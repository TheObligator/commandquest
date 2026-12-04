package forge.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.staticfiles.Location;
import io.javalin.json.JavalinJackson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.tinylog.Logger;

/**
 * Entry point for the Forge web (game) server. It only runs live games. Accounts, decks and stop
 * presets live in Convex (see docs/web-dev.md), so the site keeps working while this server is down.
 *
 * <p>Endpoints:
 * <ul>
 *   <li>{@code GET /health} — liveness check</li>
 *   <li>{@code WS  /ws} — the game socket (docs/game-protocol.md, {@link GameHub})</li>
 * </ul>
 *
 * <p>Deploys hand over between two servers, slots {@code a} and {@code b} (docs/game-host.md): each
 * also answers under {@code /<slot>/} ({@code /a/ws}, {@code /a/health}), which the tunnel routes to it,
 * and {@code POST /admin/drain} makes the old one take no new games and exit once its games are over.
 *
 * <p>Environment: {@code SLOT} ({@code a} or {@code b}; unset: no slot), {@code PORT} (default 8080), {@code WEB_DIST} (also serve the built frontend
 * from this directory), {@code ALLOWED_ORIGINS} (comma-separated site origins that may open the
 * WebSocket and read {@code /health}; unset allows any, for local dev), {@code GIT_SHA} (reported
 * by {@code /health}), {@code CONVEX_ISSUERS} (Convex deployments whose sign-ins are accepted),
 * {@code MAX_GAMES} (simultaneous games, default 4), {@code FORGE_ASSETS} (upstream forge-gui dir),
 * {@code REPLAY_SECRET} or {@code REPLAY_SECRET_FILE} (record games and send their replays to Convex,
 * docs/replays.md; unset: no replays), {@code GAME_SAVE_DIR} (save games in progress there and put them back after
 * a crash or a restart; unset: games aren't saved), {@code SLOT_FILE} (the deploy script's current slot).
 */
public final class WebServer {

    public static final int DEFAULT_PORT = 8080;

    private WebServer() {
    }

    /**
     * Settings that differ between production, dev and tests.
     *
     * @param allowedOrigins site origins allowed to use the server from a browser; empty allows any
     * @param version reported by /health, so the site can tell which build is running
     * @param tables where multiplayer tables' rosters come from; null: the Convex deployment each player signed in with
     */
    public record Options(Path webDist, Set<String> allowedOrigins, String version, ConvexAuth auth, int maxGames, TableRosters tables, String slot) {
        public Options(Path webDist, Set<String> allowedOrigins, String version, ConvexAuth auth, int maxGames, TableRosters tables) {
            this(webDist, allowedOrigins, version, auth, maxGames, tables, null);
        }

        public Options(Path webDist, Set<String> allowedOrigins, String version, ConvexAuth auth, int maxGames) {
            this(webDist, allowedOrigins, version, auth, maxGames, null, null);
        }

        public Options(Path webDist) {
            this(webDist, Set.of(), null);
        }

        public Options(Path webDist, Set<String> allowedOrigins, String version) {
            this(webDist, allowedOrigins, version, null, 4);
        }

        boolean allows(String origin) {
            return allowedOrigins.isEmpty() || (origin != null && allowedOrigins.contains(origin));
        }
    }

    public static Javalin create(Options opts) {
        return create(opts, hub -> { });
    }

    /** {@code setup}: adjusts the game hub before it serves anyone (tests shorten its timeouts). */
    static Javalin create(Options opts, java.util.function.Consumer<GameHub> setup) {
        ObjectMapper mapper = new ObjectMapper();
        GameHub hub = new GameHub(opts.auth() != null ? opts.auth() : ConvexAuth.fromEnv(), opts.maxGames(), ReplayUploads.fromEnv(), opts.tables());
        setup.accept(hub);
        long startedAt = System.currentTimeMillis();
        String slot = opts.slot();
        // Each route also under /<slot>/, which the tunnel sends to this server during a handover.
        java.util.List<String> prefixes = slot == null ? java.util.List.of("") : java.util.List.of("", "/" + slot);
        return Javalin.create(config -> {
            config.startup.showJavalinBanner = false;
            config.jsonMapper(new JavalinJackson(mapper, false));
            if (opts.webDist() != null) {
                config.staticFiles.add(opts.webDist().toAbsolutePath().toString(), Location.EXTERNAL);
            }
            // The site lives on another origin (commandquest.app) than this server
            // (game.commandquest.app), so /health needs CORS. Browsers don't apply CORS to
            // WebSockets, so the upgrade checks Origin itself: another site can't open a socket
            // with a visitor's browser.
            // /health also under both slots' paths, naming this server's slot: without the tunnel's slot routes
            // every path reaches one server, and that's how the deploy script and the site tell.
            java.util.List<String> healthPrefixes = slot == null ? prefixes : java.util.List.of("", "/a", "/b");
            for (String pre : healthPrefixes) config.routes.get(pre + "/health", ctx -> {
                String origin = ctx.header("Origin");
                if (origin != null && opts.allows(origin)) {
                    ctx.header("Access-Control-Allow-Origin", opts.allowedOrigins().isEmpty() ? "*" : origin);
                    ctx.header("Vary", "Origin");
                }
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("status", "ok");
                if (opts.version() != null) {
                    body.put("version", opts.version());
                }
                // Games in progress, including ones waiting for a player to reconnect. The nightly
                // auto-deploy (scripts/game-service.sh auto-deploy) only restarts at zero.
                body.put("games", hub.activeGames());
                if (slot != null) {
                    body.put("slot", slot);
                }
                body.put("draining", hub.draining());
                body.put("startedAt", startedAt);
                ctx.json(body);
            });
            // The deploy script announces a restart (scripts/game-service.sh): players get a countdown. It needs the
            // token in RESTART_TOKEN_FILE (requests through the tunnel come from localhost too).
            // A newer server took over (a deploy's handover): take no new games, exit once these are over.
            config.routes.post("/admin/drain", ctx -> {
                checkToken(ctx);
                hub.drain(() -> {
                    Logger.info("Drained: no games left, exiting");
                    System.exit(0);
                });
                ctx.result("ok");
            });
            config.routes.post("/admin/restart-notice", ctx -> {
                checkToken(ctx);
                int seconds = Math.max(0, Math.min(3600, Integer.parseInt(ctx.queryParamAsClass("seconds", String.class).getOrDefault("300"))));
                hub.announceRestart(seconds, "1".equals(ctx.queryParam("end")));
                ctx.result("ok");
            });
            for (String pre : prefixes) config.routes.wsBeforeUpgrade(pre + "/ws", ctx -> {
                if (!opts.allows(ctx.header("Origin"))) {
                    throw new ForbiddenResponse("Origin not allowed");
                }
            });
            for (String pre : prefixes) config.routes.ws(pre + "/ws", ws -> {
                ws.onConnect(ctx -> {
                    ctx.enableAutomaticPings();
                    hub.onConnect(ctx);
                });
                ws.onMessage(ctx -> hub.onMessage(ctx, ctx.message()));
                ws.onClose(hub::onClose);
            });
        });
    }

    /** Admin calls come from the deploy script with the secret in RESTART_TOKEN_FILE (tunnel requests come from localhost too). */
    private static void checkToken(io.javalin.http.Context ctx) {
        String want = restartToken();
        String got = ctx.header("X-Restart-Token");
        if (want == null || got == null || !java.security.MessageDigest.isEqual(want.getBytes(), got.getBytes())) {
            throw new ForbiddenResponse("No");
        }
    }

    /** The slot serving new games, from the deploy script's SLOT_FILE; null if unknown. */
    static String currentSlot(String file) {
        try {
            String s = file == null ? null : java.nio.file.Files.readString(java.nio.file.Path.of(file)).trim();
            return s != null && s.matches("[ab]") ? s : null;
        } catch (java.io.IOException e) {
            return null;
        }
    }

    /** The secret in RESTART_TOKEN_FILE, or null when there's none. */
    private static String restartToken() {
        String file = System.getenv("RESTART_TOKEN_FILE");
        try {
            String t = file == null ? null : java.nio.file.Files.readString(java.nio.file.Path.of(file)).trim();
            return t == null || t.length() < 16 ? null : t;
        } catch (java.io.IOException e) {
            return null;
        }
    }

    /** Starts Forge in the background so the first game doesn't wait ~5 s for the card index. */
    private static void warmUp(Javalin app) {
        Thread t = new Thread(() -> {
            try {
                forge.web.engine.ForgeEngine.start();
            } catch (RuntimeException e) {
                Logger.error(e, "Forge engine failed to start");
            }
        }, "forge-warmup");
        t.setDaemon(true);
        t.start();
    }

    private static String env(String name) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? null : v.trim();
    }

    public static void main(String[] args) {
        int port = env("PORT") != null ? Integer.parseInt(env("PORT")) : DEFAULT_PORT;
        Path dist = env("WEB_DIST") != null ? Path.of(env("WEB_DIST")) : null;
        if (dist != null && !Files.isDirectory(dist)) {
            Logger.warn("WEB_DIST {} is not a directory; not serving the frontend", dist);
            dist = null;
        }
        Set<String> origins = env("ALLOWED_ORIGINS") == null ? Set.of()
                : Arrays.stream(env("ALLOWED_ORIGINS").split(",")).map(String::trim)
                        .filter(o -> !o.isEmpty()).collect(Collectors.toUnmodifiableSet());
        if (origins.isEmpty()) {
            Logger.warn("ALLOWED_ORIGINS is unset: any website may connect (fine for local dev only)");
        }
        int maxGames = env("MAX_GAMES") != null ? Integer.parseInt(env("MAX_GAMES")) : 4;
        String slot = env("SLOT");
        if (slot != null && !slot.matches("[ab]")) {
            Logger.warn("SLOT {} isn't a or b; ignoring it", slot);
            slot = null;
        }
        String theSlot = slot;
        Path saves = env("GAME_SAVE_DIR") != null ? Path.of(env("GAME_SAVE_DIR")) : null;
        GameHub[] theHub = new GameHub[1];
        Javalin app = create(new Options(dist, origins, env("GIT_SHA"), ConvexAuth.fromEnv(), maxGames, null, slot), hub -> {
            theHub[0] = hub;
            if (saves != null) {
                hub.saveGamesIn(saves);
            }
            // Started while another slot is current (the Mac logged in again, or launchd restarted a server
            // that was draining): take no new games, and stop once any are over.
            String current = currentSlot(env("SLOT_FILE"));
            if (theSlot != null && current != null && !current.equals(theSlot)) {
                Logger.info("Slot {} is current, not {}: draining", current, theSlot);
                hub.drain(() -> System.exit(0));
            }
        });
        app.start(port);
        // Games saved before a crash or a restart of the Mac come back (players signing in wait for it).
        Thread restore = new Thread(theHub[0]::restoreSaved, "restore-games");
        restore.setDaemon(true);
        restore.start();
        warmUp(app);
    }
}
