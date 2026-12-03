package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
 * Convoke as part of paying: no step of its own; while paying, untapped creatures are mana sources.
 * A click taps one for a symbol of its color (else generic), a second click takes it back, a creature
 * with its own mana ability asks which, cancelling untaps them, and Auto-pay uses them only for what
 * the lands can't pay.
 */
public class ConvokeTest {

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

    private static Card make(Game g, Player me, String name, ZoneType zone) throws Exception {
        return UseLaterTest.onGameThread(g, () -> UseLaterTest.make(me, name, zone));
    }

    private static String unpaid(Player me) {
        SpellAbility sa = me.getPaidForSA();
        return sa == null || sa.getManaCostBeingPaid() == null ? "" : sa.getManaCostBeingPaid().toString();
    }

    @Test(timeOut = 240_000)
    public void convokeWhilePaying() throws Exception {
        MyRandom.setRandom(new Random(5));
        List<String> sent = new CopyOnWriteArrayList<>();
        BrowserSeat seat = new BrowserSeat(JSON, sent::add);
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), seat),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            untilMyMain(session, seat);
            Game g = session.game();
            var ctl = seat.webController();
            Player me = ctl.getPlayer();
            // Nothing else to pay with but what each step sets up.
            UseLaterTest.onGameThread(g, () -> {
                me.getManaPool().resetPool();
                for (Card c : me.getCardsIn(ZoneType.Battlefield)) {
                    c.tap(true, null, null);
                }
                return null;
            });
            Card bears1 = make(g, me, "Grizzly Bears", ZoneType.Battlefield);
            Card bears2 = make(g, me, "Grizzly Bears", ZoneType.Battlefield);
            Card thopter = make(g, me, "Ornithopter", ZoneType.Battlefield);
            Card elves = make(g, me, "Llanowar Elves", ZoneType.Battlefield);
            UseLaterTest.onGameThread(g, () -> {
                elves.setSickness(false);   // so its own mana ability works too
                return null;
            });
            for (int i = 0; i < 3; i++) {
                make(g, me, "Forest", ZoneType.Battlefield);
            }
            Card wurm = make(g, me, "Siege Wurm", ZoneType.Hand);   // {5}{G}{G}, convoke

            // Casting goes straight to paying: no "choose creatures to tap for convoke" first.
            FThreads.invokeInEdtLater(() -> ctl.selectCard(wurm.getView(), null, null));
            waitFor("paying", () -> ctl.getInputQueue().getInput() instanceof InputPayMana && seat.shownInput() == ctl.getInputQueue().getInput());
            Assert.assertNull(seat.openAsk(), "no convoke step");
            Assert.assertEquals(unpaid(me), "{5}{G}{G}");
            Payment.Info info = Payment.info(ctl, me);
            Assert.assertEquals(info.helpers(), "Convoke");
            Assert.assertTrue(info.sources().containsAll(List.of(bears1.getId(), bears2.getId(), thopter.getId(), elves.getId())), "creatures are sources: " + info.sources());

            // A green creature pays {G}; clicked again, it's taken back.
            FThreads.invokeInEdtAndWait(() -> ctl.selectCard(bears1.getView(), null, null));
            Assert.assertTrue(bears1.isTapped());
            Assert.assertEquals(unpaid(me), "{5}{G}");
            Assert.assertEquals(Payment.info(ctl, me).helped().get(bears1.getId()), "G");
            FThreads.invokeInEdtAndWait(() -> ctl.selectCard(bears1.getView(), null, null));
            Assert.assertFalse(bears1.isTapped());
            Assert.assertEquals(unpaid(me), "{5}{G}{G}");

            FThreads.invokeInEdtAndWait(() -> ctl.selectCard(bears1.getView(), null, null));
            FThreads.invokeInEdtAndWait(() -> ctl.selectCard(bears2.getView(), null, null));
            Assert.assertEquals(unpaid(me), "{5}");
            // A colorless creature pays generic.
            FThreads.invokeInEdtAndWait(() -> ctl.selectCard(thopter.getView(), null, null));
            Assert.assertEquals(unpaid(me), "{4}");

            // Llanowar Elves can also make {G} itself: which mana?
            FThreads.invokeInEdtLater(() -> ctl.selectCard(elves.getView(), null, null));
            waitFor("which mana", () -> seat.openAsk() != null);
            ObjectNode ask = seat.openAsk();
            Assert.assertTrue(ask.path("mana").asBoolean(), "asked by the card: " + ask);
            int convoke = -1;
            for (int i = 0; i < ask.path("options").size(); i++) {
                JsonNode o = ask.path("options").get(i);
                if ("Convoke".equals(o.path("tag").asText())) {
                    convoke = i;
                }
            }
            Assert.assertEquals(ask.path("options").size(), 2, "its own {G} and convoke: " + ask);
            Assert.assertTrue(convoke >= 0, "a convoke option: " + ask);
            seat.answer(ask.path("id").asInt(), JSON.createArrayNode().add(convoke), null);
            waitFor("convoked", () -> elves.isTapped() && unpaid(me).equals("{3}"));

            // The lands pay the rest; the spell remembers which creatures convoked it.
            FThreads.invokeInEdtLater(() -> Payment.ok(ctl, me));
            waitFor("auto-paid, waiting to confirm", () -> AutoPay.held(ctl) != null || ctl.getInputQueue().getInput() instanceof InputPassPriority);
            if (AutoPay.held(ctl) != null) {
                FThreads.invokeInEdtLater(() -> Payment.ok(ctl, me));
            }
            waitFor("cast", () -> ctl.getInputQueue().getInput() instanceof InputPassPriority && wurm.getZone().getZoneType() == ZoneType.Stack);
            var convoked = g.getStack().peek().getSpellAbility().getTappedForConvoke();
            Assert.assertTrue(convoked.containsAll(List.of(bears1, bears2, thopter, elves)), "convoked by: " + convoked);
        } finally {
            session.abort();
        }
    }

    @Test(timeOut = 240_000)
    public void cancelUntapsAndAutoPayHelps() throws Exception {
        MyRandom.setRandom(new Random(6));
        List<String> sent = new CopyOnWriteArrayList<>();
        BrowserSeat seat = new BrowserSeat(JSON, sent::add);
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), seat),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            untilMyMain(session, seat);
            Game g = session.game();
            var ctl = seat.webController();
            Player me = ctl.getPlayer();
            UseLaterTest.onGameThread(g, () -> {
                me.getManaPool().resetPool();
                for (Card c : me.getCardsIn(ZoneType.Battlefield)) {
                    c.tap(true, null, null);
                }
                return null;
            });
            Card[] bears = new Card[5];
            for (int i = 0; i < bears.length; i++) {
                bears[i] = make(g, me, "Grizzly Bears", ZoneType.Battlefield);
            }
            Card f1 = make(g, me, "Forest", ZoneType.Battlefield);
            Card f2 = make(g, me, "Forest", ZoneType.Battlefield);
            Card wurm = make(g, me, "Siege Wurm", ZoneType.Hand);

            // Cancelling the cast untaps the creatures that helped.
            FThreads.invokeInEdtLater(() -> ctl.selectCard(wurm.getView(), null, null));
            waitFor("paying", () -> ctl.getInputQueue().getInput() instanceof InputPayMana && seat.shownInput() == ctl.getInputQueue().getInput());
            FThreads.invokeInEdtAndWait(() -> ctl.selectCard(bears[0].getView(), null, null));
            Assert.assertTrue(bears[0].isTapped());
            FThreads.invokeInEdtLater(() -> Payment.cancel(ctl, me));
            waitFor("cancelled", () -> ctl.getInputQueue().getInput() instanceof InputPassPriority && wurm.getZone().getZoneType() == ZoneType.Hand);
            waitFor("untapped", () -> !bears[0].isTapped());

            // Two Forests and five Bears for {5}{G}{G}: Auto-pay taps the five creatures and both lands.
            waitFor("priority shown", () -> seat.shownInput() == ctl.getInputQueue().getInput());
            FThreads.invokeInEdtLater(() -> ctl.selectCard(wurm.getView(), null, null));
            waitFor("paying again", () -> ctl.getInputQueue().getInput() instanceof InputPayMana && seat.shownInput() == ctl.getInputQueue().getInput());
            FThreads.invokeInEdtLater(() -> Payment.ok(ctl, me));
            waitFor("auto-paid, waiting to confirm", () -> AutoPay.held(ctl) != null || ctl.getInputQueue().getInput() instanceof InputPassPriority);
            if (AutoPay.held(ctl) != null) {
                Assert.assertTrue(AutoPay.held(ctl).names().contains("Grizzly Bears"), "says it tapped the creatures: " + AutoPay.held(ctl).names());
                FThreads.invokeInEdtLater(() -> Payment.ok(ctl, me));
            }
            waitFor("cast", () -> ctl.getInputQueue().getInput() instanceof InputPassPriority && wurm.getZone().getZoneType() == ZoneType.Stack);
            for (Card b : bears) {
                Assert.assertTrue(b.isTapped(), "all five helped");
            }
            Assert.assertTrue(f1.isTapped() && f2.isTapped(), "and both lands");
        } finally {
            session.abort();
        }
    }
}
