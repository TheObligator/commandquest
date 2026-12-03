package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import forge.game.card.Card;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.input.InputConfirm;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/** A "you may" trigger asks in a window: the card, the question in plain words, what set it off, and its always yes / no setting. */
public class YouMayTest {

    @BeforeClass
    public void startEngine() {
        ForgeEngine.start();
    }

    @Test(timeOut = 300_000)
    public void primordialSageAsksInAWindow() throws Exception {
        CombosTest.Person p = CombosTest.table(9, 0);
        try {
            UseLaterTest.onGameThread(p.game(), () -> UseLaterTest.make(p.me(), "Primordial Sage", ZoneType.Battlefield));
            Card elves = UseLaterTest.onGameThread(p.game(), () -> UseLaterTest.make(p.me(), "Llanowar Elves", ZoneType.Hand));
            PaymentTest.waitFor(p::priority, "priority");
            p.got.clear();
            CombosTest.edt(() -> p.ctl().selectCard(elves.getView(), null, null));
            PaymentTest.waitFor(() -> Payment.info(p.ctl(), p.me()) != null, "the payment");
            CombosTest.edt(() -> Payment.payFree(p.ctl(), p.game(), p.me()));
            // Forge asks an optional trigger as it resolves: pass priority with it on the stack.
            PaymentTest.waitFor(() -> p.priority() && p.game().getStack().size() >= 2, "the trigger on the stack");
            CombosTest.edt(() -> p.ctl().selectButtonOk());
            PaymentTest.waitFor(() -> p.ctl().getInputQueue().getInput() instanceof InputConfirm && p.ctl().youMay() != null, "the you may");
            PaymentTest.waitFor(() -> p.got.stream().anyMatch(m -> m.path("entering").path("youMay").asBoolean()), "the prompt");
            JsonNode e = p.got.stream().filter(m -> m.path("entering").path("youMay").asBoolean()).reduce((a, b) -> b).orElseThrow().path("entering");
            Assert.assertEquals(e.path("heading").asText(), "Primordial Sage", e.toString());
            Assert.assertEquals(e.path("title").asText(), "Whenever you cast a creature spell", e.toString());
            Assert.assertEquals(e.path("question").asText(), "Draw a card?", e.toString());
            Assert.assertEquals(e.path("cause").path("name").asText(), "Llanowar Elves", e.toString());
            Assert.assertTrue(e.path("preset").path("key").asText().startsWith("Primordial Sage"), e.toString());
            Assert.assertTrue(e.path("preset").path("mayAsk").asBoolean());
            int hand = p.me().getCardsIn(ZoneType.Hand).size();
            CombosTest.edt(() -> p.ctl().selectButtonOk());
            PaymentTest.waitFor(() -> p.ctl().youMay() == null, "answered");
            PaymentTest.waitFor(() -> p.me().getCardsIn(ZoneType.Hand).size() == hand + 1 || !p.game().getStack().isEmpty(), "the trigger");
        } finally {
            p.session.abort();
        }
    }
}
