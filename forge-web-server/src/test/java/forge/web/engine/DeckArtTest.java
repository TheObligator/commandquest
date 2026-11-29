package forge.web.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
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
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/**
 * Cards on the table show the printing their owner's deck has: a precon copied from the precon
 * page keeps its own art (Star Trek Commander's Orb of the Emissary), not Scryfall's default printing.
 */
public class DeckArtTest {

    private static final String ORB = "abe6d2a2-3bc7-4998-bd46-50af74344b5d"; // Scryfall: trc #484
    private static final String SOL_RING = "11111111-2222-3333-4444-555555555555";
    private final ObjectMapper json = new ObjectMapper();

    @BeforeClass
    public void startEngine() {
        ForgeEngine.start();
    }

    private ObjectNode deckJson() {
        ObjectNode deck = json.createObjectNode();
        ArrayNode cards = deck.putArray("cards");
        cards.addObject().put("name", "Alhammarret's Archive").put("quantity", 1).put("board", "main")
                .put("set", "trc").put("collectorNumber", "484").put("scryfallId", ORB);
        cards.addObject().put("name", "Sol Ring").put("quantity", 1).put("board", "main").put("scryfallId", SOL_RING);
        cards.addObject().put("name", "Arcane Signet").put("quantity", 1).put("board", "main").put("scryfallId", "not an id");
        return deck;
    }

    @Test
    public void deckCardsMapToTheirPrintings() {
        Map<String, String> art = Decks.cardArt(deckJson());
        Assert.assertEquals(art.get("card:Alhammarret's Archive|TRC"), ORB, "by name and Forge set: " + art);
        Assert.assertEquals(art.get("card:Alhammarret's Archive"), ORB);
        Assert.assertEquals(art.get("card:Sol Ring"), SOL_RING, "a printing with no set still counts by name");
        Assert.assertFalse(art.containsKey("card:Arcane Signet"), "a malformed id is dropped");
        Assert.assertEquals(ViewJson.cardArt(art, "Sol Ring", "C21"), SOL_RING, "another set falls back to the name");
        Assert.assertNull(ViewJson.cardArt(art, "Island", "TRC"));
    }

    private static Deck deck(String commander, String basic) {
        Deck d = new Deck(commander);
        d.getOrCreate(DeckSection.Commander).add(commander, 1);
        d.getMain().add(basic, 99);
        return d;
    }

    @Test(timeOut = 240_000)
    public void cardsAreSentWithTheirOwnersPrinting() throws Exception {
        MyRandom.setRandom(new Random(5));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            PlayerView meView = PaymentTest.untilMyMain(session, browser);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            ViewJson views = new ViewJson(json);
            Map<String, String> art = Decks.cardArt(deckJson());
            views.setTokenArt(owner -> owner != null && owner.getId() == meView.getId() ? art : null);

            Card orb = CardFactory.getCard(StaticData.instance().getCommonCards().getCard("Alhammarret's Archive", "TRC"), me, g);
            g.getAction().moveTo(ZoneType.Hand, orb, null, null);
            ObjectNode o = views.card(g.getView(), orb.getView(), meView, true);
            Assert.assertEquals(o.path("art").asText(), ORB, "shows the precon's printing: " + o);

            Card forest = me.getCardsIn(ZoneType.Library).get(0);
            Assert.assertFalse(views.card(g.getView(), forest.getView(), meView, true).has("art"), "no printing in the deck: shown by name");
        } finally {
            session.abort();
        }
    }
}
