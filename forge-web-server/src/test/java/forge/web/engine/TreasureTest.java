package forge.web.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.StaticData;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.card.CardFactory;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.input.InputPassPriority;
import forge.gamemodes.match.input.InputPayMana;
import forge.gui.FThreads;
import forge.util.MyRandom;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/**
 * Treasures: a click goes straight to "which color?" (no "sacrifice it?"), a tapped one clicked while
 * paying says why instead of an empty "Choose an ability", and Auto-pay uses one when it's needed.
 */
public class TreasureTest {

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

    private static Card treasure(Game g, Player me) throws Exception {
        return UseLaterTest.onGameThread(g, () -> {
            Card t = CardFactory.getCard(StaticData.instance().getAllTokens().getToken("c_a_treasure_sac"), me, g);
            return g.getAction().moveToPlay(t, me, null, AbilityKey.newMap());
        });
    }

    @Test(timeOut = 240_000)
    public void treasures() throws Exception {
        MyRandom.setRandom(new Random(11));
        List<String> sent = new CopyOnWriteArrayList<>();
        BrowserSeat seat = new BrowserSeat(JSON, sent::add);
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), seat),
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
            Player me = seat.webController().getPlayer();
            var ctl = seat.webController();

            // Clicked with priority: straight to which color, then it's gone and the mana is there.
            Card first = treasure(g, me);
            FThreads.invokeInEdtLater(() -> ctl.selectCard(first.getView(), null, null)); // blocks until answered
            waitFor("which color", () -> seat.openAsk() != null);
            ObjectNode ask = seat.openAsk();
            Assert.assertTrue(ask.path("mana").asBoolean() && ask.path("options").size() == 5, "which color, not sacrifice it?: " + ask);
            seat.answerOpenWithDefaults();
            waitFor("the mana", () -> me.getManaPool().totalMana() == 1);
            Assert.assertEquals(first.getZone().getZoneType(), ZoneType.Graveyard);
            waitFor("priority again", () -> seat.openAsk() == null && ctl.getInputQueue().getInput() instanceof InputPassPriority
                    && seat.shownInput() == ctl.getInputQueue().getInput());
            UseLaterTest.onGameThread(g, () -> {
                me.getManaPool().resetPool();
                for (Card c : me.getCardsIn(ZoneType.Battlefield)) {
                    if (c.isLand()) {
                        c.tap(true, null, null);
                    }
                }
                return null;
            });

            // Paying for Grizzly Bears with a Forest and a Treasure: Auto-pay uses the Treasure.
            Card forest = UseLaterTest.onGameThread(g, () -> UseLaterTest.make(me, "Forest", ZoneType.Battlefield));
            Card second = treasure(g, me);
            Card tapped = treasure(g, me);
            UseLaterTest.onGameThread(g, () -> {
                tapped.tap(true, null, null);
                return null;
            });
            Card bears = UseLaterTest.onGameThread(g, () -> UseLaterTest.make(me, "Grizzly Bears", ZoneType.Hand));
            FThreads.invokeInEdtLater(() -> ctl.selectCard(bears.getView(), null, null));
            waitFor("paying", () -> ctl.getInputQueue().getInput() instanceof InputPayMana && seat.shownInput() == ctl.getInputQueue().getInput());

            // A tapped Treasure clicked while paying: a notice, no empty "Choose an ability" left open.
            int before = sent.size();
            FThreads.invokeInEdtLater(() -> ctl.selectCard(tapped.getView(), null, null));
            waitFor("a notice", () -> sent.subList(before, sent.size()).stream().anyMatch(m -> m.contains("\"notice\"") && m.contains("is tapped")));
            Assert.assertNull(seat.openAsk(), "no question left open");

            FThreads.invokeInEdtLater(() -> Payment.ok(ctl, me));
            waitFor("bears paid for", () -> ctl.getInputQueue().getInput() instanceof InputPassPriority);
            Assert.assertEquals(bears.getZone().getZoneType(), ZoneType.Stack);
            Assert.assertTrue(forest.isTapped());
            Assert.assertEquals(second.getZone().getZoneType(), ZoneType.Graveyard);
        } finally {
            session.abort();
        }
    }
}
