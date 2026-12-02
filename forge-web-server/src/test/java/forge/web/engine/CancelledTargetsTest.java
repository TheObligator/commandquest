package forge.web.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.GameState;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.input.InputPassPriority;
import forge.gui.FThreads;
import forge.util.MyRandom;
import java.util.List;
import java.util.Random;
import java.util.function.BooleanSupplier;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/**
 * Cancelling an activation after its only target was chosen for you leaves the ability ready to
 * use again. (Wand of Orcus with Sefris the only creature: equip, tap a land, Cancel. Forge kept
 * Sefris as the equip's target, so the Wand then had "nothing it can target".)
 */
public class CancelledTargetsTest {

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

    private static void waitFor(String what, BooleanSupplier cond) throws InterruptedException {
        long end = System.currentTimeMillis() + 30_000;
        while (!cond.getAsBoolean()) {
            Assert.assertTrue(System.currentTimeMillis() < end, "timed out waiting: " + what);
            Thread.sleep(5);
        }
    }

    @Test(timeOut = 240_000)
    public void equipStillWorksAfterCancellingItsPayment() throws Exception {
        MyRandom.setRandom(new Random(11));
        BrowserSeat seat = new BrowserSeat(JSON, s -> { });
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Sefris of the Hidden Ways", "Swamp"), seat),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            BooleanSupplier ready = () -> seat.openAsk() != null || (seat.webController() != null
                    && seat.webController().getInputQueue().getInput() != null && seat.shownInput() == seat.webController().getInputQueue().getInput());
            long end = System.currentTimeMillis() + 60_000;
            while (true) {
                Assert.assertTrue(System.currentTimeMillis() < end, "never reached my main phase");
                if (ready.getAsBoolean()) {
                    var ctl = seat.webController();
                    Game g = session.game();
                    if (seat.openAsk() == null && ctl.getInputQueue().getInput() instanceof InputPassPriority
                            && g.getPhaseHandler().isPlayerTurn(ctl.getPlayer()) && g.getPhaseHandler().getPhase() == PhaseType.MAIN1
                            && g.getStack().isEmpty()) {
                        break;
                    }
                    if (seat.openAsk() != null) {
                        seat.answerOpenWithDefaults();
                    } else {
                        GameSessionTest.pass(ctl);
                    }
                }
                Thread.sleep(30);
            }
            Game g = session.game();
            var ctl = seat.webController();
            Player me = ctl.getPlayer();
            Card[] cards = UseLaterTest.onGameThread(g, () -> {
                GameState st = new GameState();
                st.parse(List.of(
                        "turn=19", "activeplayer=p0", "activephase=MAIN1", "p0life=32", "p1life=40", "p0landsplayed=1",
                        "p0battlefield=Swamp;Island;Plains;Sefris of the Hidden Ways|IsCommander;Wand of Orcus",
                        "p0command=",
                        "p1battlefield=Island"));
                st.applyToGame(g);
                Card wand = me.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.getName().equals("Wand of Orcus")).findFirst().orElseThrow();
                Card swamp = me.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.getName().equals("Swamp")).findFirst().orElseThrow();
                return new Card[] {wand, swamp};
            });
            Card wand = cards[0];
            Card swamp = cards[1];
            waitFor("priority", () -> ctl.getInputQueue().getInput() instanceof InputPassPriority);

            // Sefris is the only creature: chosen for you, straight to paying.
            FThreads.invokeInEdtLater(() -> ctl.selectCard(wand.getView(), null, null));
            waitFor("the equip's payment", () -> Payment.info(ctl, me) != null);
            FThreads.invokeInEdtLater(() -> ctl.selectCard(swamp.getView(), null, null));
            waitFor("the Swamp paid {1}", () -> {
                Payment.Info info = Payment.info(ctl, me);
                return swamp.isTapped() && info != null && info.cost().equals("{2}")
                        && ctl.getInputQueue().getInput() == seat.shownInput();
            });
            FThreads.invokeInEdtLater(ctl::selectButtonCancel);
            waitFor("back to priority", () -> ctl.getInputQueue().getInput() instanceof InputPassPriority && !swamp.isTapped());

            Assert.assertFalse(UseLaterTest.onGameThread(g, () -> Explain.noTargets(wand, me, null, null)),
                    "the Wand still has Sefris to equip");
            FThreads.invokeInEdtLater(() -> ctl.selectCard(wand.getView(), null, null));
            waitFor("the equip's payment again", () -> Payment.info(ctl, me) != null);
        } finally {
            session.abort();
        }
    }
}
