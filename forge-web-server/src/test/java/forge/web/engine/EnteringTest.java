package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.keyword.Keyword;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.input.InputConfirm;
import forge.gamemodes.match.input.InputSelectCardsFromList;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/** Questions asked as a permanent enters say which card is entering, in plain words (Entering). */
public class EnteringTest {

    @BeforeClass
    public void startEngine() {
        ForgeEngine.start();
    }

    /** Casts it for free and passes priority, until Forge asks something that isn't priority. */
    private static Card castAndResolve(CombosTest.Person p, String name) throws Exception {
        Card c = UseLaterTest.onGameThread(p.game(), () -> UseLaterTest.make(p.me(), name, ZoneType.Hand));
        PaymentTest.waitFor(p::priority, "priority");
        CombosTest.edt(() -> p.ctl().selectCard(c.getView(), null, null));
        PaymentTest.waitFor(() -> Payment.info(p.ctl(), p.me()) != null, "the payment");
        CombosTest.edt(() -> Payment.payFree(p.ctl(), p.game(), p.me()));
        PaymentTest.waitFor(() -> p.priority() && !p.game().getStack().isEmpty(), name + " on the stack");
        CombosTest.edt(() -> p.ctl().selectButtonOk());
        PaymentTest.waitFor(() -> p.ready() && !p.priority(), "a question as " + name + " enters");
        return c;
    }

    /** The last prompt sent, once it has the question's buttons. */
    private static JsonNode prompt(CombosTest.Person p) throws Exception {
        PaymentTest.waitFor(() -> last(p) != null && last(p).has("entering"), "a prompt about the card entering");
        return last(p);
    }

    private static JsonNode last(CombosTest.Person p) {
        for (int i = p.got.size() - 1; i >= 0; i--) {
            if (p.got.get(i).path("t").asText().equals("prompt")) {
                return p.got.get(i);
            }
        }
        return null;
    }

    @Test(timeOut = 300_000)
    public void unleashRiotAndDevourSayWhatTheyDo() throws Exception {
        CombosTest.Person p = CombosTest.table(3, 0);
        try {
            // Unleash: "With counter" is OK.
            Card cackler = castAndResolve(p, "Rakdos Cackler");
            Assert.assertTrue(p.ctl().getInputQueue().getInput() instanceof InputConfirm);
            JsonNode e = prompt(p).path("entering");
            Assert.assertEquals(e.path("card").asInt(), cackler.getId(), e.toString());
            Assert.assertEquals(e.path("title").asText(), "Unleash");
            Assert.assertEquals(e.path("ok").asText(), "With counter");
            Assert.assertEquals(e.path("cancel").asText(), "No counter");
            Assert.assertTrue(e.path("question").asText().startsWith("Enter with a +1/+1 counter?"), e.toString());
            CombosTest.edt(() -> p.ctl().selectButtonOk());
            PaymentTest.waitFor(() -> p.priority() && p.game().getStack().isEmpty(), "Rakdos Cackler resolved");
            Assert.assertEquals(p.game().getCardState(cackler).getCounters(CounterEnumType.P1P1), 1);
            Assert.assertFalse(last(p).has("entering"), "priority again: nothing entering");

            // Riot: No (Cancel) is haste, and it says so.
            Card riot = castAndResolve(p, "Gruul Spellbreaker");
            e = prompt(p).path("entering");
            Assert.assertEquals(e.path("title").asText(), "Riot");
            Assert.assertEquals(e.path("ok").asText(), "+1/+1 counter");
            Assert.assertEquals(e.path("cancel").asText(), "Haste");
            CombosTest.edt(() -> p.ctl().selectButtonCancel());
            PaymentTest.waitFor(() -> p.priority() && p.game().getStack().isEmpty(), "Gruul Spellbreaker resolved");
            Card spellbreaker = p.game().getCardState(riot);
            Assert.assertEquals(spellbreaker.getCounters(CounterEnumType.P1P1), 0);
            Assert.assertTrue(spellbreaker.hasKeyword(Keyword.HASTE), "haste");

            // Devour 1: sacrifice one of the two Elves.
            Card elf = UseLaterTest.onGameThread(p.game(), () -> {
                UseLaterTest.make(p.me(), "Llanowar Elves", ZoneType.Battlefield);
                return UseLaterTest.make(p.me(), "Llanowar Elves", ZoneType.Battlefield);
            });
            Card mulcher = castAndResolve(p, "Skullmulcher");
            e = prompt(p).path("entering");
            Assert.assertEquals(e.path("title").asText(), "Devour 1");
            Assert.assertEquals(e.path("ok").asText(), "Choose creatures");
            Assert.assertEquals(e.path("cancel").asText(), "Don't sacrifice");
            Assert.assertTrue(e.path("question").asText().contains("1 +1/+1 counter for each one"), e.toString());
            int before = p.got.size();
            CombosTest.edt(() -> p.ctl().selectButtonOk());
            PaymentTest.waitFor(() -> p.ctl().getInputQueue().getInput() instanceof InputSelectCardsFromList && p.ready(), "the sacrifice pick");
            PaymentTest.waitFor(() -> p.got.size() > before && last(p).path("entering").has("pick"), "the pick says what it's for");
            e = last(p).path("entering");
            Assert.assertTrue(e.path("pick").asText().startsWith("Choose the creatures to sacrifice (up to "), e.toString());
            CombosTest.edt(() -> p.ctl().selectCard(elf.getView(), null, null));
            CombosTest.edt(() -> p.ctl().selectButtonOk());
            PaymentTest.waitFor(() -> p.priority() && p.game().getCardState(mulcher).isInPlay(), "Skullmulcher resolved");
            Assert.assertEquals(p.game().getCardState(mulcher).getCounters(CounterEnumType.P1P1), 1);
        } finally {
            p.session.abort();
        }
    }
}
