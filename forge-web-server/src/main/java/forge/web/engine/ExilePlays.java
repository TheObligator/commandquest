package forge.web.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardPlayOption;
import forge.game.player.Player;
import forge.game.staticability.StaticAbility;
import forge.game.zone.ZoneType;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.tinylog.Logger;

/**
 * Exiled cards a player may play (impulse draw, Light Up the Stage, Gonti, cascade-like "you may
 * cast it this turn"), whoever owns them, for the table's "From exile" window. Listed whether or not
 * the player has priority or can afford them; the "playable" glow says which can be used right now.
 * A land is left out when the permission only lets you cast spells.
 */
final class ExilePlays {
    private ExilePlays() {
    }

    /** "Until the end of your next turn, you may play…" → "Until the end of your next turn". */
    private static final Pattern UNTIL = Pattern.compile("^\\s*(until [^,.]+|for as long as [^,.]+|during [^,.]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern THIS_TURN = Pattern.compile("\\bthis turn\\b", Pattern.CASE_INSENSITIVE);

    /** [{id, until?, soon?, from?}] for {@code p}. Call on the game thread. */
    static ArrayNode list(ObjectMapper json, Game g, Player p) {
        ArrayNode out = json.createArrayNode();
        if (g == null || p == null) {
            return out;
        }
        try {
            for (Card c : g.getCardsIn(ZoneType.Exile)) {
                CardPlayOption o = usable(c, p);
                if (o == null) {
                    continue;
                }
                ObjectNode e = out.addObject();
                e.put("id", c.getId());
                String until = until(o.getAbility());
                if (until != null) {
                    e.put("until", until);
                    String low = until.toLowerCase(Locale.ROOT);
                    if (low.equals("this turn") || low.contains("end of turn") || low.contains("end of this turn")) {
                        e.put("soon", true);
                    }
                }
                String from = source(o, c);
                if (from != null) {
                    e.put("from", from);
                }
            }
        } catch (RuntimeException ex) {
            Logger.debug(ex, "Couldn't list exiled cards you may play");
        }
        return out;
    }

    /** The permission that lets {@code p} play {@code c}, or null (none, or a land under a cast-only one). */
    private static CardPlayOption usable(Card c, Player p) {
        List<CardPlayOption> opts = c.mayPlay(p);
        for (CardPlayOption o : opts) {
            if (!c.isLand() || !castOnly(o.getAbility())) {
                return o;
            }
        }
        return null;
    }

    /** "You may cast…": only spells, so not a land. */
    private static boolean castOnly(StaticAbility sta) {
        if (sta == null) {
            return false;
        }
        String valid = sta.getParam("ValidSA");
        if (valid != null && valid.startsWith("Spell")) {
            return true;
        }
        String affected = sta.getParam("Affected");
        return affected != null && affected.contains("nonLand");
    }

    /** How long the permission lasts, from its text: "Until the end of your next turn", "This turn". */
    private static String until(StaticAbility sta) {
        if (sta == null) {
            return null;
        }
        String desc = sta.getParam("Description");
        if (desc == null || desc.isBlank()) {
            return null;
        }
        Matcher m = UNTIL.matcher(desc);
        if (m.find()) {
            String s = m.group(1).trim();
            return Character.toUpperCase(s.charAt(0)) + s.substring(1);
        }
        return THIS_TURN.matcher(desc).find() ? "This turn" : null;
    }

    /** What exiled it or lets you play it: the effect's source card, else the card granting it. */
    private static String source(CardPlayOption o, Card c) {
        Card host = o.getHost();
        if (host == null) {
            return null;
        }
        Card src = host.getEffectSource() != null ? host.getEffectSource() : host;
        return src == c ? null : src.getName();
    }
}
