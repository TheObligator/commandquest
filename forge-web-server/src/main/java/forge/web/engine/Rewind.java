package forge.web.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.eventbus.AllowConcurrentEvents;
import com.google.common.eventbus.Subscribe;
import forge.game.Game;
import forge.game.GameLogEntry;
import forge.game.GameLogEntryType;
import forge.game.card.Card;
import forge.game.card.CardView;
import forge.game.event.GameEvent;
import forge.game.event.GameEventCardStatsChanged;
import forge.game.event.GameEventPlayerPriority;
import forge.game.event.GameEventPlayerStatsChanged;
import forge.game.event.GameEventSnapshotRestored;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.undo.GameMemento;
import forge.gamemodes.match.YieldUpdate;
import forge.gamemodes.match.input.InputPassPriority;
import forge.gui.FThreads;
import forge.player.PlayerControllerHuman;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.tinylog.Logger;

/**
 * Rewinding the game (docs/rewind.md). The host picks how far back players may ask to go, from 0 (off) to 4:
 * <ol>
 * <li>undo your last action (a spell, an ability, a land, a declaration), unless you've learned something since,</li>
 * <li>back to any moment this turn since you last learned something hidden (a card drawn, scryed, looked at, or
 * one played from a hand you couldn't see),</li>
 * <li>back to any moment this turn,</li>
 * <li>back into the previous turn (a whole turn).</li>
 * </ol>
 * The game is saved (Forge's {@link GameMemento}, which keeps only what changed) each time a player is about to get
 * priority, and put back at that same point: rewinding happens on the game thread when the next player is about to
 * get priority, so Forge carries on as if that earlier priority had just come round. When other people are playing,
 * every one of them has to agree first; AI seats always agree.
 */
public final class Rewind {

    public static final int MAX_LEVEL = 4;
    /** How the game log line about a rewind starts. */
    static final String REWOUND = "Rewound to ";
    /** Saved points kept at most, and the heap their history may pin (oldest dropped first). */
    private static final int MAX_POINTS = 800;
    private static final long MAX_BYTES = Math.min(128L << 20, Runtime.getRuntime().maxMemory() / 6);

    /**
     * A saved moment: a player was about to get priority. {@code knew}: how many times each player had learned
     * something hidden by then ({@link #learned}). {@code actor}: who acted right after it (cast a spell, activated an
     * ability, played a land, declared attackers or blockers), if anyone did. {@code holder}: who was getting
     * priority. Several points share one {@code memento} when only priority moved on between them.
     */
    private record Point(int id, GameMemento memento, int logSize, int turn, PhaseType phase, String turnPlayer,
            String priorityPlayer, CombatState combat, java.util.Map<Player, Integer> knew, Player[] actor, Player holder) {
        boolean sameStep(int t, PhaseType p) {
            return turn == t && phase == p;
        }
    }

    /**
     * Somewhere a player may rewind to now: the point, the level that allows it, and what to show. {@code last}: it's
     * the moment just before their own last action (what "Undo last action" takes back).
     */
    public record Option(int point, int level, String label, int turn, String phase, String player, boolean stepStart,
            String kind, boolean last) {
        public Option(int point, int level, String label, int turn, String phase, String player, boolean stepStart, String kind) {
            this(point, level, label, turn, phase, player, stepStart, kind, false);
        }
    }

    // ---- what each player knows ----

    /** Every card each player has seen face up (by id: a card keeps its id from zone to zone). */
    private final java.util.Map<Player, Set<Integer>> seen = new java.util.HashMap<>();
    /** Every card seen anywhere, hidden or not: one that isn't new (a token) was hidden from whoever hadn't seen it. */
    private final Set<Integer> known = new java.util.HashSet<>();
    /** How many times each player has seen a card they couldn't see before. Never goes back down, even on a rewind. */
    private final java.util.Map<Player, Integer> learned = new java.util.HashMap<>();
    private boolean looked;

    private final class Request {
        final Player by;
        final Option target;
        /** For attackers / blockers: the declaration to click back in once it's asked again (null: none). */
        final Plan plan;
        final Set<Player> waiting = new LinkedHashSet<>();
        boolean approved;

        Request(Player by, Option target, Plan plan) {
            this.by = by;
            this.target = target;
            this.plan = plan;
        }
    }

    /**
     * A combat declaration to put back: {@code attackers} pairs are (attacker id, defender id, 1 if the defender is a
     * player), blockers pairs (blocker id, attacker id). {@code declarer} makes it.
     */
    record Plan(Player declarer, boolean attackers, List<int[]> pairs) {
    }

    /** After a combat rewind: the declaration waiting to be clicked back in. */
    private volatile Plan replan;
    private boolean watching;

    private final Game game;
    private final int level;
    private final GameMemento.Recorder recorder = new GameMemento.Recorder();
    private final List<Point> points = new ArrayList<>();   // oldest first
    private int nextId = 1;
    /** Something happened since the newest point. */
    private volatile boolean dirty = true;
    /** The game log's size when a priority was last looked at: things done by hand are only in the log. */
    private int logMark = -1;

    /**
     * Forge's "who has priority". Passing priority changes nothing else, so that moment is the newest save with this
     * set ({@link #onPriority}) instead of another walk through the whole game, which is most of what rewinding costs.
     * Null if Forge no longer has the field: then every priority is saved in full.
     */
    private static final java.lang.reflect.Field PRIORITY = priorityField();

    private static java.lang.reflect.Field priorityField() {
        try {
            java.lang.reflect.Field f = PhaseHandler.class.getDeclaredField("pPlayerPriority");
            f.setAccessible(true);
            return f.getType() == Player.class ? f : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            Logger.warn(e, "Rewind: can't set who has priority, so every priority is saved in full");
            return null;
        }
    }

    private static final StackWalker STACK = StackWalker.getInstance();

    /**
     * Is the event being announced Forge's check before someone gets priority? It works every card's stats out
     * again there and says they changed even when nothing came of it; anything that did change them (a creature
     * dying, a trigger) has an event of its own. The same event from anywhere else is a real change.
     */
    private static boolean beforePriority() {
        return STACK.walk(frames -> frames.limit(40).anyMatch(f -> f.getMethodName().equals("checkStateBasedEffects")
                && f.getClassName().equals(PhaseHandler.class.getName())));
    }

    /** How many times the whole game has been saved (tests). */
    private int fullSaves;

    synchronized int fullSaves() {
        return fullSaves;
    }
    /** Between the start and end events of a restore: its own events aren't changes. */
    private volatile boolean restoring;
    private int lostPlayers;
    private Request pending;
    /** The last thing that happened to a request, for everyone to see once (e.g. "Bob declined"). */
    private String note;
    private int noteId;
    private Runnable changed = () -> { };
    /** A combo is running: the moments in between aren't saved, so the whole run is one step back. */
    private volatile boolean held;

    void hold(boolean on) {
        held = on;
        if (!on) {
            dirty = true;
        }
    }

    /** Changes whenever a rewind is asked for, answered or done. */
    synchronized int activity() {
        return noteId * 2 + (pending != null ? 1 : 0);
    }

    public Rewind(Game game, int level) {
        this.game = game;
        this.level = Math.max(0, Math.min(MAX_LEVEL, level));
    }

    public int level() {
        return level;
    }

    /** Called (on any thread) when something players see about rewinding changed outside a game event. */
    public void onChange(Runnable r) {
        changed = r == null ? () -> { } : r;
    }

    // ---- the game thread ----

    // AllowConcurrentEvents: Guava would otherwise lock this object for every event, and a game ending on another
    // thread (Game.setGameOver holds the game's lock while it fires events) would deadlock with the game thread
    // here (which calls the synchronized Game.isGameOver). This class does its own locking.
    @Subscribe
    @AllowConcurrentEvents
    public void onEvent(GameEvent ev) {
        if (level == 0) {
            return;
        }
        if (ev instanceof GameEventSnapshotRestored r) {
            restoring = r.start();
            if (!r.start()) {
                dirty = false;
            }
            return;
        }
        if (restoring) {
            return;
        }
        if (ev instanceof GameEventPlayerPriority) {
            onPriority();
            return;
        }
        if (PRIORITY == null || !(ev instanceof forge.game.event.GameEventCardStatsChanged) || !beforePriority()) {
            dirty = true;
        }
        if (ev instanceof forge.game.event.GameEventSpellAbilityCast c && !c.si().isTrigger()) {
            acted(c.si().getActivatingPlayer());
        } else if (ev instanceof forge.game.event.GameEventLandPlayed l) {
            acted(l.player());
        } else if (ev instanceof forge.game.event.GameEventAttackersDeclared a && !a.attackersMap().isEmpty()) {
            acted(a.player());
        } else if (ev instanceof forge.game.event.GameEventBlockersDeclared b && !b.blockers().isEmpty()) {
            acted(b.defendingPlayer());
        } else if (ev instanceof forge.game.event.GameEventCardChangeZone z && z.card() != null) {
            Card c = game.findById(z.card().getId());
            if (c != null) {
                synchronized (this) {
                    if (looked) {
                        lookAt(c, humans());
                    }
                }
            }
        }
    }

    /** The newest saved point's id, or -1. */
    synchronized int newestPoint() {
        return points.isEmpty() ? -1 : points.get(points.size() - 1).id();
    }

    /** {@code who} is acting now, in a way Forge doesn't announce (sacrificing a Treasure for mana): it's their last action. */
    void actedNow(Player who) {
        acted(who == null ? null : who.getView());
    }

    /** The game was put back to point {@code id} another way ({@link SacUndo}): the points saved since are gone. */
    synchronized void forgetAfter(int id) {
        int i = id < 0 ? -1 : indexOf(id);
        if (i >= 0 || id < 0) {
            points.subList(i + 1, points.size()).clear();   // (none saved before it: all of them)
        }
        dirty = true;   // maybe not just as that point had it (a land tapped since then)
        changed.run();
    }

    /** {@code who} did something after the newest point: undoing their last action goes back there. */
    private synchronized void acted(PlayerView who) {
        Player p = who == null ? null : game.getPlayer(who.getId());
        if (p != null && !points.isEmpty()) {
            Player[] actor = points.get(points.size() - 1).actor();
            if (actor[0] == null) {
                actor[0] = p;
            }
        }
    }

    /** Who moved a card or changed something by hand ({@link ManualActions}) since the log was that long. */
    private Player byHand(int from) {
        List<GameLogEntry> log = game.getGameLog().getAllEntries();
        for (int i = from; i < log.size(); i++) {
            String m = log.get(i).message();
            if (m.endsWith(" (by hand)")) {
                for (Player p : game.getPlayers()) {
                    if (m.startsWith(p.getName() + " ")) {
                        return p;
                    }
                }
            }
        }
        return null;
    }

    /** The people at the table (AI seats never ask to rewind). */
    private List<Player> humans() {
        List<Player> out = new ArrayList<>();
        for (Player p : game.getPlayers()) {
            if (p.getController() instanceof PlayerControllerHuman) {
                out.add(p);
            }
        }
        return out;
    }

    /**
     * Notes every card each person can see now (game thread; e.g. a prompt is showing them cards from a library).
     * A card they hadn't seen before, that isn't new to the game, is something they've learned.
     */
    public synchronized void look() {
        if (level == 0 || restoring) {
            return;
        }
        List<Player> people = humans();
        for (Card c : game.getCardsInGame()) {
            lookAt(c, people);
        }
        looked = true;
    }

    /** {@code who} was shown these cards (by id), e.g. revealed from a hand. */
    public synchronized void saw(PlayerView who, Iterable<Integer> ids) {
        Player p = who == null ? null : game.getPlayer(who.getId());
        if (level == 0 || restoring || p == null) {
            return;
        }
        for (int id : ids) {
            see(p, id, known.contains(id));
        }
    }

    private void lookAt(Card c, List<Player> people) {
        CardView v = c.getView();
        boolean old = known.contains(c.getId());
        for (Player p : people) {
            PlayerView pv = p.getView();
            if (v.canBeShownTo(pv) && v.canFaceDownBeShownTo(pv)) {
                see(p, c.getId(), old && looked);
            }
        }
        known.add(c.getId());
    }

    private void see(Player p, int id, boolean wasHidden) {
        if (seen.computeIfAbsent(p, x -> new java.util.HashSet<>()).add(id) && wasHidden) {
            learned.merge(p, 1, Integer::sum);
        }
    }

    /** {@code p} has learned something hidden since point {@code pt}. */
    private boolean learnedSince(Point pt, Player p) {
        return learned.getOrDefault(p, 0) > pt.knew().getOrDefault(p, 0);
    }

    /** A player is about to get priority: rewind now if that was agreed, else save this moment if it's new. */
    private void onPriority() {
        watchInputs();
        Plan stale = replan;
        if (stale != null) {
            PhaseType now = game.getPhaseHandler().getPhase();
            PhaseType declared = stale.attackers() ? PhaseType.COMBAT_DECLARE_ATTACKERS : PhaseType.COMBAT_DECLARE_BLOCKERS;
            if (now != null && !now.isBefore(declared)) {
                replan = null;   // the declaration came and went (or never came): forget it
            }
        }
        Request go;
        synchronized (this) {
            int lost = (int) game.getRegisteredPlayers().stream().filter(Player::hasLost).count();
            if (lost != lostPlayers) {
                // A player left the game: Forge has told everyone and cleaned up after them. No going back past that.
                lostPlayers = lost;
                points.clear();
                recorder.detach();
                if (pending != null) {
                    say("Rewind cancelled: a player left the game.");
                    pending = null;
                }
            }
            go = pending != null && pending.approved ? pending : null;
        }
        if (go != null) {
            execute(go);
            return;
        }
        if (GameSession.isOver(game)) {
            return;
        }
        PhaseHandler ph = game.getPhaseHandler();
        look();
        synchronized (this) {
            Point last = points.isEmpty() ? null : points.get(points.size() - 1);
            if (last != null && last.actor()[0] == null) {
                last.actor()[0] = byHand(last.logSize());
            }
            if (held && last != null && last.turn() == ph.getTurn()) {
                return;
            }
            int logSize = game.getGameLog().size();
            boolean same = !dirty && logSize == logMark && last != null && last.sameStep(ph.getTurn(), ph.getPhase());
            logMark = logSize;
            Player holder = ph.getPriorityPlayer();
            if (same && (PRIORITY == null || holder == null || holder == last.holder())) {
                return;   // the very same moment: rewinding to the newest point gives the same game
            }
            try {
                // Only priority moved on: the same game as the newest point, with someone else about to act.
                GameMemento m = same ? last.memento() : recorder.capture(game);
                if (!same) {
                    fullSaves++;
                }
                points.add(new Point(nextId++, m, logSize, ph.getTurn(), ph.getPhase(),
                        name(ph.getPlayerTurn()), name(holder), CombatState.of(ph.getCombat()),
                        java.util.Map.copyOf(learned), new Player[1], holder));
                dirty = false;
            } catch (RuntimeException | OutOfMemoryError e) {
                Logger.warn(e, "Couldn't save the game for rewinding");
                points.clear();
                recorder.reset();
                return;
            }
            prune();
        }
    }

    /** Keeps only the points someone could still rewind to, within the size limits. */
    private void prune() {
        int keepFrom = points.size() - 1;
        for (Player p : game.getPlayers()) {
            for (Option o : options(p)) {
                keepFrom = Math.min(keepFrom, indexOf(o.point()));
            }
        }
        if (pending != null) {
            // while people decide, the game goes on: keep where they're deciding about
            int asked = indexOf(pending.target.point());
            if (asked >= 0) {
                keepFrom = Math.min(keepFrom, asked);
            }
        }
        if (keepFrom > 0) {
            points.subList(0, keepFrom).clear();
        }
        while (points.size() > 2 && (points.size() > MAX_POINTS || retainedBytes() > MAX_BYTES)
                && (pending == null || points.get(0).id() != pending.target.point())) {
            points.remove(0);
        }
    }

    private long retainedBytes() {
        long n = recorder.liveBytes();
        GameMemento counted = null;
        for (Point p : points) {
            if (p.memento() != counted) {   // (points that share a save are next to each other)
                counted = p.memento();
                n += counted.retainedBytes();
            }
        }
        return n;
    }

    /** Game thread, at a priority: puts the game back to the agreed point. */
    private void execute(Request req) {
        Point target;
        synchronized (this) {
            pending = null;
            int i = indexOf(req.target.point());
            target = i < 0 ? null : points.get(i);
            if (target == null) {
                say("Rewind cancelled: that point is no longer saved.");
                changed.run();
                return;
            }
        }
        game.fireEvent(new GameEventSnapshotRestored(true));
        boolean ok;
        try {
            ok = target.memento().restore();
            if (ok && PRIORITY != null && target.holder() != null && !target.holder().hasLost()
                    && game.getPhaseHandler().getPriorityPlayer() != target.holder()) {
                PRIORITY.set(game.getPhaseHandler(), target.holder());   // a point that shares an earlier save
            }
        } catch (RuntimeException | IllegalAccessException e) {
            Logger.error(e, "Rewind failed");
            ok = false;
        }
        synchronized (this) {
            if (!ok) {
                // nothing was written: the history is unusable, but the game is as it was
                points.clear();
                recorder.reset();
                say("Rewind failed: the game carries on from here.");
            } else {
                if (!target.memento().problems.isEmpty()) {
                    Logger.warn("Rewind problems: {}", target.memento().problems);
                }
                points.subList(indexOf(target.id()) + 1, points.size()).clear();
                if (target.combat() != null) {
                    target.combat().restore(game);
                }
                replan = req.plan;
                game.getGameLog().truncateTo(target.logSize());
                game.getGameLog().add(GameLogEntryType.INFORMATION,
                        REWOUND + logLabel(req.target) + " (asked by " + name(req.by) + ").");
                logMark = game.getGameLog().size();
                say("Rewound: " + req.target.label());
            }
        }
        if (ok) {
            refreshViews();
            for (Player p : game.getPlayers()) {
                // an auto-pass set after that point would skip straight past it again
                if (p.getController() instanceof PlayerControllerHuman h) {
                    h.applyYieldUpdate(new YieldUpdate.ClearMarker(p.getView()));
                    h.applyYieldUpdate(new YieldUpdate.SetAutoPassUntilEndOfTurn(p.getView(), false));
                }
            }
        }
        game.fireEvent(new GameEventSnapshotRestored(false));
        if (ok) {
            PhaseHandler ph = game.getPhaseHandler();
            game.fireEvent(new GameEventPlayerPriority(PlayerView.get(ph.getPlayerTurn()), ph.getPhase(),
                    PlayerView.get(ph.getPriorityPlayer())));
        }
        changed.run();
    }

    /**
     * Who attacks whom and who blocks what. Forge keeps these in lazily built maps that {@link GameMemento} can't
     * look inside, so a rewind would leave the later attacks and blocks in place; each point keeps its own copy.
     * {@code attacks}: (attacker id, defender id, 1 if a player). {@code blocks}: (attacker id, blocker id).
     * {@code blocked}: (attacker id, 1 if its band is blocked, 0 if not), for bands where that was decided.
     */
    record CombatState(List<int[]> attacks, List<int[]> blocks, List<int[]> blocked) {
        static CombatState of(forge.game.combat.Combat c) {
            if (c == null) {
                return null;
            }
            List<int[]> attacks = new ArrayList<>();
            List<int[]> blocks = new ArrayList<>();
            List<int[]> blocked = new ArrayList<>();
            for (Card a : c.getAttackers()) {
                forge.game.GameEntity d = c.getDefenderByAttacker(a);
                if (d != null) {
                    attacks.add(new int[] {a.getId(), d.getId(), d instanceof Player ? 1 : 0});
                }
                for (Card b : c.getBlockers(a)) {
                    blocks.add(new int[] {a.getId(), b.getId()});
                }
                var band = c.getBandOfAttacker(a);
                if (band != null && band.isBlocked() != null) {
                    blocked.add(new int[] {a.getId(), band.isBlocked() ? 1 : 0});
                }
            }
            return new CombatState(attacks, blocks, blocked);
        }

        /**
         * Combat's lists of who attacks and blocks, its damage orders and its "last known" copies of combatants. Forge's
         * own way out of combat (removeFromCombat) leaves empty bands and those copies behind, which would make a
         * creature look like it's still attacking; so they're emptied outright and the saved state is added back.
         */
        private static final String[] COMBAT_LISTS = {"attackedByBands", "blockedBands", "attackersOrderedForDamageAssignment",
                "blockersOrderedForDamageAssignment", "lkiCache"};

        /** Makes the game's current combat say this again. */
        void restore(Game game) {
            forge.game.combat.Combat c = game.getPhaseHandler().getCombat();
            if (c == null) {
                return;
            }
            List<Card> touched = new ArrayList<>(c.getAttackers());
            touched.addAll(c.getAllBlockers());
            for (String name : COMBAT_LISTS) {
                try {
                    java.lang.reflect.Field f = forge.game.combat.Combat.class.getDeclaredField(name);
                    f.setAccessible(true);
                    Object list = ((com.google.common.base.Supplier<?>) f.get(c)).get();
                    if (list instanceof com.google.common.collect.Multimap<?, ?> m) {
                        m.clear();
                    } else if (list instanceof java.util.Map<?, ?> m) {
                        m.clear();
                    } else if (list instanceof java.util.Collection<?> col) {
                        col.clear();
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    Logger.warn(e, "Couldn't reset combat's {}", name);
                }
            }
            for (int[] x : attacks) {
                Card a = game.findById(x[0]);
                forge.game.GameEntity d = x[2] == 1 ? game.getPlayer(x[1]) : game.findById(x[1]);
                if (a != null && d != null) {
                    c.addAttacker(a, d);
                }
            }
            for (int[] x : blocks) {
                Card a = game.findById(x[0]);
                Card b = game.findById(x[1]);
                if (a != null && b != null && c.isAttacking(a)) {
                    c.addBlocker(a, b);
                }
            }
            for (int[] x : blocked) {
                Card a = game.findById(x[0]);
                var band = a == null ? null : c.getBandOfAttacker(a);
                if (band != null) {
                    band.setBlocked(x[1] == 1);
                }
            }
            touched.addAll(c.getAttackers());
            touched.addAll(c.getAllBlockers());
            for (Card t : touched) {
                t.updateAttackingForView();
                t.updateBlockingForView();
            }
        }
    }

    /** Watches each person's prompts, to click a declaration back in after a combat rewind. */
    private void watchInputs() {
        if (watching) {
            return;
        }
        watching = true;
        for (Player p : game.getPlayers()) {
            if (p.getController() instanceof PlayerControllerHuman h) {
                h.getInputQueue().addObserver((o, arg) -> onInput(p, h));
            }
        }
    }

    /** A prompt changed for {@code p}: if it's the declaration we're waiting for, click it back in. */
    private void onInput(Player p, PlayerControllerHuman h) {
        Plan plan = replan;
        if (plan == null || plan.declarer() != p) {
            return;
        }
        forge.gamemodes.match.input.Input in = h.getInputQueue().getInput();
        boolean match = plan.attackers() ? in instanceof forge.gamemodes.match.input.InputAttack
                : in instanceof forge.gamemodes.match.input.InputBlock;
        if (!match) {
            return;
        }
        replan = null;
        // Click once the game thread is waiting for the answer, as a person's clicks would: until then it's still
        // setting up the prompt (and syncing views) and the clicks would race it.
        Thread gameThread = Thread.currentThread();
        Thread waiter = new Thread(() -> {
            long until = System.currentTimeMillis() + 3000;
            while (gameThread.getState() != Thread.State.WAITING && gameThread.getState() != Thread.State.TIMED_WAITING
                    && System.currentTimeMillis() < until) {
                Thread.onSpinWait();
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    return;
                }
            }
            FThreads.invokeInEdtLater(() -> replay(plan, in));
        }, "rewind-replan");
        waiter.setDaemon(true);
        waiter.start();
    }

    /** Clicks a declaration back into its prompt (on Forge's UI thread). */
    private void replay(Plan plan, forge.gamemodes.match.input.Input in) {
        {   // (Forge ignores clicks on a prompt that's already over)
            for (int[] pair : plan.pairs()) {
                Card first = game.findById(pair[0]);
                if (plan.attackers()) {
                    if (pair[2] == 1) {
                        Player d = game.getPlayer(pair[1]);
                        if (d != null) {
                            in.selectPlayer(d, null);
                        }
                    } else {
                        Card d = game.findById(pair[1]);
                        if (d != null) {
                            in.selectCard(d, null, null);
                        }
                    }
                    if (first != null) {
                        var c = game.getPhaseHandler().getCombat();
                        if (c == null || !c.isAttacking(first)) {   // a click on an attacker takes it back
                            in.selectCard(first, null, null);
                        }
                    }
                } else {
                    Card attacker = game.findById(pair[1]);
                    var c = game.getPhaseHandler().getCombat();
                    if (attacker != null && first != null && (c == null || !c.isBlocking(first, attacker))) {
                        in.selectCard(attacker, null, null);   // which attacker the next click blocks
                        in.selectCard(first, null, null);      // (a click on a blocker of it takes the block back)
                    }
                }
            }
        }
    }

    private void refreshViews() {
        game.getTriggerHandler().resetActiveTriggers();
        for (Player p : game.getPlayers()) {
            p.updateAllZonesForView();
            p.updateManaForView();
        }
        game.updateStackForView();
        game.updatePhaseForView();
        game.updatePlayerTurnForView();
        game.updateTurnForView();
        game.updateCombatForView();
        game.fireEvent(new GameEventCardStatsChanged(game.getCardsInGame()));
        game.fireEvent(new GameEventPlayerStatsChanged(game.getPlayers()));
    }

    // ---- requests (any thread) ----

    /** {@code by} asks to rewind to {@code point}. Returns why not, or null when asked (or done, alone). */
    public String request(Player by, int point) {
        return request(by, point, TIMELINE);
    }

    /** {@code kind}: {@link #TIMELINE}, {@link #ATTACKERS} or {@link #BLOCKERS}. */
    public String request(Player by, int point, String kind) {
        synchronized (this) {
            String why = cantAsk(by);
            if (why != null) {
                return why;
            }
            Option target = options(by).stream().filter(o -> o.point() == point && o.kind().equals(kind)).findFirst().orElse(null);
            if (target == null) {
                return "You can't rewind to there.";
            }
            // Declaring again starts from what was declared: only the changes need making.
            Plan plan = kind.equals(ATTACKERS) ? attackPlan(List.of(), false) : kind.equals(BLOCKERS) ? blockPlan(by, List.of(), false) : null;
            return ask(by, target, plan);
        }
    }

    /** {@link #requestChange(Player, List)} for one creature. */
    public String requestChange(Player by, int cardId) {
        return requestChange(by, List.of(cardId));
    }

    /**
     * {@code by} wants these creatures of theirs in or out of the attack (or the blocks) declared this combat: a
     * rewind to just before they were declared, with the same declaration clicked back in, plus or minus these
     * creatures. They must all be in it, or all out of it. Until combat damage.
     */
    public String requestChange(Player by, List<Integer> cardIds) {
        synchronized (this) {
            String why = cantAsk(by);
            if (why != null) {
                return why;
            }
            var combat = game.getPhaseHandler().getCombat();
            List<Card> cards = new ArrayList<>();
            for (int id : cardIds) {
                Card card = game.findById(id);
                if (card == null || combat == null || card.getController() != by || !card.isCreature()
                        || !card.isInZone(forge.game.zone.ZoneType.Battlefield)) {
                    return "That can't be changed now.";
                }
                if (!cards.contains(card)) {
                    cards.add(card);
                }
            }
            if (cards.isEmpty()) {
                return "Pick a creature of yours.";
            }
            boolean attacking = combat.getAttackingPlayer() == by;
            String kind = attacking ? ATTACKERS : BLOCKERS;
            Option target = options(by).stream().filter(o -> o.kind().equals(kind)).findFirst().orElse(null);
            if (target == null) {
                return attacking ? "Attackers can only be changed until combat damage." : "Blockers can only be changed in the declare blockers step.";
            }
            java.util.function.Predicate<Card> inIt = attacking ? combat::isAttacking : combat::isBlocking;
            boolean in = cards.stream().allMatch(inIt);
            if (!in && cards.stream().anyMatch(inIt)) {
                return attacking ? "Pick creatures that are all attacking, or none of them." : "Pick creatures that are all blocking, or none of them.";
            }
            Plan plan = attacking ? attackPlan(cards, in) : blockPlan(by, cards, in);
            if (plan == null) {
                return "There's nothing for them to block.";
            }
            String who = cards.size() == 1 ? cards.get(0).getName() : cards.size() + " creatures";
            String label = (attacking ? in ? "Stop attacking with " : "Attack with " : in ? "Stop blocking with " : "Block with ")
                    + who + (in ? "" : " too");
            return ask(by, new Option(target.point(), target.level(), label, target.turn(), target.phase(), target.player(),
                    false, kind), plan);
        }
    }

    private String cantAsk(Player by) {
        if (level == 0) {
            return "Rewinding is off in this game.";
        }
        if (by == null || by.hasLost() || GameSession.isOver(game)) {
            return "You can't rewind now.";
        }
        if (pending != null) {
            return name(pending.by) + " already asked to rewind.";
        }
        return null;
    }

    /** This combat's attacks, with {@code change} taken out ({@code out}) or added (to the defender most attack). */
    private Plan attackPlan(List<Card> change, boolean out) {
        var combat = game.getPhaseHandler().getCombat();
        if (combat == null) {
            return null;
        }
        List<int[]> pairs = new ArrayList<>();
        java.util.Map<forge.game.GameEntity, Integer> often = new java.util.HashMap<>();
        for (Card a : combat.getAttackers()) {
            forge.game.GameEntity d = combat.getDefenderByAttacker(a);
            if (d == null || out && change.contains(a)) {
                continue;
            }
            often.merge(d, 1, Integer::sum);
            pairs.add(new int[] {a.getId(), d.getId(), d instanceof Player ? 1 : 0});
        }
        if (!out && !change.isEmpty()) {
            // the defender most of the others attack, else the first one there is
            forge.game.GameEntity d = often.entrySet().stream().max(java.util.Map.Entry.comparingByValue())
                    .map(java.util.Map.Entry::getKey).orElse(combat.getDefenders().isEmpty() ? null : combat.getDefenders().get(0));
            if (d == null) {
                return null;
            }
            for (Card c : change) {
                pairs.add(new int[] {c.getId(), d.getId(), d instanceof Player ? 1 : 0});
            }
        }
        return new Plan(combat.getAttackingPlayer(), true, pairs);
    }

    /** {@code by}'s blocks this combat, with {@code change} taken out ({@code out}) or added (to an attacker coming at them). */
    private Plan blockPlan(Player by, List<Card> change, boolean out) {
        var combat = game.getPhaseHandler().getCombat();
        if (combat == null) {
            return null;
        }
        List<int[]> pairs = new ArrayList<>();
        for (Card a : combat.getAttackers()) {
            for (Card b : combat.getBlockers(a)) {
                if (b.getController() == by && !(out && change.contains(b))) {
                    pairs.add(new int[] {b.getId(), a.getId()});
                }
            }
        }
        if (!out && !change.isEmpty()) {
            Card attacker = combat.getAttackersOf(by).stream().findFirst()
                    .orElse(combat.getAttackers().isEmpty() ? null : combat.getAttackers().get(0));
            if (attacker == null) {
                return null;
            }
            for (Card c : change) {
                pairs.add(new int[] {c.getId(), attacker.getId()});
            }
        }
        return new Plan(by, false, pairs);
    }

    /** Opens a request (or does it at once, alone at the table). Holding this object's lock. */
    private String ask(Player by, Option target, Plan plan) {
        boolean kick;
        {
            Request r = new Request(by, target, plan);
            for (Player p : game.getPlayers()) {
                if (p != by && !p.hasLost() && p.getController() instanceof PlayerControllerHuman) {
                    r.waiting.add(p);
                }
            }
            r.approved = r.waiting.isEmpty();
            pending = r;
            kick = r.approved;
            if (!kick) {
                say(name(by) + " asks to rewind: " + target.label());
            }
        }
        if (kick) {
            kick();
        }
        FThreads.invokeInEdtLater(changed);   // not under this lock: refreshing reads the view
        return null;
    }

    /** {@code who} answers the open request. */
    public String vote(Player who, boolean yes) {
        boolean kick = false;
        synchronized (this) {
            if (pending == null || pending.approved || !pending.waiting.contains(who)) {
                return "There's nothing to answer.";
            }
            if (!yes) {
                say(name(who) + " declined to rewind.");
                pending = null;
            } else {
                pending.waiting.remove(who);
                if (pending.waiting.isEmpty()) {
                    pending.approved = true;
                    kick = true;
                }
            }
        }
        if (kick) {
            kick();
        }
        changed.run();
        return null;
    }

    /** The asker takes the request back (before it happens). */
    public String cancel(Player who) {
        synchronized (this) {
            if (pending == null || pending.by != who) {
                return "There's nothing to cancel.";
            }
            pending = null;
            say(name(who) + " took back the rewind request.");
        }
        changed.run();
        return null;
    }

    /** A player left (or the game ended): don't keep everyone waiting on them. */
    public void playerLeft(Player p) {
        boolean kick = false;
        synchronized (this) {
            if (pending == null) {
                return;
            }
            if (pending.by == p) {
                pending = null;
            } else if (pending.waiting.remove(p) && pending.waiting.isEmpty()) {
                pending.approved = true;
                kick = true;
            }
        }
        if (kick) {
            kick();
        }
        changed.run();
    }

    /**
     * The rewind was agreed: it happens at the next priority. If a person is sitting at their priority prompt, that's
     * now; end their prompt without an answer, and Forge asks again, which is that next priority.
     */
    private void kick() {
        for (Player p : game.getPlayers()) {
            if (p.getController() instanceof PlayerControllerHuman h
                    && h.getInputQueue().getInput() instanceof InputPassPriority inp) {
                FThreads.invokeInEdtLater(inp::restartPrompt);
            }
        }
    }

    private void say(String text) {
        note = text;
        noteId++;
    }

    // ---- what players see ----

    /**
     * The timeline {@code me} may rewind along now, newest first: every saved moment within the host's limit, with the
     * level that allows it and what happened right after it (what rewinding there takes back).
     * <ul>
     * <li>1: just before {@code me}'s own last action this turn (a spell resolving isn't an action: undoing a creature
     * that has entered takes the spell back to hand, not just its resolving), if they've learned nothing since;</li>
     * <li>2: any other moment this turn since they last learned something hidden;</li>
     * <li>3: any moment this turn;</li>
     * <li>4: any moment of the previous turn.</li>
     * </ul>
     */
    synchronized List<Option> options(Player me) {
        List<Option> out = new ArrayList<>();
        int n = points.size();
        if (level == 0 || n == 0 || GameSession.isOver(game)) {
            return out;
        }
        PhaseHandler ph = game.getPhaseHandler();
        int turn = ph.getTurn();
        PhaseType phase = ph.getPhase();
        // Does the game still look exactly like the newest point? Then that one isn't a rewind.
        boolean atNewest = !dirty && points.get(n - 1).sameStep(turn, phase);
        int newest = atNewest ? n - 2 : n - 1;
        if (newest < 0) {
            return out;
        }
        Point top = points.get(n - 1);
        if (top.actor()[0] == null) {
            top.actor()[0] = byHand(top.logSize());   // (actions by hand are only in the log)
        }
        int lastAction = -1;
        for (int i = newest; i >= 0 && points.get(i).turn() == turn; i--) {
            if (me != null && points.get(i).actor()[0] == me) {
                lastAction = i;
                break;
            }
        }
        List<GameLogEntry> log = game.getGameLog().getAllEntries();
        for (int i = newest; i >= 0; i--) {
            Point p = points.get(i);
            int needs;
            if (p.turn() == turn) {
                needs = me != null && learnedSince(p, me) ? 3 : i == lastAction ? 1 : 2;
            } else if (p.turn() == turn - 1) {
                needs = 4;
            } else {
                break;   // older than any level reaches
            }
            if (needs > level) {
                if (needs >= 3) {
                    break;   // everything older is at least as far
                }
                continue;   // level 1: only the last action
            }
            int logEnd = i + 1 < n ? points.get(i + 1).logSize() : log.size();
            String did = action(log, p.logSize(), logEnd);
            boolean start = stepStart(i) == i;
            if (did == null && !start && !out.isEmpty() && i != lastAction) {
                continue;   // nothing to show: priority just moved on (the step's start or the action before covers it)
            }
            String label = did != null ? "Before: " + did
                    : start ? "Start of " + where(p, turn)
                    : p.priorityPlayer() + " had priority";
            out.add(new Option(p.id(), needs, label, p.turn(), stepName(p), p.turnPlayer(), start, TIMELINE, i == lastAction));
        }
        combat(out, turn, phase);
        return out;
    }

    /** Option kinds: a moment on the timeline, or declaring attackers or blockers again. */
    public static final String TIMELINE = "timeline", ATTACKERS = "attackers", BLOCKERS = "blockers";

    /**
     * Until combat damage, attackers and then blockers can be declared again, whatever the host's level (as long as
     * rewinding is on): back to the last moment before they were declared, the end of the step before.
     */
    private void combat(List<Option> out, int turn, PhaseType phase) {
        if (phase != PhaseType.COMBAT_DECLARE_ATTACKERS && phase != PhaseType.COMBAT_DECLARE_BLOCKERS) {
            return;
        }
        Point beforeAttacks = lastIn(turn, PhaseType.COMBAT_BEGIN);
        if (beforeAttacks != null) {
            out.add(new Option(beforeAttacks.id(), 1, "Change attackers", turn, stepName(beforeAttacks),
                    beforeAttacks.turnPlayer(), false, ATTACKERS));
        }
        Point beforeBlocks = phase == PhaseType.COMBAT_DECLARE_BLOCKERS ? lastIn(turn, PhaseType.COMBAT_DECLARE_ATTACKERS) : null;
        if (beforeBlocks != null) {
            out.add(new Option(beforeBlocks.id(), 1, "Change blockers", turn, stepName(beforeBlocks),
                    beforeBlocks.turnPlayer(), false, BLOCKERS));
        }
    }

    /** The newest point of that step of that turn. */
    private Point lastIn(int turn, PhaseType phase) {
        for (int i = points.size() - 1; i >= 0; i--) {
            Point p = points.get(i);
            if (p.sameStep(turn, phase)) {
                return p;
            }
            if (p.turn() < turn) {
                break;
            }
        }
        return null;
    }

    /** Index of the first point of the step point {@code i} is in. */
    private int stepStart(int i) {
        Point p = points.get(i);
        while (i > 0 && points.get(i - 1).sameStep(p.turn(), p.phase())) {
            i--;
        }
        return i;
    }

    private int indexOf(int id) {
        for (int i = 0; i < points.size(); i++) {
            if (points.get(i).id() == id) {
                return i;
            }
        }
        return -1;
    }

    /** What the game log says happened between two of its sizes (the first line that isn't about phases or mana). */
    private static String action(List<GameLogEntry> log, int from, int to) {
        for (int i = from; i < Math.min(to, log.size()); i++) {
            GameLogEntry e = log.get(i);
            if (e.type() != GameLogEntryType.PHASE && e.type() != GameLogEntryType.TURN && e.type() != GameLogEntryType.MANA
                    && !(e.type() == GameLogEntryType.INFORMATION && e.message().startsWith(REWOUND))) {
                String m = e.message();
                return m.length() > 90 ? m.substring(0, 87) + "…" : m;
            }
        }
        return null;
    }

    /** "Before: X" → "before X", "Start of …" → "the start of …", combat → "declare … again". */
    private static String logLabel(Option o) {
        if (!o.kind().equals(TIMELINE)) {
            return "declare " + o.kind() + " again";
        }
        String label = o.label();
        if (label.startsWith("Before: ")) {
            return "before " + label.substring(8);
        }
        if (label.startsWith("Start of ")) {
            return "the start of " + label.substring(9);
        }
        return "when " + label;
    }

    private static String stepName(Point p) {
        return p.phase() == null ? "?" : p.phase().nameForUi;
    }

    private static String where(Point p, int currentTurn) {
        if (p.turn() == currentTurn) {
            return stepName(p);
        }
        return stepName(p) + " (turn " + p.turn() + ", " + p.turnPlayer() + ")";
    }

    private static String name(Player p) {
        return p == null ? "?" : p.getName();
    }

    /** The {@code rewind} part of {@code me}'s view. */
    public synchronized ObjectNode json(ObjectMapper json, Player me) {
        ObjectNode o = json.createObjectNode();
        o.put("level", level);
        if (level == 0) {
            return o;
        }
        ArrayNode opts = o.putArray("options");
        for (Option opt : options(me)) {
            ObjectNode x = opts.addObject();
            x.put("point", opt.point());
            x.put("level", opt.level());
            x.put("label", opt.label());
            x.put("turn", opt.turn());
            x.put("phase", opt.phase());
            x.put("player", opt.player());
            x.put("stepStart", opt.stepStart());
            x.put("kind", opt.kind());
            x.put("last", opt.last());
        }
        if (pending != null) {
            ObjectNode p = o.putObject("pending");
            p.put("by", name(pending.by));
            p.put("mine", pending.by == me);
            p.put("label", pending.target.label());
            p.put("approved", pending.approved);
            p.put("needsMe", pending.waiting.contains(me));
            ArrayNode w = p.putArray("waitingOn");
            pending.waiting.forEach(x -> w.add(name(x)));
        }
        if (note != null) {
            o.put("note", note);
            o.put("noteId", noteId);
        }
        return o;
    }
}
