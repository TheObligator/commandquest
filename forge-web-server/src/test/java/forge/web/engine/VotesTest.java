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

    /** Voting for a permanent (Council's Judgment) is done by clicking it on the table, with the count on the prompt. */
    @Test(timeOut = 300_000)
    public void councilsJudgmentVotesOnTheTable() throws Exception {
        CombosTest.Person p = CombosTest.table(9, 0);
        try {
            Card c = UseLaterTest.onGameThread(p.game(), () -> UseLaterTest.make(p.me(), "Council's Judgment", ZoneType.Hand));
            forge.game.player.Player them = p.game().getPlayers().stream().filter(x -> x != p.me()).findFirst().orElseThrow();
            Card ring = UseLaterTest.onGameThread(p.game(), () -> UseLaterTest.make(them, "Sol Ring", ZoneType.Battlefield));
            PaymentTest.waitFor(p::priority, "priority");
            CombosTest.edt(() -> p.ctl().selectCard(c.getView(), null, null));
            PaymentTest.waitFor(() -> Payment.info(p.ctl(), p.me()) != null, "the payment");
            CombosTest.edt(() -> Payment.payFree(p.ctl(), p.game(), p.me()));
            PaymentTest.waitFor(() -> p.priority() && !p.game().getStack().isEmpty(), "on the stack");
            p.got.clear();
            CombosTest.edt(() -> p.ctl().selectButtonOk());
            PaymentTest.waitFor(() -> p.ctl().tableVote() != null
                    && p.ctl().getInputQueue().getInput() instanceof forge.gamemodes.match.input.InputSelectEntitiesFromList<?>, "the vote on the table");
            Assert.assertNull(p.seat.openAsk(), "no vote window");
            PaymentTest.waitFor(() -> p.got.stream().anyMatch(m -> m.has("vote")), "the prompt with the count");
            JsonNode prompt = p.got.stream().filter(m -> m.has("vote")).reduce((a, b) -> b).orElseThrow();
            Assert.assertEquals(prompt.path("vote").path("cardName").asText(), "Council's Judgment");
            Assert.assertEquals(prompt.path("card").path("name").asText(), "Council's Judgment", "the card asking is shown: " + prompt);
            CombosTest.edt(() -> p.ctl().selectCard(ring.getView(), null, null));
            PaymentTest.waitFor(() -> p.ready() && p.ctl().tableVote() == null && Votes.current(p.game()) == null, "the vote is over");
            Assert.assertTrue(ring.getZone() == null || !ring.isInPlay() || p.game().getCardState(ring).isInZone(ZoneType.Exile),
                    "Sol Ring was voted out");
        } finally {
            p.session.abort();
        }
    }
}
