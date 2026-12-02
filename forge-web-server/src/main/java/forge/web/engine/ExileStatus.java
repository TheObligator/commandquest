package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.card.CardStateName;
import forge.game.CardTraitBase;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardPlayOption;
import forge.game.card.CardState;
import forge.game.card.CounterEnumType;
import forge.game.player.Player;
import forge.game.staticability.StaticAbility;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Why a card is in exile and what can be done with it, all public: suspended (with its time
 * counters), foretold, plotted, warped, on an adventure, who may play it (impulse draw, Hostage
 * Taker…) and the card it was exiled with (Oblivion Ring, Hideaway…).
 *
 * <p>Adds {@code exileStatus} to each exiled card of a view ({@link ViewJson#game}), a list of
 * {@code {kind, …}} in order of importance: {@code suspended} ({@code time}), {@code foretold},
 * {@code plotted}, {@code warped}, {@code adventure}, {@code play} ({@code players}, {@code source},
 * {@code text}, {@code free}) and {@code with} ({@code source}, {@code sourceController}). A face-down
 * card gets it too, without naming the card itself. Read it on the game thread, like the rest of the view.
 */
final class ExileStatus {
    private ExileStatus() {
    }

    static void annotate(Game g, ObjectNode view, ObjectMapper json) {
        if (g == null) {
            return;
        }
        for (JsonNode p : view.path("players")) {
            for (JsonNode c : p.path("exile")) {
                Card card = g.findById(c.path("id").asInt());
                if (card == null) {
                    continue;
                }
                ArrayNode list = of(card, json);
                if (!list.isEmpty()) {
                    ((ObjectNode) c).set("exileStatus", list);
                }
            }
        }
    }

    static ArrayNode of(Card card, ObjectMapper json) {
        ArrayNode out = json.createArrayNode();
        if (card.hasSuspend()) {
            out.addObject().put("kind", "suspended").put("time", card.getCounters(CounterEnumType.TIME));
        }
        if (card.isForetold()) {
            out.addObject().put("kind", "foretold");
        }
        if (card.isPlotted()) {
            out.addObject().put("kind", "plotted");
        }
        if (card.isWarped()) {
            out.addObject().put("kind", "warped");
        }
        boolean adventure = card.isOnAdventure();
        if (adventure) {
            out.addObject().put("kind", "adventure");
        }
        Set<String> playSources = new HashSet<>();
        Set<String> seen = new HashSet<>();
        for (var e : card.getMayPlay().entrySet()) {
            CardPlayOption opt = e.getValue();
            StaticAbility st = e.getKey();
            String source = sourceName(opt.getHost(), card);
            ObjectNode o = json.createObjectNode().put("kind", "play");
            ArrayNode players = o.putArray("players");
            StringBuilder key = new StringBuilder(source == null ? "" : source);
            if (opt.getPlayers() != null) {
                for (Player pl : opt.getPlayers()) {
                    players.add(String.valueOf(pl.getId()));
                    key.append('|').append(pl.getId());
                }
            }
            if (!seen.add(key.toString())) {
                continue;   // the same permission twice (two statics of one effect)
            }
            if (source != null) {
                o.put("source", source);
                playSources.add(source);
            }
            String text = st.hasParam("Description") ? st.getParam("Description") : null;
            if (text != null && !text.isBlank()) {
                o.put("text", text.replace("CARDNAME", "this card").replace("EFFECTSOURCE", source == null ? "it" : source));
            }
            if (opt.getPayManaCost() == CardPlayOption.PayManaCost.NO) {
                o.put("free", true);
            }
            out.add(o);
        }
        Card with = card.getExiledWith();
        if (with != null && !with.equals(card) && !adventure && keepsTrack(with, card)) {
            String source = sourceName(with, card);
            if (source != null && !playSources.contains(source)) {
                ObjectNode o = out.addObject().put("kind", "with").put("source", source);
                Card holder = with.getEffectSource() != null ? with.getEffectSource() : with;
                if (holder.getController() != null) {
                    o.put("sourceController", String.valueOf(holder.getController().getId()));
                }
                // The card holding it, while it's on the battlefield (Oblivion Ring): the table shows
                // the exiled card tucked under it.
                if (holder.isInZone(forge.game.zone.ZoneType.Battlefield)) {
                    o.put("sourceId", holder.getId());
                }
            }
        }
        return out;
    }

    /**
     * Whether the card it was exiled with does anything more with it. Forge marks every exiled card
     * with its source, so Bojuka Bog or Swords to Plowshares would otherwise "hold" what they exiled.
     * A source keeps track when it returns the card when it leaves (Banisher Priest), imprinted it
     * (Chrome Mox), still remembers it, or its rules refer to the cards exiled with it (Oblivion Ring,
     * Hideaway lands, "for each card exiled with…").
     */
    static boolean keepsTrack(Card with, Card card) {
        Card holder = with.getEffectSource() != null ? with.getEffectSource() : with;
        for (Card src : holder == with ? List.of(with) : List.of(with, holder)) {
            if (src.getUntilLeavesBattlefield().contains(card) || src.getImprintedCards().contains(card)
                    || src.isRemembered(card) || mentionsExiledWith(src)) {
                return true;
            }
        }
        return false;
    }

    private static boolean mentionsExiledWith(Card src) {
        if (src.getSVars().values().stream().anyMatch(ExileStatus::exiledWith)) {
            return true;
        }
        List<CardTraitBase> traits = new ArrayList<>();
        src.getSpellAbilities().forEach(traits::add);
        src.getTriggers().forEach(traits::add);
        src.getStaticAbilities().forEach(traits::add);
        src.getReplacementEffects().forEach(traits::add);
        for (CardStateName name : src.getStates()) {
            CardState st = src.getState(name);
            if (st.getSVars().values().stream().anyMatch(ExileStatus::exiledWith)) {
                return true;
            }
            st.getSpellAbilities().forEach(traits::add);
            st.getTriggers().forEach(traits::add);
            st.getStaticAbilities().forEach(traits::add);
            st.getReplacementEffects().forEach(traits::add);
        }
        return traits.stream().anyMatch(t -> t.getMapParams().values().stream().anyMatch(ExileStatus::exiledWith));
    }

    private static boolean exiledWith(String text) {
        return text != null && text.contains("ExiledWith");
    }

    /**
     * The card behind a permission or an exile: an effect's source card (Light Up the Stage), not
     * "… Effect". Null for the card itself (a permission given by hand), which may be face down.
     */
    private static String sourceName(Card host, Card card) {
        if (host == null) {
            return null;
        }
        Card src = host.getEffectSource() != null ? host.getEffectSource() : host;
        return src.equals(card) ? null : src.getName();
    }
}
