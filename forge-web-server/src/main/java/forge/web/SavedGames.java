package forge.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.deck.Deck;
import forge.deck.io.DeckSerializer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.tinylog.Logger;

/**
 * Games in progress, written to disk so a new server can carry them on after a crash or a restart
 * of the Mac (docs/game-host.md, GameSave). Each game has a folder: its seats' decks (Forge's deck
 * files, written once) and {@code game.json}, its seats and the latest save, replaced at each quiet
 * moment. A game that ends is deleted. One folder per deploy slot, so a server only restores its own.
 */
final class SavedGames {
    /** Saves older than this aren't restored (and are cleaned up). */
    static final long MAX_AGE_MS = 12L * 60 * 60 * 1000;

    /** A seat as the game was set up: who plays it (null: Forge AI), the art its deck shows in, and the browser's settings. */
    record SeatSave(String name, String user, Map<String, String> art, String deckId, JsonNode abilities, JsonNode later, boolean freePlay) {}

    /** A saved game: its seats (decks in the same order), rewind level, its table (null: a game against AI), and the save. */
    record Loaded(String id, List<SeatSave> seats, List<Deck> decks, int rewind, String tableIssuer, String tableKey, JsonNode game) {}

    private final Path dir;
    private final ObjectMapper json = new ObjectMapper();

    SavedGames(Path dir) {
        this.dir = dir;
    }

    /** A new game's folder, with its decks; its id. */
    String begin(List<Deck> decks) throws IOException {
        String id = UUID.randomUUID().toString();
        Path g = dir.resolve(id);
        Files.createDirectories(g);
        for (int i = 0; i < decks.size(); i++) {
            DeckSerializer.writeDeck(decks.get(i), g.resolve(i + ".dck").toFile());
        }
        return id;
    }

    /** Writes the game's latest save (replacing the last one in one step). */
    void write(String id, List<SeatSave> seats, int rewind, String tableIssuer, String tableKey, ObjectNode game) {
        ObjectNode o = json.createObjectNode();
        o.put("savedAt", System.currentTimeMillis());
        o.put("rewind", rewind);
        if (tableKey != null) {
            o.put("tableIssuer", tableIssuer);
            o.put("tableKey", tableKey);
        }
        ArrayNode s = o.putArray("seats");
        for (SeatSave seat : seats) {
            ObjectNode j = s.addObject();
            j.put("name", seat.name());
            if (seat.user() != null) {
                j.put("user", seat.user());
                j.put("freePlay", seat.freePlay());
                if (seat.deckId() != null) {
                    j.put("deckId", seat.deckId());
                }
                if (seat.abilities() != null && !seat.abilities().isMissingNode()) {
                    j.set("abilities", seat.abilities());
                }
                if (seat.later() != null && !seat.later().isMissingNode()) {
                    j.set("later", seat.later());
                }
            }
            j.set("art", json.valueToTree(seat.art() == null ? Map.of() : seat.art()));
        }
        o.set("game", game);
        Path g = dir.resolve(id);
        try {
            Path tmp = g.resolve("game.json.tmp");
            Files.writeString(tmp, json.writeValueAsString(o));
            Files.move(tmp, g.resolve("game.json"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Logger.warn(e, "Couldn't save game {}", id);
        }
    }

    /** The game is over: forget it. */
    void delete(String id) {
        deleteFolder(dir.resolve(id));
    }

    /** Games saved and not over, newest first; folders too old or unreadable are deleted. */
    List<Loaded> load() {
        List<Loaded> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (Stream<Path> games = Files.list(dir)) {
            for (Path g : games.toList()) {
                Loaded l = read(g);
                if (l == null) {
                    deleteFolder(g);
                } else {
                    out.add(l);
                }
            }
        } catch (IOException e) {
            Logger.warn(e, "Couldn't read the saved games");
        }
        return out;
    }

    private Loaded read(Path g) {
        try {
            Path file = g.resolve("game.json");
            if (!Files.isRegularFile(file)) {
                return null;   // never got to a quiet moment
            }
            JsonNode o = json.readTree(Files.readString(file));
            if (System.currentTimeMillis() - o.path("savedAt").asLong() > MAX_AGE_MS) {
                return null;
            }
            List<SeatSave> seats = new ArrayList<>();
            List<Deck> decks = new ArrayList<>();
            int i = 0;
            for (JsonNode s : o.path("seats")) {
                Map<String, String> art = new java.util.HashMap<>();
                s.path("art").fields().forEachRemaining(e -> art.put(e.getKey(), e.getValue().asText()));
                seats.add(new SeatSave(s.path("name").asText(), s.path("user").asText(null), art, s.path("deckId").asText(null),
                        s.path("abilities"), s.path("later"), s.path("freePlay").asBoolean(true)));
                Deck d = DeckSerializer.fromFile(g.resolve(i++ + ".dck").toFile());
                if (d == null) {
                    return null;
                }
                decks.add(d);
            }
            return new Loaded(g.getFileName().toString(), seats, decks, o.path("rewind").asInt(0),
                    o.path("tableIssuer").asText(null), o.path("tableKey").asText(null), o.path("game"));
        } catch (IOException | RuntimeException e) {
            Logger.warn(e, "A saved game couldn't be read: {}", g);
            return null;
        }
    }

    private static void deleteFolder(Path g) {
        try (Stream<Path> files = Files.list(g)) {
            for (Path f : files.toList()) {
                Files.deleteIfExists(f);
            }
            Files.deleteIfExists(g);
        } catch (IOException e) {
            Logger.debug(e, "Couldn't delete {}", g);
        }
    }
}
