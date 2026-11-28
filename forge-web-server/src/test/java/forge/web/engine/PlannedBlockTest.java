package forge.web.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.StaticData;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardFactory;
import forge.game.combat.Combat;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.zone.ZoneType;
import forge.util.MyRandom;
import java.util.List;
import java.util.Random;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/**
 * While you're still declaring blockers, the creature you've put on an attacker goes to the browser
 * as blocking it. Forge lists it only among the planned blockers until the blocks are confirmed, so
 * reading the declared ones showed every attacker as unblocked and no block arrows.
 */
public class PlannedBlockTest {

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
    public void aBlockBeingDeclaredIsSent() throws Exception {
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

            Card attacker = CardFactory.getCard(StaticData.instance().getCommonCards().getCard("Grizzly Bears"), ai, g);
            Card blocker = CardFactory.getCard(StaticData.instance().getCommonCards().getCard("Grizzly Bears"), me, g);
            g.getAction().moveTo(ZoneType.Battlefield, attacker, null, null);
            g.getAction().moveTo(ZoneType.Battlefield, blocker, null, null);

            Combat combat = new Combat(ai);
            g.getPhaseHandler().setCombat(combat);
            try {
                combat.addAttacker(attacker, me);
                combat.addBlocker(attacker, blocker);   // what a click in InputBlock does; not yet confirmed
                g.updateCombatForView();

                ObjectNode o = new ViewJson(new ObjectMapper()).card(g.getView(), blocker.getView(), meView, true);
                Assert.assertEquals(o.path("blocking").asText(), "Grizzly Bears", "names what it blocks: " + o);
                Assert.assertEquals(o.path("blockingIds").size(), 1, "one attacker: " + o);
                Assert.assertEquals(o.path("blockingIds").get(0).asInt(), attacker.getId(), "by id: " + o);
            } finally {
                g.getPhaseHandler().setCombat(null);
            }
        } finally {
            session.abort();
        }
    }
}
