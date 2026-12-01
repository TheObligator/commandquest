package forge.web.engine;

import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Warns before you cast a spell that a permanent will counter as soon as it's cast, with no way
 * around it: Chalice of the Void with as many charge counters as the spell's mana value, Lunar
 * Force, Nether Void-style "counter that spell" triggers. Triggers you could get past (counter it
 * unless its controller pays, "you may", ones that depend on how the spell is paid for) don't warn,
 * and neither do spells that can't be countered.
 */
public final class CounterWarning {

    private CounterWarning() {
    }

    /**
     * What would counter this click's spell, as "Chalice of the Void will counter Lightning Bolt: …",
     * or null. {@code ability}/{@code label}: the one picked from the card's menu, else everything
     * it can do now (it only warns when every spell the click could start is countered). Read on
     * Forge's UI thread.
     */
    public static String check(Card card, Player me, Integer ability, String label) {
        try {
            List<SpellAbility> spells = new ArrayList<>();
            boolean other = false;
            for (SpellAbility sa : card.getAllPossibleAbilities(me, true)) {
                if (sa.isManaAbility()) {
                    continue;
                }
                if (ability != null && sa.getId() != ability && (label == null || !label.equals(sa.getView().getDescription()))) {
                    continue;
                }
                if (sa.isSpell()) {
                    spells.add(sa);
                } else {
                    other = true;   // a land or an ability: no cast trigger
                }
            }
            if (spells.isEmpty() || other) {
                return null;
            }
            String first = null;
            for (SpellAbility sa : spells) {
                String why = counteredBy(card, sa, me);
                if (why == null) {
                    return null;
                }
                if (first == null) {
                    first = why;
                }
            }
            return first;
        } catch (RuntimeException e) {
            return null;   // when in doubt, don't get in the way
        }
    }

    /** The permanent that counters {@code spell} the moment it's cast, as a message; null when none will. */
    static String counteredBy(Card card, SpellAbility spell, Player me) {
        // Its mana value isn't known until X is chosen.
        if (card.getManaCost().countX() > 0) {
            return null;
        }
        if (spell.getActivatingPlayer() == null) {
            spell.setActivatingPlayer(me);
        }
        Game g = me.getGame();
        Map<AbilityKey, Object> run = AbilityKey.mapFromCard(card);
        run.put(AbilityKey.Activator, me);
        run.put(AbilityKey.SpellAbility, spell);
        List<Card> sources = new ArrayList<>(g.getCardsIn(ZoneType.Battlefield));
        sources.addAll(g.getCardsIn(ZoneType.Command));
        for (Card host : sources) {
            for (Trigger t : host.getTriggers()) {
                if (t.getMode() != TriggerType.SpellCast || !surelyCounters(t) || !t.zonesCheck(g.getZoneOf(host))) {
                    continue;
                }
                if (!t.requirementsCheck(g) || !t.performTest(run)) {
                    continue;
                }
                SpellAbility counter = t.ensureAbility();
                if (!counterable(card, spell, counter)) {
                    return null;   // it can't be countered, by this or anything
                }
                String rule = t.toString();
                rule = rule == null ? "" : rule.trim();
                String counters = countersBehind(host, t);
                String head = counters != null
                        ? host.getName() + " has " + counters + ", so it will counter " + card.getName() + " (mana value " + card.getCMC() + ")"
                        : host.getName() + " will counter " + card.getName();
                return head + " as soon as you cast it." + (rule.isEmpty() ? "" : " " + host.getName() + ": " + rule);
            }
        }
        return null;
    }

    /**
     * The counters on the permanent that pick which spells it counters, as "1 charge counter": for
     * a trigger whose mana value check reads them (Chalice of the Void's "mana value equal to the
     * number of charge counters"). Null for any other trigger.
     */
    static String countersBehind(Card host, Trigger t) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("cmc(?:EQ|LE|GE|LT|GT|NE)([A-Za-z]\\w*)")
                .matcher(t.getParamOrDefault("ValidCard", ""));
        while (m.find()) {
            String svar = host.getSVar(m.group(1));
            if (svar != null && svar.startsWith("Count$CardCounters.")) {
                String type = svar.substring("Count$CardCounters.".length());
                int n = host.getCounters(forge.game.card.CounterType.getType(type));
                String name = type.toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
                return n + " " + name + " counter" + (n == 1 ? "" : "s");
            }
        }
        return null;
    }

    /**
     * A cast trigger that counters the spell outright: its effect is a plain Counter of the spell
     * that was cast, with no "unless", no "you may", and nothing about how it was paid for.
     */
    private static boolean surelyCounters(Trigger t) {
        for (String p : List.of("OptionalDecider", "ValidSA", "NoColoredMana", "TargetsValid", "ActivatorThisTurnCast",
                "ActivatorThisTurnCastEach", "CheckSVar", "IsPresent")) {
            if (t.hasParam(p)) {
                return false;
            }
        }
        SpellAbility sa = t.ensureAbility();
        if (sa == null || sa.getApi() != ApiType.Counter || sa.usesTargeting()) {
            return false;
        }
        if (sa.hasParam("UnlessCost") || sa.hasParam("OptionalDecider")) {
            return false;
        }
        for (String p : sa.getMapParams().keySet()) {
            if (p.startsWith("Condition")) {
                return false;
            }
        }
        String defined = sa.getParamOrDefault("Defined", "");
        return defined.startsWith("Triggered");
    }

    /**
     * Can this counter it? Forge's own check, plus the card's own "This spell can't be countered"
     * (Carnage Tyrant), which only applies once it's on the stack.
     */
    private static boolean counterable(Card card, SpellAbility spell, SpellAbility counter) {
        if (counter != null && !spell.isCounterableBy(counter)) {
            return false;
        }
        for (ReplacementEffect re : card.getReplacementEffects()) {
            if (re.getMode() == ReplacementType.Counter && "CantHappen".equals(re.getParam("Layer"))
                    && re.getParamOrDefault("ValidCard", "").startsWith("Card.Self")) {
                return false;
            }
        }
        return true;
    }
}
