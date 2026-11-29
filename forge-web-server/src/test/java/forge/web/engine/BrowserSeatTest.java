package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import forge.gamemodes.net.ProtocolMethod;
import forge.gamemodes.net.event.GuiGameEvent;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.testng.Assert;
import org.testng.annotations.Test;

/** What the browser is sent for Forge's prompts, without a game. */
public class BrowserSeatTest {

    private static JsonNode lastPrompt(ObjectMapper json, List<String> sent) throws Exception {
        for (int i = sent.size() - 1; i >= 0; i--) {
            JsonNode m = json.readTree(sent.get(i));
            if (m.path("t").asText().equals("prompt")) {
                return m;
            }
        }
        return null;
    }

    @Test
    public void promptTextArrivingAfterItsButtonsIsResent() throws Exception {
        ObjectMapper json = new ObjectMapper();
        List<String> sent = new CopyOnWriteArrayList<>();
        BrowserSeat seat = new BrowserSeat(json, sent::add);
        seat.send(new GuiGameEvent(ProtocolMethod.showPromptMessage, null, "Would you like to play or draw?", null));
        // Forge's yes/no and mulligan inputs set their buttons first, then their text.
        seat.send(new GuiGameEvent(ProtocolMethod.updateButtons, null, "Keep", "Mulligan", true, true, true));
        seat.send(new GuiGameEvent(ProtocolMethod.showPromptMessage, null, "Keep this hand?", null));
        long end = System.currentTimeMillis() + 2000;
        JsonNode p = null;
        while (System.currentTimeMillis() < end) {
            p = lastPrompt(json, sent);
            if (p != null && p.path("message").asText().equals("Keep this hand?")) {
                break;
            }
            Thread.sleep(20);
        }
        Assert.assertNotNull(p);
        Assert.assertEquals(p.path("message").asText(), "Keep this hand?", "the prompt shows its own question");
        Assert.assertEquals(p.path("ok").path("label").asText(), "Keep");
        Assert.assertEquals(p.path("cancel").path("label").asText(), "Mulligan");

        // Once nothing is asked, later text doesn't bring back an old prompt.
        int before = sent.size();
        seat.send(new GuiGameEvent(ProtocolMethod.awaitNextInput));
        seat.send(new GuiGameEvent(ProtocolMethod.showPromptMessage, null, "Waiting for opponent…", null));
        Thread.sleep(200);
        Assert.assertEquals(sent.size(), before + 1, "only 'waiting' was sent");
        seat.close();
    }

    @Test
    public void colorChoicesReadNaturally() {
        Assert.assertEquals(BrowserSeat.label("BLACK"), "Black");
        Assert.assertEquals(BrowserSeat.label("COLORLESS"), "Colorless");
        Assert.assertEquals(BrowserSeat.label("OK"), "OK");
    }

    /** Asks Forge's question on another thread (it blocks), answers it like the browser, returns Forge's value. */
    private static Object askAndAnswer(BrowserSeat seat, List<String> sent, ObjectMapper json, GuiGameEvent ev, String answer) throws Exception {
        java.util.concurrent.CompletableFuture<Object> result = java.util.concurrent.CompletableFuture.supplyAsync(() -> seat.sendAndWait(ev));
        JsonNode ask = null;
        long end = System.currentTimeMillis() + 3000;
        while (ask == null && System.currentTimeMillis() < end) {
            for (String m : sent) {
                JsonNode n = json.readTree(m);
                if (n.path("t").asText().equals("ask")) {
                    ask = n;
                }
            }
            Thread.sleep(20);
        }
        Assert.assertNotNull(ask, "asked");
        sent.clear();
        seat.answer(ask.path("id").asInt(), json.readTree(answer), null);
        return result.get(3, java.util.concurrent.TimeUnit.SECONDS);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void orderAndDivideQuestions() throws Exception {
        ObjectMapper json = new ObjectMapper();
        List<String> sent = new CopyOnWriteArrayList<>();
        BrowserSeat seat = new BrowserSeat(json, sent::add);

        Object order = askAndAnswer(seat, sent, json, new GuiGameEvent(ProtocolMethod.order,
                "Order the triggers", "Resolves first", 0, 0, List.of("A", "B", "C"), null, null, false, false), "[2,0,1]");
        Assert.assertEquals(((forge.gui.interfaces.IGuiGame.OrderResult<Object>) order).ordered(), List.of("C", "A", "B"));

        java.util.Map<Object, Integer> targets = new java.util.LinkedHashMap<>();
        targets.put("x", 0);
        targets.put("y", 0);
        Object split = askAndAnswer(seat, sent, json, new GuiGameEvent(ProtocolMethod.assignGenericAmount,
                null, targets, 5, true, "damage"), "[2,3]");
        Assert.assertEquals(split, java.util.Map.of("x", 2, "y", 3));

        // Not adding up (or breaking "at least 1"): Forge's default split instead.
        Object bad = askAndAnswer(seat, sent, json, new GuiGameEvent(ProtocolMethod.assignGenericAmount,
                null, targets, 5, true, "damage"), "[5,0]");
        Assert.assertEquals(bad, java.util.Map.of("x", 4, "y", 1));
        seat.close();
    }

    /** Yes/no questions are marked, so the browser keeps them in its Decision panel; other choices get a window. */
    @Test
    public void yesNoQuestionsAreMarked() throws Exception {
        ObjectMapper json = new ObjectMapper();
        List<String> sent = new CopyOnWriteArrayList<>();
        BrowserSeat seat = new BrowserSeat(json, sent::add);
        java.util.concurrent.CompletableFuture<Object> yes = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                seat.sendAndWait(new GuiGameEvent(ProtocolMethod.confirm, null, "Pay {2}?", true, null)));
        JsonNode ask = waitForAsk(sent, json);
        Assert.assertTrue(ask.path("yesNo").asBoolean(), "confirm is yes/no");
        sent.clear();
        seat.answer(ask.path("id").asInt(), json.readTree("[0]"), null);
        Assert.assertEquals(yes.get(3, java.util.concurrent.TimeUnit.SECONDS), true);

        java.util.concurrent.CompletableFuture<Object> pick = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                seat.sendAndWait(new GuiGameEvent(ProtocolMethod.getChoices, "Choose a mode", 1, 1, List.of("A", "B", "C"), null, null)));
        ask = waitForAsk(sent, json);
        Assert.assertFalse(ask.has("yesNo"), "a list of options isn't yes/no");
        seat.answer(ask.path("id").asInt(), json.readTree("[1]"), null);
        Assert.assertEquals(pick.get(3, java.util.concurrent.TimeUnit.SECONDS), List.of("B"));
        seat.close();
    }

    private static JsonNode waitForAsk(List<String> sent, ObjectMapper json) throws Exception {
        long end = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < end) {
            for (String m : sent) {
                JsonNode n = json.readTree(m);
                if (n.path("t").asText().equals("ask")) {
                    return n;
                }
            }
            Thread.sleep(20);
        }
        throw new AssertionError("asked");
    }

    @Test
    public void scryArrangement() throws Exception {
        ObjectMapper json = new ObjectMapper();
        List<String> sent = new CopyOnWriteArrayList<>();
        BrowserSeat seat = new BrowserSeat(json, sent::add);
        // Forge sends the whole library and the cards you may move (a and b); b stays on top, a goes to the bottom.
        Object result = askAndAnswer(seat, sent, json, new GuiGameEvent(ProtocolMethod.manipulateCardList,
                "Move cards to top or bottom of library", List.of("a", "b", "c", "d"), List.of("a", "b"), true, true, false), "[1,-1,0]");
        Assert.assertEquals(result, List.of("b", "c", "d", "a"));
        // A card left out: Forge's default (everything where it was).
        Object bad = askAndAnswer(seat, sent, json, new GuiGameEvent(ProtocolMethod.manipulateCardList,
                "Move cards", List.of("a", "b", "c"), List.of("a", "b"), true, true, false), "[1]");
        Assert.assertEquals(bad, List.of("a", "b", "c"));
        seat.close();
    }

    /** Scry and surveil in one window: the top cards in order, -1, then the ones going away; a bad answer is ignored. */
    @Test
    public void scryWindow() throws Exception {
        ObjectMapper json = new ObjectMapper();
        List<String> sent = new CopyOnWriteArrayList<>();
        BrowserSeat seat = new BrowserSeat(json, sent::add);
        java.util.concurrent.CompletableFuture<List<List<Integer>>> result = java.util.concurrent.CompletableFuture.supplyAsync(
                () -> seat.arrangeTop("Surveil 3", List.of("a", "b", "c"), "graveyard"));
        JsonNode ask = null;
        long end = System.currentTimeMillis() + 3000;
        while (ask == null && System.currentTimeMillis() < end) {
            for (String m : sent) {
                JsonNode n = json.readTree(m);
                if (n.path("t").asText().equals("ask")) {
                    ask = n;
                }
            }
            Thread.sleep(20);
        }
        Assert.assertNotNull(ask, "asked");
        Assert.assertEquals(ask.path("kind").asText(), "scry");
        Assert.assertEquals(ask.path("away").asText(), "graveyard");
        Assert.assertEquals(ask.path("options").size(), 3);
        int id = ask.path("id").asInt();
        seat.answer(id, json.readTree("[2,-1,0]"), null); // b missing: ignored
        seat.answer(id, json.readTree("[2,2,-1,0,1]"), null); // c twice: ignored
        Thread.sleep(100);
        Assert.assertFalse(result.isDone(), "still waiting for a good answer");
        seat.answer(id, json.readTree("[2,0,-1,1]"), null);
        Assert.assertEquals(result.get(3, java.util.concurrent.TimeUnit.SECONDS), List.of(List.of(2, 0), List.of(1)));

        // Everything kept on top (no -1) is fine too.
        Assert.assertEquals(BrowserSeat.topAndAway(json.readTree("[1,0]"), 2), List.of(List.of(1, 0), List.of()));
        seat.close();
    }

    /** The first ask the seat sent, waiting up to 3 seconds for it. */
    private static JsonNode firstAsk(ObjectMapper json, List<String> sent) throws Exception {
        long end = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < end) {
            for (String m : sent) {
                JsonNode n = json.readTree(m);
                if (n.path("t").asText().equals("ask")) {
                    return n;
                }
            }
            Thread.sleep(20);
        }
        Assert.fail("not asked");
        return null;
    }

    /** Fact or Fiction: splitting answers with pile 1's cards; choosing a pile answers 0 or 1 (anything else waits). */
    @Test
    public void factOrFictionPiles() throws Exception {
        ObjectMapper json = new ObjectMapper();
        List<String> sent = new CopyOnWriteArrayList<>();
        BrowserSeat seat = new BrowserSeat(json, sent::add);
        java.util.concurrent.CompletableFuture<List<Integer>> split = java.util.concurrent.CompletableFuture.supplyAsync(
                () -> seat.splitPiles("Fact or Fiction", "Split these cards", List.of("a", "b", "c", "d", "e"), null, null, null));
        JsonNode ask = firstAsk(json, sent);
        Assert.assertEquals(ask.path("kind").asText(), "split");
        Assert.assertEquals(ask.path("options").size(), 5);
        seat.answer(ask.path("id").asInt(), json.readTree("[4,0,9,0]"), null); // out of range and repeats dropped
        Assert.assertEquals(split.get(3, java.util.concurrent.TimeUnit.SECONDS), List.of(4, 0));

        sent.clear();
        java.util.concurrent.CompletableFuture<Boolean> pick = java.util.concurrent.CompletableFuture.supplyAsync(
                () -> seat.choosePile("Fact or Fiction", "Choose one", List.of("a"), List.of("b", "c"), true, false, null, null, null));
        ask = firstAsk(json, sent);
        Assert.assertEquals(ask.path("kind").asText(), "piles");
        Assert.assertEquals(ask.path("sizes").toString(), "[1,2]");
        Assert.assertEquals(ask.path("shown").toString(), "[true,false]");
        Assert.assertEquals(ask.path("options").size(), 1, "a face-down pile's cards aren't sent");
        int id = ask.path("id").asInt();
        seat.answer(id, json.readTree("[2]"), null); // not a pile: ignored
        Thread.sleep(100);
        Assert.assertFalse(pick.isDone(), "still waiting");
        seat.answer(id, json.readTree("[1]"), null);
        Assert.assertEquals(pick.get(3, java.util.concurrent.TimeUnit.SECONDS), Boolean.FALSE, "pile 2");
        seat.close();
    }
}
