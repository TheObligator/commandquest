package forge.web.engine;

import forge.game.Game;
import forge.game.GameEntity;
import forge.game.GameObject;
import forge.game.card.Card;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.spellability.TargetRestrictions;
import forge.game.zone.ZoneType;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Targets that can only be chosen one way are chosen for you. When a spell or ability needs
 * targets and there are exactly as many legal ones as it needs (the only creature for "target
 * creature", the only spell for Negate), there's nothing to ask, so they're picked and casting goes
 * on to the cost. Forge only does this for triggered abilities, and for a lone opponent.
 * <p>
 * Also: what each targeting step of a spell is for ({@link #role}, "artifact" for Decimate's first
 * target), and whether every step has something to target ({@link #missingStep}).
 */
public final class AutoTarget {

    private AutoTarget() {
    }

    /**
     * The targets {@code sa} has to take, when the rules leave only one way to choose them; null when
     * the player has a choice to make (or it's a case we don't decide for them: random targets,
     * dividing an amount among several, targets that must relate to each other).
     */
    public static List<GameObject> forced(SpellAbility sa) {
        try {
            if (sa == null || !sa.usesTargeting() || !sa.getTargets().isEmpty() || sa.getActivatingPlayer() == null) {
                return null;
            }
            TargetRestrictions tgt = sa.getTargetRestrictions();
            if (tgt == null || tgt.isRandomTarget() || sa.hasParam("DividedUpTo")) {
                return null;
            }
            int min = sa.getMinTargets();
            if (min < 1 || sa.getMaxTargets() < min) {
                return null;   // "up to": choosing none is a choice too
            }
            List<GameObject> found = new ArrayList<>();
            List<ZoneType> zones = tgt.getZone();
            Game g = sa.getHostCard().getGame();
            if (zones.contains(ZoneType.Stack)) {
                if (zones.size() > 1) {
                    return null;   // a spell or a permanent: Forge offers spells two ways, not worth guessing
                }
                for (SpellAbilityStackInstance si : g.getStack()) {
                    if (sa.canTargetSpellAbility(si.getSpellAbility())) {
                        found.add(si.getSpellAbility());
                    }
                }
            } else {
                for (GameEntity e : tgt.getAllCandidates(sa)) {
                    if (e instanceof Card c && c.isInZone(ZoneType.Stack)) {
                        return null;
                    }
                    found.add(e);
                }
            }
            if (found.size() != min) {
                return null;
            }
            if (min > 1 && (related(sa, tgt) || sa.isDividedAsYouChoose())) {
                return null;   // several that must fit together, or an amount to split: let them see it
            }
            return found;
        } catch (RuntimeException e) {
            return null;   // when in doubt, ask
        }
    }

    /**
     * "Up to" targets worth suggesting, which start chosen for you to confirm or change (null when
     * there's nothing to suggest):
     * <ul>
     *   <li>Your own: the legal choices all fit and are all yours, and the ability helps what it
     *       targets (Picard's +1/+1 counter on your one other creature).</li>
     *   <li>An opponent's: the ability can only target opponents' things and the choices all fit
     *       (the one creature an opponent controls).</li>
     *   <li>One from each opponent: each opponent with exactly one choice has it chosen.</li>
     * </ul>
     * Cards only: a player could be picked too, so that's theirs to decide.
     */
    public static List<Card> suggested(SpellAbility sa, forge.game.player.Player me) {
        try {
            if (sa == null || me == null || !sa.usesTargeting() || !sa.getTargets().isEmpty() || sa.getActivatingPlayer() == null) {
                return null;
            }
            TargetRestrictions tgt = sa.getTargetRestrictions();
            if (tgt == null || tgt.isRandomTarget() || sa.isDividedAsYouChoose() || tgt.getZone().contains(ZoneType.Stack)) {
                return null;
            }
            int max = sa.getMaxTargets();
            if (sa.getMinTargets() != 0 || max < 1) {
                return null;
            }
            List<Card> found = new ArrayList<>();
            for (GameEntity e : tgt.getAllCandidates(sa)) {
                if (!(e instanceof Card c)) {
                    return null;
                }
                found.add(c);
            }
            if (found.isEmpty()) {
                return null;
            }
            boolean allMine = found.stream().allMatch(c -> holder(c) == me);
            if (allMine) {
                return helps(sa) && found.size() <= max && (found.size() == 1 || !related(sa, tgt)) ? found : null;
            }
            if (!opponentsOnly(sa) || found.stream().anyMatch(c -> holder(c) == me)) {
                return null;
            }
            if (tgt.isForEachPlayer() || tgt.isDifferentControllers()) {
                // One from each opponent: the ones that are their controller's only choice.
                java.util.Map<forge.game.player.Player, List<Card>> byPlayer = new java.util.LinkedHashMap<>();
                for (Card c : found) {
                    byPlayer.computeIfAbsent(holder(c), k -> new ArrayList<>()).add(c);
                }
                List<Card> picks = new ArrayList<>();
                for (List<Card> theirs : byPlayer.values()) {
                    if (theirs.size() == 1) {
                        picks.add(theirs.get(0));
                    }
                }
                return picks.isEmpty() || picks.size() > max ? null : picks;
            }
            return found.size() <= max && (found.size() == 1 || !related(sa, tgt)) ? found : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Whose it is for targeting: the controller on the battlefield, else the owner (a graveyard card). */
    private static forge.game.player.Player holder(Card c) {
        return c.isInZone(ZoneType.Battlefield) ? c.getController() : c.getOwner();
    }

    private static final Pattern OPPONENTS = Pattern.compile("(?i).*(OppCtrl|OppOwn|ControlledBy (Player\\.)?Opponent|OwnedBy (Player\\.)?Opponent).*");

    /** Can it only target opponents' things? ("Creature.OppCtrl", "Card.OppOwn"…, every kind it lists.) */
    static boolean opponentsOnly(SpellAbility sa) {
        String valid = sa.getParamOrDefault("ValidTgts", "");
        if (valid.isBlank()) {
            return false;
        }
        for (String v : valid.split(",")) {
            if (!OPPONENTS.matcher(v.trim()).matches()) {
                return false;
            }
        }
        return true;
    }

    /** Does this ability do good to what it targets? (A short list: counters, pumps, untapping, protection, regrowth.) */
    static boolean helps(SpellAbility sa) {
        if (sa.hasParam("IsCurse") || sa.getApi() == null) {
            return false;
        }
        switch (sa.getApi()) {
            case PutCounter:
                String type = sa.getParamOrDefault("CounterType", "");
                if (type.isEmpty() || type.contains(",") || type.matches("M\\d+M\\d+")) {
                    return false;   // a choice of counters, or -1/-1 and the like
                }
                return forge.game.card.CounterType.getType(type).getAiCategory() != forge.game.card.CounterAiCategory.Negative;
            case Pump:
                return !sa.getParamOrDefault("NumAtt", "").startsWith("-") && !sa.getParamOrDefault("NumDef", "").startsWith("-");
            case Untap:
            case Regenerate:
            case Protection:
            case PreventDamage:
                return true;
            case ChangeZone:
                String from = sa.getParamOrDefault("Origin", "");
                String to = sa.getParamOrDefault("Destination", "");
                return from.equals("Graveyard") && (to.equals("Hand") || to.equals("Battlefield"));
            default:
                return false;
        }
    }

    /**
     * Proliferate's good picks for {@code me}: you and your permanents whose counters are all good,
     * and opponents and their permanents whose counters are all bad (poison, -1/-1…).
     */
    public static <T extends GameEntity> List<T> goodToProliferate(Iterable<T> options, forge.game.player.Player me) {
        List<T> good = new ArrayList<>();
        for (T e : options) {
            try {
                boolean mine = e instanceof forge.game.player.Player p ? p == me : e instanceof Card c && c.getController() == me;
                Card host = e instanceof Card c ? c : null;
                boolean any = false;
                boolean ok = true;
                for (forge.game.card.CounterType ct : e.getCounters().elementSet()) {
                    if (e.getCounters().count(ct) <= 0) {
                        continue;
                    }
                    any = true;
                    boolean bad = badCounter(ct, host);
                    if (mine == bad) {
                        ok = false;
                        break;
                    }
                }
                if (any && ok) {
                    good.add(e);
                }
            } catch (RuntimeException ex) {
                // leave it for the player
            }
        }
        return good;
    }

    private static boolean badCounter(forge.game.card.CounterType ct, Card host) {
        if (ct.is(forge.game.card.CounterEnumType.POISON)) {
            return true;
        }
        if (host != null) {
            return forge.ai.ComputerUtil.isNegativeCounter(ct, host);
        }
        return ct.getAiCategory() == forge.game.card.CounterAiCategory.Negative;
    }

    /** Targets that must relate to each other (different controllers, same creature type, a total mana value…). */
    private static boolean related(SpellAbility sa, TargetRestrictions tgt) {
        return tgt.isUniqueTargets() || tgt.isDifferentControllers() || tgt.isSameController() || tgt.isForEachPlayer()
                || tgt.isWithSameCreatureType() || tgt.isWithoutSameCreatureType() || tgt.isWithSameCardType()
                || tgt.isDifferentCMC() || tgt.isDifferentNames() || tgt.isEqualToughness()
                || sa.hasParam("MaxTotalTargetCMC") || sa.hasParam("MaxTotalTargetPower");
    }

    /** Chooses {@code targets} for {@code sa} (from {@link #forced}), with the whole amount on a lone divided target. */
    public static void choose(SpellAbility sa, List<GameObject> targets) {
        for (GameObject t : targets) {
            sa.getTargets().add(t);
        }
        if (sa.isDividedAsYouChoose() && targets.size() == 1 && sa.getStillToDivide() > 0 && targets.get(0) instanceof GameEntity e) {
            sa.addDividedAllocation(e, sa.getStillToDivide());
        }
    }

    private static final Pattern PROMPT_LEAD = Pattern.compile(
            "^(?:select|choose|pick)\\s+(?:up to (?:one|two|three|four|five|\\w+|\\d+)\\s+)?(?:an?\\s+)?(?:another\\s+)?(?:other\\s+)?(?:targets?\\s+)?",
            Pattern.CASE_INSENSITIVE);

    /**
     * What a targeting step is for, from Forge's prompt: "artifact" for "Select target artifact",
     * "creature an opponent controls" for "Select target creature an opponent controls". Null when
     * there's nothing useful ("Select any target", or no targeting).
     */
    public static String role(SpellAbility step) {
        if (step == null || !step.usesTargeting() || step.getTargetRestrictions() == null) {
            return null;
        }
        String prompt = step.getTargetRestrictions().getVTSelection();
        if (prompt == null || prompt.isBlank()) {
            return null;
        }
        String r = PROMPT_LEAD.matcher(prompt.trim()).replaceFirst("").trim();
        r = r.replaceAll("[.:]+$", "").replaceFirst("(?i)^(?:another|other)\\s+", "").trim();
        if (r.isEmpty() || r.toLowerCase(Locale.ROOT).equals("any target") || r.toLowerCase(Locale.ROOT).startsWith("any ")) {
            return null;
        }
        return r.substring(0, 1).toLowerCase(Locale.ROOT) + r.substring(1);
    }

    /** How many steps of {@code sa}'s chain (root first) choose targets. */
    public static int targetingSteps(SpellAbility sa) {
        int n = 0;
        for (SpellAbility step = sa == null ? null : sa.getRootAbility(); step != null; step = step.getSubAbility()) {
            if (step.usesTargeting()) {
                n++;
            }
        }
        return n;
    }

    /**
     * The first targeting step after the first one of {@code sa}'s chain that has nothing it can
     * target ("target land" with no land out), or null when each has something. Decimate needs all
     * four; Forge lets you choose three and then quietly gives up. Steps whose targets depend on an
     * earlier step's ("a creature that player controls") aren't judged here.
     */
    public static SpellAbility missingStep(SpellAbility sa) {
        for (SpellAbility step = sa.getSubAbility(); step != null; step = step.getSubAbility()) {
            if (!step.usesTargeting() || dependsOnEarlier(step)) {
                continue;
            }
            TargetRestrictions tr = step.getTargetRestrictions();
            if (tr == null || tr.getMinTargets(step.getHostCard(), step) == 0 || tr.getZone().contains(ZoneType.Stack)) {
                continue;
            }
            if (step.getActivatingPlayer() == null) {
                step.setActivatingPlayer(sa.getActivatingPlayer());
            }
            if (!tr.hasCandidates(step)) {
                return step;
            }
        }
        return null;
    }

    private static boolean dependsOnEarlier(SpellAbility step) {
        String valid = step.getParamOrDefault("ValidTgts", "");
        return valid.contains("Target") || valid.contains("Parent") || valid.contains("Remembered") || valid.contains("Chosen")
                || step.hasParam("TargetsWithDefinedController") || step.hasParam("TargetingPlayer")
                || step.hasParam("TargetsWithSharedCardType") || step.hasParam("TargetsWithRelatedProperty")
                || step.hasParam("TargetsWithSameController") || step.hasParam("TargetsWithDifferentControllers")
                || step.hasParam("TargetMin") && step.getParam("TargetMin").matches(".*[A-Za-z].*");
    }
}
