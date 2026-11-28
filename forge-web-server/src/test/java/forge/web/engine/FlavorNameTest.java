package forge.web.engine;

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
import forge.item.PaperCard;
import forge.util.MyRandom;
import java.util.List;
import java.util.Random;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/**
 * A printing with a flavor name (Universes Beyond: Star Trek Commander's "Orb of the Emissary" is
 * Alhammarret's Archive) goes to the browser under its real name. Scryfall has no card called
 * "Orb of the Emissary", so a card sent under that name showed up with no art.
 */
public class FlavorNameTest {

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

    @Test(timeOut = 240_000)
    public void flavorNamedCardsAreSentByTheirRealName() throws Exception {
        MyRandom.setRandom(new Random(5));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            PlayerView meView = PaymentTest.untilMyMain(session, browser);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());

            PaperCard orb = StaticData.instance().getCommonCards().getCard("Alhammarret's Archive", "TRC");
            Assert.assertNotNull(orb, "Forge has the Star Trek Commander printing");
            Card c = CardFactory.getCard(orb, me, g);
            g.getAction().moveTo(ZoneType.Hand, c, null, null);
            Assert.assertEquals(c.getView().getCurrentState().getName(), "Orb of the Emissary", "Forge displays the flavor name");

            ObjectNode o = new ViewJson(new ObjectMapper()).card(g.getView(), c.getView(), meView, true);
            Assert.assertEquals(o.path("name").asText(), "Alhammarret's Archive", "sent by the name Scryfall knows: " + o);
        } finally {
            session.abort();
        }
    }
}
