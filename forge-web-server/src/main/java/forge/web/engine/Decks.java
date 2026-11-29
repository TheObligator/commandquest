package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import forge.StaticData;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.card.CardEdition;
import forge.deck.io.DeckSerializer;
import forge.item.PaperCard;
import forge.util.MyRandom;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Decks for a game: a player's deck sent by the browser, and Forge's Commander precons for AI seats. */
public final class Decks {

    /**
     * The most cards a deck may have, commander included. Commander decks are 100 cards, but a
     * Rulebreaker like Whtz, the Bibliophile lifts the maximum; this cap keeps the server safe.
     * Matches MAX_DECK_SIZE in web/convex/model/deckRules.ts.
     */
    public static final int MAX_DECK_SIZE = 1000;

    private Decks() {
    }

    /** A deck the browser sent, for a game without free play. */
    public static Deck fromJson(JsonNode deck) {
        return fromJson(deck, false);
    }

    /**
     * A deck the browser sent: {@code {name, cards: [{name, quantity, board, standIn?}]}} (the Convex
     * deck shape). With free play, a card Forge doesn't have plays as its {@code standIn}
     * (Scryfall's data, see {@link StandIns}).
     */
    public static Deck fromJson(JsonNode deck, boolean freePlay) {
        Deck d = new Deck(deck.path("name").asText("Deck"));
        Set<String> unknown = new LinkedHashSet<>();
        int standIns = 0;
        int total = 0;
        for (JsonNode c : deck.path("cards")) {
            String name = c.path("name").asText("").trim();
            int qty = c.path("quantity").asInt(1);
            String board = c.path("board").asText("main");
            if (name.isEmpty() || qty < 1 || qty > 250 || !(board.equals("main") || board.equals("commander"))) {
                continue;
            }
            DeckSection section = board.equals("commander") ? DeckSection.Commander : DeckSection.Main;
            String forgeName = resolve(name);
            if (forgeName == null) {
                PaperCard standIn = freePlay && c.has("standIn") && standIns < StandIns.MAX_PER_DECK ? StandIns.build(c.path("standIn")) : null;
                if (standIn == null) {
                    unknown.add(name);
                } else {
                    standIns++;
                    d.getOrCreate(section).add(standIn, qty);
                    total += qty;
                }
                continue;
            }
            // The printing you picked (Scryfall set + collector number), so the card's set, and the
            // tokens it makes, match it. Forge's own choice if it doesn't have that printing.
            PaperCard print = printing(forgeName, c.path("set").asText(""), c.path("collectorNumber").asText(""));
            if (print != null) {
                d.getOrCreate(section).add(print, qty);
            } else {
                d.getOrCreate(section).add(forgeName, qty);
            }
            total += qty;
        }
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("Forge doesn't know these cards: " + String.join(", ", unknown)
                    + (freePlay ? "." : ". Turn on free play to play them by hand."));
        }
        if (d.get(DeckSection.Commander) == null || d.get(DeckSection.Commander).isEmpty()) {
            throw new IllegalArgumentException("This deck has no commander.");
        }
        if (total > MAX_DECK_SIZE) {
            throw new IllegalArgumentException("This deck has " + total + " cards. Games allow at most " + MAX_DECK_SIZE + ".");
        }
        return d;
    }

    /**
     * Forge's name for a card, or null if Forge doesn't have it. Scryfall names double-faced cards
     * "Front // Back"; Forge knows them by the front face. Card scripts load lazily, so ask Forge to
     * load the card before looking it up.
     */
    static String resolve(String name) {
        if (name.contains("|")) {
            return null; // Forge reads "|" as a set code
        }
        StaticData data = StaticData.instance();
        for (String candidate : name.contains(" // ") ? new String[] {name, name.substring(0, name.indexOf(" // "))} : new String[] {name}) {
            data.attemptToLoadCard(candidate);
            if (data.getCommonCards().getCard(candidate) != null) {
                return candidate;
            }
        }
        return null;
    }

    /** Prefix of a card's entry in a seat's art map (beside its token art, see {@link #cardArt}). */
    static final String CARD_ART = "card:";

    private static final java.util.regex.Pattern SCRYFALL_ID =
            java.util.regex.Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    /**
     * The printings a deck's cards are shown in (the Scryfall id the browser sent with each card: a
     * precon's own printings, or the ones you picked): {@code "card:<Forge name>|<Forge set>"} and
     * {@code "card:<Forge name>"} -> Scryfall id. It goes in the seat's art map with the token art, and
     * {@link ViewJson} sends it as each card's {@code art}, so the table shows those printings. (An AI
     * seat's art is {@link #forgeArt} instead.)
     */
    public static java.util.Map<String, String> cardArt(JsonNode deck) {
        java.util.Map<String, String> art = new java.util.HashMap<>();
        for (JsonNode c : deck.path("cards")) {
            String id = c.path("scryfallId").asText("");
            if (art.size() >= 600 || !SCRYFALL_ID.matcher(id).matches()) {
                continue;
            }
            String name = resolve(c.path("name").asText("").trim());
            if (name == null) {
                continue;
            }
            CardEdition ed = editionForScryfall(c.path("set").asText(""));
            if (ed != null) {
                art.putIfAbsent(CARD_ART + name + "|" + ed.getCode(), id);
            }
            art.putIfAbsent(CARD_ART + name, id);
        }
        return art;
    }

    /**
     * The printings Forge plays a deck's cards in, for a deck no browser sent (an AI seat's precon):
     * {@code "card:<name>|<Forge set>"} and {@code "card:<name>"} -> {@code "<Scryfall set>/<number>"},
     * the same printing on Scryfall. Like {@link #cardArt}, so the table shows a precon in its own art.
     */
    public static java.util.Map<String, String> forgeArt(Deck deck) {
        java.util.Map<String, String> art = new java.util.HashMap<>();
        for (java.util.Map.Entry<DeckSection, forge.deck.CardPool> section : deck) {
            for (PaperCard pc : section.getValue().toFlatList()) {
                String number = pc.getCollectorNumber();
                CardEdition ed = StaticData.instance().getEditions().get(pc.getEdition());
                if (ed == null || number == null || number.isEmpty() || number.equals(forge.item.IPaperCard.NO_COLLECTOR_NUMBER)
                        || number.contains("/") || ed.getScryfallCode().isEmpty()) {
                    continue;
                }
                String print = ed.getScryfallCode() + "/" + number;
                art.putIfAbsent(CARD_ART + pc.getName() + "|" + ed.getCode(), print);
                art.putIfAbsent(CARD_ART + pc.getName(), print);
            }
        }
        return art;
    }

    /** Forge's edition for a Scryfall set code, or null. */
    public static CardEdition editionForScryfall(String scryfallSet) {
        if (scryfallSet == null || scryfallSet.isEmpty()) {
            return null;
        }
        for (CardEdition e : StaticData.instance().getEditions()) {
            if (scryfallSet.equalsIgnoreCase(e.getScryfallCode())) {
                return e;
            }
        }
        return null;
    }

    private static PaperCard printing(String name, String scryfallSet, String number) {
        CardEdition ed = editionForScryfall(scryfallSet);
        if (ed == null) {
            return null;
        }
        StaticData data = StaticData.instance();
        data.attemptToLoadCard(name, ed.getCode());
        // Forge falls back to another printing when it lacks the one asked for, so check the set.
        // Collector numbers can differ between Forge and Scryfall; the set is what matters most.
        PaperCard pc = number.isEmpty() ? null : data.getCommonCards().getCard(name, ed.getCode(), number);
        if (pc == null || !ed.getCode().equals(pc.getEdition())) {
            pc = data.getCommonCards().getCard(name, ed.getCode());
        }
        return pc != null && ed.getCode().equals(pc.getEdition()) ? pc : null;
    }

    /** {@code count} different random Commander precons that ship with Forge (res/quest/commanderprecons). */
    public static List<Deck> randomPrecons(int count) {
        File dir = new File(ForgeEngine.findAssets().toFile(), "res/quest/commanderprecons");
        File[] files = dir.listFiles((f, n) -> n.endsWith(".dck"));
        if (files == null || files.length < count) {
            throw new IllegalStateException("No Commander precons in " + dir);
        }
        Arrays.sort(files); // the same pool order on every OS, so a seeded game picks the same decks
        List<File> pool = new ArrayList<>(Arrays.asList(files));
        List<Deck> decks = new ArrayList<>();
        while (decks.size() < count && !pool.isEmpty()) {
            Deck d = DeckSerializer.fromFile(pool.remove(MyRandom.getRandom().nextInt(pool.size())));
            if (d != null && d.get(DeckSection.Commander) != null && !d.get(DeckSection.Commander).isEmpty()) {
                decks.add(d);
            }
        }
        return decks;
    }
}
