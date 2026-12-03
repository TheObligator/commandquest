package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.game.Game;
import forge.game.GameState;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import java.util.List;
import java.util.Map;

/**
 * A game written down so a new server can carry it on after a crash or a restart of the Mac
 * (docs/game-host.md). It's Forge's own game-state format (every zone, in order, with counters,
 * attachments, tapped and face-down cards, life, counters, mana pools, the turn and step) plus what
 * that format leaves out and Commander needs: commander damage and commander tax, the monarch, the
 * initiative, and day or night.
 * <p>
 * Lost on a restore: effects "until end of turn" and other effects from spells that resolved, delayed
 * triggers, how many spells were cast this turn, and rewind history. Only taken at a quiet moment
 * ({@link #quiet}): a player getting priority with nothing on the stack, outside combat.
 */
public final class GameSave {
    private GameSave() {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    /** A good moment to save: nothing on the stack, not in combat or cleanup (Forge's format can't hold those). */
    static boolean quiet(Game g) {
        PhaseType p = g.getPhaseHandler().getPhase();
        return p != null && g.getStack().isEmpty() && !PhaseType.PHASE_GROUPS.get(2).contains(p) && p != PhaseType.CLEANUP
                && p != PhaseType.UNTAP && !g.isGameOver();
    }

    /** The game now, as JSON. Game thread. */
    static ObjectNode capture(Game g) {
        GameState state = new GameState();
        state.initFromGame(g);
        ObjectNode o = JSON.createObjectNode();
        o.put("state", state.toString());
        ArrayNode players = o.putArray("players");
        for (Player p : g.getPlayers()) {
            ObjectNode pj = players.addObject();
            pj.put("name", p.getName());
            ObjectNode casts = pj.putObject("commanderCasts");
            for (Card c : p.getCommanders()) {
                int n = p.getCommanderCast(c);
                if (n > 0) {
                    casts.put(c.getName(), n);
                }
            }
            ArrayNode damage = pj.putArray("commanderDamage");
            for (Map.Entry<Card, Integer> e : p.getCommanderDamage()) {
                if (e.getValue() > 0 && e.getKey().getOwner() != null) {
                    damage.addObject().put("owner", e.getKey().getOwner().getName()).put("card", e.getKey().getName()).put("damage", e.getValue());
                }
            }
        }
        if (g.getMonarch() != null) {
            o.put("monarch", g.getMonarch().getName());
        }
        if (g.getHasInitiative() != null) {
            o.put("initiative", g.getHasInitiative().getName());
        }
        if (g.getDayTime() != null) {
            o.put("day", g.getDayTime());
        }
        return o;
    }

    /** The players, by name, in the order the save has them; null if this game's seating doesn't match. */
    static List<Player> seating(Game g, JsonNode save) {
        List<Player> now = g.getPlayers();
        JsonNode saved = save.path("players");
        if (saved.size() != now.size()) {
            return null;
        }
        for (int i = 0; i < now.size(); i++) {
            if (!now.get(i).getName().equals(saved.get(i).path("name").asText())) {
                return null;
            }
        }
        return now;
    }

    /**
     * Puts the saved game onto {@code g}, a new game with the same players and decks that's about to
     * give its first priority (Forge's start-game hook, game thread).
     */
    static void apply(Game g, JsonNode save) {
        List<Player> players = seating(g, save);
        if (players == null) {
            throw new IllegalStateException("The saved game's players don't match this game's");
        }
        GameState state = new GameState();
        state.parse(List.of(scriptedTokens(save.path("state").asText(""), players.get(0)).split("\n")));
        state.applyToGame(g);   // on the game thread: right away
        JsonNode saved = save.path("players");
        for (int i = 0; i < players.size(); i++) {
            Player p = players.get(i);
            for (Card c : p.getCommanders()) {
                int n = saved.get(i).path("commanderCasts").path(c.getName()).asInt(0);
                for (int k = 0; k < n; k++) {
                    p.incCommanderCast(c);
                }
            }
            for (JsonNode d : saved.get(i).path("commanderDamage")) {
                Player owner = byName(players, d.path("owner").asText());
                Card commander = owner == null ? null : owner.getCommanders().stream()
                        .filter(c -> c.getName().equals(d.path("card").asText())).findFirst().orElse(null);
                if (commander != null) {
                    p.addCommanderDamage(commander, d.path("damage").asInt());
                }
            }
            updateCommanderDamageView(p);
        }
        Player monarch = byName(players, save.path("monarch").asText(null));
        if (monarch != null) {
            g.getAction().becomeMonarch(monarch, null);
        }
        Player initiative = byName(players, save.path("initiative").asText(null));
        if (initiative != null) {
            g.getAction().takeInitiative(initiative, null);
        }
        if (save.has("day")) {
            g.setDayTime(save.path("day").asBoolean());
        }
    }

    /**
     * Forge updates a player's view of commander damage only from inside its damage code (the method is
     * package-private), so the restored damage is pushed to the view the same way, by reflection.
     */
    private static void updateCommanderDamageView(Player p) {
        try {
            java.lang.reflect.Method m = forge.game.player.PlayerView.class.getDeclaredMethod("updateCommanderDamage", Player.class);
            m.setAccessible(true);
            m.invoke(p.getView(), p);
        } catch (ReflectiveOperationException | RuntimeException e) {
            org.tinylog.Logger.warn(e, "Couldn't show restored commander damage");
        }
    }

    /**
     * Forge's format writes a token as its name, size, types and keywords ("t:Treasure Token,P:0,T:0,…,
     * Image:c_a_treasure_sac|2X2|22|1"), and reads it back as a token with no abilities: a Treasure that
     * can't make mana. A token made from a token script (its image key starts with the script's name)
     * whose name and size match it is read from that script instead ("T:c_a_treasure_sac|Set:2X2"),
     * abilities and all, keeping its modifiers (tapped, counters…). Tokens of another size (X/X ones)
     * are left as they were.
     */
    static String scriptedTokens(String state, Player anyone) {
        StringBuilder out = new StringBuilder(state.length());
        for (String line : state.split("\n", -1)) {
            int eq = line.indexOf('=');
            if (out.length() > 0) {
                out.append('\n');
            }
            if (eq < 0 || !line.contains("t:")) {
                out.append(line);
                continue;
            }
            out.append(line, 0, eq + 1);
            String[] elements = line.substring(eq + 1).split(";", -1);
            for (int i = 0; i < elements.length; i++) {
                out.append(i == 0 ? "" : ";").append(elements[i].startsWith("t:") ? scriptedToken(elements[i], anyone) : elements[i]);
            }
        }
        return out.toString();
    }

    private static String scriptedToken(String element, Player anyone) {
        int bar = element.indexOf('|');
        String head = bar < 0 ? element : element.substring(0, bar);
        String mods = bar < 0 ? "" : element.substring(bar);
        String[] fields = head.substring(2).split(",");
        String name = fields[0];
        String power = null;
        String toughness = null;
        String image = null;
        for (String f : fields) {
            if (f.startsWith("P:")) {
                power = f.substring(2);
            } else if (f.startsWith("T:")) {
                toughness = f.substring(2);
            } else if (f.startsWith("Image:")) {
                image = f.substring(6);
            }
        }
        if (image == null) {
            return element;
        }
        String[] key = image.split("%7C|\\|");   // script, set, collector number, art
        try {
            forge.item.PaperToken token = key.length > 1
                    ? forge.StaticData.instance().getAllTokens().getToken(key[0], key[1])
                    : forge.StaticData.instance().getAllTokens().getToken(key[0]);
            if (token == null) {
                return element;
            }
            Card proto = forge.game.card.CardFactory.getCard(token, anyone, anyone.getGame());
            if (!proto.getName().equals(name) || !String.valueOf(proto.getBasePower()).equals(power)
                    || !String.valueOf(proto.getBaseToughness()).equals(toughness)) {
                return element;
            }
        } catch (RuntimeException e) {
            return element;
        }
        String set = key.length > 1 && !mods.contains("|Set:") ? "|Set:" + key[1] : "";
        return "T:" + key[0] + set + mods;
    }

    private static Player byName(List<Player> players, String name) {
        if (name == null) {
            return null;
        }
        for (Player p : players) {
            if (p.getName().equals(name)) {
                return p;
            }
        }
        return null;
    }
}
