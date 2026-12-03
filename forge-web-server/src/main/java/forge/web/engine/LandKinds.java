package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.game.Game;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardUtil;
import forge.game.spellability.AbilityManaPart;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * What kind of land each land on the battlefield is, so the board can group lands that tap for the
 * same mana:
 * <ul>
 * <li>{@code mana}: the mana it can make, as letters in WUBRGC order ("GU" is written "UG"; "WUBRG"
 * for any color; "" for none). Lands that make what's in your commander's color identity (Command
 * Tower) or what an opponent's land could (Exotic Orchard) say what they can make in this game;</li>
 * <li>{@code utilityLand}: it does more than make mana: an ability you can activate on the
 * battlefield other than a mana ability (Rogue's Passage, fetch lands), a static ability (Reliquary
 * Tower), or a trigger other than entering (Temple of Mystery's scry) or being tapped for mana (City
 * of Brass's damage).</li>
 * </ul>
 * Read it on the game thread, like the rest of the view.
 */
final class LandKinds {
    private LandKinds() {
    }

    private static final String ORDER = "WUBRGC";

    /** Adds the fields above to each land on each battlefield of a view ({@link ViewJson#game}). */
    static void annotate(Game g, ObjectNode view) {
        if (g == null) {
            return;
        }
        for (JsonNode p : view.path("players")) {
            for (JsonNode c : p.path("battlefield")) {
                if (c.path("hidden").asBoolean()) {
                    continue;
                }
                Card card = g.findById(c.path("id").asInt());
                if (card == null || !card.isLand() || card.isFaceDown()) {
                    continue;
                }
                try {
                    ((ObjectNode) c).put("mana", mana(card));
                    if (doesMore(card)) {
                        ((ObjectNode) c).put("utilityLand", true);
                    }
                } catch (RuntimeException e) {
                    // A card script Forge can't read this way: the board just doesn't group it.
                }
            }
        }
    }

    /** The mana {@code card}'s mana abilities can make, in WUBRGC order. */
    static String mana(Card card) {
        Set<Character> out = new LinkedHashSet<>();
        for (SpellAbility sa : card.getManaAbilities()) {
            for (SpellAbility s = sa; s != null; s = s.getSubAbility()) {
                if (s.getApi() == ApiType.ManaReflected) {
                    Set<String> colors = CardUtil.getReflectableManaColors(s);
                    // Nothing to reflect yet (no opponent has a land): it's an "any color" land.
                    for (String col : colors.isEmpty() ? Set.of("W", "U", "B", "R", "G") : colors) {
                        add(out, col);
                    }
                    continue;
                }
                AbilityManaPart mp = s.getManaPart();
                if (mp == null) {
                    continue;
                }
                if (mp.isAnyMana()) {
                    add(out, "W U B R G");
                    continue;
                }
                String produced = mp.isComboMana() ? mp.getComboColors(s) : mp.getOrigProduced();
                if (produced.contains("Chosen")) {
                    String chosen = card.getChosenColor();
                    produced = produced.replace("Chosen", chosen == null || chosen.isEmpty() ? "W U B R G" : forge.card.MagicColor.toShortString(chosen));
                }
                add(out, produced);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (char ch : ORDER.toCharArray()) {
            if (out.contains(ch)) {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static void add(Set<Character> out, String produced) {
        for (String part : produced.split("[\\s,]+")) {
            if (part.matches("\\d+")) {
                if (!part.equals("0")) {
                    out.add('C');
                }
            } else if (part.equalsIgnoreCase("Any")) {
                for (char ch : "WUBRG".toCharArray()) {
                    out.add(ch);
                }
            } else if (part.length() == 1 && ORDER.contains(part)) {
                out.add(part.charAt(0));
            }
        }
    }

    /** Whether {@code card} does more than make mana (see the class comment). */
    static boolean doesMore(Card card) {
        for (SpellAbility sa : card.getNonManaAbilities()) {
            ZoneType zone = sa.getRestrictions().getZone();
            if (sa.isActivatedAbility() && (zone == null || zone == ZoneType.Battlefield)) {
                return true;
            }
        }
        for (StaticAbility st : card.getStaticAbilities()) {
            if (!st.hasParam("Secondary") && !st.hasParam("CharacteristicDefining")) {
                return true;
            }
        }
        for (Trigger t : card.getTriggers()) {
            TriggerType mode = t.getMode();
            boolean self = "Card.Self".equals(t.getParam("ValidCard"));
            boolean enters = mode == TriggerType.ChangesZone && "Battlefield".equals(t.getParam("Destination")) && self;
            boolean tapped = (mode == TriggerType.Taps || mode == TriggerType.TapsForMana) && self;
            if (!enters && !tapped) {
                return true;
            }
        }
        return false;
    }
}
