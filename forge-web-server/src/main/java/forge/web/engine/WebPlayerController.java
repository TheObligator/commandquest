package forge.web.engine;

import forge.LobbyPlayer;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.GameType;
import forge.game.ability.ApiType;
import forge.game.cost.CostPart;
import forge.game.cost.CostPayLife;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.phase.PhaseType;
import forge.game.player.DelayedReveal;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.player.PlayerController.BinaryChoiceType;
import forge.game.player.PlayerController.FullControlFlag;
import forge.game.player.PlayerView;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.input.Input;
import forge.gamemodes.match.input.InputConfirm;
import forge.gamemodes.match.input.InputPassPriority;
import forge.gamemodes.match.input.InputSelectEntitiesFromList;
import forge.gamemodes.match.input.InputSyncronizedBase;
import forge.gui.FThreads;
import forge.player.AutoYieldStore.TriggerDecision;
import forge.player.PlayerControllerHuman;
import forge.util.collect.FCollection;
import forge.util.collect.FCollectionView;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import forge.game.card.CardView;
import forge.util.Localizer;
import forge.util.MessageUtil;
import forge.util.ThreadUtil;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.tinylog.Logger;

/**
 * A browser player's controller: Forge's human controller with the mulligan done as Commander
 * plays it.
 * <ul>
 *   <li><b>The first mulligan is free</b> in every Commander game. Forge only makes it free with
 *       3+ players or in Brawl, so a 1v1 Commander game would cost a card.</li>
 *   <li><b>Cards go to the bottom when you keep</b> (London mulligan, CR 103.5): after a mulligan
 *       you see the new seven and decide again; only the hand you keep has cards put back. Forge
 *       asks for them straight after each mulligan, before you've decided to keep.</li>
 *   <li><b>An automatic upkeep stop</b> when you can use an upkeep-only ability ({@link UpkeepStop}).</li>
 *   <li><b>Abilities put off to a step</b> are used there ({@link UseLater}).</li>
 *   <li><b>Revealed cards show in a window you close</b>, without stopping the game. Forge waits
 *       on an OK (with "End Turn" beside it) or a list to dismiss.</li>
 *   <li><b>Scry and surveil in one window</b> with the cards, for any number of cards. Forge asks
 *       about a single card by name, and about several in two steps.</li>
 *   <li><b>Conceding waits for a safe moment</b> ({@link #concede}).</li>
 * </ul>
 */
public class WebPlayerController extends PlayerControllerHuman {

    /** This player's browser; null when there's none (questions then go Forge's way). */
    private final BrowserSeat seat;

    /** A saved game is being put back onto this new game (GameSave): its opening questions answer themselves. */
    private boolean restoring() {
        return seat != null && seat.restoring();
    }
    /** This player's auto-yield and always yes / no settings, per ability. */
    private final AbilitySettings abilities;
    /** Abilities this player has put off to a step. */
    private final UseLater later;
    /** The card {@link UpkeepStop} found when this player last got priority, or null. */
    private volatile Card upkeepCard;
    /** Turn on which the player was last told about an automatic upkeep stop. */
    private int toldOnTurn = -1;

    public WebPlayerController(Game game, Player p, LobbyPlayer lp, BrowserSeat seat) {
        super(game, p, lp);
        this.seat = seat;
        this.abilities = seat == null ? new AbilitySettings() : seat.abilities();
        this.later = seat == null ? new UseLater() : seat.later();
    }

    // ---- Auto-yield and always yes / no: ours, with a scope per ability, instead of Forge's ----

    @Override
    public boolean shouldAutoYield(String key) {
        return !getYieldController().getDisableAutoYields() && abilities.autoYield(key);
    }

    @Override
    public void setShouldAutoYield(String key, boolean autoYield, boolean isAbilityScope) {
        abilities.setAutoYield(key, autoYield);
        super.setShouldAutoYield(key, autoYield, isAbilityScope); // passes priority now if it's on top of the stack
    }

    @Override
    public TriggerDecision getTriggerDecision(String key) {
        return getYieldController().getDisableAutoTriggers() ? TriggerDecision.ASK : abilities.decision(key);
    }

    @Override
    public void setTriggerDecision(String key, TriggerDecision decision, boolean isAbilityScope) {
        abilities.setDecision(key, decision);
        super.setTriggerDecision(key, decision, isAbilityScope); // answers it now if Forge is asking
    }

    /** For every copy of the ability, or only this card's. */
    public void setEveryCopy(String key, boolean every) {
        abilities.setEveryCopy(key, every);
    }

    /** What the player always answers to the "you may" of the triggered ability this effect is part of. */
    private TriggerDecision decisionFor(SpellAbility sa) {
        String key = sa != null && AbilitySettings.optional(sa) ? AbilitySettings.key(sa) : null;
        return key == null ? TriggerDecision.ASK : getTriggerDecision(key);
    }

    /**
     * "You may" asked by an effect as it resolves ("You may cast the copies"): always yes / no answers it.
     * Not the other things Forge confirms, like "cancel the search?" or "cancel choosing?", where yes means
     * stopping, or questions with their own two answers.
     */
    @Override
    public boolean confirmAction(SpellAbility sa, PlayerActionConfirmMode mode, String message,
                                 List<String> options, Card cardToShow, Map<String, Object> params) {
        if (restoring()) {
            return false;   // a saved game is being put back: its start-of-game questions don't count
        }
        boolean youMay = (mode == null || mode == PlayerActionConfirmMode.Random || mode == PlayerActionConfirmMode.ChangeZoneGeneral)
                && (options == null || options.isEmpty())
                && (message == null || !message.startsWith(CANCEL_SEARCH));
        if (youMay) {
            TriggerDecision d = decisionFor(sa);
            if (d != TriggerDecision.ASK) {
                return d == TriggerDecision.ACCEPT;
            }
        }
        Entering e = Entering.of(Entering.replacement(sa), Entering.Ask.CONFIRM, 0);
        if (e == null && youMay && sa != null && sa.getHostCard() != null) {
            // "You may…" as an effect resolves: a window with the card, its ability and the question.
            Card host = sa.getHostCard();
            String key = AbilitySettings.optional(sa.getRootAbility()) || AbilitySettings.optional(sa) ? AbilitySettings.key(sa) : null;
            Entering about = Entering.about(host, "You may", Entering.abilityText(sa), message, null, null);
            YouMay may = new YouMay(key, Entering.abilityText(sa), mine(host), cause(sa.getRootAbility()));
            return withYouMay(may, () -> asEntering(about, () -> super.confirmAction(sa, mode, message, options, cardToShow, params)));
        }
        if (e == null && options != null && options.size() == 2 && sa != null && !youMay) {
            // Two answers of its own (over or under, this or that): a window, not the Decision panel
            e = Entering.about(sa.getHostCard(), sa.getHostCard() == null ? "" : sa.getHostCard().getName(), Entering.abilityText(sa), null, null, null);
        }
        Entering asked = e;
        return asEntering(asked, () -> super.confirmAction(sa, mode, message, options, cardToShow, params));
    }

    // ---- "You may" in a window: optional triggers and effects ----

    /**
     * A "you may" question on screen: the ability's settings {@code key} (null when always yes / no
     * can't answer it), its {@code text}, whether it's on a card you own ({@code mine}, for saving
     * with the deck), and the card that set it off ({@code cause}), if any.
     */
    public record YouMay(String key, String text, boolean mine, Card cause) {
        /** Adds {@code youMay: true}, {@code preset: {key, text, mayAsk, mine?}} and {@code cause: {card, name}}. */
        void into(com.fasterxml.jackson.databind.node.ObjectNode entering) {
            entering.put("youMay", true);
            if (key != null) {
                com.fasterxml.jackson.databind.node.ObjectNode p = entering.putObject("preset");
                p.put("key", key);
                p.put("text", text);
                p.put("mayAsk", true);
                if (mine) {
                    p.put("mine", true);
                }
            }
            if (cause != null) {
                com.fasterxml.jackson.databind.node.ObjectNode c = entering.putObject("cause");
                c.put("card", cause.getId());
                c.put("name", cause.getName());
            }
        }
    }

    private volatile YouMay youMay;

    /** The "you may" on screen, or null. */
    public YouMay youMay() {
        return youMay;
    }

    private <T> T withYouMay(YouMay may, java.util.function.Supplier<T> ask) {
        YouMay before = youMay;
        youMay = may;
        try {
            return ask.get();
        } finally {
            youMay = before;
        }
    }

    private boolean mine(Card host) {
        return host != null && getPlayer().equals(host.getOwner()) && !host.isToken();
    }

    /** The card that set off a triggered ability (the creature that entered, the attacker), if the player can see it. */
    private Card cause(SpellAbility sa) {
        if (sa == null) {
            return null;
        }
        for (forge.game.ability.AbilityKey k : List.of(forge.game.ability.AbilityKey.Card, forge.game.ability.AbilityKey.Attacker,
                forge.game.ability.AbilityKey.Blocker, forge.game.ability.AbilityKey.Source)) {
            Object o = sa.getTriggeringObjects().get(k);
            if (o instanceof Card c && c != sa.getHostCard() && !c.isFaceDown()) {
                forge.game.zone.Zone z = getGame().getZoneOf(c);
                if (c.getController() == getPlayer() || z == null || z.getZoneType().isKnown()) {
                    return c;
                }
            }
        }
        return null;
    }

    /** An optional ("you may") triggered ability: asked in a window with the card, what set it off, and always yes / no. */
    @Override
    public boolean confirmTrigger(forge.game.trigger.WrappedAbility wrapper) {
        forge.game.trigger.Trigger t = wrapper.getTrigger();
        Card host = t == null ? null : t.getHostCard();
        if (restoring() || host == null) {
            return super.confirmTrigger(wrapper);
        }
        String text = t.replaceAbilityText(t.toString(), host.getCurrentState());
        String[] parts = youMayParts(text);
        Entering about = Entering.about(host, parts[0], text, parts[1], null, null);
        YouMay may = new YouMay(AbilitySettings.key(host, t), text, mine(host), cause(wrapper.getWrappedAbility()));
        return withYouMay(may, () -> asEntering(about, () -> super.confirmTrigger(wrapper)));
    }

    /**
     * A triggered ability's text split for the window: [when it happens ("Whenever a creature enters"),
     * the question ("Draw a card?")]. "…, you may draw a card." asks "Draw a card?"; else "Use this ability?".
     */
    static String[] youMayParts(String text) {
        String t = text == null ? "" : text.replaceAll("\\s*\\([^)]*\\)", "").trim();
        String when = "Use this ability?";
        String head = "Triggered ability";
        int comma = t.indexOf(", ");
        if (comma > 0 && t.matches("(?is)^(when|whenever|at)\\b.*")) {
            head = t.substring(0, comma);
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)\\byou may ([^.]+)\\.").matcher(t);
        if (m.find()) {
            String q = m.group(1).trim();
            when = Character.toUpperCase(q.charAt(0)) + q.substring(1) + "?";
        }
        return new String[] {head, when};
    }

    // ---- Questions asked as a permanent enters (Unleash, Riot, Devour…): see Entering ----

    /** What's entering while Forge asks this player about it, for the prompt; null otherwise. */
    private volatile Entering entering;

    /** The card entering that the question on screen is about, or null. */
    public Entering entering() {
        return entering;
    }

    private <T> T asEntering(Entering e, java.util.function.Supplier<T> ask) {
        if (e == null) {
            return ask.get();
        }
        Entering before = entering;
        entering = e;
        try {
            return ask.get();
        } finally {
            entering = before;
        }
    }

    @Override
    public boolean confirmReplacementEffect(forge.game.replacement.ReplacementEffect replacementEffect, SpellAbility effectSA,
                                            GameEntity affected, String question) {
        Entering e = Entering.of(replacementEffect, Entering.Ask.APPLY, 0);
        return asEntering(e, () -> super.confirmReplacementEffect(replacementEffect, effectSA, affected, question));
    }

    @Override
    public boolean payCostToPreventEffect(forge.game.cost.Cost cost, SpellAbility sa, boolean alreadyPaid, FCollectionView<Player> allPayers) {
        Entering e = Entering.of(Entering.replacement(sa), Entering.Ask.UNLESS, 0);
        if (e == null) {
            e = Entering.unless(sa, cost);   // Fabricate, echo, "unless you pay {1}": a window, in plain words
        }
        Entering asked = e;
        return asEntering(asked, () -> super.payCostToPreventEffect(cost, sa, alreadyPaid, allPayers));
    }

    /** Tap or untap, odds or evens, heads or tails…: in a window naming the card and its ability, not the Decision panel. */
    @Override
    public boolean chooseBinary(SpellAbility sa, String question, BinaryChoiceType kindOfChoice, Boolean defaultVal) {
        Card host = sa == null ? null : sa.getHostCard();
        String title = switch (kindOfChoice) {
            case HeadsOrTails -> "Heads or tails";
            case TapOrUntap -> "Tap or untap";
            case OddsOrEvens -> "Odd or even";
            case UntapOrLeaveTapped -> "Untap it?";
            case PlayOrDraw -> "Play or draw";
            case LeftOrRight -> "Left or right";
            case AddOrRemove -> "Add or remove a counter";
            case IncreaseOrDecrease -> "Increase or decrease";
            default -> StringUtils.capitalize(String.join(" or ", kindOfChoice.toString().split("Or")).toLowerCase());
        };
        Entering e = kindOfChoice == BinaryChoiceType.PlayOrDraw ? null : Entering.about(host, title, Entering.abilityText(sa), null, null, null);
        return asEntering(e, () -> super.chooseBinary(sa, question, kindOfChoice, defaultVal));
    }

    @Override
    public CardCollectionView choosePermanentsToSacrifice(SpellAbility sa, int min, int max, CardCollectionView valid, String message) {
        Entering e = Entering.of(Entering.replacement(sa), Entering.Ask.SACRIFICE, max);
        return asEntering(e, () -> super.choosePermanentsToSacrifice(sa, min, max, valid, message));
    }

    /** Forge's "Cancel search? Up to N more cards can be selected.", up to the number. */
    private static final String CANCEL_SEARCH = cancelSearch();

    private static String cancelSearch() {
        String s = Localizer.getInstance().getMessage("lblCancelSearchUpToSelectNumCards", "#");
        int at = s.indexOf('#');
        return at > 0 ? s.substring(0, at) : s;
    }

    // ---- Targets with only one possible choice are chosen for you ({@link AutoTarget}) ----

    /**
     * Targeting steps whose targets were chosen for you: {@code "only"} (the only legal choice) or
     * {@code "suggested"} (an "up to" pick you confirmed as it was). Read by {@link BrowserSeat} for the
     * bar's "chosen for you".
     */
    private final Map<SpellAbility, String> autoSteps = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /** How {@code step}'s targets were chosen for you ("only", "suggested"), or null when you chose them. */
    public String autoKind(SpellAbility step) {
        return step == null ? null : autoSteps.get(step);
    }

    /** A note for the pick prompt that's up now, saying what was chosen for you (proliferate), or null. */
    private volatile String pickNote;

    public String pickNote() {
        return pickNote;
    }

    @Override
    public boolean chooseTargetsFor(SpellAbility sa) {
        if (cancelling(sa)) {
            return false;   // Cancel was pressed in the modes or optional-costs window: back out
        }
        autoSteps.remove(sa);
        List<forge.game.GameObject> forced = AutoTarget.forced(sa);
        if (forced != null) {
            AutoTarget.choose(sa, forced);
            autoSteps.put(sa, "only");
            if (forced.size() >= sa.getMaxTargets()) {
                return super.chooseTargetsFor(sa);   // all it takes: Forge sees it done, and marks them
            }
            // All there are, but fewer than it may take ("one or two target creatures" with one out):
            // Forge would ask for more, so finish here, marking them as Forge would.
            keepMarks(sa);
            return true;
        }
        List<Card> suggested = AutoTarget.suggested(sa, getPlayer());
        if (suggested != null) {
            return confirmSuggested(sa, suggested);
        }
        return super.chooseTargetsFor(sa);
    }

    /**
     * "Up to" targets that start chosen (Picard's counter on your one other creature): Forge's target
     * prompt with them already picked, so you confirm, change or drop them.
     */
    private boolean confirmSuggested(SpellAbility sa, List<Card> suggested) {
        AutoTarget.choose(sa, new ArrayList<>(suggested));
        autoSteps.put(sa, "suggested");
        forge.gamemodes.match.input.InputSelectTargets inp = new forge.gamemodes.match.input.InputSelectTargets(
                this, forge.game.card.CardUtil.getValidCardsToTarget(sa), sa, false, null, null, null, false);
        inp.showAndWait();
        if (inp.hasCancelled()) {
            sa.clearTargets();
            autoSteps.remove(sa);
            // A trigger's "up to" just goes without; a spell or ability being started is called off.
            return sa.getRootAbility().isTrigger();
        }
        List<Card> now = new ArrayList<>(sa.getTargets().getTargetCards());
        if (now.size() != suggested.size() || !now.containsAll(suggested)) {
            autoSteps.remove(sa);   // changed: yours now
        }
        keepMarks(sa);
        return true;
    }

    /** Keeps what's chosen marked through paying, as Forge does once the last targeting step is done. */
    private void keepMarks(SpellAbility sa) {
        if (keepingMarks() && !forge.gamemodes.match.input.TargetingProgress.hasLaterTargetingStep(sa)) {
            getKeptMarks().addAll(forge.gamemodes.match.input.TargetingProgress.chosenTargets(sa));
            getGui().setSelection(forge.gamemodes.match.Selection.ofChosen(getKeptMarks()));
        }
    }

    /**
     * Proliferate starts with the good picks chosen (you and your permanents with only good
     * counters, opponents and theirs with only bad ones); you confirm or change them.
     */
    @Override
    @SuppressWarnings("unchecked")
    public <T extends GameEntity> List<T> chooseEntitiesForEffect(FCollectionView<T> optionList, int min, int max, DelayedReveal delayedReveal,
                                                                SpellAbility sa, String title, Player targetedPlayer, Map<String, Object> params) {
        if (sa == null || sa.getApi() != ApiType.Proliferate || optionList.isEmpty() || delayedReveal != null) {
            return super.chooseEntitiesForEffect(optionList, min, max, delayedReveal, sa, title, targetedPlayer, params);
        }
        List<T> good = AutoTarget.goodToProliferate(optionList, getPlayer());
        InputSelectEntitiesFromList<T> input = new InputSelectEntitiesFromList<>(this, min, max, optionList, sa) {
            {
                selected.addAll(good);
            }
        };
        input.setCancelAllowed(min == 0);
        input.setMessage(MessageUtil.formatMessage(title, getPlayer(), targetedPlayer));
        pickNote = good.isEmpty() ? null : "Chosen for you: " + (good.size() == 1 ? "the one" : "the " + good.size())
                + " where more counters help you. Change them if you like.";
        try {
            input.showAndWait();
        } finally {
            pickNote = null;
        }
        return new ArrayList<>((java.util.Collection<T>) input.getSelected());
    }

    /** Whether a spell is being cast, so what targeting chose stays marked through paying for it (Forge's private flag). */
    private boolean keepingMarks() {
        try {
            java.lang.reflect.Field f = PlayerControllerHuman.class.getDeclaredField("keepTargetsMarked");
            f.setAccessible(true);
            return f.getBoolean(this);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    /** Always no also skips picking which card to cast ("You may cast the copies"); always yes still lets you pick. */
    @Override
    public <T extends GameEntity> T chooseSingleEntityForEffect(FCollectionView<T> optionList, DelayedReveal delayedReveal,
            SpellAbility sa, String title, boolean isOptional, Player targetedPlayer, Map<String, Object> params) {
        if (isOptional && delayedReveal == null && sa != null && sa.getApi() == ApiType.Play
                && decisionFor(sa) == TriggerDecision.DECLINE) {
            return null;
        }
        return super.chooseSingleEntityForEffect(optionList, delayedReveal, sa, title, isOptional, targetedPlayer, params);
    }

    /**
     * "Pass until my turn, through everything" (MTGO's F6): the turn it was chosen on, or -1 when off.
     * Unlike Forge's yields, an opponent casting something doesn't end it; it passes every priority
     * until this player's next turn starts. Decisions only you can make (blockers, choices for your
     * triggers) still ask you.
     */
    private volatile int passingFrom = -1;

    public void setPassUntilMyTurn(boolean on) {
        passingFrom = on ? getGame().getPhaseHandler().getTurn() : -1;
    }

    /** Whether {@link #setPassUntilMyTurn} is still going; it ends when this player's next turn starts. */
    public boolean passingUntilMyTurn() {
        int from = passingFrom;
        if (from < 0) {
            return false;
        }
        var ph = getGame().getPhaseHandler();
        if (ph.getTurn() > from && ph.isPlayerTurn(player)) {
            passingFrom = -1;
            return false;
        }
        return true;
    }

    // ---- Conceding: on the game's own thread, at a safe moment ----

    /** How often a concession that hasn't happened yet frees whatever the game waits on this player for. */
    private static final int SETTLE_MS = 250;
    /** The player is told why they're still in the game after this many of those. */
    private static final int SETTLE_NOTICE = 6;
    /** With nobody to wait for and no priority in this many of those (30 s), the game's thread is stuck or gone. */
    private static final int SETTLE_STUCK = 120;
    /** Out of the game, anything it still asks is freed for this many of those. */
    private static final int SETTLE_AFTER = 40;

    private volatile boolean conceding;
    /** Someone just left as this player was about to get priority: have Forge check the game over first. */
    private boolean askAgain;

    /**
     * Concedes at the next moment someone is about to get priority ({@link GameSession} takes it there, on the game
     * thread). Forge would take the player out of the game right here, on the forge-ui thread, while the game thread
     * may be halfway through something with their cards: it crashed, or looped forever looking for the next player.
     * Until then, everything the game asks this player is answered for them.
     */
    @Override
    public void concede() {
        if (player == null || conceding || player.hasLost() || GameSession.isOver(getGame())) {
            return;
        }
        conceding = true;
        settle(0, 0, 0);
    }

    /** The player has asked to leave and is still in the game. */
    boolean concessionDue() {
        return conceding && !player.hasLost();
    }

    /** See {@link #askAgain}. Game thread. */
    void askAgain() {
        askAgain = true;
    }

    private void settle(int tick, int idle, int after) {
        Game g = getGame();
        if (GameSession.isOver(g)) {
            return;
        }
        answerForThem();
        if (player.hasLost()) {
            after++;
        } else {
            // Nobody else's decision is cut short: only a priority prompt, which is asked again straight away.
            String waitingOn = null;
            for (Player p : g.getRegisteredPlayers()) {
                if (p == player || !(p.getController() instanceof PlayerControllerHuman other)) {
                    continue;
                }
                Input input = other.getInputQueue().getInput();
                if (input instanceof InputPassPriority prompt) {
                    prompt.restartPrompt();
                } else if (input != null || (other instanceof WebPlayerController w && w.seat != null && w.seat.asking())) {
                    waitingOn = p.getName();
                }
            }
            idle = waitingOn == null ? idle + 1 : 0;
            if (idle >= SETTLE_STUCK) {
                Logger.warn("{} conceded and the game hasn't moved for {} s: taking them out of it now", player.getName(), SETTLE_STUCK * SETTLE_MS / 1000);
                super.concede();
                return;
            }
            if (tick == SETTLE_NOTICE && seat != null) {
                seat.notice("Conceding: you're out as soon as " + (waitingOn == null ? "the game finishes what it's doing." : waitingOn + " has chosen."));
            }
        }
        if (after >= SETTLE_AFTER) {
            return;
        }
        int nextIdle = idle;
        int nextAfter = after;
        ThreadUtil.delay(SETTLE_MS, () -> {
            if (seat != null) {
                seat.answerOpenWithDefaults(); // here too: the forge-ui thread may itself be waiting on one
            }
            FThreads.invokeInEdtLater(() -> settle(tick + 1, nextIdle, nextAfter));
        });
    }

    /** Frees whatever the game waits on this player for. */
    private void answerForThem() {
        if (seat != null) {
            seat.answerOpenWithDefaults();
        }
        Input input = getInputQueue().getInput();
        if (input instanceof InputPassPriority prompt) {
            prompt.restartPrompt();
        } else if (input instanceof InputSyncronizedBase waiting) {
            waiting.stop();
        }
    }

    /** Runs on the game thread each time this player gets priority, before Forge decides whether to skip. */
    @Override
    public List<SpellAbility> chooseSpellAbilityToPlay() {
        if (askAgain || player.hasLost()) {
            askAgain = false;
            return List.of(); // not a pass: Forge checks the game over and comes back
        }
        if (comboActive()) {
            return super.chooseSpellAbilityToPlay(); // every pass is the player's own
        }
        if (dueNow()) {
            return List.of(auto);
        }
        if (passingUntilMyTurn() || passOwnAbility()) {
            getGui().awaitNextInput();
            later.passed();
            return null; // pass
        }
        Card found = null;
        try {
            found = UpkeepStop.reason(getGame(), player);
        } catch (RuntimeException e) {
            // Never let the check break the game: without it you simply get your normal stops.
        }
        upkeepCard = found;
        List<SpellAbility> chosen = super.chooseSpellAbilityToPlay();
        if (chosen == null) {
            stopHere = false;
            later.passed();
        }
        return chosen;
    }

    /** The browser seat this controller answers for (null in some tests). */
    public BrowserSeat seat() {
        return seat;
    }

    // ---- Combos: while recording or running one, nothing is skipped or answered for the player ----

    private boolean comboActive() {
        return seat != null && seat.combos().active();
    }

    @Override
    public boolean isMacroActive() {
        return comboActive() || super.isMacroActive();
    }

    // ---- Use later: an ability put off to this step ----

    /** The ability being used for the player, or just used. */
    private volatile SpellAbility auto;
    /** True while {@link #auto} is being put on the stack: its costs are paid without asking. */
    private boolean playingAuto;
    /** The stack item of an ability used for the player, which they then pass on as they would have; -1: none. */
    private int passOn = -1;
    /** Give the player priority here even without a stop (until they pass). */
    private volatile boolean stopHere;
    /** Paying life for an ability used for the player asks first when it would leave them with less than this. */
    static final int KEEP_LIFE = 5;

    public UseLater later() {
        return later;
    }

    /** An ability put off until now is to be used ({@link #auto}). Also ends auto-passing when the player has to decide about one. */
    private boolean dueNow() {
        UseLater.Next next;
        try {
            next = later.next(getGame(), player);
        } catch (RuntimeException e) {
            Logger.warn(e, "Couldn't check the abilities put off until later");
            return false;
        }
        if (next.ability() != null) {
            auto = next.ability();
            return true;
        }
        if (next.stop()) {
            stopForPlayer();
        }
        if (next.notice() != null && seat != null) {
            seat.notice(next.notice());
        }
        return false;
    }

    private void stopForPlayer() {
        stopHere = true;
        passingFrom = -1;
        getYieldController().applyInterrupt();
        if (seat != null) {
            seat.refresh();
        }
    }

    /** The ability just used for the player is on top of the stack: pass on it, once. */
    private boolean passOwnAbility() {
        int id = passOn;
        passOn = -1;
        var top = getGame().getStack().peek();
        return id >= 0 && top != null && top.getId() == id;
    }

    // ---- Votes: the count so far, for the voter and everyone else ----

    @Override
    public Object vote(SpellAbility sa, String prompt, List<Object> options, com.google.common.collect.ListMultimap<Object, Player> votes,
                       Player forPlayer, boolean optional) {
        if (seat == null || restoring() || options.isEmpty() || sa == null || sa.getHostCard() == null) {
            return super.vote(sa, prompt, options, votes, forPlayer, optional);
        }
        String question = forPlayer == player ? "Your vote." : "Vote for " + forPlayer.getName() + ".";
        com.fasterxml.jackson.databind.node.ObjectNode state = Votes.describe(sa, question, options, votes, forPlayer);
        Game g = getGame();
        Votes.voting(g, state);
        try {
            if (Votes.onTable(options)) {
                // Permanents or players: click one on the table, as when choosing a target.
                FCollection<GameEntity> choices = new FCollection<>();
                options.forEach(o -> choices.add((GameEntity) o));
                InputSelectEntitiesFromList<GameEntity> input = new InputSelectEntitiesFromList<>(this, optional ? 0 : 1, 1, choices, sa);
                input.setCancelAllowed(optional);
                input.setMessage(sa.getHostCard().getName() + ": " + (forPlayer == player ? "vote" : "vote for " + forPlayer.getName())
                        + (prompt == null || prompt.isBlank() ? "" : "\n" + prompt));
                tableVote = state;
                try {
                    input.showAndWait();
                } finally {
                    tableVote = null;
                }
                if (input.hasCancelled() || input.getSelected().isEmpty()) {
                    return optional ? null : super.vote(sa, prompt, options, votes, forPlayer, optional);
                }
                return input.getFirstSelected();
            }
            Integer i = seat.chooseVote(sa.getHostCard().getView(), state, options, Entering.abilityText(sa), optional);
            if (i == null) {
                return optional ? null : super.vote(sa, prompt, options, votes, forPlayer, optional);
            }
            return options.get(i);
        } finally {
            Votes.done(g);
        }
    }

    private volatile com.fasterxml.jackson.databind.node.ObjectNode tableVote;

    /** The vote being cast by clicking on the table (for the prompt's {@code vote}), or null. */
    public com.fasterxml.jackson.databind.node.ObjectNode tableVote() {
        return tableVote;
    }

    // ---- Types and colors chosen as a card enters ----

    /**
     * While a type or color is being chosen: {@code about}, "Cavern of Souls is entering" when it's chosen
     * as a card enters (else null); {@code counts}, for creature types, how many of your cards have each.
     */
    /** {@code manaColors}, for a color: true when it's for mana (shown as symbols), false for anything else (as words). */
    public record Choosing(String about, Map<String, Integer> counts, Boolean manaColors) {
        Choosing(String about, Map<String, Integer> counts) {
            this(about, counts, null);
        }
    }

    private volatile Choosing choosing;

    /** What the type or color question on screen is about, or null. */
    public Choosing choosing() {
        return choosing;
    }

    private <T> T choosingFor(Choosing c, java.util.function.Supplier<T> ask) {
        Choosing before = choosing;
        choosing = c;
        try {
            return ask.get();
        } finally {
            choosing = before;
        }
    }

    private static String enteringNote(SpellAbility sa) {
        forge.game.replacement.ReplacementEffect re = Entering.replacement(sa);
        return re == null || re.getHostCard() == null ? null : re.getHostCard().getName() + " is entering";
    }

    /** Your cards' creature types, counted as Forge sorts them (changelings and clones left out). */
    private Map<String, Integer> creatureTypeCounts() {
        Map<String, Integer> counts = new java.util.HashMap<>();
        for (Card c : player.getAllCards()) {
            if (c.hasKeyword(forge.game.keyword.Keyword.CHANGELING) || c.getType().hasAllCreatureTypes() || !c.isCreature()) {
                continue;
            }
            for (String t : c.getType().getCreatureTypes()) {
                counts.merge(t, 1, Integer::sum);
            }
        }
        return counts;
    }

    @Override
    public String chooseSomeType(String kindOfType, SpellAbility sa, Collection<String> validTypes, boolean isOptional) {
        Map<String, Integer> counts = "Creature".equals(kindOfType) ? creatureTypeCounts() : Map.of();
        return choosingFor(new Choosing(enteringNote(sa), counts), () -> super.chooseSomeType(kindOfType, sa, validTypes, isOptional));
    }

    @Override
    public byte chooseColor(String message, SpellAbility sa, forge.card.ColorSet colors) {
        return choosingFor(new Choosing(enteringNote(sa), Map.of(), aboutMana(sa)), () -> super.chooseColor(message, sa, colors));
    }

    @Override
    public forge.card.ColorSet chooseColors(String message, SpellAbility sa, int min, int max, forge.card.ColorSet options) {
        return choosingFor(new Choosing(enteringNote(sa), Map.of(), aboutMana(sa)), () -> super.chooseColors(message, sa, min, max, options));
    }

    private static final java.util.regex.Pattern MANA_OF_COLOR =
            java.util.regex.Pattern.compile("mana[^.]*chosen colou?r|chosen colou?r[^.]*\\bmana\\b", java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * Is a color being chosen for mana: a mana ability's color, or a card whose chosen color is about
     * mana (Utopia Sprawl, Caged Sun)? Not for protection, Painter's Servant and the like.
     */
    static boolean aboutMana(SpellAbility sa) {
        if (sa == null) {
            return false;
        }
        for (SpellAbility part = sa.getRootAbility(); part != null; part = part.getSubAbility()) {
            if (part.isManaAbility() || part.getApi() == forge.game.ability.ApiType.Mana) {
                return true;
            }
        }
        Card host = sa.getHostCard();
        return host != null && MANA_OF_COLOR.matcher(host.getOracleText()).find();
    }

    // ---- Modal spells: every mode in one window ----

    /**
     * All the modes at once, ticked or counted (when a mode may be chosen more than once), with each
     * mode's extra cost (spree, tiered), escalate's cost per extra mode and pawprints, instead of
     * Forge's one window per mode.
     */
    @Override
    public List<forge.game.spellability.AbilitySub> chooseModeForAbility(SpellAbility sa, List<forge.game.spellability.AbilitySub> possible,
            int min, int num, boolean allowRepeat) {
        if (cancelling(sa)) {
            return new ArrayList<>();   // the optional costs were cancelled: don't ask the modes too
        }
        if ((!allowRepeat && min == num && num == possible.size()) || seat == null || restoring() || possible.isEmpty()) {
            return super.chooseModeForAbility(sa, possible, min, num, allowRepeat);
        }
        Card host = sa.getHostCard();
        boolean weighted = possible.stream().anyMatch(sub -> sub.hasParam("Pawprint"));
        // Every mode, in the card's order: those Forge left out (no legal target, chosen before) greyed with why.
        List<forge.game.spellability.AbilitySub> all = new ArrayList<>(sa.getAdditionalAbilityList("Choices"));
        if (!all.containsAll(possible)) {
            all = new ArrayList<>(possible);
        }
        List<BrowserSeat.ModeOpt> opts = new ArrayList<>();
        boolean costs = false;
        for (forge.game.spellability.AbilitySub sub : all) {
            String cost = sub.hasParam("ModeCost") ? manaText(sub.getParam("ModeCost")) : null;
            costs |= cost != null;
            int weight = weighted && sub.hasParam("Pawprint") ? forge.game.ability.AbilityUtils.calculateAmount(host, sub.getParam("Pawprint"), sub) : 1;
            opts.add(new BrowserSeat.ModeOpt(sub.toUnsuppressedString(), cost, weight, null, possible.contains(sub) ? null : whyNotMode(sub)));
        }
        String escalate = escalateCost(host);
        String base = null;
        if ((costs || escalate != null) && sa.getPayCosts() != null && sa.getPayCosts().hasManaCost()) {
            base = sa.getPayCosts().getTotalMana().getSimpleString();
        }
        String message = modesMessage(min, num, allowRepeat, weighted, possible.size())
                + (escalate != null ? " Escalate: " + escalate + " for each mode after the first." : "");
        boolean canCancel = !sa.isTrigger() && !sa.isCopied();
        List<Integer> picked = seat.chooseModes(host.getView(), host.getName(), message, opts,
                new BrowserSeat.ModeRules(min, num, allowRepeat, weighted, base, escalate != null && escalate.startsWith("{") ? escalate : null, false, canCancel));
        if (picked == BrowserSeat.CANCELLED) {
            cancelCast(sa);
            return new ArrayList<>();
        }
        if (picked == null) {
            return super.chooseModeForAbility(sa, possible, min, num, allowRepeat);
        }
        List<forge.game.spellability.AbilitySub> chosen = new ArrayList<>();
        for (int i : picked) {
            forge.game.spellability.AbilitySub sub = all.get(i);
            if (possible.contains(sub)) {
                chosen.add(sub);
            }
        }
        return chosen;
    }

    /** Why Forge left a mode out (CharmEffect.makePossibleOptions): it has no legal target, or it was chosen before. */
    static String whyNotMode(forge.game.spellability.AbilitySub sub) {
        if (sub.usesTargeting() && sub.getMinTargets() > 0) {
            return "No legal target";
        }
        return "Already chosen";
    }

    /** The card being cast or activated by this player right now, or null. */
    private volatile Card casting;

    /**
     * The card a question is about when Forge didn't say: the spell or ability resolving, else the one
     * this player is casting or activating. Null when neither.
     */
    public Card askingCard() {
        Game g = getGame();
        SpellAbility r = g == null ? null : g.getStack().getResolvingAbility();
        if (r != null && r.getHostCard() != null) {
            return r.getHostCard();
        }
        return casting;
    }

    // ---- Cancel in the modes and optional-costs windows ----

    /**
     * The card whose casting was cancelled in the modes or optional-costs window. Forge has no way to
     * back out there, so the next targeting or paying step for it is refused ({@link RefuseCosts}),
     * and Forge rolls the spell back to where it came from.
     */
    private volatile Card cancelled;

    private void cancelCast(SpellAbility sa) {
        cancelled = sa.getHostCard();
    }

    /** Whether {@code sa} is the spell or ability being cancelled. */
    private boolean cancelling(SpellAbility sa) {
        Card c = cancelled;
        return c != null && sa != null && sa.getHostCard() != null && sa.getHostCard().getId() == c.getId();
    }

    @Override
    public forge.game.cost.CostDecisionMakerBase getCostDecisionMaker(Player player, SpellAbility ability, boolean effect, String orString) {
        if (!effect && cancelling(ability)) {
            cancelled = null;
            return new RefuseCosts(player, ability);
        }
        return super.getCostDecisionMaker(player, ability, effect, orString);
    }

    /**
     * Kicker, buyback, entwine, bargain…: each optional cost with what it costs and does, and the total,
     * in the modes window ({@code optional}), instead of Forge's bare "Choose optional costs" list.
     */
    @Override
    public List<forge.game.spellability.OptionalCostValue> chooseOptionalCosts(SpellAbility chosen, List<forge.game.spellability.OptionalCostValue> optionalCost) {
        if (seat == null || restoring() || optionalCost.isEmpty()) {
            return super.chooseOptionalCosts(chosen, optionalCost);
        }
        Card host = chosen.getHostCard();
        List<BrowserSeat.ModeOpt> opts = new ArrayList<>();
        for (forge.game.spellability.OptionalCostValue v : optionalCost) {
            forge.game.cost.Cost cost = v.getCost();
            boolean mana = cost.isOnlyManaCost();
            String name = v.getType().getName();
            String label = name.isEmpty() || name.startsWith("(") || v.getType() == forge.game.spellability.OptionalCost.Generic
                    ? "Pay " + cost.toSimpleString() + (name.startsWith("(") ? " " + name : "")
                    : name + (mana ? "" : ": " + cost.toSimpleString());
            opts.add(new BrowserSeat.ModeOpt(label, mana ? cost.getTotalMana().getSimpleString() : null, 1, optionalEffect(host, v.getType())));
        }
        String base = chosen.getPayCosts() != null && chosen.getPayCosts().hasManaCost() ? chosen.getPayCosts().getTotalMana().getSimpleString() : null;
        List<Integer> picked = seat.chooseModes(host.getView(), host.getName(),
                optionalCost.size() == 1 ? "Pay the optional cost?" : "Pay any of the optional costs?", opts,
                new BrowserSeat.ModeRules(0, optionalCost.size(), false, false, base, null, true, !chosen.isTrigger() && !chosen.isCopied()));
        if (picked == BrowserSeat.CANCELLED) {
            cancelCast(chosen);
            return new ArrayList<>();
        }
        if (picked == null) {
            return super.chooseOptionalCosts(chosen, optionalCost);
        }
        List<forge.game.spellability.OptionalCostValue> out = new ArrayList<>();
        picked.forEach(i -> out.add(optionalCost.get(i)));
        return out;
    }

    /** What paying an optional cost does, from the card's text ("If this spell was kicked, …"), else its reminder text. */
    static String optionalEffect(Card host, forge.game.spellability.OptionalCost type) {
        String oracle = host.getOracleText() == null ? "" : host.getOracleText().replace("\\n", "\n");
        String word = switch (type) {
            case Kicker1, Kicker2 -> "kicked";
            case Bargain -> "bargained";
            case PromiseGift -> "gift was promised";
            case Entwine -> "entwine";
            default -> null;
        };
        if (word != null) {
            for (String line : oracle.split("\n")) {
                for (String sentence : line.split("(?<=\\.)\\s+")) {
                    if (sentence.toLowerCase().contains(word) && !sentence.startsWith(type.getName() + " ")) {
                        return sentence.replaceAll("^\\(|\\)$", "").trim();
                    }
                }
            }
        }
        String keyword = type.getName();
        if (!keyword.isEmpty() && !keyword.startsWith("(")) {
            for (forge.game.keyword.KeywordInterface k : host.getKeywords()) {
                if (k.getKeyword() != null && keyword.equalsIgnoreCase(k.getKeyword().toString().replace('_', ' '))) {
                    return k.getReminderText();
                }
            }
        }
        return null;
    }

    /** A mana cost as Forge writes it in a script ("3 W W", "1") as symbols ("{3}{W}{W}"). */
    static String manaText(String script) {
        try {
            return new forge.card.mana.ManaCost(new forge.card.mana.ManaCostParser(script)).getSimpleString();
        } catch (RuntimeException e) {
            return script;
        }
    }

    /** Escalate's cost: mana as symbols ("{1}"), anything else in words ("Discard a card"); null without escalate. */
    static String escalateCost(Card host) {
        for (forge.game.keyword.KeywordInterface k : host.getKeywords(forge.game.keyword.Keyword.ESCALATE)) {
            String[] parts = k.getOriginal().split(":", 2);
            if (parts.length < 2) {
                continue;
            }
            String cost = parts[1].trim();
            if (cost.matches("[0-9WUBRGCXS ]+")) {
                return manaText(cost);
            }
            try {
                return StringUtils.capitalize(new forge.game.cost.Cost(cost, false).toSimpleString());
            } catch (RuntimeException e) {
                return cost;
            }
        }
        return null;
    }

    private static final String[] NUMBERS = {"zero", "one", "two", "three", "four", "five", "six"};

    private static String number(int n) {
        return n >= 0 && n < NUMBERS.length ? NUMBERS[n] : String.valueOf(n);
    }

    /** "Choose two.", "Choose one or more.", "Choose three. You may choose the same mode more than once." */
    static String modesMessage(int min, int max, boolean repeat, boolean weighted, int modes) {
        String what;
        if (weighted) {
            what = "Choose up to " + max + " {P} worth of modes.";
        } else if (min == max) {
            what = "Choose " + number(max) + ".";
        } else if (min <= 1 && max >= modes && !repeat) {
            what = min == 0 ? "Choose any number." : "Choose one or more.";
        } else {
            what = min == 0 ? "Choose up to " + number(max) + "." : "Choose " + number(min) + " to " + number(max) + ".";
        }
        return repeat ? what + " You may choose the same mode more than once." : what;
    }

    // ---- Convoke and improvise as part of paying (see Convoke) ----

    private final Convoke convoke = new Convoke();

    public Convoke convoke() {
        return convoke;
    }

    /** No step of its own: while paying, the creatures or artifacts work like mana sources ({@link Convoke}). */
    @Override
    public Map<Card, forge.card.mana.ManaCostShard> chooseCardsForConvokeOrImprovise(SpellAbility sa, forge.card.mana.ManaCost manaCost,
            CardCollectionView untappedCards, boolean artifacts, boolean creatures, Integer maxReduction) {
        if (!restoring()) {
            convoke.offer(sa, artifacts, creatures, maxReduction);
        }
        return new java.util.HashMap<>();
    }

    /** Working out whether a delve spell is affordable: as many cards as it could take, without asking. */
    @Override
    public CardCollectionView chooseCardsToDelve(int genericAmount, forge.game.card.CardCollection grave) {
        if (Explain.checking()) {
            return new forge.game.card.CardCollection(grave.subList(0, Math.min(Math.max(0, genericAmount), grave.size())));
        }
        return super.chooseCardsToDelve(genericAmount, grave);
    }

    /** A click on a creature or artifact that can help pay (convoke, improvise) taps it for that; anything else is Forge's. */
    @Override
    public boolean selectCard(CardView cardView, List<CardView> others, forge.util.ITriggerEvent triggerEvent) {
        Card card = cardView == null ? null : getGame().findById(cardView.getId());
        if (card != null && convoke.click(this, card)) {
            return true;
        }
        return super.selectCard(cardView, others, triggerEvent);
    }

    @Override
    public boolean playChosenSpellAbility(SpellAbility chosenSa) {
        boolean forPlayer = chosenSa == auto;
        String label = UseLater.applies(chosenSa) ? UseLater.label(chosenSa) : null;
        Card host = chosenSa.getHostCard();
        boolean played;
        playingAuto = forPlayer;
        Card castingBefore = casting;
        casting = host;
        try {
            played = super.playChosenSpellAbility(chosenSa);
        } finally {
            casting = castingBefore;
            playingAuto = false;
            auto = null;
            cancelled = null;   // a Cancel only ever backs out of this one
        }
        convoke.finished(chosenSa, played);
        if (!played) {
            forgetTargets(chosenSa);
        }
        if (played && label != null) {
            later.used(host.getId(), label);
        }
        if (forPlayer) {
            var top = getGame().getStack().peek();
            if (!played) {
                stopForPlayer(); // they backed out (of choosing a target, say): it's theirs to decide
            } else if (top != null && top.getActivatingPlayer() == player && top.getSourceCard() != null && top.getSourceCard().getId() == host.getId()) {
                passOn = top.getId();
            }
        }
        return played;
    }

    /**
     * A cancelled cast or activation: Forge's rollback leaves an ability's chosen targets on it (the
     * card's own ability object, used again next time). With them there, Forge counts the target as
     * taken, so an Equip whose only creature had been chosen looked like it had nothing left to target.
     */
    private static void forgetTargets(SpellAbility sa) {
        for (SpellAbility step = sa; step != null; step = step.getSubAbility()) {
            if (step.usesTargeting()) {
                step.clearTargets();
            }
        }
    }

    /** Costs of an ability used for the player: they said to use it, so no "do you want to sacrifice it?". */
    @Override
    public boolean confirmPayment(CostPart part, String question, SpellAbility sa) {
        if (playingAuto && auto != null && sa.getHostCard() == auto.getHostCard()
                && !(part instanceof CostPayLife && player.getLife() - part.getAbilityAmount(sa) < KEEP_LIFE)) {
            return true;
        }
        // A Treasure or Lotus Petal clicked for mana: sacrificing it is what the click was for.
        if (part instanceof forge.game.cost.CostSacrifice && part.payCostFromSource() && sa.isManaAbility()) {
            return true;
        }
        return super.confirmPayment(part, question, sa);
    }

    @Override
    public boolean isUiSetToSkipPhase(PlayerView turnPlayer, PhaseType phase) {
        if (comboActive()) {
            return false;
        }
        boolean skip = super.isUiSetToSkipPhase(turnPlayer, phase);
        if (skip && stopHere) {
            return false;
        }
        Card card = upkeepCard;
        if (!skip || phase != PhaseType.UPKEEP || card == null) {
            return skip;
        }
        int turn = getGame().getPhaseHandler().getTurn();
        if (seat != null && toldOnTurn != turn) {
            toldOnTurn = turn;
            seat.notice("Stopped in upkeep: " + card.getName() + " has an ability you can only use now.");
        }
        return false;
    }

    /**
     * Whoever wins the die roll is asked whether to play first: Yes (OK, Space) and they do. No in a
     * two-player game hands it to the opponent; with more players, you then click the seat of the
     * player who goes first, or Cancel to be asked again. (Forge asks "play or draw" in 1v1 and goes
     * straight to a player list in multiplayer.)
     */
    @Override
    public Player chooseStartingPlayer(boolean isFirstGame) {
        if (restoring()) {
            return player;   // the saved game sets whose turn it is
        }
        List<Player> others = new ArrayList<>(getGame().getPlayersInTurnOrder());
        others.remove(player);
        if (others.isEmpty()) {
            return player;
        }
        String why = isFirstGame ? "You won the die roll." : "You lost the last game, so you choose who starts.";
        while (!conceding) {
            InputConfirm first = new InputConfirm(this, "Do you want to play first?\n" + why, "Yes", "No", true);
            first.showAndWait();
            if (conceding || first.getResult()) {
                return player;
            }
            if (others.size() == 1) {
                return others.get(0);
            }
            // Forge formats this message with String.format, so it must not contain a percent sign.
            InputSelectEntitiesFromList<Player> pick = new InputSelectEntitiesFromList<>(this, 1, 1, new FCollection<>(others));
            pick.setMessage("Who plays first?\nClick the player who goes first, or Cancel to go back.");
            pick.setCancelAllowed(true);
            pick.showAndWait();
            Player chosen = pick.hasCancelled() ? null : pick.getFirstSelected();
            if (chosen != null) {
                return chosen;
            }
        }
        return player; // they concede once the game gets going
    }

    /** How many cards keeping this hand costs, given Forge's count. */
    static int cardsToBottom(Game g, int forgeCount) {
        boolean forgeFree = g.getPlayers().size() > 2 || g.getRules().hasAppliedVariant(GameType.Brawl)
                || g.getRules().getGameType() == GameType.RogueCommander; // as MulliganService decides it
        boolean commander = g.getRules().hasAppliedVariant(GameType.Commander);
        return Math.max(0, commander && !forgeFree ? forgeCount - 1 : forgeCount);
    }

    /**
     * The London mulligan's cards to put back, as Forge last counted them after a mulligan's draw: they go to the
     * bottom only once the hand is kept. Kept here because Forge's keep question doesn't pass this count (for the
     * London rule it passes 0, as Forge puts them back straight after the draw).
     */
    private int deferredTuck;

    /** Called by Forge after each mulligan's draw. Defers the choice to {@link #mulliganKeepHand}. */
    @Override
    public CardCollectionView tuckCardsViaMulligan(CardCollectionView hand, int cardsToReturn) {
        int n = cardsToBottom(getGame(), cardsToReturn);
        // So many mulligans that nothing is left: Forge won't ask whether to keep, so put the hand back now.
        if (n >= hand.size()) {
            deferredTuck = 0;
            return new CardCollection(hand);
        }
        deferredTuck = cardsToReturn;
        return new CardCollection();
    }

    @Override
    public boolean mulliganKeepHand(Player mulliganingPlayer, int cardsToReturn) {
        if (restoring()) {
            return true;   // the saved game puts back everyone's hand
        }
        boolean keep = !conceding && super.mulliganKeepHand(mulliganingPlayer, cardsToReturn);
        if (conceding) {
            return true; // they concede once the game gets going
        }
        if (keep) {
            CardCollectionView hand = player.getCardsIn(ZoneType.Hand);
            int n = Math.min(cardsToBottom(getGame(), deferredTuck), hand.size());
            deferredTuck = 0;
            if (n > 0) {
                for (Card c : super.tuckCardsViaMulligan(hand, n)) {
                    getGame().getAction().moveToLibrary(c, -1, null);
                }
            }
        }
        return keep;
    }

    /** A scry or surveil done by hand: the cards to keep on top (top first) and the ones to put away, by id. */
    public record Arrangement(List<Integer> top, Collection<Integer> away) { }

    /** Set just before a scry or surveil by hand ({@link ManualActions#arrange}); used once, by the next one. */
    private volatile Arrangement arrangement;

    void arrangeNext(Arrangement a) {
        arrangement = a;
    }

    /** The planned split of {@code topN}: cards the plan doesn't name stay on top, after the ones it does. */
    private ImmutablePair<CardCollection, CardCollection> planned(CardCollection topN) {
        Arrangement a = arrangement;
        arrangement = null;
        if (a == null) {
            return null;
        }
        CardCollection top = new CardCollection();
        CardCollection away = new CardCollection();
        for (int id : a.top()) {
            topN.stream().filter(c -> c.getId() == id).findFirst().ifPresent(top::add);
        }
        List<Card> rest = new ArrayList<>(topN);
        rest.removeAll(top);
        for (Card c : rest) {
            (a.away().contains(c.getId()) ? away : top).add(c);
        }
        return ImmutablePair.of(top, away);
    }

    @Override
    public ImmutablePair<CardCollection, CardCollection> arrangeForScry(CardCollection topN) {
        ImmutablePair<CardCollection, CardCollection> p = planned(topN);
        if (p != null || seat == null) {
            return p != null ? p : super.arrangeForScry(topN);
        }
        getGame().getUndoManager().barrier("Scry");
        return topOrAway(topN, "Scry " + topN.size(), "bottom");
    }

    @Override
    public ImmutablePair<CardCollection, CardCollection> arrangeForSurveil(CardCollection topN) {
        ImmutablePair<CardCollection, CardCollection> p = planned(topN);
        if (p != null || seat == null) {
            return p != null ? p : super.arrangeForSurveil(topN);
        }
        getGame().getUndoManager().barrier("Surveil");
        return topOrAway(topN, "Surveil " + topN.size(), "graveyard");
    }

    // ---- Numbers (X, "choose a number", how many times): one stepper window ----

    /**
     * Choosing X or another announced number: Forge's limits, as in {@code PlayerControllerHuman},
     * asked in the browser's number window. For an X in a mana cost it shows the most X you can pay.
     */
    @Override
    public Integer announceRequirements(SpellAbility ability, int min, int max, String announce) {
        if (seat == null || restoring()) {
            return super.announceRequirements(ability, min, max, announce);
        }
        Card host = ability.getHostCard();
        forge.game.cost.Cost cost = ability.getPayCosts();
        boolean isX = "X".equals(announce);
        if (isX && cost != null) {
            Integer costX = cost.getMaxForNonManaX(ability, getPlayer(), false);
            if (costX != null && !isFullControl(FullControlFlag.AllowPaymentStartWithMissingResources)) {
                max = Math.min(max, costX);
            }
        }
        if (min > max) {
            return null;
        }
        boolean mandatory = cost != null && cost.isMandatory();
        String name = isX ? ability.getParamOrDefault("XAnnounceTitle", announce) : ability.getParamOrDefault("AnnounceTitle", announce);
        String title = "NumTimes".equals(announce) && cost != null
                ? Localizer.getInstance().getMessage("lblHowManyTimesToPay", cost.getTotalMana(), host.getTranslatedName())
                : Localizer.getInstance().getMessage("lblChooseAnnounceForCard", name, host.getTranslatedName());
        if (min == max) {
            return min;
        }
        int xs = isX ? ChooseAmount.xShards(ability) : 0;
        Integer most = xs > 0 ? ChooseAmount.mostX(ability, getPlayer(), min, max) : null;
        Integer n = seat.chooseNumber(title, min, max, new BrowserSeat.AmountInfo(host.getView(), getPlayer().getView(), !mandatory,
                xs > 0 ? ChooseAmount.manaCost(ability) : null, xs, most, getPlayer().getManaPool().totalMana()));
        return n == null && mandatory ? Integer.valueOf(min) : n;
    }

    /** "Choose a number" and amounts for a cost (Forge's list of numbers): the number window. */
    @Override
    public int chooseNumber(SpellAbility sa, String title, int min, int max) {
        if (seat == null || restoring() || min >= max) {
            return super.chooseNumber(sa, title, min, max);
        }
        Integer n = seat.chooseNumber(title, min, max, amountInfo(sa));
        return n == null ? min : n;
    }

    /** How many times to pay a keyword's cost (multikicker, replicate…): the number window. */
    @Override
    public int chooseNumberForKeywordCost(SpellAbility sa, forge.game.cost.Cost cost, forge.game.keyword.KeywordInterface keyword, String prompt, int max) {
        if (seat == null || restoring() || max <= 1) {
            return super.chooseNumberForKeywordCost(sa, cost, keyword, prompt, max);
        }
        Integer n = seat.chooseNumber(prompt, 0, max, amountInfo(sa));
        return n == null ? 0 : n;
    }

    private BrowserSeat.AmountInfo amountInfo(SpellAbility sa) {
        Card host = sa == null ? null : sa.getHostCard();
        Player by = sa == null ? null : sa.getActivatingPlayer();
        return new BrowserSeat.AmountInfo(host == null ? null : host.getView(), by == null ? null : by.getView(), false, null, 0, null, 0);
    }

    /**
     * Splitting cards into two piles (Fact or Fiction, cast by someone else): one window with both
     * piles. Other choices of several cards go to Forge's usual question.
     */
    @Override
    public CardCollectionView chooseCardsForEffect(CardCollectionView sourceList, SpellAbility sa, String title, int min, int max,
                                                   boolean isOptional, Map<String, Object> params) {
        if (seat == null || sa == null || sa.getApi() != ApiType.TwoPiles || min != 0 || max != sourceList.size() || sourceList.isEmpty()) {
            return super.chooseCardsForEffect(sourceList, sa, title, min, max, isOptional, params);
        }
        Card host = sa.getHostCard();
        Player caster = sa.getActivatingPlayer();
        Player chooser = pileChooser(sa, caster);
        List<Card> cards = new ArrayList<>();
        sourceList.forEach(cards::add);
        tempShowCards(sourceList);
        try {
            List<CardView> views = new ArrayList<>();
            cards.forEach(c -> views.add(c.getView()));
            String who = chooser == null ? "Someone" : chooser == getPlayer() ? "You" : chooser.getName();
            List<Integer> pile1 = seat.splitPiles(host == null ? "Split into two piles" : host.getName(),
                    "Split these cards into two piles. " + who + (chooser == getPlayer() ? " choose" : " chooses") + " one.",
                    views, host == null ? null : host.getView(), caster == null ? null : caster.getView(), chooser == null ? null : chooser.getView());
            CardCollection out = new CardCollection();
            if (pile1 != null) {
                pile1.forEach(i -> out.add(cards.get(i)));
            }
            return out;
        } finally {
            endTempShowCards();
        }
    }

    /** Who picks a pile (Fact or Fiction: its caster), when it's one player we can tell in advance. */
    private Player pileChooser(SpellAbility sa, Player caster) {
        return onlyPlayer(sa, sa.hasParam("Chooser") ? sa.getParam("Chooser") : sa.getParamOrDefault("Defined", "You"));
    }

    /** The one player {@code def} names for this ability, or null for none or several. */
    private static Player onlyPlayer(SpellAbility sa, String def) {
        try {
            var players = forge.game.ability.AbilityUtils.getDefinedPlayers(sa.getHostCard(), def, sa);
            return players.size() == 1 ? players.get(0) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Choosing one of two piles: one window with both, by the card that made them. */
    @Override
    public boolean chooseCardsPile(SpellAbility sa, CardCollectionView pile1, CardCollectionView pile2, String faceUp) {
        if (seat == null) {
            return super.chooseCardsPile(sa, pile1, pile2, faceUp);
        }
        // Forge's rule for which piles show: "False" both, "One" only pile 2, "True" neither.
        boolean show1 = "False".equals(faceUp);
        boolean show2 = !"True".equals(faceUp);
        Card host = sa == null ? null : sa.getHostCard();
        Player caster = sa == null ? null : sa.getActivatingPlayer();
        if (show1) {
            tempShowCards(pile1);
        }
        if (show2) {
            tempShowCards(pile2);
        }
        try {
            List<CardView> v1 = new ArrayList<>();
            List<CardView> v2 = new ArrayList<>();
            pile1.forEach(c -> v1.add(c.getView()));
            pile2.forEach(c -> v2.add(c.getView()));
            // Who split them, when the card says (Fact or Fiction: an opponent; with one opponent, that one).
            Player splitter = sa == null || !sa.hasParam("Separator") ? caster : onlyPlayer(sa, sa.getParam("Separator"));
            String by = splitter == null ? "The cards were split into two piles." : (splitter == getPlayer() ? "You" : splitter.getName()) + " split the cards into two piles.";
            Boolean first = seat.choosePile(host == null ? "Choose a pile" : host.getName(), by + " Choose one.", v1, v2, show1, show2,
                    host == null ? null : host.getView(), caster == null ? null : caster.getView(), splitter == null ? null : splitter.getView());
            return first == null || first;
        } finally {
            endTempShowCards();
        }
    }

    /**
     * Asks in one window where each of {@code topN} goes: on top of the library (in an order) or
     * {@code away} ("bottom" or "graveyard"). Returns (top, away), top card first; null for an
     * empty pile. Without an answer (the browser left), everything stays on top as it was.
     */
    private ImmutablePair<CardCollection, CardCollection> topOrAway(CardCollection topN, String title, String away) {
        tempShowCards(topN);
        try {
            List<CardView> views = new ArrayList<>();
            topN.forEach(c -> views.add(c.getView()));
            List<List<Integer>> piles = seat.arrangeTop(title, views, away);
            if (piles == null) {
                return ImmutablePair.of(new CardCollection(topN), null);
            }
            CardCollection top = new CardCollection();
            CardCollection rest = new CardCollection();
            piles.get(0).forEach(i -> top.add(topN.get(i)));
            piles.get(1).forEach(i -> rest.add(topN.get(i)));
            return ImmutablePair.of(top.isEmpty() ? null : top, rest.isEmpty() ? null : rest);
        } finally {
            endTempShowCards();
        }
    }

    /**
     * Cards revealed to this player (an opponent's hand, a card someone revealed, a library you
     * searched and found nothing in): a window the player closes, while the game goes on.
     */
    @Override
    protected void reveal(CardCollectionView cards, ZoneType zone, PlayerView owner, String message, boolean addSuffix) {
        if (seat == null) {
            super.reveal(cards, zone, owner, message, addSuffix);
            return;
        }
        getGame().getUndoManager().barrier("Information revealed");
        Localizer loc = Localizer.getInstance();
        String zoneName = zone.getTranslatedName().toLowerCase();
        if (StringUtils.isBlank(message)) {
            message = loc.getMessage("lblLookCardInPlayerZone", "{player's}", zoneName);
        } else if (addSuffix) {
            message += " " + loc.getMessage("lblPlayerZone", "{player's}", zoneName);
        }
        String title = MessageUtil.formatMessage(message, getLocalPlayerView(), owner);
        List<CardView> views = new ArrayList<>();
        cards.forEach(c -> views.add(c.getView()));
        String note = views.isEmpty()
                ? MessageUtil.formatMessage(loc.getMessage("lblThereNoCardInPlayerZone", "{player's}", zoneName), getLocalPlayerView(), owner)
                : null;
        // Reveals made while one stack item resolves (each player revealing the top of their library,
        // say) share a group, so the browser shows them in one window with a section per player.
        String group = null;
        String source = null;
        try {
            if (getGame().getStack().isResolving() && getGame().getStack().peek() != null) {
                group = "s" + getGame().getStack().peek().getId();
                source = getGame().getStack().getResolvingAbility().getHostCard().getTranslatedName();
            }
        } catch (RuntimeException e) {
            group = null; // no grouping: the reveal still shows in its own window
        }
        seat.showCards(title, views, note, owner, zoneName, group, source);
    }
}
