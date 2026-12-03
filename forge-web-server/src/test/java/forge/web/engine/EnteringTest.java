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

    @Test(timeOut = 300_000)
    public void copiesFabricateAndTypesSayWhatTheyAreAbout() throws Exception {
        CombosTest.Person p = CombosTest.table(4, 0);
        try {
            // Clone: enter as a copy, in plain words.
            UseLaterTest.onGameThread(p.game(), () -> UseLaterTest.make(p.me(), "Grizzly Bears", ZoneType.Battlefield));
            castAndResolve(p, "Clone");
            JsonNode e = prompt(p).path("entering");
            Assert.assertEquals(e.path("title").asText(), "Enter as a copy", e.toString());
            Assert.assertEquals(e.path("ok").asText(), "Choose what to copy");
            Assert.assertEquals(e.path("cancel").asText(), "Enter as itself");
            Assert.assertFalse(e.has("heading"), "it is entering");
            CombosTest.edt(() -> p.ctl().selectButtonCancel());
            PaymentTest.waitFor(() -> p.priority() && p.game().getStack().isEmpty(), "Clone resolved");

            // Fabricate 2: counters or Servos, in a window titled with the card's name.
            Card angel = UseLaterTest.onGameThread(p.game(), () -> UseLaterTest.make(p.me(), "Angel of Invention", ZoneType.Hand));
            CombosTest.edt(() -> p.ctl().selectCard(angel.getView(), null, null));
            PaymentTest.waitFor(() -> Payment.info(p.ctl(), p.me()) != null, "the payment");
            CombosTest.edt(() -> Payment.payFree(p.ctl(), p.game(), p.me()));
            PaymentTest.waitFor(() -> p.priority() && !p.game().getStack().isEmpty(), "the Angel on the stack");
            CombosTest.edt(() -> p.ctl().selectButtonOk());
            PaymentTest.waitFor(() -> p.ready() && (!p.priority() || !p.game().getStack().isEmpty() && p.game().getStack().peek().isTrigger()), "the Fabricate trigger");
            if (p.priority()) {
                CombosTest.edt(() -> p.ctl().selectButtonOk());   // resolve the trigger
                PaymentTest.waitFor(() -> p.ready() && !p.priority(), "the Fabricate question");
            }
            e = prompt(p).path("entering");
            Assert.assertEquals(e.path("heading").asText(), "Angel of Invention", e.toString());
            Assert.assertEquals(e.path("ok").asText(), "Put 2 +1/+1 counters on it");
            Assert.assertEquals(e.path("cancel").asText(), "Create two 1/1 Servos");
            CombosTest.edt(() -> p.ctl().selectButtonOk());
            PaymentTest.waitFor(() -> p.priority() && p.game().getStack().isEmpty(), "Fabricate resolved");
            Assert.assertEquals(p.game().getCardState(angel).getCounters(CounterEnumType.P1P1), 2);
            Assert.assertFalse(last(p).has("entering"), "priority again: no window");

            // Cavern of Souls: the creature type is chosen as it enters, your own types counted.
            Card cavern = UseLaterTest.onGameThread(p.game(), () -> UseLaterTest.make(p.me(), "Cavern of Souls", ZoneType.Hand));
            forge.gui.FThreads.invokeInEdtLater(() -> p.ctl().selectCard(cavern.getView(), null, null));
            PaymentTest.waitFor(() -> p.seat.openAsk() != null, "which creature type");
            com.fasterxml.jackson.databind.node.ObjectNode ask = p.seat.openAsk();
            Assert.assertEquals(ask.path("about").asText(), "Cavern of Souls is entering", ask.path("about").toString());
            boolean angelCounted = false;
            for (JsonNode o : ask.path("options")) {
                if (o.path("label").asText().equals("Angel")) {
                    angelCounted = o.path("count").asInt() >= 1;
                }
            }
            Assert.assertTrue(angelCounted, "Angel of Invention's type is counted");
            p.seat.answerOpenWithDefaults();
        } finally {
            p.session.abort();
        }
    }

    /** A color for mana (Caged Sun) shows mana symbols; any other color (Painter's Servant) its name. */
    @Test(timeOut = 300_000)
    public void colorChoicesForManaCarrySymbols() throws Exception {
        Assert.assertEquals(BrowserSeat.colorWord("Green"), "G");
        Assert.assertNull(BrowserSeat.colorWord("Angel"));
        CombosTest.Person p = CombosTest.table(5, 0);
        try {
            Assert.assertEquals(symbols(p, "Caged Sun"), "WUBRG");
            Assert.assertEquals(symbols(p, "Painter's Servant"), "", "not about mana: the colors' names");
        } finally {
            p.session.abort();
        }
    }

    /** Casts the card and returns the mana symbols on its color question, then answers it. */
    private static String symbols(CombosTest.Person p, String name) throws Exception {
        castAndResolve(p, name);
        PaymentTest.waitFor(() -> p.seat.openAsk() != null, "which color for " + name);
        JsonNode ask = p.seat.openAsk();
        Assert.assertEquals(ask.path("options").size(), 5, ask.toString());
        StringBuilder symbols = new StringBuilder();
        for (JsonNode o : ask.path("options")) {
            symbols.append(o.path("mana").asText());
            Assert.assertFalse(o.path("label").asText().isEmpty(), ask.toString());
        }
        p.seat.answer(ask.path("id").asInt(), new com.fasterxml.jackson.databind.ObjectMapper().readTree("[0]"), null);
        PaymentTest.waitFor(() -> p.priority() && p.game().getStack().isEmpty(), name + " resolved");
        return symbols.toString();
    }
}
