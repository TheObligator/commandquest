package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.game.card.Card;
import forge.game.zone.ZoneType;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/** A vote asks in its own window, with the votes so far and the voters in turn order, and is shown to the others meanwhile. */
public class VotesTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @BeforeClass
    public void startEngine() {
        ForgeEngine.start();
    }

    @Test(timeOut = 300_000)
    public void expropriateAsksWithTheCount() throws Exception {
        CombosTest.Person p = CombosTest.table(9, 0);
        try {
            Card c = UseLaterTest.onGameThread(p.game(), () -> UseLaterTest.make(p.me(), "Expropriate", ZoneType.Hand));
            PaymentTest.waitFor(p::priority, "priority");
            CombosTest.edt(() -> p.ctl().selectCard(c.getView(), null, null));
            PaymentTest.waitFor(() -> Payment.info(p.ctl(), p.me()) != null, "the payment");
            CombosTest.edt(() -> Payment.payFree(p.ctl(), p.game(), p.me()));
            PaymentTest.waitFor(() -> p.priority() && !p.game().getStack().isEmpty(), "Expropriate on the stack");
            CombosTest.edt(() -> p.ctl().selectButtonOk());
            PaymentTest.waitFor(() -> p.seat.openAsk() != null, "the vote");

            ObjectNode ask = p.seat.openAsk();
            Assert.assertEquals(ask.path("kind").asText(), "vote", ask.toString());
            Assert.assertEquals(ask.path("title").asText(), "Expropriate");
            Assert.assertEquals(ask.path("options").size(), 2, ask.toString());
            JsonNode voters = ask.path("voters");
            Assert.assertEquals(voters.size(), 2);
            Assert.assertEquals(voters.get(0).path("player").asText(), String.valueOf(p.me().getId()), "the caster votes first");
            Assert.assertTrue(voters.get(0).path("now").asBoolean());
            ObjectNode current = Votes.current(p.game());
            Assert.assertNotNull(current, "the others can follow it");
            Assert.assertEquals(current.path("voter").asText(), String.valueOf(p.me().getId()));

            p.seat.answer(ask.path("id").asInt(), JSON.createArrayNode().add(0), null);
            PaymentTest.waitFor(() -> p.ready() && p.seat.openAsk() == null && Votes.current(p.game()) == null, "the vote is over");
        } finally {
            p.session.abort();
        }
    }
}
