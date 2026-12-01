package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.zone.ZoneType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * What each player is or has that isn't a card on the table, all public: the initiative, the monarch,
 * the city's blessing, speed, the Ring (how often it tempted them, and their Ring-bearer), the
 * dungeon they're in (its rooms, the room they're in and the rooms they went through), the dungeons
 * they completed, and their emblems. Plus day or night, for the whole table.
 *
 * <p>Adds {@code designations} to each player of a view ({@link ViewJson#game}) when they have any:
 * {@code initiative}, {@code monarch}, {@code blessing} (booleans), {@code speed}, {@code ring}
 * ({@code level}, {@code bearer}, {@code bearerName}), {@code dungeon} ({@code id}, {@code name},
 * {@code room}, {@code rooms} of {@code {name, text, next}}, {@code visited}), {@code completed}
 * (dungeon names) and {@code emblems} (card ids, in the command zone). Adds {@code dayNight}
 * ("day" or "night") to the view. Read it on the game thread, like the rest of the view.
 */
final class Designations {
    private Designations() {
    }

    /** Rooms each dungeon (by card id) went through, per game: Forge only keeps the current one. */
    private static final Map<Game, Map<Integer, List<String>>> VISITED = Collections.synchronizedMap(new WeakHashMap<>());

    static void annotate(Game g, ObjectNode view, ObjectMapper json) {
        if (g == null) {
            return;
        }
        if (g.isDay()) {
            view.put("dayNight", "day");
        } else if (g.isNight()) {
            view.put("dayNight", "night");
        }
        for (JsonNode pj : view.path("players")) {
            Player p = playerById(g, pj.path("id").asText());
            if (p == null) {
                continue;
            }
            ObjectNode d = of(g, p, json);
            if (!d.isEmpty()) {
                ((ObjectNode) pj).set("designations", d);
            }
            threats(g, p, (ObjectNode) pj, json);
        }
    }

    /**
     * What each other player's commander would deal this player in one attack, on its
     * {@code commanderDamageFrom} entry: {@code hit} (its combat damage, twice with double strike),
     * {@code double} and {@code onField}. Off the battlefield it's the card's own power: anthems,
     * equipment and the like only count once it's out. A commander whose next hit would reach 21
     * gets an entry even before it has dealt any damage.
     */
    static void threats(Game g, Player p, ObjectNode pj, ObjectMapper json) {
        for (Player owner : g.getRegisteredPlayers()) {
            if (owner == p) {
                continue;
            }
            for (Card c : owner.getCommanders()) {
                if (c.getController() == p || c.isInZone(ZoneType.Stack)) {
                    continue;
                }
                boolean twice = c.hasDoubleStrike();
                int hit = Math.max(0, c.getNetCombatDamage()) * (twice ? 2 : 1);
                int dealt = p.getCommanderDamage(c);
                ObjectNode e = null;
                JsonNode from = pj.path("commanderDamageFrom");
                for (JsonNode x : from) {
                    if (x.path("card").asInt() == c.getId()) {
                        e = (ObjectNode) x;
                    }
                }
                if (e == null) {
                    if (hit == 0 || dealt + hit < 21) {
                        continue;
                    }
                    ArrayNode a = from.isArray() ? (ArrayNode) from : pj.putArray("commanderDamageFrom");
                    e = a.addObject();
                    e.put("owner", String.valueOf(owner.getId()));
                    e.put("card", c.getId());
                    e.put("name", c.getName());
                    e.put("damage", dealt);
                }
                e.put("hit", hit);
                if (twice) {
                    e.put("double", true);
                }
                e.put("onField", c.isInZone(ZoneType.Battlefield));
            }
        }
    }

    private static Player playerById(Game g, String id) {
        for (Player p : g.getRegisteredPlayers()) {
            if (String.valueOf(p.getId()).equals(id)) {
                return p;
            }
        }
        return null;
    }

    static ObjectNode of(Game g, Player p, ObjectMapper json) {
        ObjectNode d = json.createObjectNode();
        if (p.hasInitiative()) {
            d.put("initiative", true);
        }
        if (p.isMonarch()) {
            d.put("monarch", true);
        }
        if (p.hasBlessing()) {
            d.put("blessing", true);
        }
        if (!p.noSpeed()) {
            d.put("speed", p.getSpeed());
        }
        if (p.getTheRing() != null) {
            ObjectNode ring = d.putObject("ring");
            ring.put("level", p.getNumRingTemptedYou());
            Card bearer = p.getRingBearer();
            if (bearer != null && bearer.isInZone(ZoneType.Battlefield)) {
                ring.put("bearer", bearer.getId());
                ring.put("bearerName", bearer.getName());
            }
        }
        ArrayNode emblems = null;
        for (Card c : p.getCardsIn(ZoneType.Command)) {
            if (c.getType().isDungeon()) {
                d.set("dungeon", dungeon(g, c, json));
            } else if (c.isEmblem()) {
                (emblems == null ? emblems = d.putArray("emblems") : emblems).add(c.getId());
            }
        }
        if (!p.getCompletedDungeons().isEmpty()) {
            ArrayNode done = d.putArray("completed");
            for (Card c : p.getCompletedDungeons()) {
                done.add(c.getName());
            }
        }
        return d;
    }

    private static ObjectNode dungeon(Game g, Card c, ObjectMapper json) {
        ObjectNode o = json.createObjectNode();
        o.put("id", c.getId());
        o.put("name", c.getName());
        String room = c.getCurrentRoom();
        if (room != null && !room.isEmpty()) {
            o.put("room", room);
        }
        ArrayNode rooms = o.putArray("rooms");
        // Forge makes a trigger per room (CardFactoryUtil, "Dungeon" keyword), in the card's order.
        for (Trigger t : c.getTriggers()) {
            SpellAbility sa = t.getOverridingAbility();
            String name = sa == null ? null : sa.getParam("RoomName");
            if (name == null) {
                continue;
            }
            ObjectNode r = rooms.addObject();
            r.put("name", name);
            String text = sa.getParam("SpellDescription");
            if (text != null) {
                r.put("text", text);
            }
            ArrayNode next = r.putArray("next");
            String nextNames = sa.getParam("NextRoomName");
            if (nextNames != null && !nextNames.isEmpty()) {
                for (String n : nextNames.split(",")) {
                    next.add(n.trim());
                }
            }
        }
        ArrayNode visited = o.putArray("visited");
        for (String v : visited(g, c)) {
            visited.add(v);
        }
        return o;
    }

    /** The rooms this dungeon went through so far, the current one last (it's noted when first seen). */
    static List<String> visited(Game g, Card c) {
        Map<Integer, List<String>> byCard = VISITED.computeIfAbsent(g, k -> Collections.synchronizedMap(new java.util.HashMap<>()));
        List<String> rooms = byCard.computeIfAbsent(c.getId(), k -> Collections.synchronizedList(new ArrayList<>()));
        String room = c.getCurrentRoom();
        if (room != null && !room.isEmpty() && (rooms.isEmpty() || !rooms.get(rooms.size() - 1).equals(room))) {
            int at = rooms.indexOf(room);
            if (at >= 0) {
                rooms.subList(at + 1, rooms.size()).clear(); // rewound to an earlier room
            } else {
                rooms.add(room);
            }
        }
        return new ArrayList<>(rooms);
    }
}
