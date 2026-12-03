package forge.web.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.eventbus.AllowConcurrentEvents;
import com.google.common.eventbus.Subscribe;
import forge.game.Game;
import forge.game.GameView;
import forge.game.event.GameEvent;
import forge.game.player.PlayerView;
import forge.gui.FThreads;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import org.tinylog.Logger;

/**
 * What a table's spectators see of its game (docs/tables.md): the table as every player sees it
 * (hands, libraries and face-down cards stay hidden), or with every card face up when the host lets
 * spectators see everything. One feed per game, shared by its spectators: it's rendered at most every
 * {@link #EVERY_MS} as the game changes, on the game thread like a replay frame, and sent to each of
 * them as a {@code state} message with {@code spectating}.
 */
public final class SpectatorFeed {
    static final long EVERY_MS = 250;
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "spectators");
        t.setDaemon(true);
        return t;
    });

    private final Game game;
    private final ObjectMapper json = new ObjectMapper();
    private final ViewJson views;
    private final boolean seeAll;
    private final Map<String, Consumer<String>> watching = new ConcurrentHashMap<>();
    private volatile String last;
    private volatile long lastAt;
    private volatile boolean dirty;
    private volatile boolean trailing;

    SpectatorFeed(Game game, boolean seeAll, Function<PlayerView, Map<String, String>> tokenArt) {
        this.game = game;
        this.seeAll = seeAll;
        this.views = new ViewJson(json, seeAll, true);
        if (tokenArt != null) {
            views.setTokenArt(tokenArt);
        }
    }

    public boolean seeAll() {
        return seeAll;
    }

    /** Starts sending the game to {@code id} (its latest state right away). */
    public void add(String id, Consumer<String> sink) {
        watching.put(id, sink);
        String now = last;
        if (now != null) {
            sink.accept(now);
        }
        FThreads.invokeInEdtLater(this::render);   // a fresh one too, like a player's reconnect
    }

    public void remove(String id) {
        watching.remove(id);
    }

    public int size() {
        return watching.size();
    }

    @Subscribe
    @AllowConcurrentEvents
    public void on(GameEvent ev) {
        if (watching.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastAt >= EVERY_MS) {
            render();
            return;
        }
        dirty = true;
        if (!trailing) {
            trailing = true;
            TIMER.schedule(() -> {
                trailing = false;
                if (dirty) {
                    FThreads.invokeInEdtLater(this::render);
                }
            }, EVERY_MS, TimeUnit.MILLISECONDS);
        }
    }

    /** Renders the table and sends it to every spectator, if it changed. */
    synchronized void render() {
        if (watching.isEmpty()) {
            return;
        }
        dirty = false;
        lastAt = System.currentTimeMillis();
        try {
            GameView gv = game.getView();
            Iterator<PlayerView> it = gv == null ? null : gv.getPlayers().iterator();
            if (it == null || !it.hasNext()) {
                return;
            }
            ObjectNode view = view(gv, it.next());
            ObjectNode o = json.createObjectNode();
            o.put("t", "state");
            o.set("view", view);
            String s = json.writeValueAsString(o);
            if (s.equals(last)) {
                return;
            }
            last = s;
            watching.values().forEach(sink -> {
                try {
                    sink.accept(s);
                } catch (RuntimeException e) {
                    Logger.debug(e, "A spectator's socket refused a message");
                }
            });
        } catch (Exception e) {
            Logger.warn(e, "Couldn't build the spectators' view");
        }
    }

    /** The spectators' view, laid out from {@code anchor}'s seat. */
    ObjectNode view(GameView gv, PlayerView anchor) {
        ObjectNode view = views.game(gv, anchor);
        Gained.annotate(game, view, json);
        Affected.annotate(game, view, json);
        ExileStatus.annotate(game, view, json);
        Changed.annotate(game, view, json);
        Designations.annotate(game, view, json);
        LandKinds.annotate(game, view);
        view.put("spectating", true);
        if (seeAll) {
            view.put("seeAll", true);
        }
        return view;
    }
}
