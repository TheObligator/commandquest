package forge.web.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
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
 * Modal spells ask every mode in one window ({@code modes}): counted when a mode can repeat, with spree
 * costs and the spell's own cost for the total. Optional costs (buyback) ask in it too, with what they cost.
 */
public class ModesTest {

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

    private static void untilMyMain(GameSession session, BrowserSeat seat) throws Exception {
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
                    return;
                }
                if (seat.openAsk() != null) {
                    seat.answerOpenWithDefaults();
                } else {
                    GameSessionTest.pass(ctl);
                }
            }
            Thread.sleep(30);
        }
    }

    private static String unpaid(Player me) {
        SpellAbility sa = me.getPaidForSA();
        return sa == null || sa.getManaCostBeingPaid() == null ? "" : sa.getManaCostBeingPaid().toString();
    }

    private static ArrayNode picks(int... i) {
        ArrayNode a = JSON.createArrayNode();
        for (int x : i) {
            a.add(x);
        }
        return a;
    }

    /** Casts {@code name} from hand and waits for the modes window. */
    private static ObjectNode cast(Game g, Player me, BrowserSeat seat, String name) throws Exception {
        var ctl = seat.webController();
        waitFor("priority", () -> ctl.getInputQueue().getInput() instanceof InputPassPriority && seat.shownInput() == ctl.getInputQueue().getInput());
        Card c = UseLaterTest.onGameThread(g, () -> UseLaterTest.make(me, name, ZoneType.Hand));
        FThreads.invokeInEdtLater(() -> ctl.selectCard(c.getView(), null, null));
        waitFor(name + "'s window", () -> seat.openAsk() != null);
        return seat.openAsk();
    }

    /** Waits for paying, notes what's unpaid, and backs out. */
    private static String payThenCancel(BrowserSeat seat, Player me) throws Exception {
        var ctl = seat.webController();
        waitFor("paying", () -> ctl.getInputQueue().getInput() instanceof InputPayMana && seat.shownInput() == ctl.getInputQueue().getInput());
        String cost = unpaid(me);
        FThreads.invokeInEdtLater(() -> Payment.cancel(ctl, me));
        waitFor("cancelled", () -> ctl.getInputQueue().getInput() instanceof InputPassPriority);
        return cost;
    }

    @Test(timeOut = 240_000)
    public void modesAndOptionalCosts() throws Exception {
        MyRandom.setRandom(new Random(8));
        List<String> sent = new CopyOnWriteArrayList<>();
        BrowserSeat seat = new BrowserSeat(JSON, sent::add);
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Talrand, Sky Summoner", "Island"), seat),
                new GameSession.Seat("AI 1", deck("Ezuri, Renegade Leader", "Forest"), null)));
        try {
            untilMyMain(session, seat);
            Game g = session.game();
            Player me = seat.webController().getPlayer();

            // Mystic Confluence: three, the same mode more than once. Draw three times.
            ObjectNode ask = cast(g, me, seat, "Mystic Confluence");
            Assert.assertEquals(ask.path("kind").asText(), "modes", "one window: " + ask);
            Assert.assertTrue(ask.path("repeat").asBoolean());
            Assert.assertEquals(ask.path("max").asInt(), 3);
            // Every mode is listed; those Forge leaves out are greyed with why (nothing on the stack to counter).
            Assert.assertEquals(ask.path("options").size(), 3, ask.toString());
            Assert.assertEquals(ask.path("options").get(0).path("off").asText(), "No legal target", ask.toString());
            Assert.assertTrue(ask.path("cancel").asBoolean(), "a spell can be cancelled here");
            Assert.assertTrue(ask.path("message").asText().contains("more than once"), ask.path("message").asText());
            seat.answer(ask.path("id").asInt(), picks(0, 0, 0), null);   // a greyed mode isn't taken
            Assert.assertNotNull(seat.openAsk(), "a mode that can't be chosen isn't taken");
            int draw = -1;
            for (int i = 0; i < ask.path("options").size(); i++) {
                if (ask.path("options").get(i).path("label").asText().toLowerCase().contains("draw")) {
                    draw = i;
                }
            }
            Assert.assertTrue(draw >= 0, "a draw mode: " + ask);
            int id = ask.path("id").asInt();
            seat.answer(id, picks(draw, draw, draw, draw), null);   // four is too many: still open
            Assert.assertNotNull(seat.openAsk(), "too many modes isn't taken");
            seat.answer(id, picks(draw, draw, draw), null);
            Assert.assertEquals(payThenCancel(seat, me), "{3}{U}{U}");

            // Final Showdown: spree. Each mode's cost, and the spell's own; one mode adds {1}.
            ask = cast(g, me, seat, "Final Showdown");
            Assert.assertEquals(ask.path("kind").asText(), "modes");
            Assert.assertEquals(ask.path("base").asText(), "{W}");
            Assert.assertEquals(ask.path("options").get(2).path("cost").asText(), "{3}{W}{W}");
            seat.answer(ask.path("id").asInt(), picks(0), null);
            Assert.assertEquals(payThenCancel(seat, me), "{1}{W}");

            // Cancel: the spell goes back to hand, nothing is cast or paid.
            ask = cast(g, me, seat, "Final Showdown");
            Assert.assertTrue(ask.path("cancel").asBoolean());
            seat.answer(ask.path("id").asInt(), null, null);
            var ctl = seat.webController();
            waitFor("back to priority", () -> ctl.getInputQueue().getInput() instanceof InputPassPriority && seat.openAsk() == null);
            Assert.assertTrue(g.getStack().isEmpty(), "nothing cast");
            Assert.assertTrue(me.getCardsIn(ZoneType.Hand).stream().anyMatch(c -> c.getName().equals("Final Showdown")), "back in hand");

            // Whispers of the Muse: buyback, with its cost; taken, the cost grows by {5}.
            ask = cast(g, me, seat, "Whispers of the Muse");
            Assert.assertEquals(ask.path("kind").asText(), "modes");
            Assert.assertTrue(ask.path("optional").asBoolean(), "optional costs: " + ask);
            Assert.assertEquals(ask.path("options").get(0).path("label").asText(), "Buyback");
            Assert.assertEquals(ask.path("options").get(0).path("cost").asText(), "{5}");
            Assert.assertEquals(ask.path("min").asInt(), 0);
            seat.answer(ask.path("id").asInt(), picks(0), null);
            Assert.assertEquals(payThenCancel(seat, me), "{5}{U}");

            // Cancelling the optional costs backs out too.
            ask = cast(g, me, seat, "Whispers of the Muse");
            seat.answer(ask.path("id").asInt(), null, null);
            waitFor("back to priority", () -> ctl.getInputQueue().getInput() instanceof InputPassPriority && seat.openAsk() == null);
            Assert.assertTrue(g.getStack().isEmpty(), "nothing cast");
        } finally {
            session.abort();
        }
    }

    @Test
    public void wording() {
        Assert.assertEquals(WebPlayerController.modesMessage(2, 2, false, false, 4), "Choose two.");
        Assert.assertEquals(WebPlayerController.modesMessage(1, 3, false, false, 3), "Choose one or more.");
        Assert.assertEquals(WebPlayerController.modesMessage(3, 3, true, false, 3), "Choose three. You may choose the same mode more than once.");
        Assert.assertEquals(WebPlayerController.manaText("3 W W"), "{3}{W}{W}");
        String[] may = WebPlayerController.youMayParts("Whenever another creature you control enters, you may pay {1}. If you do, draw a card.");
        Assert.assertEquals(may[0], "Whenever another creature you control enters");
        Assert.assertEquals(may[1], "Pay {1}?");
        Assert.assertEquals(WebPlayerController.youMayParts("Draw a card.")[1], "Use this ability?");
    }
}
