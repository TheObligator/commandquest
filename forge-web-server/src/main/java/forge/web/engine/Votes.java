package forge.web.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.collect.ListMultimap;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * A vote in progress (Council's Judgment, Expropriate, Tempt with…): the choices, the votes cast so far
 * and who votes next. The player voting gets it in their vote window ({@code ask} kind {@code vote});
 * while a person votes, everyone else's view has it as {@code vote}, so they can follow the count.
 * Forge asks each player in turn ({@code VoteEffect}); AI votes are instant, and the result goes to the
 * game log as before.
 */
public final class Votes {

    private Votes() {
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<Game, ObjectNode> CURRENT = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Game, Runnable> REFRESH = Collections.synchronizedMap(new WeakHashMap<>());

    /** How to refresh every seat of {@code g} (GameSession), so the others see a vote start and end. */
    static void onChange(Game g, Runnable refresh) {
        REFRESH.put(g, refresh);
    }

    /** The vote someone is casting in {@code g} now, or null. */
    static ObjectNode current(Game g) {
        return g == null ? null : CURRENT.get(g);
    }

    /** What an option is called: a mode's text, a card's or player's name. */
    static String label(Object o) {
        if (o instanceof SpellAbility sa) {
            String d = sa.getDescription();
            return d == null || d.isBlank() ? sa.toString() : d;
        }
        if (o instanceof GameEntity e) {
            return e.getName();
        }
        return String.valueOf(o);
    }

    /**
     * The vote as JSON: {@code {card, cardName, question, voter, options: [{label, cardId?, playerId?,
     * votes: [player ids]}], voters: [{player, votes: [labels], now?}]}}, players from the one who
     * started it, in turn order.
     */
    static ObjectNode describe(SpellAbility sa, String question, List<Object> options, ListMultimap<Object, Player> votes, Player voter) {
        ObjectNode o = JSON.createObjectNode();
        Card host = sa.getHostCard();
        if (host != null) {
            o.put("card", host.getId());
            o.put("cardName", host.getName());
        }
        o.put("question", question);
        o.put("voter", ViewJson.id(voter.getView()));
        ArrayNode opts = o.putArray("options");
        for (Object opt : options) {
            ObjectNode e = opts.addObject();
            e.put("label", label(opt));
            if (opt instanceof Card c) {
                e.put("cardId", c.getId());
            } else if (opt instanceof Player p) {
                e.put("playerId", ViewJson.id(p.getView()));
            }
            ArrayNode by = e.putArray("votes");
            for (Player p : votes.get(opt)) {
                by.add(ViewJson.id(p.getView()));
            }
        }
        ArrayNode voters = o.putArray("voters");
        Game g = voter.getGame();
        List<Player> order = new ArrayList<>(g.getPlayersInTurnOrder());
        int start = sa.getActivatingPlayer() == null ? -1 : order.indexOf(sa.getActivatingPlayer());
        if (start > 0) {
            Collections.rotate(order, -start);
        }
        for (Player p : order) {
            if (!p.isInGame()) {
                continue;
            }
            ObjectNode v = voters.addObject();
            v.put("player", ViewJson.id(p.getView()));
            ArrayNode cast = v.putArray("votes");
            for (Map.Entry<Object, Player> e : votes.entries()) {
                if (e.getValue() == p) {
                    cast.add(label(e.getKey()));
                }
            }
            if (p == voter) {
                v.put("now", true);
            }
        }
        return o;
    }

    /** Whether every option can be clicked on the table: a permanent on the battlefield, or a player. */
    static boolean onTable(List<Object> options) {
        for (Object o : options) {
            boolean ok = o instanceof Player || (o instanceof Card c && c.isInPlay());
            if (!ok) {
                return false;
            }
        }
        return !options.isEmpty();
    }

    /** While a vote is on: each permanent voted for gets {@code votes}, the ids of the players who voted for it. */
    static void annotate(ObjectNode vote, ObjectNode view) {
        if (vote == null) {
            return;
        }
        Map<Integer, ArrayNode> by = new java.util.HashMap<>();
        for (com.fasterxml.jackson.databind.JsonNode o : vote.path("options")) {
            if (o.has("cardId") && o.path("votes").size() > 0) {
                by.put(o.path("cardId").asInt(), (ArrayNode) o.path("votes"));
            }
        }
        if (by.isEmpty()) {
            return;
        }
        for (com.fasterxml.jackson.databind.JsonNode pl : view.path("players")) {
            for (com.fasterxml.jackson.databind.JsonNode c : pl.path("battlefield")) {
                ArrayNode v = by.get(c.path("id").asInt());
                if (v != null) {
                    ((ObjectNode) c).set("votes", v.deepCopy());
                }
            }
        }
    }

    /** {@code voter} is voting (shown to the others) until {@link #done}. */
    static void voting(Game g, ObjectNode state) {
        CURRENT.put(g, state);
        refresh(g);
    }

    static void done(Game g) {
        if (CURRENT.remove(g) != null) {
            refresh(g);
        }
    }

    private static void refresh(Game g) {
        Runnable r = REFRESH.get(g);
        if (r != null) {
            r.run();
        }
    }
}
