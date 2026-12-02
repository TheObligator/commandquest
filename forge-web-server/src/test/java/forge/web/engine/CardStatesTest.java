package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.StaticData;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardFactory;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.zone.ZoneType;
import forge.util.MyRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/**
 * States Forge keeps on the card rather than its view reach the browser: phased out, goaded (by whom),
 * suspected, exerted, and a mutated creature's merged cards, with their abilities listed like gained
 * ones (from the card they're printed on, without Mutate itself).
 */
public class CardStatesTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @BeforeClass
    public void startEngine() {
        ForgeEngine.start();
    }

    private static Deck deck(String commander, String basic) {
        Deck d = new Deck(commander);
        d.getOrCreate(DeckSection.Commander).add(commander, 1);
        d.getMain().add(basic, 99);
        return d;
    }

    /** What GameState does to put {@code bottom} under {@code top} (or on it, {@code onTop}). */
    private static void merge(Card permanent, Card other, boolean onTop) {
        Game g = permanent.getGame();
        other.setMergedToCard(permanent);
        if (!permanent.hasMergedCard()) {
            permanent.addMergedCard(permanent);
        }
        if (onTop) {
            permanent.addMergedCardToTop(other);
        } else {
            permanent.addMergedCard(other);
        }
        permanent.removeMutatedStates();
        long ts = g.getNextTimestamp();
        permanent.setMutatedTimestamp(ts);
        permanent.addCloneState(CardFactory.getMutatedCloneStates(permanent, null), ts);
        permanent.setTimesMutated(permanent.getTimesMutated() + 1);
        permanent.updateStateForView();
    }

    private static JsonNode find(ObjectNode view, int id) {
        for (JsonNode p : view.path("players")) {
            for (JsonNode c : p.path("battlefield")) {
                if (c.path("id").asInt() == id) {
                    return c;
                }
            }
        }
        return null;
    }

    private static List<String> texts(JsonNode list) {
        List<String> out = new ArrayList<>();
        list.forEach(e -> out.add(e.path("text").asText()));
        return out;
    }

    @Test(timeOut = 240_000)
    public void statesAndMutatePilesAreSent() throws Exception {
        MyRandom.setRandom(new Random(5));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            PlayerView meView = PaymentTest.untilMyMain(session, browser);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Player ai = g.getPlayers().stream().filter(p -> p != me).findFirst().orElseThrow();

            ObjectNode view = UseLaterTest.onGameThread(g, () -> {
                Card goaded = UseLaterTest.make(me, "Grizzly Bears", ZoneType.Battlefield);
                goaded.addGoad(g.getNextTimestamp(), ai);
                Card phased = UseLaterTest.make(me, "Llanowar Elves", ZoneType.Battlefield);
                phased.setPhasedOut(me);
                Card suspect = UseLaterTest.make(me, "Grizzly Bears", ZoneType.Battlefield);
                suspect.setSuspected(true);
                suspect.exert();

                // Bears on top of Gemrazer: Gemrazer's reach, trample and trigger, not its mutate.
                Card top = UseLaterTest.make(me, "Grizzly Bears", ZoneType.Battlefield);
                merge(top, Card.fromPaperCard(StaticData.instance().getCommonCards().getCard("Gemrazer"), me), false);
                // Dreamtail Heron mutated onto Runeclaw Bear: the bear's own card is under it.
                Card under = UseLaterTest.make(me, "Runeclaw Bear", ZoneType.Battlefield);
                merge(under, Card.fromPaperCard(StaticData.instance().getCommonCards().getCard("Dreamtail Heron"), me), true);

                ObjectNode v = new ViewJson(JSON).game(g.getView(), meView);
                Gained.annotate(g, v, JSON);
                v.put("ids", goaded.getId() + "," + phased.getId() + "," + suspect.getId() + "," + top.getId() + "," + under.getId());
                return v;
            });
            String[] ids = view.path("ids").asText().split(",");
            JsonNode goaded = find(view, Integer.parseInt(ids[0]));
            Assert.assertEquals(goaded.path("goadedBy").get(0).asText(), String.valueOf(ai.getId()), goaded.toString());

            JsonNode phased = find(view, Integer.parseInt(ids[1]));
            Assert.assertNotNull(phased, "a phased-out permanent is still sent, in its place");
            Assert.assertTrue(phased.path("phasedOut").asBoolean(), phased.toString());

            JsonNode suspect = find(view, Integer.parseInt(ids[2]));
            Assert.assertTrue(suspect.path("suspected").asBoolean(), suspect.toString());
            Assert.assertTrue(suspect.path("exerted").asBoolean(), suspect.toString());
            Assert.assertFalse(goaded.has("suspected"));

            JsonNode top = find(view, Integer.parseInt(ids[3]));
            Assert.assertEquals(top.path("merged").size(), 1, top.toString());
            Assert.assertEquals(top.path("merged").get(0).path("name").asText(), "Gemrazer");
            Assert.assertEquals(top.path("merged").get(0).path("zone").asText(), "battlefield");
            List<String> gained = texts(top.path("gained"));
            Assert.assertTrue(gained.contains("Reach") && gained.contains("Trample"), gained.toString());
            Assert.assertTrue(gained.stream().anyMatch(t -> t.startsWith("Whenever this creature mutates")), gained.toString());
            for (JsonNode e : top.path("gained")) {
                Assert.assertEquals(e.path("mutateTrigger").asBoolean(), e.path("text").asText().startsWith("Whenever this creature mutates"), e.toString());
            }
            Assert.assertTrue(gained.stream().noneMatch(t -> t.startsWith("Mutate")), "not Mutate itself: " + gained);
            for (JsonNode e : top.path("gained")) {
                Assert.assertEquals(e.path("source").asText(), "Gemrazer", e.toString());
                Assert.assertTrue(e.path("mutate").asBoolean(), e.toString());
            }
            Assert.assertFalse(texts(top.path("keywords")).contains("Reach"), "Gemrazer's reach is listed as from it, not as the bears' own");

            JsonNode heron = find(view, Integer.parseInt(ids[4]));
            Assert.assertEquals(heron.path("name").asText(), "Dreamtail Heron", heron.toString());
            JsonNode self = heron.path("merged").get(0);
            Assert.assertEquals(self.path("name").asText(), "Runeclaw Bear", heron.toString());
            Assert.assertTrue(self.path("self").asBoolean());
            Assert.assertTrue(texts(heron.path("keywords")).contains("Flying"), "the top card's flying is its own: " + heron);
        } finally {
            session.abort();
        }
    }

}
