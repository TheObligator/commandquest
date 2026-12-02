package forge.web.engine;

import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.zone.ZoneType;
import forge.util.MyRandom;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/**
 * A game saved at a quiet moment and put back onto a new game with the same seats and decks: the
 * board, hands and libraries, life, whose turn and which step, and what Forge's format leaves out
 * (commander damage and tax, the monarch).
 */
public class GameSaveTest {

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

    private static List<String> names(Player p, ZoneType z) {
        return p.getCardsIn(z).stream().map(Card::getName).collect(Collectors.toList());
    }

    @Test(timeOut = 240_000)
    public void aSavedGameComesBack() throws Exception {
        MyRandom.setRandom(new Random(9));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession first = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        ObjectNode save;
        List<String> myField;
        List<String> myHand;
        List<String> myLibraryTop;
        int turn;
        try {
            PlayerView meView = PaymentTest.untilMyMain(first, browser);
            Game g = first.game();
            Player me = g.getPlayer(meView.getId());
            Player ai = g.getPlayers().stream().filter(p -> p != me).findFirst().orElseThrow();
            save = UseLaterTest.onGameThread(g, () -> {
                UseLaterTest.make(me, "Llanowar Elves", ZoneType.Battlefield);
                UseLaterTest.make(me, "Sol Ring", ZoneType.Battlefield);
                UseLaterTest.make(ai, "Counterspell", ZoneType.Graveyard);
                me.setLife(31, null);
                Card talrand = ai.getCommanders().get(0);
                me.addCommanderDamage(talrand, 7);
                ai.incCommanderCast(talrand);
                ai.incCommanderCast(talrand);
                g.getAction().becomeMonarch(ai, null);
                Assert.assertTrue(GameSave.quiet(g), "my main phase, nothing on the stack");
                return GameSave.capture(g);
            });
            myField = names(me, ZoneType.Battlefield);
            myHand = names(me, ZoneType.Hand);
            myLibraryTop = names(me, ZoneType.Library).subList(0, 5);
            turn = g.getPhaseHandler().getTurn();
        } finally {
            first.abort();
        }

        // A new game with the same seats and decks takes the save as it starts.
        MyRandom.setRandom(new Random(77));
        GameSessionTest.ScriptedBrowser again = new GameSessionTest.ScriptedBrowser();
        GameSession second = GameSession.startCommander(List.of(
                        new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), again),
                        new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)),
                new GameSession.Options(0, null, null).withSaving(save, null));
        try {
            PlayerView meView = PaymentTest.untilMyMain(second, again);
            Game g = second.game();
            Player me = g.getPlayer(meView.getId());
            Player ai = g.getPlayers().stream().filter(p -> p != me).findFirst().orElseThrow();
            Assert.assertEquals(g.getPhaseHandler().getPhase(), PhaseType.MAIN1);
            Assert.assertEquals(g.getPhaseHandler().getTurn(), turn, "the same turn");
            Assert.assertEquals(me.getLife(), 31);
            Assert.assertEquals(names(me, ZoneType.Battlefield), myField);
            Assert.assertEquals(names(me, ZoneType.Hand), myHand);
            Assert.assertEquals(names(me, ZoneType.Library).subList(0, 5), myLibraryTop, "the library in the same order");
            Assert.assertTrue(names(ai, ZoneType.Graveyard).contains("Counterspell"));
            Card talrand = ai.getCommanders().get(0);
            Assert.assertEquals(talrand.getName(), "Talrand, Sky Summoner");
            Assert.assertEquals(me.getCommanderDamage(talrand), 7, "commander damage");
            Assert.assertEquals(ai.getCommanderCast(talrand), 2, "commander tax");
            Assert.assertEquals(g.getMonarch(), ai, "the monarch");
            Assert.assertEquals(meView.getCommanderDamage(talrand.getView()), 7, "and the view shows the damage");
        } finally {
            second.abort();
        }
    }
}
