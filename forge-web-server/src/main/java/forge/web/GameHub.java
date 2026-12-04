package forge.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameLogEntryType;
import forge.game.card.Card;
import forge.game.card.CounterType;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.spellability.SpellAbility;
import forge.gamemodes.match.input.InputPassPriority;
import forge.player.AutoYieldStore.TriggerDecision;
import forge.player.PlayerControllerHuman;
import forge.gamemodes.match.YieldUpdate;
import forge.gui.FThreads;
import forge.interfaces.IGameController;
import forge.web.engine.AbilitySettings;
import forge.web.engine.AutoPass;
import forge.web.engine.BrowserSeat;
import forge.web.engine.Combos;
import forge.web.engine.Decks;
import forge.web.engine.WebPlayerController;
import forge.web.engine.Explain;
import forge.web.engine.ManualActions;
import forge.web.engine.ManaTaps;
import forge.web.engine.Payment;
import forge.web.engine.Rewind;
import forge.web.engine.UseLater;
import forge.web.engine.ForgeEngine;
import forge.web.engine.GameSession;
import io.javalin.websocket.WsContext;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.tinylog.Logger;

/**
 * The game socket ({@code /ws}). Each browser signs in with its Convex token, then starts a game
 * against Forge AI and plays it: the protocol is in docs/game-protocol.md. One game per user;
 * starting another ends the old one. A game belongs to its player, not to the socket: if the
 * socket closes, the game waits {@link #reconnectGrace} for that player to sign in again (a
 * reloaded tab, a dropped connection), then ends. Signing in from another tab takes the game over.
 *
 * <p>Multiplayer tables (docs/tables.md): every player's browser sends {@code table} with the
 * table's game key and their deck. The roster comes from Convex ({@link TableRosters}); once all
 * its players are in (or {@link #gatherWait} has passed), one game starts with a human seat for
 * each of them. A player who leaves such a game for good concedes; the others play on.
 */
public final class GameHub {

    /** Simultaneous games on this server (each runs AI on the Mac's CPU). */
    private final int maxGames;
    private final ConvexAuth auth;
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, Conn> conns = new ConcurrentHashMap<>();
    /** Each user's game, by user id. */
    private final Map<String, Hosted> games = new ConcurrentHashMap<>();
    /** Where table games' rosters come from. */
    private final TableRosters rosters;
    /** Table games waiting for their players, by game key. */
    private final Map<String, Gathering> gathering = new ConcurrentHashMap<>();
    /** Tables' games that started, by game key (spectators find them here). */
    private final Map<String, TableGame> tableGames = new ConcurrentHashMap<>();
    /** How long a table's game waits for all its players before starting with whoever's there. */
    private volatile Duration gatherWait = Duration.ofSeconds(60);
    /** How long a game waits for its player after their socket closes. */
    private volatile Duration reconnectGrace = Duration.ofMinutes(5);
    private final ScheduledExecutorService timers = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "game-expiry");
        t.setDaemon(true);
        return t;
    });
    /** Engine start and game setup are slow; keep them off Jetty's threads. */
    private final ExecutorService work = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "game-setup");
        t.setDaemon(true);
        return t;
    });

    private static final class Conn {
        final WsContext ws;
        volatile String user;
        /** The game this socket is playing, if any. */
        volatile Hosted game;
        /** The game this socket is watching, if any. */
        volatile forge.web.engine.SpectatorFeed watching;

        Conn(WsContext ws) {
            this.ws = ws;
        }
    }

    /** Where finished games' replays go; null: games aren't recorded. */
    private final GameSession.ReplaySink replays;

    /** A user's game, and the socket it's currently shown on (null while they're away). */
    private static final class Hosted {
        final String user;
        final String seatName;
        volatile BrowserSeat seat;
        volatile GameSession session;
        volatile Conn conn;
        volatile ScheduledFuture<?> expiry;
        /** The last auto-pass mode the player set, for a reconnecting browser. */
        volatile String autoPass;
        /** The table this game is for (null: a quick game against AI). */
        volatile TableGame table;
        /** Put back from a save after a restart: the player is told when they come back. */
        volatile boolean restored;
        /** What they did lately and what went wrong, for their bug reports (docs/feedback.md). */
        final ReportTrail trail = new ReportTrail();
        /** When they last sent the game so far with a bug report (epoch ms). */
        volatile long lastReport;

        Hosted(String user, String seatName, Conn conn) {
            this.user = user;
            this.seatName = seatName;
            this.conn = conn;
        }

        boolean running() {
            GameSession s = session;
            return s != null && !s.isOver();
        }
    }

    /** A table's game, shared by its players' {@link Hosted}. */
    private static final class TableGame {
        final String issuer;
        final String key;
        final List<Hosted> players = new java.util.concurrent.CopyOnWriteArrayList<>();
        final java.util.concurrent.atomic.AtomicBoolean reported = new java.util.concurrent.atomic.AtomicBoolean();
        /** The game, once it started (spectators watch it). */
        volatile GameSession session;

        TableGame(String issuer, String key) {
            this.issuer = issuer;
            this.key = key;
        }
    }

    /** A table's game waiting for its players to come in with their decks. Guarded by itself. */
    private static final class Gathering {
        final String issuer;
        final String key;
        final TableRosters.Roster roster;
        /** By user ("issuer#id"), in the order they came in. */
        final Map<String, Joined> joined = new java.util.LinkedHashMap<>();
        ScheduledFuture<?> timeout;
        boolean started;

        Gathering(String issuer, String key, TableRosters.Roster roster) {
            this.issuer = issuer;
            this.key = key;
            this.roster = roster;
        }
    }

    private record Joined(Conn conn, Deck deck, Map<String, String> tokens, String deckId, JsonNode abilities, JsonNode later) {}

    private static final java.util.regex.Pattern GAME_KEY = java.util.regex.Pattern.compile("^[0-9a-f]{32}$");

    public GameHub(ConvexAuth auth, int maxGames) {
        this(auth, maxGames, null);
    }

    public GameHub(ConvexAuth auth, int maxGames, GameSession.ReplaySink replays) {
        this(auth, maxGames, replays, null);
    }

    public GameHub(ConvexAuth auth, int maxGames, GameSession.ReplaySink replays, TableRosters rosters) {
        this.auth = auth;
        this.maxGames = maxGames;
        this.replays = replays;
        this.rosters = rosters != null ? rosters : new TableRosters.Http();
    }

    /** How long a table's game waits for everyone (tests shorten it). */
    void setGatherWait(Duration wait) {
        this.gatherWait = wait;
    }

    /** When the server will restart for an update (epoch ms), announced by the deploy script; 0 for none. */
    private volatile long restartAt;
    /** The announced restart ends games in progress instead of putting them back (production's updates). */
    private volatile boolean restartEnds;

    /**
     * The server restarts in {@code seconds} (an update, from scripts/game-service.sh): tells everyone signed in now,
     * and whoever signs in before then, so they can see a countdown. {@code ends}: games in progress end then.
     */
    public void announceRestart(int seconds, boolean ends) {
        restartEnds = ends;
        restartAt = System.currentTimeMillis() + seconds * 1000L;
        for (Conn c : conns.values()) {
            if (c.user != null) {
                send(c, restartMsg());
            }
        }
        Logger.info("Restart announced in {} s", seconds);
    }

    private ObjectNode restartMsg() {
        ObjectNode o = msg("restart");
        o.put("at", restartAt);
        o.put("seconds", Math.max(0, (restartAt - System.currentTimeMillis() + 999) / 1000));
        o.put("ends", restartEnds);
        return o;
    }

    public void onConnect(WsContext ws) {
        conns.put(ws.sessionId(), new Conn(ws));
    }

    /** How long a game waits for its player to come back (tests shorten it). */
    void setReconnectGrace(Duration grace) {
        this.reconnectGrace = grace;
    }

    public void onClose(WsContext ws) {
        Conn c = conns.remove(ws.sessionId());
        if (c != null && c.watching != null) {
            c.watching.remove(ws.sessionId());
            c.watching = null;
        }
        Hosted h = c == null ? null : c.game;
        if (h == null) {
            return;
        }
        synchronized (h) {
            if (h.conn != c) {
                return;
            }
            if (h.running()) {
                away(h);
                return;
            }
        }
        endGame(h);
    }

    /** Keeps the game for a while: the player may be reloading the page or reconnecting. Call holding h. */
    private void away(Hosted h) {
        away(h, reconnectGrace);
    }

    private void away(Hosted h, Duration grace) {
        h.conn = null;
        if (h.seat != null) {
            h.seat.combos().stop();
        }
        h.expiry = timers.schedule(() -> {
            if (h.conn == null) {
                Logger.info("Game for {} ended: they didn't come back", h.user);
                endGame(h);
            }
        }, grace.toMillis(), TimeUnit.MILLISECONDS);
        Logger.info("Game for {} is waiting for them to reconnect", h.user);
    }

    public void onMessage(WsContext ws, String text) {
        Conn c = conns.get(ws.sessionId());
        if (c == null) {
            return;
        }
        JsonNode m;
        try {
            m = json.readTree(text);
        } catch (Exception e) {
            error(c, "Bad message");
            return;
        }
        String t = m.path("t").asText();
        if (t.equals("ping")) {
            send(c, msg("pong"));
            return;
        }
        if (t.equals("hello")) {
            hello(c, m.path("token").asText(null));
            return;
        }
        if (c.user == null) {
            error(c, "Sign in first");
            return;
        }
        Hosted playing = c.game;
        if (playing != null) {
            playing.trail.action(t, text);
        }
        if (inCombo(c, t, m)) {
            return;
        }
        switch (t) {
            case "start" -> {
                if (!refuseWhileDraining(c)) {
                    start(c, m);
                }
            }
            case "table" -> {
                // Already playing it here (a reload): fine. Otherwise the newer server starts it.
                Hosted cur = games.get(c.user);
                boolean resuming = cur != null && cur.table != null && cur.running() && cur.table.key.equals(m.path("key").asText(""));
                if (resuming || !refuseWhileDraining(c)) {
                    table(c, m);
                }
            }
            case "watch" -> watch(c, m.path("key").asText(""));
            case "unwatch" -> unwatch(c);
            case "ok" -> act(c, ctl -> {
                note(c, m);
                ok(c, ctl);
            });
            case "cancel" -> act(c, ctl -> {
                note(c, m);
                forge.web.engine.Payment.cancel(ctl, me(c));
            });
            case "combo" -> combo(c, m);
            case "concede" -> {
                BrowserSeat seat = seat(c);
                if (seat != null) {
                    seat.answerOpenWithDefaults(); // Forge can't take the concession while it waits on a question
                }
                rewindLeft(c);
                act(c, IGameController::concede);
            }
            case "card" -> {
                int id = m.path("id").asInt();
                act(c, ctl -> {
                    note(c, m);
                    click(c, ctl, id, null, null, m.path("confirmed").asBoolean(false));
                });
            }
            case "actions" -> {
                int id = m.path("id").asInt();
                act(c, ctl -> actions(c, ctl, id));
            }
            case "ability" -> {
                int id = m.path("id").asInt();
                int ability = m.path("ability").asInt();
                String label = m.path("label").asText(null);
                act(c, ctl -> {
                    note(c, m);
                    click(c, ctl, id, ability, label, m.path("confirmed").asBoolean(false));
                });
            }
            case "player" -> {
                int id = m.path("id").asInt();
                act(c, ctl -> {
                    Player p = game(c) == null ? null : game(c).getPlayer(id);
                    if (p != null) {
                        note(c, m);
                        BrowserSeat seat = seat(c);
                        Player me = seat == null || seat.player() == null ? null : game(c).getPlayer(seat.player().getId());
                        forge.game.spellability.SpellAbility sa = Explain.targeting(input(ctl));
                        String why = me == null || sa == null || sa.canTarget(p) ? null : Explain.whyNotTarget(sa, p, me);
                        if (why != null) {
                            notice(c, why);
                        }
                        ctl.selectPlayer(p.getView(), null);
                    }
                });
            }
            case "picks" -> act(c, ctl -> picks(c, ctl, m.path("picks"), m.path("ok").asBoolean(true)));
            case "stack" -> {
                // A spell or ability on the stack, picked as a target (Negate and other counterspells).
                int id = m.path("id").asInt();
                act(c, ctl -> {
                    Game g = game(c);
                    if (g == null) {
                        return;
                    }
                    for (forge.game.spellability.SpellAbilityStackInstance si : g.getStack()) {
                        if (si.getId() == id) {
                            ctl.selectStackItem(si.getView());
                            return;
                        }
                    }
                });
            }
            case "answer" -> {
                BrowserSeat seat = seat(c);
                if (seat != null) {
                    note(c, m);
                    seat.answer(m.path("id").asInt(), m.path("choice"), m.path("text").asText(null));
                }
            }
            case "stops" -> stops(c, m.path("stops"));
            case "yield" -> yieldTo(c, m.path("key").asText(""), m.path("autoYield"), m.path("decision").asText(null), m.path("everyCopy"));
            case "later" -> later(c, m);
            case "manual" -> manual(c, m);
            case "payFree" -> payFree(c);
            case "manaOptions" -> manaOptions(c, m.path("ids"));
            case "tapForMana" -> tapForMana(c, m);
            case "payPool" -> payPool(c, m);
            case "library" -> library(c, m);
            case "libraryCards" -> libraryCards(c, m.path("top").asInt(0), m.path("log").asBoolean(false), m.path("owner").asInt(-1));
            case "letSearch" -> letSearch(c, m.path("to").asInt(-1), true);
            case "endSearch" -> letSearch(c, m.path("owner").asInt(-1), false);
            case "details" -> details(c, m.path("id").asInt());
            case "counter" -> counter(c, m.path("id").asInt(), m.path("type").asText(""), m.path("delta").asInt());
            case "yieldsOff" -> act(c, ctl -> {
                ctl.setDisableAutoYields(m.path("off").asBoolean());
                BrowserSeat seat = seat(c);
                if (seat != null) {
                    seat.refresh();
                }
            });
            case "autopass" -> autoPass(c, m.path("mode").asText(null));
            case "rewind" -> rewind(c, m);
            case "report" -> report(c, m.path("replay").asBoolean(true));
            default -> error(c, "Unknown message: " + t);
        }
    }

    private void hello(Conn c, String token) {
        work.execute(() -> {
            try {
                String user = auth.verify(token);
                // Just started: games saved before a crash are being put back; this player's may be one.
                restoredAll.await(2, TimeUnit.MINUTES);
                c.user = user;
                Hosted h = games.get(user);
                boolean resume = h != null && h.running() && h.seat != null;
                ObjectNode hello = msg("hello");
                hello.put("game", resume);
                if (resume) {
                    hello.put("autoPass", h.autoPass);
                }
                send(c, hello);
                if (restartAt > System.currentTimeMillis()) {
                    send(c, restartMsg());
                }
                if (resume) {
                    resume(c, h);
                }
            } catch (Exception e) {
                Logger.info("Sign-in refused: {}", e.getMessage());
                error(c, "Sign-in failed: " + e.getMessage());
                c.ws.closeSession(4401, "sign-in failed");
            }
        });
    }

    /** Shows the player's game on this socket (a reload, a reconnect, or another tab taking it over). */
    private void resume(Conn c, Hosted h) {
        Conn old;
        synchronized (h) {
            ScheduledFuture<?> expiry = h.expiry;
            if (expiry != null) {
                expiry.cancel(false);
                h.expiry = null;
            }
            old = h.conn;
            h.conn = c;
            c.game = h;
        }
        if (old != null && old != c) {
            old.game = null;
            send(old, msg("moved"));
        }
        Logger.info("{} is back in their game", h.user);
        FThreads.invokeInEdtLater(h.seat::replay); // reads the game view, like every other action
        if (h.restored) {
            h.restored = false;
            ObjectNode note = msg("notice");
            note.put("message", "The game server restarted, and your game was put back as it was at the last quiet moment. "
                    + "Effects that lasted until end of turn are gone.");
            send(c, note);
        }
    }

    private volatile boolean draining;

    /** A newer server has taken over: no new games here. */
    public boolean draining() {
        return draining;
    }

    /**
     * Stops taking new games (a deploy's handover: a newer server takes them) and runs {@code onEmpty}
     * once no game is left, after a grace period for players coming back to one.
     */
    public void drain(Runnable onEmpty) {
        drain(onEmpty, 30_000);
    }

    /** {@code graceMs}: how long before the first check (tests shorten it). */
    void drain(Runnable onEmpty, long graceMs) {
        if (draining) {
            return;
        }
        draining = true;
        Logger.info("Draining: {} game(s) left; new games go to the newer server", activeGames());
        java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();
        timers.scheduleWithFixedDelay(() -> {
            if (activeGames() == 0 && gathering.isEmpty() && restoredAll.getCount() == 0 && done.compareAndSet(false, true)) {
                onEmpty.run();
            }
        }, graceMs, Math.max(100, Math.min(10_000, graceMs)), TimeUnit.MILLISECONDS);
    }

    /** A draining server takes no new games: the browser reconnects to the newer server and asks again. */
    private boolean refuseWhileDraining(Conn c) {
        if (!draining) {
            return false;
        }
        send(c, msg("serverMoved"));
        return true;
    }

    /** Games that haven't ended, including ones waiting for their players to reconnect. */
    public long activeGames() {
        return games.values().stream().filter(Hosted::running).map(h -> h.session).distinct().count();
    }

    private void start(Conn c, JsonNode m) {
        Hosted previous = games.get(c.user); // one game per user, even across tabs
        if (previous != null) {
            Conn other = previous.conn;
            endGame(previous);
            if (other != null && other != c) {
                send(other, msg("replaced"));
            }
        }
        if (activeGames() >= maxGames) {
            error(c, "The game server is full right now. Try again in a few minutes.");
            return;
        }
        int opponents = Math.max(1, Math.min(3, m.path("opponents").asInt(3)));
        work.execute(() -> {
            try {
                ForgeEngine.start();
                boolean freePlay = m.path("freePlay").asBoolean(true);
                Deck mine = Decks.fromJson(m.path("deck"), freePlay);
                List<GameSession.Seat> seats = new ArrayList<>();
                int rewindLevel = m.path("rewind").asInt(0);
                String name = m.path("name").asText("You").trim();
                name = name.isEmpty() || name.length() > 40 || name.startsWith("AI ") ? "You" : name;
                Hosted h = new Hosted(c.user, name, c);
                // Messages go to whichever socket shows the game now (none while the player is away).
                BrowserSeat seat = new BrowserSeat(json, s -> {
                    Conn to = h.conn;
                    if (to != null) {
                        sendRaw(to, s);
                    }
                });
                seat.setFreePlay(freePlay);
                seat.setDeck(m.path("deck").path("id").asText(null), m.path("deck").path("abilities"), m.path("deck").path("later"));
                h.seat = seat;
                seats.add(new GameSession.Seat(name, mine, seat, deckArt(m.path("deck"))));
                List<Deck> ai = Decks.randomPrecons(opponents);
                for (int i = 0; i < ai.size(); i++) {
                    seats.add(new GameSession.Seat("AI " + (i + 1), ai.get(i), null));
                }
                games.put(c.user, h);
                c.game = h;
                List<SavedGames.SeatSave> saves = new ArrayList<>();
                saves.add(new SavedGames.SeatSave(name, c.user, deckArt(m.path("deck")), m.path("deck").path("id").asText(null),
                        m.path("deck").path("abilities"), m.path("deck").path("later"), freePlay));
                for (int i = 0; i < ai.size(); i++) {
                    saves.add(new SavedGames.SeatSave("AI " + (i + 1), null, null, null, null, null, false));
                }
                Saving saving = saving(null, seats, saves, rewindLevel, null);
                h.session = GameSession.startCommander(seats,
                        withSaving(new GameSession.Options(rewindLevel, replays, Map.of(name, c.user)), saving, null));
                forgetWhenOver(h.session, saving);
                Logger.info("Game started for {} ({} AI)", c.user, ai.size());
            } catch (IllegalArgumentException e) {
                error(c, e.getMessage());
            } catch (RuntimeException e) {
                Logger.error(e, "Couldn't start a game");
                error(c, "Couldn't start the game: " + e.getMessage());
            }
        });
    }

    /**
     * Joins a table's game: {@code {t:"table", key, deck}}. The player has to be on the roster Convex
     * has for the key. The game starts once everyone on it has joined.
     */
    private void table(Conn c, JsonNode m) {
        String key = m.path("key").asText("");
        int hash = c.user.lastIndexOf('#');
        if (!GAME_KEY.matcher(key).matches() || hash <= 0) {
            error(c, "That isn't a table's game.");
            return;
        }
        String issuer = c.user.substring(0, hash);
        String userId = c.user.substring(hash + 1);
        Hosted current = games.get(c.user);
        if (current != null && current.table != null && current.table.key.equals(key) && current.running()) {
            resume(c, current);   // already playing it (another tab, or a repeated message): show it here
            return;
        }
        work.execute(() -> {
            try {
                Gathering g = gathering.get(key);
                if (g == null) {
                    TableRosters.Roster roster = rosters.fetch(issuer, key);
                    if (roster == null) {
                        ObjectNode gone = msg("tableGone");
                        gone.put("message", "This table's game isn't on any more.");
                        send(c, gone);
                        return;
                    }
                    g = gathering.computeIfAbsent(key, k -> gather(issuer, k, roster));
                }
                if (!g.issuer.equals(issuer) || g.roster.players().stream().noneMatch(p -> p.user().equals(userId))) {
                    error(c, "You're not playing at this table.");
                    return;
                }
                ForgeEngine.start();
                Deck deck = Decks.fromJson(m.path("deck"), g.roster.freePlay());
                Map<String, String> tokens = deckArt(m.path("deck"));
                boolean everyone;
                synchronized (g) {
                    if (g.started) {
                        ObjectNode gone = msg("tableGone");
                        gone.put("message", "This table's game started without you.");
                        send(c, gone);
                        return;
                    }
                    g.joined.put(c.user, new Joined(c, deck, tokens, m.path("deck").path("id").asText(null), m.path("deck").path("abilities"), m.path("deck").path("later")));
                    everyone = g.joined.size() >= g.roster.players().size();
                }
                if (everyone) {
                    launch(g);
                } else {
                    gatherStatus(g);
                }
            } catch (IllegalArgumentException e) {
                error(c, e.getMessage());
            } catch (Exception e) {
                Logger.warn(e, "Couldn't join a table's game");
                error(c, "Couldn't reach the table: " + e.getMessage());
            }
        });
    }

    /**
     * Watch a table's game as a spectator: someone the table lists as watching (its roster, fetched
     * now, so people who started watching after the game began are there). Before the game has
     * started they're told to wait ({@code watchWaiting}) and the browser asks again.
     */
    private void watch(Conn c, String key) {
        int hash = c.user.lastIndexOf('#');
        if (!GAME_KEY.matcher(key).matches() || hash <= 0) {
            error(c, "That isn't a table's game.");
            return;
        }
        String issuer = c.user.substring(0, hash);
        String userId = c.user.substring(hash + 1);
        work.execute(() -> {
            try {
                TableRosters.Roster roster = rosters.fetch(issuer, key);
                if (roster == null) {
                    ObjectNode gone = msg("tableGone");
                    gone.put("message", "This table's game isn't on any more.");
                    send(c, gone);
                    return;
                }
                if (roster.players().stream().anyMatch(p -> p.user().equals(userId))) {
                    error(c, "You're playing at this table.");
                    return;
                }
                if (roster.watchers().stream().noneMatch(p -> p.user().equals(userId))) {
                    error(c, "You're not watching this table.");
                    return;
                }
                TableGame table = tableGames.get(key);
                if (table == null && draining) {
                    send(c, msg("serverMoved"));   // a new game starts on the newer server
                    return;
                }
                GameSession session = table == null ? null : table.session;
                forge.web.engine.SpectatorFeed feed = session == null ? null : session.spectators(roster.spectatorsSeeAll());
                if (feed == null) {
                    send(c, msg("watchWaiting"));
                    return;
                }
                unwatch(c);
                c.watching = feed;
                ObjectNode ok = msg("watching");
                ok.put("seeAll", feed.seeAll());
                send(c, ok);
                feed.add(c.ws.sessionId(), s -> sendRaw(c, s));
                Logger.info("Someone is watching a table's game ({} watching)", feed.size());
            } catch (Exception e) {
                Logger.warn(e, "Couldn't watch a table's game");
                error(c, "Couldn't reach the table: " + e.getMessage());
            }
        });
    }

    private void unwatch(Conn c) {
        forge.web.engine.SpectatorFeed feed = c.watching;
        if (feed != null) {
            feed.remove(c.ws.sessionId());
            c.watching = null;
        }
    }

    private Gathering gather(String issuer, String key, TableRosters.Roster roster) {
        Gathering g = new Gathering(issuer, key, roster);
        g.timeout = timers.schedule(() -> work.execute(() -> launch(g)), gatherWait.toMillis(), TimeUnit.MILLISECONDS);
        return g;
    }

    /** Tells everyone waiting for a table's game who's still to come. */
    private void gatherStatus(Gathering g) {
        List<Conn> to = new ArrayList<>();
        ObjectNode o = msg("tableWaiting");
        synchronized (g) {
            o.put("joined", g.joined.size());
            o.put("total", g.roster.players().size());
            ArrayNode waiting = o.putArray("waitingFor");
            for (TableRosters.Player p : g.roster.players()) {
                if (!g.joined.containsKey(g.issuer + "#" + p.user())) {
                    waiting.add(p.name());
                }
            }
            g.joined.values().forEach(j -> to.add(j.conn()));
        }
        o.put("seconds", gatherWait.toSeconds());
        to.forEach(c -> send(c, o));
    }

    /** Starts a table's game with the players who came: everyone, or whoever had joined when the wait ran out. */
    private void launch(Gathering g) {
        List<Map.Entry<String, Joined>> joined;
        synchronized (g) {
            if (g.started) {
                return;
            }
            g.started = true;
            if (g.timeout != null) {
                g.timeout.cancel(false);
            }
            joined = new ArrayList<>(g.joined.entrySet());
        }
        gathering.remove(g.key, g);
        TableGame table = new TableGame(g.issuer, g.key);
        if (joined.isEmpty()) {
            tableOver(table);
            return;
        }
        if (activeGames() >= maxGames) {
            joined.forEach(e -> error(e.getValue().conn(), "The game server is full right now. Try again in a few minutes."));
            tableOver(table);
            return;
        }
        try {
            ForgeEngine.start();
            List<GameSession.Seat> seats = new ArrayList<>();
            Map<String, String> users = new java.util.LinkedHashMap<>();
            Set<String> names = new HashSet<>();
            List<String> missing = new ArrayList<>();
            for (TableRosters.Player p : g.roster.players()) {
                if (joined.stream().noneMatch(e -> e.getKey().equals(g.issuer + "#" + p.user()))) {
                    missing.add(p.name());
                }
            }
            for (Map.Entry<String, Joined> e : joined) {
                String user = e.getKey();
                Joined j = e.getValue();
                Hosted previous = games.get(user); // one game per user
                if (previous != null) {
                    Conn other = previous.conn;
                    endGame(previous);
                    if (other != null && other != j.conn()) {
                        send(other, msg("replaced"));
                    }
                }
                String rosterName = g.roster.players().stream().filter(p -> user.equals(g.issuer + "#" + p.user()))
                        .map(TableRosters.Player::name).findFirst().orElse("Player");
                String name = seatName(rosterName, names);
                Hosted h = new Hosted(user, name, j.conn());
                h.table = table;
                BrowserSeat seat = new BrowserSeat(json, s -> {
                    Conn to = h.conn;
                    if (to != null) {
                        sendRaw(to, s);
                    }
                });
                seat.setFreePlay(g.roster.freePlay());
                seat.setDeck(j.deckId(), j.abilities(), j.later());
                h.seat = seat;
                seats.add(new GameSession.Seat(name, j.deck(), seat, j.tokens()));
                users.put(name, user);
                table.players.add(h);
            }
            int ai = Math.max(g.roster.ai(), seats.size() < 2 ? 2 - seats.size() : 0);
            List<Deck> aiDecks = Decks.randomPrecons(Math.min(ai, 8 - seats.size()));
            for (int i = 0; i < aiDecks.size(); i++) {
                seats.add(new GameSession.Seat("AI " + (i + 1), aiDecks.get(i), null));
            }
            for (Hosted h : table.players) {
                games.put(h.user, h);
                Conn c = h.conn;
                synchronized (h) {
                    if (c != null && conns.get(c.ws.sessionId()) == c) {
                        c.game = h;
                    } else {
                        away(h);   // their socket closed while the others were joining
                    }
                }
            }
            List<SavedGames.SeatSave> saves = new ArrayList<>();
            for (GameSession.Seat seat : seats) {
                String user = users.get(seat.name());
                Joined j = user == null ? null : joined.stream().filter(e -> e.getKey().equals(user)).map(Map.Entry::getValue).findFirst().orElse(null);
                saves.add(j == null
                        ? new SavedGames.SeatSave(seat.name(), null, null, null, null, null, false)
                        : new SavedGames.SeatSave(seat.name(), user, seat.tokenArt(), j.deckId(), j.abilities(), j.later(), g.roster.freePlay()));
            }
            Saving saving = saving(null, seats, saves, g.roster.rewind(), table);
            GameSession session = GameSession.startCommander(seats, withSaving(new GameSession.Options(g.roster.rewind(), replays, users), saving, null));
            forgetWhenOver(session, saving);
            for (Hosted h : table.players) {
                h.session = session;
            }
            table.session = session;
            tableGames.put(table.key, table);
            session.onOver(() -> tableOver(table));
            if (!missing.isEmpty()) {
                ObjectNode note = msg("notice");
                note.put("message", String.join(", ", missing) + " didn't join in time: the game started without them.");
                table.players.forEach(h -> {
                    Conn c = h.conn;
                    if (c != null) {
                        send(c, note);
                    }
                });
            }
            Logger.info("Table game started: {} players, {} AI", table.players.size(), aiDecks.size());
        } catch (RuntimeException e) {
            Logger.error(e, "Couldn't start a table's game");
            for (Hosted h : table.players) {
                games.remove(h.user, h);
                Conn c = h.conn;
                if (c != null && c.game == h) {
                    c.game = null;
                }
            }
            joined.forEach(j -> error(j.getValue().conn(), "Couldn't start the game: " + e.getMessage()));
            tableOver(table);
        }
    }

    // ---- Saved games: carried on after a crash or a restart of the Mac (SavedGames, GameSave) ----

    private volatile SavedGames saved;
    /** Open once games saved before this server started are back (or when nothing is saved). */
    private volatile java.util.concurrent.CountDownLatch restoredAll = new java.util.concurrent.CountDownLatch(0);
    /** How long a restored game waits for its players to come back. */
    private static final Duration RESTORED_GRACE = Duration.ofMinutes(15);

    /** Save games in progress in {@code dir}. */
    public void saveGamesIn(java.nio.file.Path dir) {
        saved = new SavedGames(dir);
        restoredAll = new java.util.concurrent.CountDownLatch(1);   // until restoreSaved has run
    }

    /** A game being saved: its folder and how to write it. */
    private record Saving(String id, java.util.function.Consumer<ObjectNode> sink) {}

    /** Starts saving a game (null when saving is off or its folder can't be made). {@code id}: an existing folder (a restore). */
    private Saving saving(String id, List<GameSession.Seat> seats, List<SavedGames.SeatSave> saves, int rewind, TableGame table) {
        SavedGames store = saved;
        if (store == null) {
            return null;
        }
        try {
            String gid = id != null ? id : store.begin(seats.stream().map(GameSession.Seat::deck).toList());
            String issuer = table == null ? null : table.issuer;
            String key = table == null ? null : table.key;
            return new Saving(gid, save -> store.write(gid, saves, rewind, issuer, key, save));
        } catch (java.io.IOException e) {
            Logger.warn(e, "Couldn't start saving a game; it can't be restored after a crash");
            return null;
        }
    }

    private static GameSession.Options withSaving(GameSession.Options o, Saving saving, JsonNode restore) {
        return saving == null && restore == null ? o : o.withSaving(restore, saving == null ? null : saving.sink());
    }

    private void forgetWhenOver(GameSession session, Saving saving) {
        SavedGames store = saved;
        if (saving != null && store != null) {
            session.onOver(() -> store.delete(saving.id()));
        }
    }

    /**
     * Puts back the games saved before this server started (a crash, or the Mac restarting): each starts
     * again from its last save and waits for its players, who are told what happened when they come back.
     * Players signing in meanwhile wait for this.
     */
    public void restoreSaved() {
        try {
            SavedGames store = saved;
            if (store == null) {
                return;
            }
            List<SavedGames.Loaded> list = store.load();
            if (list.isEmpty()) {
                return;
            }
            ForgeEngine.start();
            for (SavedGames.Loaded l : list) {
                try {
                    restore(l);
                } catch (RuntimeException e) {
                    Logger.error(e, "Couldn't restore saved game {}", l.id());
                    store.delete(l.id());
                }
            }
        } finally {
            restoredAll.countDown();
        }
    }

    private void restore(SavedGames.Loaded l) {
        TableGame table = l.tableKey() == null ? null : new TableGame(l.tableIssuer(), l.tableKey());
        List<GameSession.Seat> seats = new ArrayList<>();
        List<Hosted> hosts = new ArrayList<>();
        Map<String, String> users = new java.util.LinkedHashMap<>();
        for (int i = 0; i < l.seats().size(); i++) {
            SavedGames.SeatSave s = l.seats().get(i);
            if (s.user() == null) {
                seats.add(new GameSession.Seat(s.name(), l.decks().get(i), null));
                continue;
            }
            Hosted h = new Hosted(s.user(), s.name(), null);
            h.table = table;
            h.restored = true;
            BrowserSeat seat = new BrowserSeat(json, msg -> {
                Conn to = h.conn;
                if (to != null) {
                    sendRaw(to, msg);
                }
            });
            seat.setFreePlay(s.freePlay());
            seat.setDeck(s.deckId(), s.abilities(), s.later());
            h.seat = seat;
            seats.add(new GameSession.Seat(s.name(), l.decks().get(i), seat, s.art()));
            users.put(s.name(), s.user());
            hosts.add(h);
            if (table != null) {
                table.players.add(h);
            }
        }
        Saving saving = saving(l.id(), seats, l.seats(), l.rewind(), table);
        GameSession session = GameSession.startCommander(seats, withSaving(new GameSession.Options(l.rewind(), replays, users), saving, l.game()));
        forgetWhenOver(session, saving);
        for (Hosted h : hosts) {
            h.session = session;
            Hosted previous = games.put(h.user, h);
            if (previous != null && previous != h) {
                endGame(previous);
            }
            synchronized (h) {
                away(h, RESTORED_GRACE);
            }
        }
        // Players come back to the game as it was saved, not to the new game's opening underneath it
        // (signing in waits for restoreSaved).
        try {
            if (!session.awaitRestored(60_000)) {
                Logger.warn("Saved game {} took over a minute to put back", l.id());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (table != null) {
            table.session = session;
            tableGames.put(table.key, table);
            session.onOver(() -> tableOver(table));
        }
        Logger.info("Restored a saved game for {} ({} seats)", users.values(), seats.size());
    }

    /** A seat name for a player: their name, made unique at this table, never one an AI seat uses. */
    static String seatName(String name, Set<String> taken) {
        String base = name == null ? "" : name.trim();
        if (base.isEmpty() || base.length() > 40 || base.regionMatches(true, 0, "AI ", 0, 3)) {
            base = "Player";
        }
        String n = base;
        for (int i = 2; !taken.add(n.toLowerCase(java.util.Locale.ROOT)); i++) {
            n = base + " " + i;
        }
        return n;
    }

    private static final java.util.regex.Pattern SCRYFALL_ID =
            java.util.regex.Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    /** The deck's art: its token art and the printings its cards are shown in ({@link Decks#cardArt}). */
    private static Map<String, String> deckArt(JsonNode deck) {
        Map<String, String> art = tokenArt(deck.path("tokens"));
        art.putAll(Decks.cardArt(deck));
        return art;
    }

    /** The deck's token art from the browser: identity -> Scryfall id (checked, at most 200). */
    private static Map<String, String> tokenArt(JsonNode tokens) {
        Map<String, String> art = new java.util.HashMap<>();
        if (tokens.isObject()) {
            tokens.fields().forEachRemaining(e -> {
                String id = e.getValue().asText("");
                if (art.size() < 200 && e.getKey().length() <= 120 && e.getKey().contains("|") && SCRYFALL_ID.matcher(id).matches()) {
                    art.put(e.getKey(), id);
                }
            });
        }
        return art;
    }

    /** Runs a player action on Forge's UI thread, where its input handling expects it. */
    private void act(Conn c, java.util.function.Consumer<IGameController> action) {
        IGameController ctl = controller(c);
        if (ctl == null) {
            return;
        }
        Hosted h = c.game;
        FThreads.invokeInEdtLater(() -> {
            try {
                action.accept(ctl);
            } catch (RuntimeException e) {
                Logger.warn(e, "Player action failed");
                if (h != null) {
                    h.trail.error(e);
                }
            }
        });
    }

    /** A bug report sends the game so far at most this often. */
    private static final long REPORT_EVERY_MS = 15_000;

    /**
     * The player is sending a bug report (docs/feedback.md): answers what they did lately, what went
     * wrong for them and Forge's crash reports since their game started, plus a token for the game so
     * far (the whole table, every hand) unless {@code replay} is false, which goes straight to Convex:
     * it's too big for this socket.
     */
    private void report(Conn c, boolean replay) {
        Hosted h = c.game;
        ObjectNode o = msg("report");
        if (h == null) {
            send(c, o);
            return;
        }
        h.trail.actions().forEach(o.putArray("actions")::add);
        h.trail.errors().forEach(o.putArray("errors")::add);
        ArrayNode engine = o.putArray("engine");
        forge.web.engine.EngineErrors.since(h.trail.startedAt).forEach(e -> engine.add(e.line()));
        GameSession s = h.session;
        forge.web.engine.Recording rec = s == null ? null : s.recording();
        long now = System.currentTimeMillis();
        if (!replay || rec == null || replays == null || now - h.lastReport < REPORT_EVERY_MS) {
            send(c, o);
            return;
        }
        h.lastReport = now;
        work.execute(() -> {
            byte[] body;
            try {
                body = rec.soFar();
            } catch (Exception e) {
                Logger.warn(e, "Couldn't write the game so far for a bug report");
                send(c, o);
                return;
            }
            replays.forReport(body, h.user).orTimeout(40, TimeUnit.SECONDS).whenComplete((token, err) -> {
                if (token != null) {
                    o.put("token", token);
                }
                send(c, o);
            });
        });
    }

    /**
     * Clicks a card for this player (Forge decides what that does). {@code ability}: the one picked
     * from the card's menu, which answers Forge's "which ability?" if it asks. If the click does
     * nothing, the browser gets a {@code notice} saying why.
     */
    private void click(Conn c, IGameController ctl, int id, Integer ability, String label, boolean confirmed) {
        Game g = game(c);
        BrowserSeat seat = seat(c);
        Player who = g == null || seat == null || seat.player() == null ? null : g.getPlayer(seat.player().getId());
        // The faded Treasure you sacrificed for mana that's still in your pool: clicking it takes that back.
        if (who != null && ability == null && priorityInput(ctl) && forge.web.engine.SacUndo.isIt(g, who, id, seat.rewind())) {
            String[] why = {null};
            java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
            g.getAction().invoke(() -> {   // on the game thread, while Forge waits on your priority
                try {
                    why[0] = forge.web.engine.SacUndo.undo(g, who, seat.rewind());
                } finally {
                    done.countDown();
                    seat.refresh();
                }
            });
            try {
                done.await(10, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (why[0] != null) {
                notice(c, why[0]);
            } else if (ctl instanceof PlayerControllerHuman h && h.getInputProxy().getInput() instanceof InputPassPriority inp) {
                FThreads.invokeInEdtLater(inp::showMessageInitial);   // the prompt again, for the game as it is now
            }
            return;
        }
        Card card = g == null ? null : g.findById(id);
        if (card == null || seat == null) {
            return;
        }
        // Your permanent you tapped for mana that's still in your pool: clicking it again takes that back.
        // Only while Forge waits on you to act (the game thread is parked), like desktop Forge's undo.
        if (ability == null && who != null && priorityInput(ctl) && g.getPhaseHandler().getPriorityPlayer() == who
                && forge.web.engine.ManaUndo.undoable(g, who, card) != null) {
            g.getAction().invoke(() -> {   // on the game thread, like tapping for mana (tapForMana)
                try {
                    forge.web.engine.ManaUndo.untap(g, who, card);
                } finally {
                    seat.refresh();
                }
            });
            return;
        }
        if (who != null && ability == null && forge.web.engine.AutoPay.release(ctl, who, card)) {
            return;   // one of the lands auto-pay tapped: untap just that one, the rest stays floating
        }
        // A click while auto-paid mana waits: take that back first, unless it's another mana source of yours to pay
        // with alongside it (swapping one auto-paid land for another).
        if (who != null && forge.web.engine.AutoPay.held(ctl) != null
                && !(card.getController() == who && !card.isTapped() && card.isInPlay()
                        && !forge.gamemodes.match.input.InputPayMana.getAllManaAbilities(card, who).isEmpty())) {
            forge.web.engine.AutoPay.undo(ctl, who);
        }
        if (who != null && priorityInput(ctl) && Explain.noTargets(card, who, ability, label)) {
            notice(c, Explain.noTargetsReason(card, who, ability, label));
            return;
        }
        // A spell a permanent will counter the moment it's cast (Chalice of the Void): ask first.
        // "Cast anyway" sends the same click back with confirmed.
        String countered = who != null && !confirmed && priorityInput(ctl) && g.getPhaseHandler().getPriorityPlayer() == who
                ? forge.web.engine.CounterWarning.check(card, who, ability, label) : null;
        if (countered != null) {
            ObjectNode o = msg("castWarning");
            o.put("id", id);
            if (ability != null) {
                o.put("ability", ability);
            }
            if (label != null) {
                o.put("label", label);
            }
            o.put("message", countered);
            send(c, o);
            return;
        }
        // A Treasure about to be sacrificed for mana: save the game first, so it can be taken back while its mana is unspent.
        if (who != null && priorityInput(ctl) && g.getPhaseHandler().getPriorityPlayer() == who
                && forge.web.engine.SacUndo.sacForManaNow(card, who)) {
            com.fasterxml.jackson.databind.node.ObjectNode look = seat.cardJson(card);
            java.util.concurrent.CountDownLatch saved = new java.util.concurrent.CountDownLatch(1);
            g.getAction().invoke(() -> {
                try {
                    forge.web.engine.SacUndo.capture(g, who, card, look, seat.rewind());
                } finally {
                    saved.countDown();
                }
            });
            try {
                saved.await(10, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        boolean used;
        seat.prefer(ability, label);
        try {
            used = ctl.selectCard(card.getView(), null, null);
        } finally {
            seat.prefer(null, null);
        }
        Player me = seat.player() == null ? null : g.getPlayer(seat.player().getId());
        if (!used && me != null) {
            ObjectNode o = msg("notice");
            String why = Explain.whyNotTarget(Explain.targeting(input(ctl)), card, me);
            o.put("message", why != null ? why : Explain.whyNot(g, me, card, priorityInput(ctl)));
            send(c, o);
        }
    }

    /** The card's abilities for its menu: everything Forge lists for this player, and whether each can be used now. */
    private void actions(Conn c, IGameController ctl, int id) {
        Game g = game(c);
        BrowserSeat seat = seat(c);
        Card card = g == null ? null : g.findById(id);
        Player me = card == null || seat == null || seat.player() == null ? null : g.getPlayer(seat.player().getId());
        ObjectNode o = msg("actions");
        o.put("id", id);
        ArrayNode list = o.putArray("actions");
        if (me != null) {
            boolean canAct = priorityInput(ctl) && g.getPhaseHandler().getPriorityPlayer() == me;
            // By id, and by text for abilities Forge rebuilds on each listing (alternative costs).
            Set<Integer> playable = new HashSet<>();
            boolean noTargets = false;
            Set<String> playableText = new HashSet<>();
            if (canAct) {
                for (SpellAbility sa : card.getAllPossibleAbilities(me, true)) {
                    if (!Explain.hasTargets(sa, me)) {
                        noTargets = true;
                        continue;
                    }
                    playable.add(sa.getId());
                    playableText.add(sa.getView().getDescription());
                }
            }
            Set<String> seen = new HashSet<>();
            for (SpellAbility sa : card.getAllPossibleAbilities(me, false)) {
                String label = sa.getView().getDescription();
                if (label == null || label.isBlank() || !seen.add(label)) {
                    continue;
                }
                ObjectNode a = list.addObject();
                a.put("ability", sa.getId());
                a.put("label", label);
                a.put("enabled", playable.contains(sa.getId()) || playableText.contains(label));
                if (UseLater.applies(sa) && (card.getController() == me || card.getOwner() == me)) {
                    a.put("later", sa.getRestrictions().isSorcerySpeed() ? "sorcery" : "any");
                }
            }
            if (playable.isEmpty()) {
                o.put("reason", noTargets ? Explain.noTargetsReason(card, me, null, null) : Explain.whyNot(g, me, card, priorityInput(ctl)));
            }
            if (canSee(card, seat.player())) {
                o.set("triggers", AbilitySettings.list(card, me, json));
            }
        }
        send(c, o);
    }

    private static boolean canSee(Card card, PlayerView me) {
        forge.game.card.CardView cv = card.getView();
        return cv.canBeShownTo(me) && (!cv.isFaceDown() || cv.canFaceDownBeShownTo(me));
    }

    /**
     * Auto-yield to an ability (Forge's yield key: this ability of this card), and for an optional
     * trigger, always answer yes (ACCEPT), no (DECLINE) or ask (ASK). {@code everyCopy}: for every copy of
     * the ability (the default), or only this card's.
     */
    private void yieldTo(Conn c, String key, JsonNode autoYield, String decision, JsonNode everyCopy) {
        if (key.isEmpty() || key.length() > 1000) {
            return;
        }
        act(c, ctl -> {
            boolean scope = ctl.getYieldController().isAbilityScope();
            if (everyCopy.isBoolean() && ctl instanceof WebPlayerController w) {
                w.setEveryCopy(key, everyCopy.asBoolean());
            }
            if (autoYield.isBoolean()) {
                ctl.setShouldAutoYield(key, autoYield.asBoolean(), scope);
            }
            if (decision != null) {
                try {
                    ctl.setTriggerDecision(key, TriggerDecision.valueOf(decision), scope);
                } catch (IllegalArgumentException e) {
                    return;
                }
            }
            BrowserSeat seat = seat(c);
            if (seat != null) {
                seat.refresh();
            }
        });
    }

    /** Not while a combo is being recorded: they're no part of playing it. */
    private static final Set<String> NOT_IN_RECORDING = Set.of("manual", "payFree", "library", "counter", "rewind", "autopass", "letSearch", "endSearch");

    /**
     * While this player runs a combo it plays for them, so their own moves are ignored (the browser may send
     * some by itself); while they record one, what can't be recorded is refused. True: nothing more to do.
     */
    private boolean inCombo(Conn c, String t, JsonNode m) {
        BrowserSeat seat = seat(c);
        if (seat == null) {
            return false;
        }
        boolean running = seat.combos().running();
        if (running && t.equals("concede")) {
            seat.combos().stop();
            return false;
        }
        boolean answering = t.equals("rewind") && !Set.of("ask", "change").contains(m.path("action").asText("ask"));
        boolean refused = NOT_IN_RECORDING.contains(t) && !answering && (running || seat.combos().recording());
        if (refused) {
            notice(c, running ? "Your combo is running. Stop it first." : "That can't be part of a combo. Stop recording first.");
        }
        return refused || (running && Combos.MOVES.contains(t));
    }

    /** This move, for the combo being recorded (if any). */
    private void note(Conn c, JsonNode m) {
        BrowserSeat seat = seat(c);
        if (seat != null && seat.combos().recording()) {
            try {
                seat.combos().note(m);
            } catch (RuntimeException e) {
                Logger.warn(e, "Couldn't record a move");
                seat.combos().cancelRecording();
            }
        }
    }

    /**
     * Combos ({@link Combos}): {@code action} {@code record}, {@code keep} ({@code name}, {@code ref}), {@code discard}; {@code run}
     * ({@code id}, {@code times}, 0 until stopped), {@code stop}; {@code rename} ({@code id}, {@code name}), {@code remove} ({@code id}).
     */
    private void combo(Conn c, JsonNode m) {
        BrowserSeat seat = seat(c);
        if (seat == null) {
            return;
        }
        String action = m.path("action").asText("");
        if (action.equals("stop")) {
            seat.combos().stop();
            return;
        }
        act(c, ctl -> {
            int id = m.path("id").asInt(-1);
            String why = switch (action) {
                case "record" -> seat.combos().record();
                case "keep" -> seat.combos().keep(m.path("name").asText(""), m.path("ref").asText(null));
                case "run" -> seat.combos().run(id, m.path("times").asInt(1));
                case "discard" -> {
                    seat.combos().cancelRecording();
                    yield null;
                }
                case "rename" -> {
                    seat.combos().rename(id, m.path("name").asText(""));
                    yield null;
                }
                case "remove" -> {
                    seat.combos().remove(id);
                    yield null;
                }
                default -> null;
            };
            if (why != null) {
                notice(c, why);
            }
            seat.refresh();
        });
    }

    /**
     * Abilities put off to a step ({@link UseLater}): {@code action} {@code set} (card {@code id}, its ability's
     * {@code label}, and when), {@code cancel} or {@code leave} (the entry's {@code id}).
     */
    private void later(Conn c, JsonNode m) {
        act(c, ctl -> {
            Game g = game(c);
            BrowserSeat seat = seat(c);
            Player me = g == null || seat == null || seat.player() == null ? null : g.getPlayer(seat.player().getId());
            if (me == null || !(ctl instanceof WebPlayerController w)) {
                return;
            }
            int id = m.path("id").asInt(-1);
            switch (m.path("action").asText("")) {
                case "set" -> {
                    Card card = g.findById(id);
                    boolean yours = card != null && canSee(card, seat.player()) && (card.getController() == me || card.getOwner() == me);
                    String why = w.later().set(g, me, yours ? card : null, m.path("label").asText(""), UseLater.Spec.of(m));
                    if (why != null) {
                        notice(c, why);
                    }
                }
                case "cancel" -> w.later().cancel(id);
                case "leave" -> w.later().leave(id);
                default -> {
                    return;
                }
            }
            seat.refresh();
        });
    }

    /**
     * A manual override from a card's menu (docs/game-protocol.md, {@code manual}): tap, turn
     * face down, move to a zone, token copy, reveal... Only your own cards.
     */
    private void manual(Conn c, JsonNode m) {
        if (!freePlay(c)) {
            return;
        }
        int id = m.path("id").asInt();
        String action = m.path("action").asText("");
        act(c, ctl -> {
            Game g = game(c);
            BrowserSeat seat = seat(c);
            Card card = g == null ? null : g.findById(id);
            if (card == null || seat == null || seat.player() == null) {
                return;
            }
            Player me = g.getPlayer(seat.player().getId());
            // Searching someone's library they let you search: you may exile cards from it, face down
            // so only you may look at them (they stay in that player's exile), or face up.
            boolean searcher = card.isInZone(forge.game.zone.ZoneType.Library) && card.getOwner() != me && seat.maySearch(card.getOwner().getId())
                    && (action.equals("exileFaceDown") || action.equals("toExile"));
            if (!searcher && !ManualActions.allowed(card, me, action)) {
                notice(c, "You can only do that to your own cards.");
                return;
            }
            if (searcher && action.equals("exileFaceDown")) {
                if (!seat.manual().run(g, me, card, action, List.of(me), seat::refresh)) {
                    notice(c, "That can't be done to this card where it is now.");
                }
                return;
            }
            List<Player> to = new ArrayList<>();
            for (JsonNode p : m.path("to")) {
                Player other = g.getPlayer(p.asInt(-1));
                // You can be one of those who may look at a card you exile face down.
                if (other != null && (other != me || action.equals("exileFaceDown")) && !to.contains(other)) {
                    to.add(other);
                }
            }
            if (!seat.manual().run(g, me, card, action, to, seat::refresh)) {
                notice(c, "That can't be done to this card where it is now.");
            }
        });
    }

    /**
     * A manual action on your own library (docs/game-protocol.md, {@code library}): draw, mill,
     * exile, reveal the top card, shuffle, scry or surveil ({@code top} / {@code away} ids). Free play only.
     */
    private void library(Conn c, JsonNode m) {
        if (!freePlay(c)) {
            return;
        }
        String action = m.path("action").asText("");
        int n = m.path("n").asInt(1);
        act(c, ctl -> {
            Game g = game(c);
            BrowserSeat seat = seat(c);
            Player me = g == null || seat == null || seat.player() == null ? null : g.getPlayer(seat.player().getId());
            if (me == null) {
                return;
            }
            List<Player> to = new ArrayList<>();
            for (JsonNode p : m.path("to")) {
                Player other = g.getPlayer(p.asInt(-1));
                if (other != null && other != me && !to.contains(other)) {
                    to.add(other);
                }
            }
            if (action.equals("scry") || action.equals("surveil")) {
                List<Integer> top = new ArrayList<>();
                List<Integer> away = new ArrayList<>();
                m.path("top").forEach(x -> top.add(x.asInt()));
                m.path("away").forEach(x -> away.add(x.asInt()));
                if (!seat.manual().arrange(g, me, action, top, away, seat::refresh)) {
                    notice(c, "Your library changed: look at the top cards again.");
                }
                return;
            }
            if (!seat.manual().library(g, me, action, n, to, seat::refresh)) {
                notice(c, "That can't be done to your library now.");
            }
        });
    }

    /**
     * Your library's cards, top first, shown only to you: all of them ({@code top} 0, a search)
     * or the top {@code top}. Free play only. {@code log}: note it in the game log (when you open it,
     * not when the list refreshes).
     */
    /**
     * Free play: let another player at the table search your library ({@code on}, {@code id} is
     * theirs), or, from the searcher, end it ({@code id} is the library's owner; then it's shuffled).
     * While it lasts they can list your library and exile cards from it, face down so only they
     * may look at them (in your exile).
     */
    private void letSearch(Conn c, int id, boolean on) {
        if (!freePlay(c)) {
            return;
        }
        Hosted host = c.game;
        act(c, ctl -> {
            Game g = game(c);
            BrowserSeat seat = seat(c);
            Player me = g == null || seat == null || seat.player() == null ? null : g.getPlayer(seat.player().getId());
            Player other = g == null ? null : g.getPlayer(id);
            if (me == null || other == null || other == me) {
                return;
            }
            if (on) {
                Hosted them = games.values().stream()
                        .filter(h -> h.session == host.session && h.seat != null && h.seat.player() != null && h.seat.player().getId() == id)
                        .findFirst().orElse(null);
                if (them == null) {
                    notice(c, other.getName() + " isn't a person at this table, so they can't search it.");
                    return;
                }
                if (them.seat.letSearch(me.getId(), true)) {
                    g.getGameLog().add(GameLogEntryType.INFORMATION, me.getName() + " lets " + other.getName() + " search their library (by hand)");
                    seat.refresh();
                }
            } else if (seat.letSearch(other.getId(), false)) {
                other.shuffle(null);
                g.getGameLog().add(GameLogEntryType.INFORMATION, me.getName() + " finished searching " + other.getName() + "'s library, and it was shuffled (by hand)");
                seat.refresh();
                games.values().stream().filter(h -> h.session == host.session && h.seat != null).forEach(h -> h.seat.refresh());
            }
        });
    }

    private void libraryCards(Conn c, int top, boolean log, int ownerId) {
        if (!freePlay(c)) {
            return;
        }
        act(c, ctl -> {
            Game g = game(c);
            BrowserSeat seat = seat(c);
            Player me = g == null || seat == null || seat.player() == null ? null : g.getPlayer(seat.player().getId());
            if (me == null) {
                return;
            }
            Player owner = me;
            int n = top;
            if (ownerId >= 0 && ownerId != me.getId()) {
                owner = g.getPlayer(ownerId);
                if (owner == null || !seat.maySearch(ownerId)) {
                    notice(c, "You can't search that library now.");
                    return;
                }
                n = 0; // a search: all of it
            }
            List<Card> lib = new ArrayList<>(owner.getCardsIn(forge.game.zone.ZoneType.Library));
            if (n > 0) {
                lib = lib.subList(0, Math.min(n, lib.size()));
            }
            ObjectNode o = msg("libraryCards");
            o.put("top", n);
            o.put("owner", String.valueOf(owner.getId()));
            ArrayNode cards = o.putArray("cards");
            for (Card card : lib) {
                cards.add(seat.revealedCard(card.getView()));
            }
            if (log && owner != me) {
                g.getGameLog().add(GameLogEntryType.INFORMATION, me.getName() + " searched " + owner.getName() + "'s library (by hand)");
                seat.refresh();
            } else if (log) {
                ManualActions.logLook(g, me, n <= 0 ? 0 : lib.size());
                seat.refresh();
            }
            send(c, o);
        });
    }

    /** OK: while you're paying mana it's Auto-pay (our planner, else Forge's); otherwise Forge's OK. */
    /** Picks made in the browser and confirmed together, then OK (see {@link forge.web.engine.Picks}). */
    private void picks(Conn c, IGameController ctl, JsonNode picks, boolean ok) {
        Game g = game(c);
        BrowserSeat seat = seat(c);
        if (g == null || seat == null) {
            return;
        }
        forge.web.engine.Picks.apply(g, ctl, seat::openAsk, picks, ok ? () -> ok(c, ctl) : null, move -> note(c, move));
    }

    private void ok(Conn c, IGameController ctl) {
        Payment.ok(ctl, me(c));
    }

    /** This connection's player in its game, or null. */
    private Player me(Conn c) {
        BrowserSeat seat = seat(c);
        Game g = game(c);
        return g == null || seat == null || seat.player() == null ? null : g.getPlayer(seat.player().getId());
    }

    /** Is free play on in this game? If not, tells the browser that manual overrides are off. */
    private boolean freePlay(Conn c) {
        BrowserSeat seat = seat(c);
        if (seat != null && seat.freePlay()) {
            return true;
        }
        notice(c, "Free play is off in this game: only the cards' own effects can do that.");
        return false;
    }

    /**
     * Free play: pay the rest of the mana cost you're paying now with nothing (for a card that
     * should be free but isn't scripted that way). Only from your own browser, so never for AI seats.
     */
    private void payFree(Conn c) {
        if (!freePlay(c)) {
            return;
        }
        act(c, ctl -> {
            Game g = game(c);
            BrowserSeat seat = seat(c);
            Player me = g == null || seat == null || seat.player() == null ? null : g.getPlayer(seat.player().getId());
            if (me != null && !Payment.payFree(ctl, g, me)) {
                notice(c, "There's no mana cost to pay right now.");
            }
        });
    }

    /** Forge's full text for a card as you may see it: rules text with what's changed (counters, granted abilities, commander casts...). */
    private void details(Conn c, int id) {
        act(c, ctl -> {
            Game g = game(c);
            BrowserSeat seat = seat(c);
            Card card = g == null ? null : g.findById(id);
            ObjectNode o = msg("details");
            o.put("id", id);
            if (card != null && seat != null && seat.player() != null) {
                forge.game.card.CardView cv = card.getView();
                PlayerView me = seat.player();
                boolean seen = canSee(card, me);
                Player who = g.getPlayer(me.getId());
                if (seen && who != null) {
                    o.set("triggers", AbilitySettings.list(card, who, json));
                }
                o.put("text", forge.gui.card.CardDetailUtil.composeCardText(cv.getCurrentState(), g.getView(), seen));
                o.put("sick", card.isInPlay() && card.isSick());
                o.put("owner", card.getOwner().getName());
                if (card.isCommander()) {
                    o.put("commanderCasts", card.getOwner().getCommanderCast(card));
                }
            }
            send(c, o);
        });
    }

    /**
     * Rewinding ({@code engine/Rewind}): {@code action} {@code ask} (to {@code point}, one of the view's
     * {@code rewind.options}), {@code yes} / {@code no} (answering someone else's request) or {@code cancel}.
     */
    private void rewind(Conn c, JsonNode m) {
        Hosted h = c.game;
        GameSession s = h == null ? null : h.session;
        BrowserSeat seat = h == null ? null : h.seat;
        Game g = game(c);
        Rewind r = s == null ? null : s.rewind();
        if (r == null || g == null || seat == null || seat.player() == null) {
            notice(c, "Rewinding is off in this game.");
            return;
        }
        Player me = g.getPlayer(seat.player().getId());
        String why = switch (m.path("action").asText("ask")) {
            case "ask" -> r.request(me, m.path("point").asInt(-1), m.path("kind").asText(Rewind.TIMELINE));
            case "yes" -> r.vote(me, true);
            case "no" -> r.vote(me, false);
            case "cancel" -> r.cancel(me);
            case "change" -> {
                List<Integer> ids = new ArrayList<>();
                m.path("cards").forEach(x -> {
                    if (ids.size() < 50) {
                        ids.add(x.asInt(-1));
                    }
                });
                if (m.has("card")) {
                    ids.add(m.path("card").asInt(-1));
                }
                yield r.requestChange(me, ids);
            }
            default -> "Unknown rewind action.";
        };
        if (why != null) {
            notice(c, why);
        }
    }

    /** This player is leaving the game: a rewind request mustn't wait on them. */
    private void rewindLeft(Conn c) {
        Hosted h = c.game;
        GameSession s = h == null ? null : h.session;
        BrowserSeat seat = h == null ? null : h.seat;
        Game g = game(c);
        Rewind r = s == null ? null : s.rewind();
        if (r != null && g != null && seat != null && seat.player() != null) {
            r.playerLeft(g.getPlayer(seat.player().getId()));
        }
    }

    /**
     * May you tap your permanents for mana now: whenever you have priority or are paying a cost (as
     * the rules allow mana abilities), or any time in a free-play game.
     */
    private boolean mayTapForMana(Conn c, IGameController ctl, Game g, Player me) {
        return freePlay(c) || Payment.input(ctl) != null || (priorityInput(ctl) && g.getPhaseHandler().getPriorityPlayer() == me);
    }

    /** The ways each of these cards can be tapped for mana (docs/game-protocol.md, {@code manaOptions}). */
    private void manaOptions(Conn c, JsonNode ids) {
        act(c, ctl -> {
            Game g = game(c);
            BrowserSeat seat = seat(c);
            Player me = g == null || seat == null || seat.player() == null ? null : g.getPlayer(seat.player().getId());
            if (me == null) {
                return;
            }
            List<Card> cards = new ArrayList<>();
            for (JsonNode id : ids) {
                Card card = g.findById(id.asInt(-1));
                if (card != null && cards.size() < 100) {
                    cards.add(card);
                }
            }
            boolean allowed = mayTapForMana(c, ctl, g, me);
            g.getAction().invoke(() -> {
                ObjectNode o = msg("manaOptions");
                ArrayNode list = o.putArray("options");
                if (allowed) {
                    ManaTaps.options(g, me, cards).forEach((id, picks) -> {
                        ObjectNode row = list.addObject();
                        row.put("id", id);
                        ArrayNode ps = row.putArray("picks");
                        for (ManaTaps.Pick p : picks) {
                            ObjectNode po = ps.addObject();
                            po.put("source", p.source());
                            po.put("ability", p.ability());
                            po.put("choice", p.choice());
                            po.put("mana", p.mana());
                            if (p.via() != null) {
                                po.put("via", p.via());
                            }
                            if (p.damage() > 0) {
                                po.put("damage", p.damage());
                            }
                            if (p.life() > 0) {
                                po.put("life", p.life());
                            }
                        }
                    });
                } else {
                    o.put("reason", "You can tap for mana when you have priority or are paying a cost.");
                }
                send(c, o);
            });
        });
    }

    /** Taps cards for mana as picked in the browser (docs/game-protocol.md, {@code tapForMana}). */
    private void tapForMana(Conn c, JsonNode m) {
        JsonNode picksJson = m.path("picks");
        act(c, ctl -> {
            Game g = game(c);
            BrowserSeat seat = seat(c);
            Player me = g == null || seat == null || seat.player() == null ? null : g.getPlayer(seat.player().getId());
            if (me == null) {
                return;
            }
            if (!mayTapForMana(c, ctl, g, me)) {
                notice(c, "You can tap for mana when you have priority or are paying a cost.");
                return;
            }
            note(c, m);
            List<ManaTaps.Pick> picks = new ArrayList<>();
            for (JsonNode p : picksJson) {
                if (picks.size() < 100) {
                    picks.add(new ManaTaps.Pick(p.path("card").asInt(-1), p.path("source").asInt(-1), p.path("ability").asInt(-1),
                            p.path("choice").asText("")));
                }
            }
            g.getAction().invoke(() -> {
                try {
                    if (ManaTaps.tap(g, me, picks) < picks.size()) {
                        notice(c, "Some of those cards couldn't be tapped for mana that way any more.");
                    }
                } finally {
                    seat.refresh();
                }
            });
        });
    }

    /**
     * While paying a cost, use mana from your pool: one of a color ({@code W U B R G C}), or
     * {@code all} for as much as it can pay.
     */
    private void payPool(Conn c, JsonNode m) {
        act(c, ctl -> {
            BrowserSeat seat = seat(c);
            Game g = game(c);
            Player me = g == null || seat == null || seat.player() == null ? null : g.getPlayer(seat.player().getId());
            if (me == null) {
                return;
            }
            note(c, m);
            Payment.payPool(ctl, me, m.path("color").asText(""));
            seat.refresh();
        });
    }

    private void notice(Conn c, String message) {
        ObjectNode o = msg("notice");
        o.put("message", message);
        send(c, o);
    }

    private static final java.util.regex.Pattern COUNTER_NAME = java.util.regex.Pattern.compile("^[A-Za-z0-9+/\\- ]{1,24}$");

    /**
     * A manual override: put counters on a permanent, or take them off ({@code delta} &lt; 0),
     * outside the rules, like players adjusting a paper board. Any permanent on the battlefield;
     * the game log says who did it.
     */
    private void counter(Conn c, int id, String type, int delta) {
        if (delta == 0 || Math.abs(delta) > 99 || !COUNTER_NAME.matcher(type).matches() || !freePlay(c)) {
            return;
        }
        act(c, ctl -> {
            Game g = game(c);
            BrowserSeat seat = seat(c);
            Card card = g == null ? null : g.findById(id);
            if (card == null || seat == null || seat.player() == null || !card.isInPlay()) {
                return;
            }
            Player me = g.getPlayer(seat.player().getId());
            CounterType ct = CounterType.getType(type);
            if (ct == null) {
                return;
            }
            int changed;
            if (delta > 0) {
                card.addCounterInternal(ct, delta, me, false, null, null); // no events, like Forge's dev-mode tool (they need trigger params)
                changed = delta;
            } else {
                changed = card.subtractCounter(ct, -delta, me);
            }
            if (changed != 0) {
                String what = Math.abs(changed) + " " + ct.getName() + " counter" + (Math.abs(changed) == 1 ? "" : "s");
                g.getGameLog().add(GameLogEntryType.INFORMATION, me.getName() + (delta > 0 ? " put " + what + " on " : " removed " + what + " from ")
                        + card.getName() + " (by hand)");
            }
            seat.refresh();
        });
    }

    /** Forge is waiting for this player to act with priority (not paying mana, choosing targets...). */
    /** The prompt Forge is waiting on from this player, if it's a human seat's. */
    private static Object input(IGameController ctl) {
        return ctl instanceof PlayerControllerHuman h ? h.getInputProxy().getInput() : null;
    }

    private static boolean priorityInput(IGameController ctl) {
        return ctl instanceof PlayerControllerHuman h && h.getInputProxy().getInput() instanceof InputPassPriority;
    }

    private IGameController controller(Conn c) {
        Hosted h = c.game;
        GameSession s = h == null ? null : h.session;
        BrowserSeat seat = h == null ? null : h.seat;
        if (s == null || seat == null || seat.player() == null || s.isOver()) {
            return null;
        }
        return s.controller(h.seatName, seat.player());
    }

    private static Game game(Conn c) {
        Hosted h = c.game;
        GameSession s = h == null ? null : h.session;
        return s == null ? null : s.game();
    }

    private static BrowserSeat seat(Conn c) {
        Hosted h = c.game;
        return h == null ? null : h.seat;
    }

    /**
     * Where to stop: {@code {"<player id>": ["UPKEEP", "MAIN1", ...]}}, the steps on that player's
     * turn where you want priority. Every other step on that player's turn is skipped.
     */
    private void stops(Conn c, JsonNode stops) {
        act(c, ctl -> {
            Game g = game(c);
            if (g == null || !stops.isObject()) {
                return;
            }
            for (Player p : g.getPlayers()) {
                JsonNode list = stops.path(String.valueOf(p.getId()));
                if (!list.isArray()) {
                    continue;
                }
                Set<String> on = new HashSet<>();
                list.forEach(n -> on.add(n.asText()));
                for (PhaseType phase : PhaseType.values()) {
                    ctl.applyYieldUpdate(new YieldUpdate.SkipPhase(p.getView(), phase, !on.contains(phase.name())));
                }
            }
        });
    }

    /** Auto-pass: END_OF_TURN, BEFORE_MY_TURN, UNTIL_MY_TURN, UNTIL_MY_TURN_ALL, ACTION_OR_END_STEP, or null to cancel. */
    private void autoPass(Conn c, String mode) {
        Hosted h = c.game;
        if (h != null) {
            h.autoPass = mode == null || mode.equals("null") ? null : mode;
        }
        act(c, ctl -> {
            Game g = game(c);
            BrowserSeat seat = seat(c);
            PlayerView me = seat == null ? null : seat.player();
            if (g == null || me == null) {
                return;
            }
            ctl.applyYieldUpdate(new YieldUpdate.ClearMarker(me));
            ctl.applyYieldUpdate(new YieldUpdate.SetAutoPassUntilEndOfTurn(me, false));
            WebPlayerController web = ctl instanceof WebPlayerController w ? w : null;
            if (web != null) {
                web.setPassUntilMyTurn(false);
            }
            if ("UNTIL_MY_TURN_ALL".equals(mode) && web != null) {
                web.setPassUntilMyTurn(true);
                // Pass the priority you have now, too.
                if (web.getInputProxy().getInput() instanceof InputPassPriority pass) {
                    pass.passPriority();
                }
                if (seat != null) {
                    seat.refresh();
                }
                return;
            }
            if (mode == null || mode.equals("null")) {
                if (seat != null) {
                    seat.refresh();
                }
                return;
            }
            YieldUpdate update = AutoPass.update(g, me, mode);
            if (update != null) {
                ctl.applyYieldUpdate(update);
            }
            if (seat != null) {
                seat.refresh(); // the view's autoPassing
            }
        });
    }

    private void endGame(Hosted h) {
        games.remove(h.user, h);
        ScheduledFuture<?> expiry = h.expiry;
        if (expiry != null) {
            expiry.cancel(false);
        }
        Conn c = h.conn;
        if (c != null && c.game == h) {
            c.game = null;
        }
        BrowserSeat seat = h.seat;
        GameSession s = h.session;
        Rewind r = s == null ? null : s.rewind();
        Game g = s == null ? null : s.game();
        if (r != null && g != null && seat != null && seat.player() != null) {
            r.playerLeft(g.getPlayer(seat.player().getId()));   // a rewind request mustn't wait on them
        }
        TableGame table = h.table;
        if (table != null) {
            table.players.remove(h);
            if (!table.players.isEmpty() && s != null && !s.isOver()) {
                concedeFor(h, s, seat);   // the other players play on
                return;
            }
        }
        if (seat != null) {
            seat.close();
        }
        if (s != null) {
            s.abort();
        }
        if (table != null) {
            tableOver(table);
        }
    }

    /** A player left a table's game for good: they concede, and their seat stops asking them anything. */
    private void concedeFor(Hosted h, GameSession s, BrowserSeat seat) {
        PlayerView me = seat == null ? null : seat.player();
        IGameController ctl = me == null ? null : s.controller(h.seatName, me);
        if (seat != null) {
            seat.answerOpenWithDefaults(); // Forge can't take the concession while it waits on a question
        }
        Logger.info("{} left their table's game: they concede", h.user);
        FThreads.invokeInEdtLater(() -> {
            try {
                if (ctl != null && !s.isOver()) {
                    ctl.concede();
                }
            } catch (RuntimeException e) {
                Logger.warn(e, "Conceding for a player who left failed");
            } finally {
                if (seat != null) {
                    seat.close();
                }
            }
        });
    }

    /** Tells Convex a table's game is over, once: the table goes back to its lobby. */
    private void tableOver(TableGame table) {
        tableGames.remove(table.key, table);
        if (table.reported.compareAndSet(false, true)) {
            rosters.ended(table.issuer, table.key);
        }
    }

    private ObjectNode msg(String type) {
        ObjectNode o = json.createObjectNode();
        o.put("t", type);
        return o;
    }

    private void error(Conn c, String message) {
        Hosted h = c.game;
        if (h != null) {
            h.trail.error("Told the player: " + message);
        }
        ObjectNode o = msg("error");
        o.put("message", message);
        send(c, o);
    }

    private void send(Conn c, ObjectNode o) {
        try {
            sendRaw(c, json.writeValueAsString(o));
        } catch (Exception e) {
            Logger.debug(e, "Send failed");
        }
    }

    /** One write at a time per socket: game updates and replies come from different threads. */
    private static void sendRaw(Conn c, String text) {
        synchronized (c) {
            if (c.ws.session.isOpen()) {
                c.ws.send(text);
            }
        }
    }
}
