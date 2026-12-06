package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.game.GameEntityView;
import forge.game.Game;
import forge.game.GameView;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.zone.ZoneType;
import java.util.HashSet;
import java.util.Set;
import forge.game.card.CardView;
import forge.game.player.PlayerView;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.StackItemView;
import forge.interfaces.IGameController;
import forge.game.spellability.SpellAbilityView;
import forge.gamemodes.net.IRemote;
import forge.gamemodes.net.ProtocolGuiGame;
import forge.gamemodes.net.event.GuiGameEvent;
import forge.gamemodes.net.event.IdentifiableNetEvent;
import forge.gamemodes.net.event.NetEvent;
import forge.gui.interfaces.IGuiGame;
import forge.util.FSerializableFunction;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.tinylog.Logger;

/**
 * One human seat's link between Forge's human controller and a browser. Forge calls
 * {@link #send} for state and prompts and {@link #sendAndWait} for questions that block the game
 * until answered. Everything goes to the browser as JSON (docs/game-protocol.md); answers come
 * back through {@link #answer}.
 */
public final class BrowserSeat implements IRemote {

    private final ObjectMapper json;
    private final ViewJson views;
    private final Consumer<String> sink;
    /** Outgoing messages in order, off the game thread. */
    private final ExecutorService out = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "seat-out");
        t.setDaemon(true);
        return t;
    });
    private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();
    private final AtomicInteger askIds = new AtomicInteger();
    private volatile ProtocolGuiGame gui;
    private volatile java.util.function.Supplier<Game> game = () -> null;
    private final ManualActions manual = new ManualActions();
    /** Players (ids) who let this player search their library right now (free play). */
    private final java.util.Set<Integer> searching = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile PlayerView me;
    private volatile String promptMessage = "";
    /** The card Forge's current prompt is about (the spell choosing targets, the card making you discard), or null. */
    private volatile CardView promptCard;
    /**
     * The prompt last sent (null while waiting), to resend when its text arrives after its buttons,
     * and to a browser that reconnects ({@link #replay()}).
     */
    private volatile ObjectNode lastPrompt;
    /** The prompt's own buttons, as Forge last set them (before the payment's Confirm / Undo auto-pay). */
    private volatile ObjectNode forgeOk;
    private volatile ObjectNode forgeCancel;
    /** What Forge's current prompt lets you click (Forge's setSelection), for the table's highlights. */
    private volatile forge.gamemodes.match.Selection selection = forge.gamemodes.match.Selection.NONE;
    /** Cards Forge is showing you right now (e.g. an opponent revealing their hand), until it hides them. */
    private volatile List<CardView> revealed = List.of();
    private volatile String lastState;
    private volatile boolean closed;
    /** Free play (chosen when the game starts): manual overrides and paying mana costs with nothing. */
    private volatile boolean freePlay = true;
    /** Your auto-yield and always yes / no settings. */
    private final AbilitySettings abilities = new AbilitySettings();
    /** The browser's id for the deck you're playing (it saves ability settings with it), or null. */
    private volatile String deckId;
    /** An ability picked from the browser's card menu: answers Forge's "which ability?" for that click. */
    private volatile Preferred preferred;

    private record Preferred(int id, String label) {
    }

    /** A question waiting for the browser, with how to turn its answer into Forge's value ({@code ev} null: a scry window). */
    private record Pending(CompletableFuture<Object> answer, List<?> options, GuiGameEvent ev, ObjectNode ask) {
    }

    public BrowserSeat(ObjectMapper json, Consumer<String> sink) {
        this.json = json;
        this.views = new ViewJson(json);
        this.sink = sink;
        this.combos = new Combos(this, json);
    }

    void attach(ProtocolGuiGame gui, Map<String, Map<String, String>> tokenArtByPlayer, java.util.function.Supplier<Game> game) {
        this.gui = gui;
        this.game = game;
        views.setTokenArt(owner -> owner == null ? null : tokenArtByPlayer.get(owner.getName()));
    }

    public PlayerView player() {
        return me;
    }

    private final Combos combos;

    /** Your combos in this game. */
    public Combos combos() {
        return combos;
    }

    /** Someone at the table is running a combo: views are sent less often, or they'd take most of the time. */
    private volatile java.util.function.BooleanSupplier comboRunning = () -> false;
    private static final int VIEW_EVERY_MS = 200;
    private volatile long lastView;
    private final java.util.concurrent.atomic.AtomicBoolean viewDue = new java.util.concurrent.atomic.AtomicBoolean();

    void setComboRunning(java.util.function.BooleanSupplier running) {
        comboRunning = running;
    }

    /** The question open now (its {@code ask} message), or null. */
    public ObjectNode openAsk() {
        return pending.values().stream().map(Pending::ask).max(java.util.Comparator.comparingInt(a -> a.path("id").asInt())).orElse(null);
    }

    /** The Forge input whose buttons were last shown: it's ready to be answered. */
    private volatile forge.gamemodes.match.input.Input shownInput;

    forge.gamemodes.match.input.Input shownInput() {
        return shownInput;
    }

    String promptMessage() {
        return promptMessage;
    }

    boolean closed() {
        return closed;
    }

    WebPlayerController webController() {
        IGuiGame g = gui;
        return g != null && me != null && gui.getGameController(me) instanceof WebPlayerController w ? w : null;
    }

    /** Abilities you've put off to a step. */
    private final UseLater later = new UseLater();

    UseLater later() {
        return later;
    }

    AbilitySettings abilities() {
        return abilities;
    }

    /** The deck you're playing: the browser's id for it, and the ability settings and put-off abilities saved with it. */
    public void setDeck(String id, JsonNode savedAbilities, JsonNode savedLater) {
        deckId = id != null && !id.isBlank() && id.length() <= 64 ? id : null;
        abilities.seed(savedAbilities);
        later.seed(savedLater);
    }

    /** Rewinding in this seat's game (null while it's off). */
    private volatile java.util.function.Supplier<Rewind> rewind = () -> null;

    void setRewind(java.util.function.Supplier<Rewind> rewind) {
        this.rewind = rewind;
    }

    public Rewind rewind() {
        return rewind.get();
    }

    /**
     * Rewinding keeps track of what each person has seen (docs/rewind.md): these cards were shown to this seat, and
     * anything else they can see now, e.g. cards of a library a prompt lets them look at.
     */
    private void sawCards(Iterable<?> shown) {
        Rewind rw = rewind.get();
        if (rw == null || me == null) {
            return;
        }
        try {
            List<Integer> ids = new ArrayList<>();
            if (shown != null) {
                for (Object x : shown) {
                    if (x instanceof CardView cv) {
                        ids.add(cv.getId());
                    }
                }
            }
            rw.saw(me, ids);
            rw.look();
        } catch (RuntimeException e) {
            org.tinylog.Logger.debug(e, "Couldn't note what was shown");
        }
    }

    /** A card of yours shown face up to you (your library, while you search it). */
    public ObjectNode revealedCard(CardView c) {
        sawCards(List.of(c));
        IGuiGame g = gui;
        GameView gv = g == null ? null : g.getGameView();
        return views.card(gv, c, me, true);
    }

    public boolean freePlay() {
        return freePlay;
    }

    public void setFreePlay(boolean on) {
        freePlay = on;
    }

    // ---- Forge -> browser ----

    @Override
    @SuppressWarnings("unchecked")
    public void send(NetEvent event) {
        if (closed || !(event instanceof GuiGameEvent ev)) {
            return;
        }
        Object[] a = ev.getObjects();
        switch (ev.getMethod()) {
            case openView -> {
                Collection<PlayerView> mine = (Collection<PlayerView>) a[0];
                me = mine.isEmpty() ? null : mine.iterator().next();
                pushState();
            }
            case setGameView, applyDelta -> pushState();
            case showPromptMessage -> {
                if (a[0] != null && !a[0].equals(me)) {
                    return;
                }
                String text = a[1] == null ? "" : String.valueOf(a[1]);
                CardView card = a.length > 2 && a[2] instanceof CardView cv ? cv : null;
                boolean changed = !text.equals(promptMessage) || !sameCard(card, promptCard);
                promptMessage = text;
                promptCard = card;
                // Forge often sets a prompt's buttons before its text (yes/no questions, mulligans):
                // resend the prompt so its buttons don't show with the previous question.
                ObjectNode last = lastPrompt;
                if (changed && last != null) {
                    ObjectNode o = last.deepCopy();
                    o.put("message", text);
                    promptCard(o);
                    lastPrompt = o;
                    emitPrompt(o);
                }
            }
            case updateButtons -> {
                if (a[0] != null && !a[0].equals(me)) {
                    return;
                }
                pushState();
                ObjectNode o = msg("prompt");
                o.put("message", promptMessage);
                promptCard(o);
                WebPlayerController asking = webController();
                Entering entering = asking == null ? null : asking.entering();
                if (entering != null) {
                    entering.into(o);
                    WebPlayerController.YouMay may = asking.youMay();
                    if (may != null) {
                        may.into((ObjectNode) o.get("entering"));
                    }
                }
                ObjectNode tableVote = asking == null ? null : asking.tableVote();
                if (tableVote != null) {
                    o.set("vote", tableVote);
                }
                o.set("ok", button((String) a[1], (Boolean) a[3]));
                o.set("cancel", button((String) a[2], (Boolean) a[4]));
                forgeOk = (ObjectNode) o.get("ok").deepCopy();
                forgeCancel = (ObjectNode) o.get("cancel").deepCopy();
                payment(o);
                blocks(o);
                lastPrompt = o;
                emitPrompt(o);
                WebPlayerController w = webController();
                shownInput = w == null ? null : w.getInputQueue().getInput();
            }
            case showRevealedCards -> {
                List<CardView> shown = new ArrayList<>();
                if (a[0] instanceof Iterable<?> it) {
                    it.forEach(c -> {
                        if (c instanceof CardView cv) {
                            shown.add(cv);
                        }
                    });
                }
                revealed = shown;
                sawCards(shown);
                pushState();
            }
            case hideRevealedCards -> {
                revealed = List.of();
                pushState();
            }
            case setSelection -> {
                selection = a[0] instanceof forge.gamemodes.match.Selection s ? s : forge.gamemodes.match.Selection.NONE;
                pushState();
            }
            case awaitNextInput -> {
                lastPrompt = null;
                emitPrompt(msg("waiting"));
            }
            case message, showErrorDialog -> {
                // Forge telling you why it didn't take your answer ("… can't be blocked by only one
                // creature", when you confirm blocks it won't accept): a toast, or you'd be stuck not knowing.
                // Only while declaring attackers or blockers: Forge's other messages (values chosen, macros…)
                // are shown elsewhere or don't apply here.
                WebPlayerController w = webController();
                Object in = w == null ? null : w.getInputQueue().getInput();
                boolean combat = in instanceof forge.gamemodes.match.input.InputBlock || in instanceof forge.gamemodes.match.input.InputAttack;
                if (combat && a.length > 0 && a[0] != null && !combos.running()) {
                    notice(String.valueOf(a[0]));
                }
            }
            case finishGame, afterGameEnd -> {
                lastPrompt = null; // nothing to answer any more (Forge then clears the prompt text)
                pushState();
                emit(msg("over"));
            }
            default -> { }
        }
    }

    /**
     * While you declare blockers, each creature attacking you (or your planeswalkers and battles):
     * {@code blockers}, your creatures that may block it, empty when it can't be blocked at all (menace
     * with one creature able to block it); {@code min} and {@code max} blockers it takes (menace: 2; max 0:
     * no limit). The browser only lets you drag what Forge would accept, and says what's still missing.
     */
    private void blocks(ObjectNode prompt) {
        try {
            WebPlayerController w = webController();
            if (w == null || !(w.getInputQueue().getInput() instanceof forge.gamemodes.match.input.InputBlock)) {
                return;
            }
            Game g = game.get();
            forge.game.combat.Combat combat = g == null ? null : g.getCombat();
            Player p = g == null || me == null ? null : g.getPlayer(me.getId());
            if (combat == null || p == null) {
                return;
            }
            prompt.set("blocks", blockRules(json, combat, p));
        } catch (RuntimeException e) {
            Logger.debug(e, "Couldn't list who can block what");
        }
    }

    /** {@link #blocks}'s list for {@code defender}, as it stands in {@code combat}. */
    static ArrayNode blockRules(ObjectMapper json, forge.game.combat.Combat combat, Player defender) {
        ArrayNode out = json.createArrayNode();
        for (Card a : combat.getAttackers()) {
            if (!defender.equals(combat.getDefenderPlayerByAttacker(a))) {
                continue;
            }
            var minMax = forge.game.staticability.StaticAbilityCantAttackBlock.getMinMaxBlocker(a, defender);
            int min = minMax.getLeft(), max = minMax.getRight();
            List<Card> able = new ArrayList<>();
            if (forge.game.combat.CombatUtil.canBeBlocked(a, null, defender)) {
                for (Card b : defender.getCreaturesInPlay()) {
                    if (combat.isBlocking(b, a) || (forge.game.combat.CombatUtil.canBlock(b) && forge.game.combat.CombatUtil.canBlock(a, b))) {
                        able.add(b);
                    }
                }
            }
            if (able.size() < min || max < 1) {
                able.clear(); // not enough of yours can block it together
            }
            ObjectNode o = out.addObject();
            o.put("attacker", a.getId());
            o.put("min", min);
            o.put("max", max == Integer.MAX_VALUE ? 0 : max);
            ArrayNode bs = o.putArray("blockers");
            able.forEach(b -> bs.add(b.getId()));
        }
        return out;
    }

    /**
     * While you pay mana for a spell or ability, the prompt says what for ({@code pay}: cost, card,
     * cardId, kind spell/ability/effect, and {@code free} when this game allows paying nothing).
     */
    private void payment(ObjectNode prompt) {
        try {
            Game g = game.get();
            Player p = g == null || me == null ? null : g.getPlayer(me.getId());
            Payment.Info info = p == null || gui == null ? null : Payment.info(gui.getGameController(me), p);
            if (info == null) {
                return;
            }
            ObjectNode pay = prompt.putObject("pay");
            pay.put("cost", info.cost());
            pay.put("card", info.card());
            pay.put("cardId", info.cardId());
            pay.put("kind", info.kind());
            pay.put("free", freePlay);
            ArrayNode sources = pay.putArray("sources");
            info.sources().forEach(sources::add);
            ArrayNode usable = pay.putArray("pool");
            info.pool().forEach(usable::add);
            if (info.helpers() != null) {
                // Convoke, improvise: creatures or artifacts that help pay; each one tapped so far and what it paid.
                pay.put("helpers", info.helpers());
                ObjectNode helped = pay.putObject("helped");
                info.helped().forEach((id, sym) -> helped.put(String.valueOf(id), sym));
                // Forge enables Auto-pay only when mana sources alone can pay.
                if (!prompt.path("ok").path("enabled").asBoolean() && info.autoPaid() == null
                        && gui.getGameController(me) instanceof WebPlayerController w
                        && w.convoke().couldHelp(p, cost -> AutoPay.sourcesCanPay(w, p, cost))) {
                    prompt.set("ok", button(prompt.path("ok").path("label").asText("Auto"), true));
                }
            }
            if (info.autoPaid() != null) {
                // Auto-paid mana waits in the pool: OK spends it, Cancel undoes it.
                pay.put("autoPaid", info.autoPaid());
                prompt.set("ok", button("Confirm", true));
                prompt.set("cancel", button("Undo auto-pay", true));
            }
        } catch (RuntimeException e) {
            Logger.debug(e, "Couldn't describe the payment");
        }
    }

    private ObjectNode button(String label, Boolean enabled) {
        ObjectNode b = json.createObjectNode();
        b.put("label", label == null ? "" : label);
        b.put("enabled", Boolean.TRUE.equals(enabled) && label != null && !label.isEmpty());
        return b;
    }

    /** Sends this player's view of the game, if it changed. Runs on the game thread for a consistent snapshot. */
    private void pushState() {
        IGuiGame g = gui;
        GameView gv = g == null ? null : g.getGameView();
        if (gv == null || me == null) {
            return;
        }
        if (comboRunning.getAsBoolean() && System.currentTimeMillis() - lastView < VIEW_EVERY_MS) {
            if (viewDue.compareAndSet(false, true)) {
                forge.util.ThreadUtil.delay(VIEW_EVERY_MS, () -> forge.gui.FThreads.invokeInEdtLater(() -> {
                    viewDue.set(false);
                    pushState();
                }));
            }
            return;
        }
        lastView = System.currentTimeMillis();
        String state;
        try {
            ObjectNode o = msg("state");
            Game live = game.get();
            if (live != null) {
                manual.keepLocked(live);
            }
            ObjectNode view = views.game(gv, me);
            reportBlankCards(view, live);
            view.set("playable", playable());
            view.set("fromExile", ExilePlays.list(json, live, live == null || me == null ? null : live.getPlayer(me.getId())));
            view.put("freePlay", freePlay);
            Rewind rw = rewind.get();
            if (rw != null && live != null) {
                view.set("rewind", rw.json(json, live.getPlayer(me.getId())));
            }
            if (!revealed.isEmpty()) {
                ArrayNode shown = view.putArray("revealed");
                revealed.forEach(c -> shown.add(views.card(gv, c, me, true))); // Forge chose to show you these
            }
            ObjectNode sel = selectionJson(gv, selection);
            if (sel != null) {
                view.set("selection", sel);
            }
            view.put("landDrop", landDrop());
            String out = outcome(live);
            if (out != null) {
                view.put("outcome", out);
            }
            untapLocks(live, view);
            Gained.annotate(live, view, json);
            Affected.annotate(live, view, json);
            ExileStatus.annotate(live, view, json);
            Changed.annotate(live, view, json);
            Designations.annotate(live, view, json);
            LandKinds.annotate(live, view);
            if (live != null) {
                SacUndo.annotate(live, live.getPlayer(me.getId()), view, rw);
                ManaUndo.annotate(live, live.getPlayer(me.getId()), view);
                convoked(live.getPlayer(me.getId()), view);
                ObjectNode vote = Votes.current(live);
                if (vote != null && !String.valueOf(me.getId()).equals(vote.path("voter").asText())) {
                    view.set("vote", vote);   // someone else is voting: follow the count
                }
                Votes.annotate(vote, view);
            }
            if (!searching.isEmpty()) {
                ArrayNode s = view.putArray("searching"); // players whose library you may search
                searching.forEach(id -> s.add(String.valueOf(id)));
            }
            yields(gv, view);
            Player self = live == null ? null : live.getPlayer(me.getId());
            ArrayNode waiting = self == null ? null : later.json(json, live, self);
            ObjectNode own = combos.json();
            if (own != null) {
                view.set("combos", own);
            }
            if (waiting != null && !waiting.isEmpty()) {
                view.set("later", waiting);
            }
            o.set("view", view);
            state = json.writeValueAsString(o);
        } catch (Exception e) {
            Logger.warn(e, "Couldn't build the game view");
            return;
        }
        if (!state.equals(lastState)) {
            lastState = state;
            emitRaw(state);
        }
    }

    /** How you left the game ("You conceded."), once you have lost; null while you're still in. */
    private String outcome(Game live) {
        Player p = live == null || me == null ? null : live.getPlayer(me.getId());
        if (p == null || !p.hasLost() || p.getOutcome() == null || p.getOutcome().lossState == null) {
            return null;
        }
        String spell = p.getOutcome().loseConditionSpell;
        return switch (p.getOutcome().lossState) {
            case Conceded -> "You conceded.";
            case LifeReachedZero -> "You lost: your life reached 0.";
            case Milled -> "You lost: you had to draw from an empty library.";
            case Poisoned -> "You lost to poison counters.";
            case CommanderDamage -> "You lost to commander damage.";
            case SpellEffect -> spell == null ? "You lost to a card's effect." : "You lost to " + spell + ".";
            case OpponentWon -> spell == null ? "You lost: an opponent won the game." : "You lost: an opponent won with " + spell + ".";
            default -> "You're out of the game.";
        };
    }

    /**
     * It's your turn and a land in your hand could still be played this turn (land drops left),
     * ignoring timing, so it's also true in combat. The browser asks before you pass the rest of
     * your turn with it unplayed. Lands include modal double-faced cards with a land face.
     */
    private boolean landDrop() {
        try {
            Game g = game.get();
            Player p = g == null || me == null ? null : g.getPlayer(me.getId());
            if (p == null || GameSession.isOver(g) || !g.getPhaseHandler().isPlayerTurn(p)) {
                return false;
            }
            for (Card c : p.getCardsIn(ZoneType.Hand)) {
                if (c.getAllSpellAbilities().anyMatch(SpellAbility::isLandAbility) && p.canPlayLand(c, true, null)) {
                    return true;
                }
            }
        } catch (RuntimeException e) {
            Logger.debug(e, "Couldn't check for a land drop");
        }
        return false;
    }

    /**
     * Your cards you could use right now and can pay for (cast, play, activate: not mana
     * abilities), for the table's "playable" glow. Empty unless you have priority.
     */
    private ArrayNode playable() {
        ArrayNode ids = json.createArrayNode();
        if (combos.running()) {
            return ids; // working out what's affordable plays with the mana pool the run is using
        }
        try {
            Game g = game.get();
            Player p = g == null || me == null ? null : g.getPlayer(me.getId());
            if (p == null || g.getPhaseHandler().getPriorityPlayer() != p || GameSession.isOver(g)) {
                return ids;
            }
            Set<Integer> seen = new HashSet<>();
            for (Card c : p.getCardsIn(PLAYABLE_ZONES)) {
                if (seen.add(c.getId()) && Explain.usableNow(c, p)) {
                    ids.add(c.getId());
                }
            }
            // The top of your library, when something lets you play it (Future Sight, Bolas's Citadel).
            Card libTop = p.getZone(ZoneType.Library).isEmpty() ? null : p.getZone(ZoneType.Library).get(0);
            if (libTop != null && seen.add(libTop.getId()) && !libTop.mayPlay(p).isEmpty() && Explain.usableNow(libTop, p)) {
                ids.add(libTop.getId());
            }
            for (Card c : g.getCardsIn(ZoneType.Exile)) { // cards others exiled that you may play
                if (c.getOwner() != p && seen.add(c.getId()) && !c.mayPlay(p).isEmpty() && Explain.usableNow(c, p)) {
                    ids.add(c.getId());
                }
            }
        } catch (RuntimeException e) {
            Logger.debug(e, "Couldn't list playable cards");
        }
        return ids;
    }

    /**
     * Adds your yield settings to each ability on the stack: {@code yieldKey} (Forge's key for
     * "this ability of this card"), {@code autoYield}, and for your optional ("may") triggers
     * {@code optional} and {@code decision} (ASK, ACCEPT or DECLINE). Also all your settings
     * ({@code abilities}) and your deck ({@code deckId}).
     */
    private void yields(GameView gv, ObjectNode view) {
        IGameController ctl = gui == null ? null : gui.getGameController(me);
        if (ctl == null) {
            return;
        }
        view.set("abilities", abilities.json(json));
        if (deckId != null) {
            view.put("deckId", deckId);
        }
        view.put("autoYieldsOff", ctl.getYieldController().getDisableAutoYields());
        // An auto-pass (until end of turn, or until a step) is still going; Forge ends it when it gets there or something needs you.
        view.put("autoPassing", ctl.getYieldController().isYieldActive()
                || (ctl instanceof WebPlayerController w && w.passingUntilMyTurn()));
        if (gv.getStack() == null) {
            return;
        }
        Map<Integer, StackItemView> byId = new java.util.HashMap<>();
        gv.getStack().forEach(s -> byId.put(s.getId(), s));
        Map<Integer, forge.game.spellability.SpellAbility> onStack = new java.util.HashMap<>();
        Game live = game.get();
        if (live != null) {
            live.getStack().forEach(si -> onStack.put(si.getId(), si.getSpellAbility()));
        }
        for (JsonNode n : view.path("stack")) {
            StackItemView s = byId.get(n.path("id").asInt());
            if (s == null || !s.isAbility() || s.getKey() == null || s.getKey().isEmpty()) {
                continue;
            }
            ObjectNode o = (ObjectNode) n;
            o.put("yieldKey", s.getKey());
            o.put("autoYield", ctl.shouldAutoYield(s.getKey()));
            if (!me.equals(s.getActivatingPlayer())) {
                continue;
            }
            forge.game.spellability.SpellAbility sa = onStack.get(s.getId());
            if (sa != null && sa.getTrigger() != null && me.getId() == sa.getHostCard().getOwner().getId() && !sa.getHostCard().isToken()) {
                o.put("mine", true);
            }
            if (s.isOptionalTrigger() || (sa != null && sa.getTrigger() != null && AbilitySettings.mayAsk(sa.getTrigger()))) {
                o.put("optional", true);
                o.put("decision", String.valueOf(ctl.getTriggerDecision(s.getKey())));
            }
        }
    }

    /** Lets this player search {@code ownerId}'s library, or ends that ({@code on} false). Returns whether it changed. */
    /**
     * A type or color chosen as a card enters: {@code about} ("Cavern of Souls is entering"); for
     * creature types, each option's {@code count} of your cards with that type.
     */
    private void chosenFor(ObjectNode o, List<?> options, FSerializableFunction<Object, String> display) {
        WebPlayerController w = webController();
        WebPlayerController.Choosing c = w == null ? null : w.choosing();
        if (c == null) {
            return;
        }
        if (c.about() != null) {
            o.put("about", c.about());
        }
        // A color: its mana symbol only when it's about mana, else its name (protection from…).
        if (c.manaColors() != null) {
            for (JsonNode opt : o.path("options")) {
                ObjectNode n = (ObjectNode) opt;
                String sym = colorWord(n.path("label").asText());
                if (c.manaColors() && sym != null) {
                    n.put("mana", sym);
                } else {
                    n.remove("mana");
                }
            }
        }
        if (!c.counts().isEmpty()) {
            for (int i = 0; i < options.size(); i++) {
                Integer n = c.counts().get(String.valueOf(options.get(i)));
                if (n != null && n > 0) {
                    ((ObjectNode) o.path("options").get(i)).put("count", n);
                }
            }
        }
    }

    /** Your creatures or artifacts tapped to help pay (convoke, improvise): {@code convoked} with the symbol each paid. */
    private void convoked(Player p, ObjectNode view) {
        WebPlayerController w = webController();
        java.util.Map<Integer, String> paid = w == null || p == null ? java.util.Map.of() : w.convoke().paid(p);
        if (paid.isEmpty()) {
            return;
        }
        for (JsonNode pl : view.path("players")) {
            for (JsonNode c : pl.path("battlefield")) {
                String sym = paid.get(c.path("id").asInt());
                if (sym != null) {
                    ((ObjectNode) c).put("convoked", sym);
                }
            }
        }
    }

    public boolean letSearch(int ownerId, boolean on) {
        boolean changed = on ? searching.add(ownerId) : searching.remove(ownerId);
        if (changed) {
            refresh();
        }
        return changed;
    }

    /** May this player search {@code ownerId}'s library right now? */
    public boolean maySearch(int ownerId) {
        return searching.contains(ownerId);
    }

    public ManualActions manual() {
        return manual;
    }

    /**
     * How many spells a stack-only prompt (Negate's) takes: its selection doesn't say (0, 0), so the
     * browser couldn't stop you picking two for a counterspell with one target. Read from the prompt;
     * one if that fails.
     */
    static int[] stackRange(forge.gamemodes.match.input.InputSelectStackItems in) {
        try {
            java.lang.reflect.Field min = forge.gamemodes.match.input.InputSelectStackItems.class.getDeclaredField("min");
            java.lang.reflect.Field max = forge.gamemodes.match.input.InputSelectStackItems.class.getDeclaredField("max");
            min.setAccessible(true);
            max.setAccessible(true);
            return new int[] {min.getInt(in), max.getInt(in)};
        } catch (ReflectiveOperationException | RuntimeException e) {
            return new int[] {1, 1};
        }
    }

    private static boolean sameCard(CardView a, CardView b) {
        return a == null ? b == null : b != null && a.getId() == b.getId();
    }

    /** Puts the card the prompt is about on it ({@code card}), as this player may see it. */
    private void promptCard(ObjectNode o) {
        CardView c = promptCard;
        IGuiGame g = gui;
        GameView gv = g == null ? null : g.getGameView();
        if (c == null) {
            o.remove("card");
            // A choice (cards to pick, a yes/no) with no card from Forge: the card it's about, so you can see it.
            WebPlayerController w = webController();
            forge.gamemodes.match.input.Input in = w == null ? null : w.getInputQueue().getInput();
            if (in instanceof forge.gamemodes.match.input.InputSelectManyBase<?> || in instanceof forge.gamemodes.match.input.InputConfirm) {
                askingCard(o, gv);
            }
        } else {
            o.set("card", views.card(gv, c, me));
        }
    }

    /** Adds {@code card}, the card the question is about ({@link WebPlayerController#askingCard}), when there's none. */
    private void askingCard(ObjectNode o, GameView gv) {
        WebPlayerController w = webController();
        if (o.has("card") || w == null || gv == null) {
            return;
        }
        try {
            Card c = w.askingCard();
            if (c != null) {
                o.set("card", views.card(gv, c.getView(), me));
            }
        } catch (RuntimeException e) {
            Logger.debug(e, "Couldn't find the card asking");
        }
    }

    /**
     * Forge's selection as ids: {@code cards} you may pick, {@code players} and {@code stack} items
     * you may target, what's {@code chosen} so far (stack items in {@code chosenStack}), and {@code actionable} cards (while paying mana:
     * the sources that can pay). Null when there's nothing to mark.
     */
    private ObjectNode selectionJson(GameView gv, forge.gamemodes.match.Selection s) {
        if (s == null || (s.cards().isEmpty() && s.targets().isEmpty() && s.chosen().isEmpty() && s.actionable().isEmpty())) {
            return null;
        }
        ObjectNode o = json.createObjectNode();
        ArrayNode cards = o.putArray("cards");
        ArrayNode players = o.putArray("players");
        ArrayNode stack = o.putArray("stack");
        s.cards().forEach(c -> cards.add(c.getId()));
        // Cards offered from places the table doesn't show (your library while you search it, an
        // opponent's hand…): their faces, so the prompt can list them. Forge offers them, so you may see them.
        ArrayNode offer = o.putArray("offer");
        for (CardView c : s.cards()) {
            ZoneType z = c.getZone();
            boolean onTable = z == ZoneType.Battlefield || z == ZoneType.Graveyard || z == ZoneType.Exile || z == ZoneType.Command
                    || z == ZoneType.Stack || (z == ZoneType.Hand && me != null && me.equals(c.getController() != null ? c.getController() : c.getOwner()));
            if (!onTable) {
                offer.add(views.card(gv, c, me, true));
            }
        }
        // The other cards you're looking at there right now (Harald's top five, or your whole
        // library while you search it: the ones you can't take), so the window shows them too, not clickable.
        ArrayNode alsoSeen = o.putArray("seen");
        if (!offer.isEmpty()) {
            java.util.Set<Integer> offered = new java.util.HashSet<>();
            s.cards().forEach(c -> offered.add(c.getId()));
            Game g = game.get();
            java.util.Set<String> zonesDone = new java.util.HashSet<>();
            for (CardView c : s.cards()) {
                if (g == null || c.getZone() != ZoneType.Library || c.getOwner() == null
                        || !zonesDone.add(c.getOwner().getId() + "/" + c.getZone())) {
                    continue;
                }
                Player owner = g.getPlayer(c.getOwner().getId());
                if (owner == null) {
                    continue;
                }
                for (Card lc : owner.getCardsIn(ZoneType.Library)) {
                    CardView v = lc.getView();
                    if (!offered.contains(v.getId()) && v.canBeShownTo(me)) {
                        alsoSeen.add(views.card(gv, v, me));
                    }
                }
            }
        }
        for (Object t : s.targets()) {
            if (t instanceof CardView c) {
                cards.add(c.getId());
            } else if (t instanceof PlayerView p) {
                players.add(ViewJson.id(p));
            } else if (t instanceof StackItemView si) {
                stack.add(si.getId());
            }
        }
        ArrayNode chosen = o.putArray("chosen");
        ArrayNode chosenStack = o.putArray("chosenStack");
        for (Object t : s.chosen()) {
            if (t instanceof CardView c) {
                chosen.add(c.getId());
            } else if (t instanceof PlayerView p) {
                chosen.add(ViewJson.id(p));
            } else if (t instanceof StackItemView si) {
                chosenStack.add(si.getId());
            }
        }
        // How many to pick (0: Forge didn't say), and whether the browser may collect the picks and
        // send them together (GameHub "picks"): only for prompts that just choose things.
        WebPlayerController w = webController();
        forge.gamemodes.match.input.Input input = w == null ? null : w.getInputQueue().getInput();
        int[] range = input instanceof forge.gamemodes.match.input.InputSelectStackItems stackPick ? stackRange(stackPick) : new int[] {s.min(), s.max()};
        o.put("min", range[0]);
        o.put("max", range[1]);
        if (input instanceof forge.gamemodes.match.input.InputSelectTargets
                || input instanceof forge.gamemodes.match.input.InputSelectEntitiesFromList<?>
                || input instanceof forge.gamemodes.match.input.InputSelectStackItems) {
            o.put("batch", true);
        }
        ArrayNode actionable = o.putArray("actionable");
        new java.util.LinkedHashSet<>(s.actionable()).forEach(c -> actionable.add(c.getId()));
        targetSteps(o, w, input);
        return o;
    }

    /**
     * What the spell being targeted or paid for has chosen, step by step ({@code steps}: each step's
     * {@code role}, its {@code targets} as "c<card>"/"p<player>", whether it's the {@code current} one
     * and whether its targets were chosen for you, {@code auto} "only" or "suggested"), when it has
     * several steps or any chosen for you; and a pick prompt's {@code note} (proliferate's picks).
     */
    private void targetSteps(ObjectNode o, WebPlayerController w, forge.gamemodes.match.input.Input input) {
        if (w == null) {
            return;
        }
        String note = input instanceof forge.gamemodes.match.input.InputSelectEntitiesFromList<?> ? w.pickNote() : null;
        if (note != null) {
            o.put("note", note);
        }
        try {
            SpellAbility current = Explain.targeting(input);
            SpellAbility spell = current;
            if (spell == null && input instanceof forge.gamemodes.match.input.InputPayMana) {
                Game g = game.get();
                Player p = g == null || me == null ? null : g.getPlayer(me.getId());
                spell = p == null ? null : p.getPaidForSA();
            }
            if (spell == null) {
                return;
            }
            SpellAbility root = spell.getRootAbility();
            boolean anyAuto = false;
            ArrayNode steps = json.createArrayNode();
            for (SpellAbility step = root; step != null; step = step.getSubAbility()) {
                if (!step.usesTargeting()) {
                    continue;
                }
                ObjectNode so = steps.addObject();
                String role = AutoTarget.role(step);
                if (role != null) {
                    so.put("role", role);
                }
                ArrayNode ts = so.putArray("targets");
                for (forge.game.GameEntity e : step.getTargets().getTargetEntities()) {
                    ts.add(e instanceof Card c ? "c" + c.getId() : e instanceof Player p ? "p" + ViewJson.id(p.getView()) : "");
                }
                for (SpellAbility sp : step.getTargets().getTargetSpells()) {
                    forge.game.spellability.SpellAbilityStackInstance si = sp.getHostCard().getGame().getStack().getInstanceMatchingSpellAbilityID(sp);
                    if (si != null) {
                        ts.add("s" + si.getId());
                    }
                }
                if (step == current) {
                    so.put("current", true);
                }
                String auto = w.autoKind(step);
                if (auto != null) {
                    so.put("auto", auto);
                    anyAuto = true;
                }
            }
            if (steps.size() > 1 || anyAuto) {
                o.set("steps", steps);
            }
        } catch (RuntimeException e) {
            // the spell changed under us: no steps this time
        }
    }

    /**
     * Marks permanents kept from untapping by hand ({@code untapLock} "next" or "never") and
     * double-faced ones that can transform ({@code transformable}, for the menu's Transform).
     */
    private void untapLocks(Game g, ObjectNode view) {
        if (g == null) {
            return;
        }
        for (JsonNode p : view.path("players")) {
            for (JsonNode c : p.path("battlefield")) {
                Card card = g.findById(c.path("id").asInt());
                String lock = card == null ? null : manual.untapLock(card);
                if (lock != null) {
                    ((ObjectNode) c).put("untapLock", lock);
                }
                if (card != null && card.isTransformable()) {
                    ((ObjectNode) c).put("transformable", true);
                }
            }
        }
    }

    /**
     * Sends the payment prompt again with what's paying it now: Auto-pay floating mana (or undoing it) taps sources
     * outside Forge's payment input, which doesn't update its prompt for that.
     */
    public void repromptPayment() {
        ObjectNode last = lastPrompt;
        ObjectNode ok = forgeOk;
        ObjectNode cancel = forgeCancel;
        if (last == null || !last.has("pay") || ok == null || cancel == null) {
            return;
        }
        ObjectNode o = last.deepCopy();
        o.remove("pay");
        o.set("ok", ok.deepCopy());
        o.set("cancel", cancel.deepCopy());
        payment(o);
        lastPrompt = o;
        emitPrompt(o);
    }

    /** Sends the view again (e.g. after a yield setting changed, which isn't a game event). */
    public void refresh() {
        lastState = null;
        pushState();
    }

    /**
     * Everything a freshly connected browser needs to carry on (after a reload or reconnect): the
     * view, the prompt on screen, and every question still waiting for an answer.
     */
    /** Cards already reported by {@link #reportBlankCards}, so each is logged once. */
    private final Set<Integer> blankReported = ConcurrentHashMap.newKeySet();

    /**
     * Logs a card this player may see that has no name or no owner. The browser shows it as a
     * blank card. This shouldn't happen; the log line says what Forge had for it, to find out why.
     */
    private void reportBlankCards(ObjectNode view, Game live) {
        for (JsonNode p : view.path("players")) {
            for (String zone : new String[] {"hand", "battlefield", "graveyard", "exile", "command"}) {
                for (JsonNode c : p.path(zone)) {
                    boolean blank = c.path("name").asText("").isEmpty() || c.path("owner").isNull();
                    if (!blank || c.path("hidden").asBoolean() || !blankReported.add(c.path("id").asInt())) {
                        continue;
                    }
                    Card card = live == null ? null : live.findById(c.path("id").asInt());
                    String forge = card == null ? "no such card in the game"
                            : "'" + card.getName() + "' in " + card.getZone() + ", owner " + card.getOwner()
                            + ", state " + card.getCurrentStateName() + ", same view " + (card.getView() == findView(p, zone, c))
                            + ", view state '" + card.getView().getCurrentState().getOracleName() + "'";
                    Logger.warn("Blank card sent to {}: {} (turn {}). Forge has: {}", me == null ? "?" : me.getName(), c,
                            live == null ? "?" : live.getPhaseHandler().getTurn(), forge);
                }
            }
        }
    }

    /** The CardView behind a card in the JSON view, found again in the game view (null if gone). */
    private CardView findView(JsonNode player, String zone, JsonNode card) {
        IGuiGame g = gui;
        GameView gv = g == null ? null : g.getGameView();
        if (gv == null) {
            return null;
        }
        for (PlayerView pv : gv.getPlayers()) {
            if (!String.valueOf(pv.getId()).equals(player.path("id").asText())) {
                continue;
            }
            Iterable<CardView> cards = switch (zone) {
                case "hand" -> pv.getHand();
                case "battlefield" -> pv.getBattlefield();
                case "graveyard" -> pv.getGraveyard();
                case "exile" -> pv.getExile();
                default -> pv.getCommand();
            };
            if (cards != null) {
                for (CardView cv : cards) {
                    if (cv.getId() == card.path("id").asInt()) {
                        return cv;
                    }
                }
            }
        }
        return null;
    }

    public void replay() {
        refresh();
        ObjectNode prompt = lastPrompt;
        if (prompt != null) {
            emit(prompt);
        }
        pending.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> emit(e.getValue().ask()));
    }

    private static final List<ZoneType> PLAYABLE_ZONES =
            List.of(ZoneType.Hand, ZoneType.Battlefield, ZoneType.Command, ZoneType.Graveyard, ZoneType.Exile);

    /** A saved game is being put back (GameSave): questions before it's in place get Forge's defaults, unasked. */
    private volatile boolean restoring;

    public boolean restoring() {
        return restoring;
    }

    public void setRestoring(boolean on) {
        restoring = on;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object sendAndWait(IdentifiableNetEvent event) {
        GuiGameEvent ev = (GuiGameEvent) event;
        Object[] a = ev.getObjects();
        if (restoring) {
            return fallback(ev);
        }
        GameView gv = gui == null ? null : gui.getGameView();
        ObjectNode o = msg("ask");
        List<?> options;
        String label = null;
        int min = 1;
        int max = 1;
        switch (ev.getMethod()) {
            case getChoices -> {
                o.put("message", str(a[0]));
                min = (Integer) a[1];
                max = (Integer) a[2];
                if (max < 0) {
                    o.put("kind", "info"); // Forge's reveal: a list to look at, nothing to pick
                    min = 0;
                    max = 0;
                }
                options = (List<?>) a[3];
                FSerializableFunction<Object, String> display = (FSerializableFunction<Object, String>) a[5];
                o.set("options", options(gv, options, display));
                dungeonRooms(o, options);
                chosenFor(o, options, display);
                ArrayNode sel = o.putArray("selected");
                if (a[4] != null) {
                    for (Object s : (Collection<?>) a[4]) {
                        int i = options.indexOf(s);
                        if (i >= 0) {
                            sel.add(i);
                        }
                    }
                }
            }
            case getAbilityToPlay -> {
                options = (List<?>) a[1];
                Object chosen = preferredOf(options);
                if (chosen != null) {
                    return chosen;
                }
                if (options.isEmpty()) {
                    // Paying mana with a card that can't make any now (a tapped Treasure): Forge still asks,
                    // with nothing to pick. Say why instead of leaving an empty question open.
                    String name = a[0] instanceof CardView host ? host.getCurrentState().getOracleName() : "That card";
                    boolean tapped = a[0] instanceof CardView host && host.isTapped();
                    notice(tapped ? name + " is tapped, so it can't make mana now." : name + " can't make mana right now.");
                    return null;
                }
                if (options.size() == 1) {
                    return options.get(0); // you clicked the card to do the only thing it can do
                }
                List<ManaOpt> mana = manaOptions(options);
                if (mana != null) {
                    // Only mana abilities (a dual land, a pain land): ask which mana, like any other mana choice.
                    options = mana;
                    o.put("message", "Which mana?");
                    SpellAbilityView first = (SpellAbilityView) mana.get(0).view();
                    if (gv != null && first.getHostCard() != null) {
                        o.set("card", views.card(gv, first.getHostCard(), me));
                    }
                    ArrayNode arr = o.putArray("options");
                    for (ManaOpt m : mana) {
                        ObjectNode e = arr.addObject();
                        e.put("label", m.label());
                        e.put("mana", m.mana());
                        if (!m.mana().isEmpty()) {
                            e.put("cost", "{" + String.join("}{", m.mana().split("")) + "}");
                        }
                        if (m.harm() != null) {
                            e.put("note", m.harm());
                        }
                    }
                } else {
                    // Cast it or cycle it…: the browser asks this in a small popup by the card.
                    o.put("message", "Choose an ability");
                    o.put("abilities", true);
                    o.set("options", options(gv, options, null));
                    if (gv != null && a[0] instanceof CardView host) {
                        o.set("card", views.card(gv, host, me));
                    }
                }
                min = 0;
            }
            case chooseSingleEntityForEffect -> {
                o.put("message", str(a[0]));
                options = (List<?>) a[1];
                min = Boolean.TRUE.equals(a[3]) ? 0 : 1;
                o.set("options", options(gv, options, null));
            }
            case chooseEntitiesForEffect -> {
                o.put("message", str(a[0]));
                options = (List<?>) a[1];
                min = (Integer) a[2];
                max = (Integer) a[3];
                o.set("options", options(gv, options, null));
            }
            case confirm -> {
                o.put("yesNo", true); // the browser asks these in the Decision panel, not a window
                o.put("message", str(a[1]));
                List<String> opts = a[3] == null ? List.of("Yes", "No") : (List<String>) a[3];
                options = opts;
                o.set("options", options(gv, opts, null));
                if (a[0] instanceof CardView c && gv != null) {
                    o.set("card", views.card(gv, c, me));
                }
                o.putArray("selected").add(Boolean.TRUE.equals(a[2]) ? 0 : 1);
            }
            case showConfirmDialog -> {
                o.put("yesNo", true);
                o.put("title", str(a[1]));
                o.put("message", str(a[0]));
                options = List.of(a[2] == null ? "Yes" : str(a[2]), a[3] == null ? "No" : str(a[3]));
                o.set("options", options(gv, options, null));
                o.putArray("selected").add(Boolean.TRUE.equals(a[4]) ? 0 : 1);
            }
            case showOptionDialog -> {
                o.put("title", str(a[1]));
                o.put("message", str(a[0]));
                options = (List<?>) a[3];
                o.set("options", options(gv, options, null));
                o.putArray("selected").add((Integer) a[4]);
            }
            case showInputDialog -> {
                o.put("title", str(a[1]));
                o.put("message", str(a[0]));
                if (a[4] != null) {
                    options = (List<?>) a[4];
                    o.set("options", options(gv, options, null));
                } else {
                    options = null;
                    o.put("kind", "text");
                    o.put("initial", str(a[3]));
                    o.put("numeric", Boolean.TRUE.equals(a[5]));
                }
            }
            case order -> {
                // Put cards (or triggers, costs…) in order: the ones already ordered first, then the rest.
                // remainingMin..remainingMax of them may be left out (usually none).
                o.put("kind", "order");
                o.put("title", str(a[0]));
                o.put("message", str(a[0]));
                o.put("top", str(a[1]));
                List<Object> all = new ArrayList<>();
                if (a[5] != null) {
                    all.addAll((List<?>) a[5]);
                }
                all.addAll((List<?>) a[4]);
                options = all;
                o.set("options", options(gv, all, null));
                min = Math.max(0, all.size() - (Integer) a[3]);
                max = Math.max(0, all.size() - (Integer) a[2]);
                if (a[6] instanceof CardView c && gv != null) {
                    o.set("card", views.card(gv, c, me));
                }
            }
            case manipulateCardList -> {
                // Scry and the like: the cards you may move (options), each to the top or the bottom
                // of your library (toTop / toBottom say which are allowed), in an order.
                o.put("kind", "arrange");
                o.put("message", str(a[0]));
                List<Object> manip = new ArrayList<>();
                ((Iterable<?>) a[2]).forEach(manip::add);
                options = manip;
                o.set("options", options(gv, manip, null));
                o.put("toTop", Boolean.TRUE.equals(a[3]));
                o.put("toBottom", Boolean.TRUE.equals(a[4]));
                min = manip.size();
                max = manip.size();
            }
            case assignGenericAmount -> {
                // Divide an amount (damage, counters…) among targets: answered with one number per option.
                o.put("kind", "distribute");
                Map<Object, Integer> targets = (Map<Object, Integer>) a[1];
                options = new ArrayList<>(targets.keySet());
                ArrayNode opts = options(gv, options, null);
                for (int i = 0; i < options.size(); i++) {
                    Integer most = targets.get(options.get(i));
                    if (most != null) {
                        ((ObjectNode) opts.get(i)).put("max", most);
                    }
                }
                o.set("options", opts);
                o.put("amount", (Integer) a[2]);
                o.put("atLeastOne", Boolean.TRUE.equals(a[3]));
                String what = a[4] == null ? "" : str(a[4]);
                o.put("message", "Divide " + a[2] + (what.isEmpty() ? "" : " " + what) + (a[0] instanceof CardView src ? " from " + src.getCurrentState().getOracleName() : ""));
                if (a[0] instanceof CardView src && gv != null) {
                    o.set("card", views.card(gv, src, me));
                }
                min = 0;
                max = options.size();
            }
            case assignCombatDamage -> {
                // Split an attacker's damage among its blockers (and the player, with trample):
                // one number per option, which the browser checks against each one's lethal damage.
                CombatDamage d = CombatDamage.of(game.get(), a);
                if (closed || !d.hasChoice()) {
                    return d.answer(d.suggestion());
                }
                o.put("kind", "damage");
                options = d.targets.stream().map(t -> (Object) t.view()).toList();
                ArrayNode opts = options(gv, options, null);
                for (int i = 0; i < options.size(); i++) {
                    CombatDamage.Target t = d.targets.get(i);
                    ((ObjectNode) opts.get(i)).put("lethal", t.lethal());
                    if (t.defender()) {
                        ((ObjectNode) opts.get(i)).put("defender", true);
                    }
                }
                o.set("options", opts);
                o.put("amount", d.amount);
                o.put("trample", d.trample);
                o.put("free", d.free);
                o.put("ordered", d.ordered);
                String name = d.source.getCurrentState().getOracleName();
                o.put("message", "Assign " + name + "'s " + d.amount + " combat damage");
                if (gv != null) {
                    o.set("card", views.card(gv, d.source, me));
                }
                min = 0;
                max = options.size();
            }
            default -> {
                // Not asked in the browser yet: Forge's default for this question.
                return defaultAnswer(ev);
            }
        }
        if (closed) {
            return fallback(ev);
        }
        if (!o.has("kind")) {
            o.put("kind", "choose");
        }
        o.put("min", min);
        o.put("max", max);
        if (o.path("options").size() > 0) {
            boolean mana = true;
            for (JsonNode x : o.path("options")) {
                mana &= x.has("mana");
            }
            if (mana) {
                o.put("mana", true);   // choosing what mana an ability makes: the browser asks by the card
            }
        }
        // a reveal shows cards outright; any other question may let you look at some (scry, a hand)
        sawCards("info".equals(o.path("kind").asText()) ? options : null);
        askingCard(o, gv);
        Object answer = waitFor(o, options, ev);
        if (answer instanceof ManaOpt m) {
            // The mana picked: that ability, making that color (Forge then doesn't ask which color).
            if (m.sa() != null && !m.choice().isEmpty() && m.sa().getManaPart() != null) {
                m.sa().getManaPart().setExpressChoice(m.choice());
            }
            return m.view();
        }
        return answer == NO_ANSWER ? fallback(ev) : answer;
    }

    /** Forge's default answer, or for combat damage the suggested split (Forge reads null there as "ask again"). */
    private Object fallback(GuiGameEvent ev) {
        if (ev.getMethod() == forge.gamemodes.net.ProtocolMethod.assignCombatDamage) {
            CombatDamage d = CombatDamage.of(game.get(), ev.getObjects());
            return d.answer(d.suggestion());
        }
        return defaultAnswer(ev);
    }

    /** What {@link #waitFor} returns when the seat closed or the wait was interrupted. */
    private static final Object NO_ANSWER = new Object();

    /** Sends question {@code o} and blocks the game thread until the browser answers it. */
    private Object waitFor(ObjectNode o, List<?> options, GuiGameEvent ev) {
        int id = askIds.incrementAndGet();
        o.put("id", id);
        Pending p = new Pending(new CompletableFuture<>(), options, ev, o);
        pending.put(id, p);
        pushState();
        emitPrompt(o);
        try {
            return p.answer().get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return NO_ANSWER;
        } catch (ExecutionException e) {
            return NO_ANSWER;
        } finally {
            pending.remove(id);
        }
    }

    /**
     * Scry or surveil in one window (kind {@code scry}): each of {@code cards} stays on top of the
     * library, in an order, or goes {@code away} ("bottom" or "graveyard"). The browser answers
     * with card indexes: the top ones (top card first), -1, then the ones going away. Returns
     * [top, away] as indexes, or null without a usable answer (the browser left).
     */
    @SuppressWarnings("unchecked")
    public List<List<Integer>> arrangeTop(String title, List<?> cards, String away) {
        if (closed) {
            return null;
        }
        GameView gv = gui == null ? null : gui.getGameView();
        ObjectNode o = msg("ask");
        o.put("kind", "scry");
        o.put("title", title);
        o.put("message", title);
        o.put("away", away);
        o.set("options", options(gv, cards, null));
        o.put("min", 0);
        o.put("max", cards.size());
        sawCards(cards);
        askingCard(o, gv);
        Object answer = waitFor(o, cards, null);
        return answer instanceof List<?> l ? (List<List<Integer>>) l : null;
    }

    /**
     * Split cards into two piles (Fact or Fiction's opponent; kind {@code split}). {@code source}:
     * the card doing it, {@code caster} its controller, {@code chooser} who then picks a pile. The
     * browser answers with the indexes of the cards in pile 1 (the rest are pile 2). Null without an
     * answer (the browser left).
     */
    @SuppressWarnings("unchecked")
    public List<Integer> splitPiles(String title, String message, List<?> cards, CardView source, PlayerView caster, PlayerView chooser) {
        if (closed) {
            return null;
        }
        GameView gv = gui == null ? null : gui.getGameView();
        ObjectNode o = msg("ask");
        o.put("kind", "split");
        o.put("title", title);
        o.put("message", message);
        o.set("options", options(gv, cards, null));
        pileSource(o, gv, source, caster);
        if (chooser != null) {
            o.put("chooser", ViewJson.id(chooser));
        }
        o.put("min", 0);
        o.put("max", cards.size());
        sawCards(cards);
        askingCard(o, gv);
        Object answer = waitFor(o, cards, null);
        return answer instanceof List<?> l ? (List<Integer>) l : null;
    }

    /**
     * Pick one of two piles (kind {@code piles}): the options are pile 1's shown cards, then pile
     * 2's; {@code sizes} says how many each pile has and {@code shown} whether its cards show (a
     * face-down pile is only a count). Answer: [0] for pile 1, [1] for pile 2. Null without one.
     */
    public Boolean choosePile(String title, String message, List<?> pile1, List<?> pile2, boolean show1, boolean show2,
                              CardView source, PlayerView caster, PlayerView splitter) {
        if (closed) {
            return null;
        }
        GameView gv = gui == null ? null : gui.getGameView();
        ObjectNode o = msg("ask");
        o.put("kind", "piles");
        o.put("title", title);
        o.put("message", message);
        List<Object> shown = new ArrayList<>();
        if (show1) {
            shown.addAll(pile1);
        }
        if (show2) {
            shown.addAll(pile2);
        }
        o.set("options", options(gv, shown, null));
        o.putArray("sizes").add(pile1.size()).add(pile2.size());
        o.putArray("shown").add(show1).add(show2);
        pileSource(o, gv, source, caster);
        if (splitter != null) {
            o.put("splitter", ViewJson.id(splitter));
        }
        o.put("min", 1);
        o.put("max", 1);
        sawCards(shown);
        Object answer = waitFor(o, shown, null);
        return answer instanceof Boolean b ? b : null;
    }

    /** What a number question ({@link #chooseNumber}) shows besides its range. */
    public record AmountInfo(CardView source, PlayerView caster, boolean cancel, String cost, int xShards, Integer most, int floating) { }

    /**
     * Choose a number from {@code min} to {@code max} (kind {@code number}): a stepper, and for an
     * X in a mana cost the cost and the most X you can pay ({@code info}). The browser answers
     * with [n]; [] cancels when {@code info.cancel()}. Null without an answer, or when cancelled.
     */
    public Integer chooseNumber(String title, int min, int max, AmountInfo info) {
        if (closed) {
            return null;
        }
        GameView gv = gui == null ? null : gui.getGameView();
        ObjectNode o = msg("ask");
        o.put("kind", "number");
        o.put("title", title);
        o.put("message", title);
        o.put("min", min);
        o.put("max", max);
        pileSource(o, gv, info.source(), info.caster());
        o.put("cancel", info.cancel());
        if (info.cost() != null && info.xShards() > 0) {
            o.put("cost", info.cost());
            o.put("xShards", info.xShards());
            if (info.most() != null) {
                o.put("most", info.most());
            }
            o.put("floating", info.floating());
        }
        Object answer = waitFor(o, null, null);
        return answer instanceof Integer n ? n : null;
    }

    /** One mode of a modal spell: its text, its extra cost (spree, tiered: "{1}", or null) and pawprints (1 otherwise). */
    /** {@code off}: why it can't be chosen (shown greyed with the reason), else null. */
    public record ModeOpt(String label, String cost, int weight, String detail, String off) {
        public ModeOpt(String label, String cost, int weight) {
            this(label, cost, weight, null, null);
        }

        public ModeOpt(String label, String cost, int weight, String detail) {
            this(label, cost, weight, detail, null);
        }
    }

    /** {@link #chooseModes}' answer when the player pressed Cancel: back out of casting it. Compare with ==. */
    public static final List<Integer> CANCELLED = java.util.Collections.unmodifiableList(new ArrayList<>());

    /**
     * How a modal spell's modes are chosen, for {@link #chooseModes}. {@code optional}: these are a spell's
     * optional costs (kicker, buyback…), not modes.
     */
    public record ModeRules(int min, int max, boolean repeat, boolean weighted, String base, String escalate, boolean optional, boolean cancel) {
        public ModeRules(int min, int max, boolean repeat, boolean weighted, String base, String escalate) {
            this(min, max, repeat, weighted, base, escalate, false, false);
        }
    }

    /**
     * A modal spell's modes, all in one window (kind {@code modes}): tick each, or with {@code repeat}
     * count each up and down. {@code max} is the most modes, or with {@code weighted} the most
     * pawprints. {@code base}, each option's {@code cost} and {@code escalate} (per mode after the first)
     * let the browser show the total. Answered with the picked indexes, a mode once per time chosen.
     * Null without an answer. Forge's UI thread or the game thread.
     */
    public List<Integer> chooseModes(CardView host, String title, String message, List<ModeOpt> opts, ModeRules rules) {
        if (closed) {
            return null;
        }
        GameView gv = gui == null ? null : gui.getGameView();
        ObjectNode o = msg("ask");
        o.put("kind", "modes");
        o.put("title", title);
        o.put("message", message);
        o.put("min", rules.min());
        o.put("max", rules.max());
        o.put("repeat", rules.repeat());
        o.put("weighted", rules.weighted());
        if (rules.optional()) {
            o.put("optional", true);
        }
        if (rules.cancel()) {
            o.put("cancel", true);
        }
        if (rules.base() != null) {
            o.put("base", rules.base());
        }
        if (rules.escalate() != null) {
            o.put("escalate", rules.escalate());
        }
        if (host != null && gv != null) {
            o.set("card", views.card(gv, host, me, true));
        }
        ArrayNode arr = o.putArray("options");
        for (ModeOpt m : opts) {
            ObjectNode e = arr.addObject();
            e.put("label", m.label());
            if (m.cost() != null) {
                e.put("cost", m.cost());
            }
            if (m.detail() != null && !m.detail().isBlank()) {
                e.put("detail", m.detail());
            }
            if (rules.weighted()) {
                e.put("weight", m.weight());
            }
            if (m.off() != null) {
                e.put("off", m.off());
            }
        }
        Object answer = waitFor(o, opts, null);
        if (answer == CANCELLED) {
            return CANCELLED;
        }
        if (!(answer instanceof List<?> l)) {
            return null;
        }
        List<Integer> out = new ArrayList<>();
        l.forEach(x -> out.add((Integer) x));
        return out;
    }

    /**
     * A vote (kind {@code vote}): {@code state} from {@link Votes#describe} (the options with the votes so
     * far, the voters in order), cards shown as cards, and the ability's text. Answered with the option's
     * index, or nothing when the vote is optional. Null without an answer. Game thread.
     */
    public Integer chooseVote(CardView host, ObjectNode state, List<Object> options, String text, boolean optional) {
        if (closed) {
            return null;
        }
        GameView gv = gui == null ? null : gui.getGameView();
        ObjectNode o = msg("ask");
        o.put("kind", "vote");
        o.put("title", state.path("cardName").asText("Vote"));
        o.put("message", state.path("question").asText());
        if (text != null && !text.isBlank()) {
            o.put("text", text);
        }
        o.put("min", optional ? 0 : 1);
        o.put("max", 1);
        if (host != null && gv != null) {
            o.set("card", views.card(gv, host, me, true));
        }
        ArrayNode opts = state.path("options").deepCopy();
        for (int i = 0; i < options.size() && i < opts.size(); i++) {
            if (options.get(i) instanceof Card c && gv != null) {
                ((ObjectNode) opts.get(i)).set("card", views.card(gv, c.getView(), me));
            }
        }
        o.set("options", opts);
        o.set("voters", state.path("voters").deepCopy());
        Object answer = waitFor(o, options, null);
        return answer instanceof Integer i ? i : null;
    }

    /** A modes answer: indexes, each repeated only when allowed, within min..max (of pawprints when weighted); else null. */
    private static List<Integer> modesAnswer(Pending p, JsonNode choice) {
        JsonNode ask = p.ask();
        if (choice == null || !choice.isArray()) {
            return null;
        }
        int n = p.options().size();
        boolean repeat = ask.path("repeat").asBoolean();
        boolean weighted = ask.path("weighted").asBoolean();
        List<Integer> picked = new ArrayList<>();
        int total = 0;
        for (JsonNode x : choice) {
            int i = x.asInt(-1);
            if (i < 0 || i >= n || (!repeat && picked.contains(i)) || ((ModeOpt) p.options().get(i)).off() != null) {
                return null;
            }
            picked.add(i);
            total += weighted ? ((ModeOpt) p.options().get(i)).weight() : 1;
        }
        int count = weighted ? total : picked.size();
        return (weighted ? picked.size() >= ask.path("min").asInt() : count >= ask.path("min").asInt()) && count <= ask.path("max").asInt() ? picked : null;
    }

    private void pileSource(ObjectNode o, GameView gv, CardView source, PlayerView caster) {
        if (source != null && gv != null) {
            o.set("card", views.card(gv, source, me, true));
        }
        if (caster != null) {
            o.put("from", ViewJson.id(caster));
        }
    }

    /** A scry answer ({@link #arrangeTop}): [top, away], each card exactly once; else null. */
    static List<List<Integer>> topAndAway(JsonNode choice, int n) {
        if (choice == null || !choice.isArray()) {
            return null;
        }
        List<Integer> top = new ArrayList<>();
        List<Integer> away = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        boolean past = false;
        for (JsonNode x : choice) {
            int i = x.asInt(-2);
            if (i == -1 && !past) {
                past = true;
            } else if (i >= 0 && i < n && seen.add(i)) {
                (past ? away : top).add(i);
            } else {
                return null;
            }
        }
        return seen.size() == n ? List.of(top, away) : null;
    }

    /**
     * Cards shown to this player ({@code shown}): a window with them that the player closes; the
     * game doesn't wait. {@code note} says why there are none ("no cards in X's hand"). {@code owner}
     * and {@code zone}: whose cards and where from. {@code group}: reveals with the same group came from
     * one stack item resolving ({@code source} names its card) and share a window, a section per owner.
     */
    public void showCards(String title, List<CardView> cards, String note, PlayerView owner, String zone, String group, String source) {
        if (closed) {
            return;
        }
        sawCards(cards);
        GameView gv = gui == null ? null : gui.getGameView();
        ObjectNode o = msg("shown");
        o.put("title", title);
        if (note != null) {
            o.put("note", note);
        }
        if (owner != null) {
            o.put("owner", ViewJson.id(owner));
        }
        if (zone != null) {
            o.put("zone", zone);
        }
        if (group != null) {
            o.put("group", group);
            o.put("source", source);
        }
        ArrayNode a = o.putArray("cards");
        cards.forEach(c -> a.add(views.card(gv, c, me, true)));
        emit(o);
    }

    /** One mana an ability can make: {@code choice} is the color to make when the ability lets you pick ("" for fixed mana). */
    private record ManaOpt(Object view, forge.game.spellability.SpellAbility sa, String choice, String mana, String label, String harm) {
    }

    /**
     * Forge asking which of a card's abilities to use, when all of them make mana: each mana they can
     * make, one option each ({G}, {U}; a pain land's {C}, {W}, {U}), so the browser shows its mana
     * buttons. An ability we can't spell out that way (a filter land's) is one option with its text.
     * Null when any option isn't a mana ability. Game thread.
     */
    private List<ManaOpt> manaOptions(List<?> items) {
        return manaOptions(items, 2);
    }

    /** {@link #manaOptions(List)}, null unless there are at least {@code least} options. */
    private List<ManaOpt> manaOptions(List<?> items, int least) {
        Game g = game.get();
        if (g == null || me == null || items.isEmpty()) {
            return null;
        }
        forge.game.player.Player player = g.getPlayer(me.getId());
        Card card = null;
        List<forge.game.spellability.SpellAbility> sas = new ArrayList<>();
        for (Object item : items) {
            if (!(item instanceof SpellAbilityView v) || v.getHostCard() == null) {
                return null;
            }
            Card host = g.findById(v.getHostCard().getId());
            if (host == null || card != null && host != card) {
                return null;
            }
            card = host;
            forge.game.spellability.SpellAbility sa = null;
            for (forge.game.spellability.SpellAbility m : host.getManaAbilities()) {
                if (m.getId() == v.getId()) {
                    sa = m;
                }
            }
            if (sa == null) {
                return null;   // not a mana ability
            }
            sas.add(sa);
        }
        List<forge.game.spellability.SpellAbility> all = new ArrayList<>(card.getManaAbilities());
        List<ManaTaps.Pick> picks = player == null ? List.of() : ManaTaps.options(g, player, List.of(card)).getOrDefault(card.getId(), List.of());
        List<ManaOpt> out = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            forge.game.spellability.SpellAbility sa = sas.get(i);
            int index = all.indexOf(sa);
            boolean any = false;
            for (ManaTaps.Pick p : picks) {
                if (p.source() == card.getId() && p.ability() == index && p.via() == null) {
                    any = true;
                    String harm = p.damage() > 0 ? p.damage() + " damage" : p.life() > 0 ? p.life() + " life" : null;
                    out.add(new ManaOpt(items.get(i), sa, p.choice(), p.mana(), "Add " + p.mana(), harm));
                }
            }
            if (!any) {
                String text = ((SpellAbilityView) items.get(i)).getDescription();
                out.add(new ManaOpt(items.get(i), sa, "", "", text == null ? "Use it" : text, null));
            }
        }
        // Colors in the usual order (W U B R G), then colorless; text-only options last.
        out.sort(java.util.Comparator.comparingInt(m -> m.mana().isEmpty() ? 99 : "WUBRGC".indexOf(m.mana().charAt(0)) & 0xff));
        return out.size() >= least ? out : null;
    }

    /**
     * "Which mana?" by a creature or artifact that can help pay (convoke, improvise: {@code word}): the
     * mana its own abilities make ({@code own}) and the symbols tapping it for {@code word} pays
     * ({@code pays}), one button each, by the card. Returns the picked mana ability (its color set) or
     * {@link Convoke.Pay}; null when cancelled. Forge's UI thread.
     */
    public Object chooseHelperMana(Card card, List<forge.game.spellability.SpellAbility> own, List<Convoke.Pay> pays, String word) {
        if (closed) {
            return null;
        }
        GameView gv = gui == null ? null : gui.getGameView();
        List<Object> picks = new ArrayList<>();
        ObjectNode o = msg("ask");
        o.put("kind", "choose");
        o.put("message", "Which mana?");
        o.put("mana", true);
        o.put("min", 0);
        o.put("max", 1);
        if (gv != null) {
            o.set("card", views.card(gv, card.getView(), me));
        }
        ArrayNode arr = o.putArray("options");
        List<ManaOpt> mine = own.isEmpty() ? List.of() : manaOptions(own.stream().map(forge.game.spellability.SpellAbility::getView).toList(), 1);
        if (mine == null) {
            mine = own.stream().map(sa -> new ManaOpt(sa.getView(), sa, "", "", sa.getDescription(), null)).toList();
        }
        for (ManaOpt m : mine) {
            ObjectNode e = arr.addObject();
            e.put("label", m.label());
            e.put("mana", m.mana());
            if (!m.mana().isEmpty()) {
                e.put("cost", "{" + String.join("}{", m.mana().split("")) + "}");
            }
            if (m.harm() != null) {
                e.put("note", m.harm());
            }
            picks.add(m);
        }
        for (Convoke.Pay p : pays) {
            ObjectNode e = arr.addObject();
            e.put("label", word + ": pay {" + p.symbol() + "}");
            e.put("mana", p.symbol());
            e.put("cost", "{" + p.symbol() + "}");
            e.put("tag", word);
            picks.add(p);
        }
        Object answer = waitFor(o, picks, null);
        if (!(answer instanceof Integer i) || i < 0 || i >= picks.size()) {
            return null;
        }
        Object pick = picks.get(i);
        if (pick instanceof ManaOpt m) {
            if (m.sa() != null && !m.choice().isEmpty() && m.sa().getManaPart() != null) {
                m.sa().getManaPart().setExpressChoice(m.choice());
            }
            return m.sa();
        }
        return pick;
    }

    private ArrayNode options(GameView gv, List<?> items, FSerializableFunction<Object, String> display) {
        ArrayNode a = json.createArrayNode();
        for (Object item : items) {
            ObjectNode o = json.createObjectNode();
            if (item instanceof CardView c) {
                boolean seen = c.canBeShownTo(me) && (!c.isFaceDown() || c.canFaceDownBeShownTo(me));
                o.put("label", seen ? c.getCurrentState().getOracleName() : "Hidden card");
                o.put("cardId", c.getId());
                if (gv != null) {
                    o.set("card", views.card(gv, c, me));
                }
            } else if (item instanceof PlayerView p) {
                o.put("label", p.getName());
                o.put("playerId", ViewJson.id(p));
            } else if (item instanceof GameEntityView e) {
                o.put("label", e.getName());
            } else if (item instanceof forge.card.MagicColor.Color col) {
                o.put("label", label(String.valueOf(item)));
                o.put("mana", col.getShortName());   // a color of mana to make: the browser shows its symbol
            } else {
                o.put("label", label(display != null ? display.apply(item) : String.valueOf(item)));
            }
            a.add(o);
        }
        return a;
    }

    /** "W" for a color's name ("white", "White"), "C" for colorless; null for anything else. */
    static String colorWord(String w) {
        return switch (w.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "white" -> "W";
            case "blue" -> "U";
            case "black" -> "B";
            case "red" -> "R";
            case "green" -> "G";
            case "colorless" -> "C";
            default -> null;
        };
    }

    /**
     * Venturing on: which room next (Forge asks with the rooms' abilities). Marks the question with
     * the dungeon ({@code dungeon}: its card id, {@code dungeonOwner}) and each option with its
     * {@code room} name, so the browser asks on the dungeon's map. Leaves any other question alone.
     */
    private void dungeonRooms(ObjectNode o, List<?> items) {
        Game g = game.get();
        if (g == null || items.isEmpty()) {
            return;
        }
        Card dungeon = null;
        List<String> rooms = new ArrayList<>();
        for (Object item : items) {
            if (!(item instanceof SpellAbilityView v) || v.getHostCard() == null) {
                return;
            }
            Card host = g.findById(v.getHostCard().getId());
            if (host == null || !host.getType().isDungeon() || dungeon != null && host != dungeon) {
                return;
            }
            dungeon = host;
            String room = roomOf(host, v.getDescription());
            if (room == null) {
                return;
            }
            rooms.add(room);
        }
        o.put("dungeon", dungeon.getId());
        o.put("dungeonOwner", String.valueOf(dungeon.getOwner().getId()));
        for (int i = 0; i < rooms.size(); i++) {
            ((ObjectNode) o.path("options").get(i)).put("room", rooms.get(i));
        }
    }

    /** The room of a dungeon whose ability reads {@code description}. */
    static String roomOf(Card dungeon, String description) {
        if (description == null) {
            return null;
        }
        // Its exact text first, then a room's text within it (a room's text can be part of another's).
        for (boolean exact : new boolean[] {true, false}) {
            for (forge.game.trigger.Trigger t : dungeon.getTriggers()) {
                forge.game.spellability.SpellAbility sa = t.getOverridingAbility();
                String name = sa == null ? null : sa.getParam("RoomName");
                String text = sa == null ? null : sa.getParam("SpellDescription");
                if (name == null) {
                    continue;
                }
                if (exact ? description.equals(sa.getDescription()) || description.equals(text) : text != null && description.contains(text)) {
                    return name;
                }
            }
        }
        return null;
    }

    private static final java.util.Set<String> COLOR_NAMES = java.util.Set.of("WHITE", "BLUE", "BLACK", "RED", "GREEN", "COLORLESS");

    /** Forge's color choices come as "BLACK": show "Black". */
    static String label(String s) {
        return s != null && COLOR_NAMES.contains(s) ? s.charAt(0) + s.substring(1).toLowerCase(java.util.Locale.ROOT) : s;
    }

    // ---- browser -> Forge ----

    /**
     * The next "which ability?" question picks this one (by id, else by its text: some abilities,
     * like alternative costs, are rebuilt with a new id each time Forge lists them). Null clears it.
     */
    public void prefer(Integer abilityId, String label) {
        preferred = abilityId == null ? null : new Preferred(abilityId, label);
    }

    private Object preferredOf(List<?> options) {
        Preferred p = preferred;
        if (p == null) {
            return null;
        }
        for (Object o : options) {
            if (o instanceof SpellAbilityView sa && sa.getId() == p.id()) {
                return o;
            }
        }
        for (Object o : options) {
            if (o instanceof SpellAbilityView sa && p.label() != null && p.label().equals(sa.getDescription())) {
                return o;
            }
        }
        return null;
    }

    /** The browser answered question {@code id}: {@code choice} is a list of option indexes, or {@code text}. */
    public void answer(int id, JsonNode choice, String text) {
        Pending p = pending.get(id);
        if (p == null) {
            return;
        }
        if (p.ev() == null) {
            String kind = p.ask().path("kind").asText();
            if (kind.equals("split")) {
                // pile 1's cards; any of them, even none
                List<Integer> pile1 = new ArrayList<>();
                if (choice != null && choice.isArray()) {
                    for (JsonNode n : choice) {
                        int i = n.asInt(-1);
                        if (i >= 0 && i < p.options().size() && !pile1.contains(i)) {
                            pile1.add(i);
                        }
                    }
                }
                p.answer().complete(pile1);
                return;
            }
            if (kind.equals("number")) {
                JsonNode ask = p.ask();
                if (choice != null && choice.isArray() && choice.size() == 1 && choice.get(0).canConvertToInt()) {
                    int n = choice.get(0).asInt();
                    if (n >= ask.path("min").asInt() && n <= ask.path("max").asInt()) {
                        p.answer().complete(n);
                    }
                } else if (ask.path("cancel").asBoolean()) {
                    p.answer().complete(null);
                }
                return;
            }
            if (kind.equals("modes")) {
                if ((choice == null || !choice.isArray()) && p.ask().path("cancel").asBoolean()) {
                    p.answer().complete(CANCELLED);
                    return;
                }
                List<Integer> modes = modesAnswer(p, choice);
                if (modes != null) {
                    p.answer().complete(modes);
                }
                return;
            }
            if (kind.equals("choose") || kind.equals("vote")) {
                // one of our own questions (chooseHelperMana): the option's index, or nothing
                int i = choice != null && choice.isArray() && choice.size() == 1 ? choice.get(0).asInt(-1) : -1;
                p.answer().complete(i >= 0 && p.options() != null && i < p.options().size() ? (Object) i : null);
                return;
            }
            if (kind.equals("piles")) {
                int i = choice != null && choice.isArray() && choice.size() == 1 ? choice.get(0).asInt(-1) : -1;
                if (i == 0 || i == 1) {
                    p.answer().complete(i == 0);
                }
                return;
            }
            // a scry window: ignore an answer that doesn't place every card, so it can be fixed
            List<List<Integer>> piles = topAndAway(choice, p.options().size());
            if (piles != null) {
                p.answer().complete(piles);
            }
            return;
        }
        List<Integer> picked = new ArrayList<>();
        if (choice != null && choice.isArray()) {
            for (JsonNode n : choice) {
                int i = n.asInt(-1);
                if (p.options() != null && i >= 0 && i < p.options().size() && !picked.contains(i)) {
                    picked.add(i);
                }
            }
        }
        List<?> opts = p.options();
        if (p.ev().getMethod() == forge.gamemodes.net.ProtocolMethod.assignGenericAmount) {
            p.answer().complete(distribution(p, choice));
            return;
        }
        if (p.ev().getMethod() == forge.gamemodes.net.ProtocolMethod.assignCombatDamage) {
            // One number per option; a split that breaks the rules gets the suggestion.
            CombatDamage d = CombatDamage.of(game.get(), p.ev().getObjects());
            int[] n = new int[d.targets.size()];
            for (int i = 0; i < n.length; i++) {
                n[i] = choice != null && choice.isArray() ? choice.path(i).asInt(-1) : -1;
            }
            p.answer().complete(d.answer(d.legal(n) ? n : d.suggestion()));
            return;
        }
        if (p.ev().getMethod() == forge.gamemodes.net.ProtocolMethod.manipulateCardList) {
            p.answer().complete(arrangement(p, choice));
            return;
        }
        Object value = switch (p.ev().getMethod()) {
            case getChoices, chooseEntitiesForEffect -> picked.stream().map(opts::get).toList();
            case getAbilityToPlay, chooseSingleEntityForEffect -> picked.isEmpty() ? null : opts.get(picked.get(0));
            case confirm, showConfirmDialog -> picked.isEmpty() ? null : picked.get(0) == 0;
            case showOptionDialog -> picked.isEmpty() ? null : picked.get(0);
            case showInputDialog -> opts == null ? text : picked.isEmpty() ? null : String.valueOf(opts.get(picked.get(0)));
            case order -> orderResult(p, picked);
            default -> null;
        };
        p.answer().complete(value);
    }

    /** An order answer: the picked options in order, if the count fits; else Forge's default. */
    private static Object orderResult(Pending p, List<Integer> picked) {
        Object[] a = p.ev().getObjects();
        int total = p.options().size();
        int left = total - picked.size();
        if (left < (Integer) a[2] || left > (Integer) a[3]) {
            return defaultAnswer(p.ev());
        }
        return new IGuiGame.OrderResult<>(picked.stream().map(i -> (Object) p.options().get(i)).toList(), false);
    }

    /**
     * An arrange answer: option indexes for the top (first = top), then -1, then the ones for the
     * bottom (last = bottom). Forge gets the whole list: top cards, the rest as they were, bottom
     * cards. Every movable card exactly once, in an allowed place; else Forge's default.
     */
    private static Object arrangement(Pending p, JsonNode choice) {
        Object[] a = p.ev().getObjects();
        List<?> manip = p.options();
        List<Object> top = new ArrayList<>();
        List<Object> bottom = new ArrayList<>();
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        boolean toBottom = false;
        if (choice != null && choice.isArray()) {
            for (JsonNode n : choice) {
                int i = n.asInt(-2);
                if (i == -1) {
                    toBottom = true;
                    continue;
                }
                if (i < 0 || i >= manip.size() || !seen.add(i)) {
                    return defaultAnswer(p.ev());
                }
                (toBottom ? bottom : top).add(manip.get(i));
            }
        }
        if (seen.size() != manip.size() || (!top.isEmpty() && !Boolean.TRUE.equals(a[3])) || (!bottom.isEmpty() && !Boolean.TRUE.equals(a[4]))) {
            return defaultAnswer(p.ev());
        }
        List<Object> result = new ArrayList<>(top);
        ((Iterable<?>) a[1]).forEach(c -> {
            if (!manip.contains(c)) {
                result.add(c);
            }
        });
        result.addAll(bottom);
        return result;
    }

    /** A divide answer: one number per option, adding up to the amount (each at least 1 if asked); else Forge's default. */
    private static Object distribution(Pending p, JsonNode choice) {
        Object[] a = p.ev().getObjects();
        int amount = (Integer) a[2];
        boolean atLeastOne = Boolean.TRUE.equals(a[3]);
        List<?> opts = p.options();
        Map<Object, Integer> result = new java.util.LinkedHashMap<>();
        int sum = 0;
        for (int i = 0; i < opts.size(); i++) {
            int n = choice != null && choice.isArray() ? choice.path(i).asInt(-1) : -1;
            if (n < (atLeastOne ? 1 : 0) || n > amount) {
                return defaultAnswer(p.ev());
            }
            result.put(opts.get(i), n);
            sum += n;
        }
        return sum == amount ? result : defaultAnswer(p.ev());
    }

    /** What Forge gets when there's no browser answer (closed seat, or a question the browser can't ask yet). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object defaultAnswer(GuiGameEvent ev) {
        Object[] a = ev.getObjects();
        return switch (ev.getMethod()) {
            case getChoices -> {
                List<?> choices = (List<?>) a[3];
                int min = (Integer) a[1];
                yield new ArrayList<>(choices.subList(0, Math.min(min, choices.size())));
            }
            case chooseEntitiesForEffect -> {
                List<?> choices = (List<?>) a[1];
                yield new ArrayList<>(choices.subList(0, Math.min((Integer) a[2], choices.size())));
            }
            case chooseSingleEntityForEffect -> Boolean.TRUE.equals(a[3]) || ((List<?>) a[1]).isEmpty() ? null : ((List<?>) a[1]).get(0);
            case confirm -> a[2];
            case showConfirmDialog -> a[4];
            case showOptionDialog -> a[4];
            case showInputDialog -> a[3];
            case order -> {
                List all = new ArrayList((List<?>) a[5]);
                all.addAll((List<?>) a[4]);
                yield new IGuiGame.OrderResult(all, false);
            }
            case manipulateCardList -> {
                List<Object> cards = new ArrayList<>();
                ((Iterable<?>) a[1]).forEach(cards::add);
                yield cards;
            }
            case assignGenericAmount -> {
                Map<Object, Integer> targets = (Map<Object, Integer>) a[1];
                Map<Object, Integer> result = new java.util.LinkedHashMap<>();
                int left = (Integer) a[2];
                boolean atLeastOne = Boolean.TRUE.equals(a[3]);
                for (Object t : targets.keySet()) {
                    result.put(t, atLeastOne ? 1 : 0);
                    left -= atLeastOne ? 1 : 0;
                }
                if (!result.isEmpty()) {
                    Object first = result.keySet().iterator().next();
                    result.put(first, result.get(first) + Math.max(0, left));
                }
                yield result;
            }
            default -> null; // assignCombatDamage: the suggested split, from fallback()
        };
    }

    /** Answers every open question with Forge's default (e.g. before conceding, which can't happen while Forge waits on one). */
    public void answerOpenWithDefaults() {
        pending.values().forEach(p -> p.answer().complete(p.ev() == null ? null : fallback(p.ev())));
    }

    /** The game waits on this player's answer to a question. */
    boolean asking() {
        return !pending.isEmpty();
    }

    /** The browser left: release every waiting question so the game thread never hangs. */
    public void close() {
        closed = true;
        combos.stop();
        pending.values().forEach(p -> p.answer().completeExceptionally(new IllegalStateException("seat closed")));
        out.shutdown();
    }

    // ---- plumbing ----

    /** Nothing to answer for now (a combo run answers). */
    void waiting() {
        emit(msg("waiting"));
    }

    /** Prompts and questions, unless a combo run is answering them. */
    private void emitPrompt(ObjectNode o) {
        if (!combos.running()) {
            emit(o);
        }
    }

    /** How {@code c} looks on the table to this player now, or null. */
    public ObjectNode cardJson(Card c) {
        GameView gv = gui == null ? null : gui.getGameView();
        return gv == null || c == null ? null : views.card(gv, c.getView(), me);
    }

    /** A short message the browser shows as a toast (e.g. why the game stopped). */
    public void notice(String message) {
        ObjectNode o = msg("notice");
        o.put("message", message);
        emit(o);
    }

    private ObjectNode msg(String type) {
        ObjectNode o = json.createObjectNode();
        o.put("t", type);
        return o;
    }

    private void emit(ObjectNode o) {
        String s = encode(o);
        if (s != null) {
            emitRaw(s);
        }
    }

    private String encode(ObjectNode o) {
        try {
            return json.writeValueAsString(o);
        } catch (Exception e) {
            Logger.warn(e, "Couldn't encode a message");
            return null;
        }
    }

    private void emitRaw(String s) {
        if (closed) {
            return;
        }
        try {
            out.execute(() -> {
                try {
                    sink.accept(s);
                } catch (RuntimeException e) {
                    Logger.debug(e, "Send to browser failed");
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // closed meanwhile
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
