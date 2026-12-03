package forge.web.engine;

import forge.ai.ComputerUtilMana;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardView;
import forge.game.cost.CostPayment;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.Zone;
import forge.game.zone.ZoneType;

/**
 * Why clicking a card did nothing, in plain words. Forge itself just ignores a click on a card
 * that can't be used, which looks like the site is broken (e.g. clicking a land in your upkeep).
 */
public final class Explain {

    private Explain() {
    }

    /** Why {@code p} can't do anything with {@code card} right now. Read on Forge's UI thread. */
    public static String whyNot(Game g, Player p, Card card, boolean priorityInput) {
        CardView cv = card.getView();
        boolean seen = cv.canBeShownTo(p.getView()) && (!cv.isFaceDown() || cv.canFaceDownBeShownTo(p.getView()));
        String name = seen ? cv.getCurrentState().getOracleName() : "that card";
        PhaseHandler ph = g.getPhaseHandler();
        if (!priorityInput) {
            return "You can't choose " + name + " for this. Follow the prompt on the left, or Cancel.";
        }
        if (ph.getPriorityPlayer() != p) {
            return "You don't have priority right now. Wait until the game stops for you.";
        }
        Zone zone = g.getZoneOf(card);
        ZoneType z = zone == null ? null : zone.getZoneType();
        PhaseType phase = ph.getPhase();
        String step = phase == null ? "this step" : phase.nameForUi;
        boolean myTurn = ph.isPlayerTurn(p);
        boolean stackEmpty = g.getStack().isEmpty();
        if (z == ZoneType.Hand && card.isLand()) {
            if (!myTurn) {
                return "You can only play a land on your own turn. It's " + ph.getPlayerTurn().getName() + "'s turn.";
            }
            if (phase == null || !phase.isMain()) {
                return "You can only play a land in a main phase. It's your " + step + " now: press OK to move on.";
            }
            if (!stackEmpty) {
                return "You can only play a land while the stack is empty.";
            }
            String rule = blockedBy(g, card, p, forge.game.staticability.StaticAbilityMode.CantPlayLand);
            if (rule != null) {
                return "You can't play " + name + ". " + rule;
            }
            if (!p.canPlayLand(card, false, null)) {
                return "You've already played a land this turn.";
            }
            return "You can't play " + name + " right now.";
        }
        if (z == ZoneType.Hand) {
            if (!card.isInstant() && !p.canCastSorcery()) {
                if (!myTurn) {
                    return name + " can only be cast on your own turn (it isn't an instant and has no flash).";
                }
                if (phase == null || !phase.isMain()) {
                    return name + " can only be cast in a main phase. It's your " + step + " now: press OK to move on.";
                }
                if (!stackEmpty) {
                    return name + " can only be cast while the stack is empty.";
                }
            }
            String rule = blockedBy(g, card, p, forge.game.staticability.StaticAbilityMode.CantBeCast);
            return rule != null ? "You can't cast " + name + ". " + rule : "You can't cast " + name + " right now.";
        }
        String rule = z == ZoneType.Battlefield ? null : blockedBy(g, card, p, forge.game.staticability.StaticAbilityMode.CantBeCast);
        if (rule != null) {
            return "You can't cast " + name + ". " + rule;
        }
        if (card.getController() != p && card.getOwner() != p) {
            return "There's nothing you can do with " + name + " right now.";
        }
        if (z == ZoneType.Battlefield) {
            String stop = blockedBy(g, card, p, forge.game.staticability.StaticAbilityMode.CantBeActivated);
            if (stop != null) {
                return "You can't activate " + name + "'s abilities. " + stop;
            }
            return name + " has no ability you can use right now" + (card.isTapped() ? " (it's tapped)." : ".");
        }
        return "There's nothing you can do with " + name + " right now.";
    }

    /**
     * Could {@code p} use {@code c} right now: cast or play it, or activate one of its abilities
     * (not mana abilities), with something to target and the mana and other costs to pay for it?
     * This is the table's "playable" glow.
     */
    public static boolean usableNow(Card c, Player p) {
        for (SpellAbility sa : c.getAllPossibleAbilities(p, true)) {
            if (!sa.isManaAbility() && hasTargets(sa, p) && affordable(sa, p)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Can {@code p} pay for it now: mana from the pool and untapped sources (with cost changes such
     * as commander tax), and its other costs? Call on the game thread.
     */
    public static boolean affordable(SpellAbility sa, Player p) {
        try {
            if (sa.getActivatingPlayer() == null) {
                sa.setActivatingPlayer(p);
            }
            return quietly(() -> CostPayment.canPayAdditionalCosts(sa.getPayCosts(), sa, false, p)
                    && ComputerUtilMana.canPayManaCost(sa, p, 0, false));
        } catch (RuntimeException e) {
            return true; // when in doubt, let Forge decide
        }
    }

    private static final ThreadLocal<Integer> CHECKING = ThreadLocal.withInitial(() -> 0);

    /**
     * Is this thread only working out whether something could be paid for ({@link #affordable})? Forge works a
     * cost out by going through its choices (how many cards to delve), and those mustn't reach the player then.
     */
    static boolean checking() {
        return CHECKING.get() > 0;
    }

    /** Runs a check of what could be paid for, during which the player is asked nothing ({@link #checking}). */
    static boolean quietly(java.util.function.BooleanSupplier check) {
        CHECKING.set(CHECKING.get() + 1);
        try {
            return check.getAsBoolean();
        } finally {
            CHECKING.set(CHECKING.get() - 1);
        }
    }

    /**
     * False when this spell or ability needs a target and nothing can be targeted right now
     * (Forge would let you start it, then quietly give up when you can't pick one).
     */
    public static boolean hasTargets(forge.game.spellability.SpellAbility sa, Player me) {
        try {
            if (sa.getActivatingPlayer() == null) {
                sa.setActivatingPlayer(me);
            }
            // Every step needs something: Decimate's land as much as its artifact.
            return rootHasTargets(sa, me) && AutoTarget.missingStep(sa) == null;
        } catch (RuntimeException e) {
            return true; // when in doubt, let Forge decide
        }
    }

    /**
     * Why casting {@code sa} is refused for want of targets: "Decimate needs a target land, and
     * there's none it can target." Null when it isn't (or when it's only the first step: the
     * table's "Nothing it can target right now." says that).
     */
    public static String missingTarget(SpellAbility sa, Player me) {
        try {
            if (sa.getActivatingPlayer() == null) {
                sa.setActivatingPlayer(me);
            }
            if (!rootHasTargets(sa, me)) {
                return null;
            }
            SpellAbility step = AutoTarget.missingStep(sa);
            if (step == null) {
                return null;
            }
            String role = AutoTarget.role(step);
            String name = sa.getHostCard().getName();
            return role == null ? name + " needs another target, and there's none it can choose."
                    : name + " also needs a target " + role + ", and there's none it can target.";
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean rootHasTargets(forge.game.spellability.SpellAbility sa, Player me) {
        try {
            if (!sa.usesTargeting()) {
                return true;
            }
            forge.game.spellability.TargetRestrictions tr = sa.getTargetRestrictions();
            if (tr == null || tr.getMinTargets(sa.getHostCard(), sa) == 0) {
                return true; // "up to": fine with none
            }
            if (sa.getActivatingPlayer() == null) {
                sa.setActivatingPlayer(me);
            }
            if (!tr.getZone().contains(ZoneType.Stack)) {
                return tr.hasCandidates(sa);
            }
            // Forge's hasCandidates says yes to anything that targets the stack, so Negate would
            // glow with nothing to counter. Look at what's actually on the stack.
            for (forge.game.spellability.SpellAbilityStackInstance si : me.getGame().getStack()) {
                if (sa.canTargetSpellAbility(si.getSpellAbility())) {
                    return true;
                }
            }
            for (forge.game.GameEntity e : tr.getAllCandidates(sa)) {
                if (!(e instanceof Card c) || !c.isInZone(ZoneType.Stack)) {
                    return true; // a player or a card elsewhere it can also target
                }
            }
            return false;
        } catch (RuntimeException e) {
            return true; // when in doubt, let Forge decide
        }
    }

    /**
     * Would this click start only things that need a target when there's none? ({@code ability}:
     * the one picked from the card's menu, else everything the card can do now.)
     */
    public static boolean noTargets(Card card, Player me, Integer ability, String label) {
        java.util.List<SpellAbility> options = new java.util.ArrayList<>();
        for (SpellAbility sa : card.getAllPossibleAbilities(me, true)) {
            if (sa.isManaAbility()) {
                continue;
            }
            if (ability == null || sa.getId() == ability || (label != null && label.equals(sa.getView().getDescription()))) {
                options.add(sa);
            }
        }
        return !options.isEmpty() && options.stream().noneMatch(sa -> hasTargets(sa, me));
    }

    /**
     * What to say when a click is refused for want of targets ({@link #noTargets}): which target is
     * missing when it's a later one ("Decimate also needs a target land…"), else that there's nothing.
     */
    public static String noTargetsReason(Card card, Player me, Integer ability, String label) {
        for (SpellAbility sa : card.getAllPossibleAbilities(me, true)) {
            if (sa.isManaAbility() || !(ability == null || sa.getId() == ability || (label != null && label.equals(sa.getView().getDescription())))) {
                continue;
            }
            String why = missingTarget(sa, me);
            if (why != null) {
                return why;
            }
        }
        return "Nothing it can target right now.";
    }

    /**
     * The spell or ability a targeting prompt is choosing targets for (Forge keeps it private on
     * {@link forge.gamemodes.match.input.InputSelectTargets}), or null for any other prompt.
     */
    public static SpellAbility targeting(Object input) {
        if (!(input instanceof forge.gamemodes.match.input.InputSelectTargets)) {
            return null;
        }
        try {
            java.lang.reflect.Field f = forge.gamemodes.match.input.InputSelectTargets.class.getDeclaredField("sa");
            f.setAccessible(true);
            return (SpellAbility) f.get(input);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Why {@code sa} can't target {@code target}, naming the rule: "Grizzly Bears has protection
     * from red (from Gods Willing), so Lightning Bolt can't target it." Null when it can, or when
     * there's nothing better to say than Forge's prompt. Read on Forge's UI thread.
     */
    public static String whyNotTarget(SpellAbility sa, forge.game.GameEntity target, Player me) {
        if (sa == null || target == null) {
            return null;
        }
        try {
            Card host = sa.getHostCard();
            String spell = host == null ? "That" : host.getName();
            boolean you = target == me;
            String who;
            if (target instanceof Card c) {
                who = shownName(c, me);
            } else if (target instanceof Player pl) {
                who = you ? "You" : pl.getName();
            } else {
                return null;
            }
            String it = you ? "you" : "it";
            forge.game.staticability.StaticAbility st =
                    forge.game.staticability.StaticAbilityCantTarget.cantTarget(target, sa);
            if (st != null) {
                forge.game.keyword.KeywordInterface ki = st.getKeyword();
                if (ki != null) {
                    String kw = Gained.title(ki.getTitle());
                    kw = kw.isEmpty() ? kw : Character.toLowerCase(kw.charAt(0)) + kw.substring(1);
                    Card from = grantedBy(target, ki);
                    String fromText = from == null || from == target || from.getName().isBlank() ? "" : " (from " + from.getName() + ")";
                    return who + (you ? " have " : " has ") + kw + fromText + ", so " + spell + " can't target " + it + ".";
                }
                return spell + " can't target " + (you ? "you" : who) + ". " + ruleText(st);
            }
            if (target instanceof Card c && c.isPhasedOut()) {
                return who + " is phased out, so nothing can target it.";
            }
            if (!sa.canTarget(target)) {
                return spell + " can't target " + (you ? "you" : who) + ".";
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    /**
     * Another card's rule that stops {@code p} casting {@code card} ({@code CantBeCast}: "Each
     * opponent can't cast noncreature spells with mana value 4 or greater"), activating its
     * abilities ({@code CantBeActivated}: Pithing Needle) or playing it as a land ({@code
     * CantPlayLand}), as "Archon of Emeria: <its rule>"; null when nothing does.
     */
    static String blockedBy(Game g, Card card, Player p, forge.game.staticability.StaticAbilityMode mode) {
        try {
            java.util.List<Card> all = new java.util.ArrayList<>(g.getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES));
            all.add(card);
            // Playing a land isn't one of the card's own abilities; its rules only look at the card.
            Iterable<SpellAbility> abilities = mode == forge.game.staticability.StaticAbilityMode.CantPlayLand
                    ? java.util.Collections.singletonList(null) : card.getSpellAbilities();
            for (SpellAbility sa : abilities) {
                boolean fits = sa == null || switch (mode) {
                    case CantBeCast -> sa.isSpell();
                    case CantBeActivated -> sa.isActivatedAbility() && !sa.isManaAbility();
                    default -> false;
                };
                if (!fits) {
                    continue;
                }
                if (sa != null && sa.getActivatingPlayer() == null) {
                    sa.setActivatingPlayer(p);
                }
                if (mode == forge.game.staticability.StaticAbilityMode.CantBeCast) {
                    card.setCastSA(sa);   // as Forge's own check does: some rules look at how it's cast
                }
                for (Card ca : all) {
                    for (forge.game.staticability.StaticAbility st : ca.getStaticAbilities()) {
                        if (!st.checkConditions(mode)) {
                            continue;
                        }
                        boolean stops = switch (mode) {
                            case CantBeCast -> forge.game.staticability.StaticAbilityCantBeCast.applyCantBeCastAbility(st, sa, card, p);
                            case CantBeActivated -> forge.game.staticability.StaticAbilityCantBeCast.applyCantBeActivatedAbility(st, sa, card, p);
                            default -> forge.game.staticability.StaticAbilityCantBeCast.applyCantPlayLandAbility(st, card, p);
                        };
                        if (stops) {
                            return ruleText(st);
                        }
                    }
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    /** A static ability as its card says it: "Archon of Emeria: Each opponent can't cast more than one spell each turn." */
    private static String ruleText(forge.game.staticability.StaticAbility st) {
        Card host = st.getHostCard();
        if (host != null && host.getEffectSource() != null) {
            host = host.getEffectSource();
        }
        String text = st.toString();
        text = text == null ? "" : text.trim();
        String by = host == null || host.getName().isBlank() ? "" : host.getName();
        if (text.isEmpty()) {
            return by.isEmpty() ? "Another card's rule stops it." : by + " stops it.";
        }
        return by.isEmpty() ? text : by + ": " + text;
    }

    /** The card that gave {@code target} this keyword, when another card did (Gods Willing, Leyline of Sanctity). */
    private static Card grantedBy(forge.game.GameEntity target, forge.game.keyword.KeywordInterface ki) {
        if (ki.getStatic() != null) {
            return Gained.source(null, ki.getStatic(), null, java.util.Map.of());
        }
        if (target instanceof Card c) {
            for (var cell : c.getChangedCardKeywords().cellSet()) {
                var kws = cell.getValue().getKeywords();
                if (kws != null && kws.stream().anyMatch(k -> k == ki)) {
                    return Gained.source(c, null, cell.getColumnKey(), Gained.staticHosts(c.getGame()));
                }
            }
        }
        if (target instanceof Player pl) {
            // A player's keywords from other cards (Leyline of Sanctity) sit on its keyword card, by the static's id.
            for (var cell : pl.getKeywordCard().getChangedCardTraits().cellSet()) {
                if (cell.getValue() instanceof forge.game.keyword.KeywordsChange kc && kc.getKeywords() != null
                        && kc.getKeywords().stream().anyMatch(k -> k == ki)) {
                    return Gained.source(null, null, cell.getColumnKey(), Gained.staticHosts(pl.getGame()));
                }
            }
        }
        return null;
    }

    /** A card's name as {@code p} may see it ("that card" when it's hidden or face down to them). */
    private static String shownName(Card card, Player p) {
        CardView cv = card.getView();
        boolean seen = cv.canBeShownTo(p.getView()) && (!cv.isFaceDown() || cv.canFaceDownBeShownTo(p.getView()));
        return seen ? cv.getCurrentState().getOracleName() : "That card";
    }
}
