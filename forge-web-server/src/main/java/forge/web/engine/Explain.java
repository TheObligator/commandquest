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
            return "You can't cast " + name + " right now.";
        }
        if (card.getController() != p && card.getOwner() != p) {
            return "There's nothing you can do with " + name + " right now.";
        }
        if (z == ZoneType.Battlefield) {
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
            return CostPayment.canPayAdditionalCosts(sa.getPayCosts(), sa, false, p)
                    && ComputerUtilMana.canPayManaCost(sa, p, 0, false);
        } catch (RuntimeException e) {
            return true; // when in doubt, let Forge decide
        }
    }

    /**
     * False when this spell or ability needs a target and nothing can be targeted right now
     * (Forge would let you start it, then quietly give up when you can't pick one).
     */
    public static boolean hasTargets(forge.game.spellability.SpellAbility sa, Player me) {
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
}
