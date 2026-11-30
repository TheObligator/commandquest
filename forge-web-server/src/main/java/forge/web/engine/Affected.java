package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementType;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityMode;
import forge.game.zone.ZoneType;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * What other cards' rules do to a permanent, which Forge keeps on those other cards: Pacifism's
 * "Enchanted creature can't attack or block", Moat's "Creatures without flying can't attack",
 * Falter's "Creatures without flying can't block this turn", Claustrophobia's "doesn't untap".
 * What a permanent gains (keywords, abilities) is {@link Gained}; this is the rest, the rules
 * that restrict it.
 *
 * <p>Adds {@code affected} to each battlefield card of a view whose face its viewer can see: a list
 * of {@code text} (the rule as its card words it), {@code source} (that card's name; for a spell's
 * lasting effect, the spell's) and {@code sourceId}. Read it on the game thread.
 */
final class Affected {
    private Affected() {
    }

    /** The static ability modes that restrict a permanent, and the parameters naming which ones. */
    private static final Map<StaticAbilityMode, String[]> MODES = new EnumMap<>(StaticAbilityMode.class);

    static {
        String[] card = {"ValidCard"};
        for (StaticAbilityMode m : new StaticAbilityMode[] {
                StaticAbilityMode.CantAttack, StaticAbilityMode.CantBlock, StaticAbilityMode.CantAttackUnless,
                StaticAbilityMode.CantBlockUnless, StaticAbilityMode.CantBeActivated, StaticAbilityMode.CantSacrifice,
                StaticAbilityMode.CantGainControl, StaticAbilityMode.CantPutCounter, StaticAbilityMode.CantRegenerate,
                StaticAbilityMode.CantTransform, StaticAbilityMode.CantCrew, StaticAbilityMode.CantExile,
                StaticAbilityMode.CantPhaseOut, StaticAbilityMode.CantPhaseIn, StaticAbilityMode.CantAttach,
                StaticAbilityMode.AssignNoCombatDamage, StaticAbilityMode.CombatDamageToughness,
                StaticAbilityMode.MinMaxBlocker}) {
            MODES.put(m, card);
        }
        MODES.put(StaticAbilityMode.CantBlockBy, new String[] {"ValidAttacker"});
        MODES.put(StaticAbilityMode.MustAttack, new String[] {"ValidCreature"});
        MODES.put(StaticAbilityMode.MustBlock, new String[] {"ValidCreature"});
        MODES.put(StaticAbilityMode.CantTarget, new String[] {"ValidCard"});
    }

    /** One rule in play and which permanents it applies to. */
    private record Rule(Card host, String text, Predicate<Card> applies) {
    }

    static void annotate(Game g, ObjectNode view, ObjectMapper json) {
        if (g == null) {
            return;
        }
        List<Rule> rules = null;
        for (JsonNode p : view.path("players")) {
            for (JsonNode c : p.path("battlefield")) {
                if (c.path("hidden").asBoolean()) {
                    continue;
                }
                Card card = g.findById(c.path("id").asInt());
                if (card == null || !card.isInPlay()) {
                    continue;
                }
                if (rules == null) {
                    rules = rules(g);
                }
                ArrayNode list = of(card, rules, json);
                if (!list.isEmpty()) {
                    ((ObjectNode) c).set("affected", list);
                }
            }
        }
    }

    static ArrayNode of(Card card, List<Rule> rules, ObjectMapper json) {
        ArrayNode out = json.createArrayNode();
        Set<String> seen = new LinkedHashSet<>();
        for (Rule r : rules) {
            if (r.host == card || !applies(r, card)) {
                continue;   // a card's own rules are printed on it
            }
            Card from = r.host.isImmutable() && r.host.getEffectSource() != null ? r.host.getEffectSource() : r.host;
            if (from == card || !seen.add(r.text + "\u0000" + from.getId())) {
                continue;
            }
            out.addObject().put("text", r.text).put("source", from.getName()).put("sourceId", from.getId());
        }
        return out;
    }

    private static boolean applies(Rule r, Card card) {
        try {
            return r.applies.test(card);
        } catch (RuntimeException e) {
            return false;   // a rule Forge can't check against this card isn't shown
        }
    }

    /** The rules in play now that restrict permanents. */
    static List<Rule> rules(Game g) {
        List<Rule> out = new ArrayList<>();
        for (Card host : g.getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES)) {
            for (StaticAbility st : host.getStaticAbilities()) {
                String text = text(st);
                if (text == null) {
                    continue;
                }
                if (st.checkMode(StaticAbilityMode.Continuous)) {
                    // "Creatures without flying can't block this turn" (Falter): a hidden keyword it
                    // gives. Shown on the ones that have it.
                    if (!st.hasParam("AddHiddenKeyword") || !st.checkConditions(StaticAbilityMode.Continuous)) {
                        continue;
                    }
                    String[] kws = st.getParam("AddHiddenKeyword").split(" & ");
                    // An aura's or equipment's rule also says what else it gives (Indrik Umbra's
                    // +4/+4 and first strike, shown elsewhere): just the restriction, then.
                    String defined = st.getParam("AffectedDefined");
                    String affected = st.getParamOrDefault("Affected", "") + " " + (defined == null ? "" : defined);
                    String said = ATTACHED.matcher(affected).find() ? hiddenText(kws) : text;
                    out.add(new Rule(host, said, c -> (defined == null || AbilityUtils.getDefinedCards(host, defined, st).contains(c))
                            && st.matchesValidParam("Affected", c) && hasHidden(c, kws)));
                    continue;
                }
                for (var e : MODES.entrySet()) {
                    if (!st.checkConditions(e.getKey())) {
                        continue;
                    }
                    String[] params = e.getValue();
                    out.add(new Rule(host, text, c -> {
                        // "Creatures can't attack you unless…" (Propaganda) isn't about your own creatures.
                        if ("You".equals(st.getParam("Target")) && c.getController() == st.getHostCard().getController()) {
                            return false;
                        }
                        for (String p : params) {
                            if (st.hasParam(p) && st.matchesValidParam(p, c)) {
                                return true;
                            }
                        }
                        return false;
                    }));
                    break;
                }
            }
            // "Enchanted creature doesn't untap during its controller's untap step" (Claustrophobia).
            for (ReplacementEffect re : host.getReplacementEffects()) {
                if (re.getMode() != ReplacementType.Untap || !re.hasParam("ValidCard") || re.isSuppressed()) {
                    continue;
                }
                if (!re.zonesCheck(g.getZoneOf(host)) || !re.requirementsCheck(g)) {
                    continue;
                }
                String text = blankToNull(re.getDescription());
                if (text != null) {
                    out.add(new Rule(host, text, c -> re.matchesValidParam("ValidCard", c)));
                }
            }
        }
        return out;
    }

    private static final java.util.regex.Pattern ATTACHED = java.util.regex.Pattern.compile("Enchanted|Equipped|Attached|Fortified");

    /** "CARDNAME can't block." as the permanent's own rule: "This creature can't block." ("…block it do so"). */
    private static String hiddenText(String[] keywords) {
        List<String> out = new ArrayList<>();
        for (String k : keywords) {
            String t = k.trim();
            out.add(t.startsWith("CARDNAME") ? "This creature" + t.substring(8) : t.replace("CARDNAME", "it"));
        }
        return String.join(" ", out);
    }

    private static boolean hasHidden(Card c, String[] keywords) {
        for (String have : c.getHiddenExtrinsicKeywords()) {
            for (String k : keywords) {
                if (have.equals(k.trim())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String text(StaticAbility st) {
        try {
            return blankToNull(st.toString());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
