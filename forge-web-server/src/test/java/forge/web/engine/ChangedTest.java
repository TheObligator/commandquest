package forge.web.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.util.MyRandom;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/** A card whose type or abilities another card changed shows what it is now, and who changed it. */
public class ChangedTest {

    @BeforeClass
    public void startEngine() {
        ForgeEngine.start();
    }

    private static <T> T onGameThread(Game g, java.util.function.Supplier<T> f) throws Exception {
        java.util.concurrent.CompletableFuture<T> out = new java.util.concurrent.CompletableFuture<>();
        g.getAction().invoke(() -> {
            try {
                out.complete(f.get());
            } catch (RuntimeException e) {
                out.completeExceptionally(e);
            }
        });
        return out.get(10, TimeUnit.SECONDS);
    }

    private static Card named(Player p, String name) {
        return p.getAllCards().stream().filter(c -> c.getName().equals(name)).findFirst().orElseThrow(() -> new AssertionError("no " + name));
    }

    private static final List<String> CARDS = List.of("Grizzly Bears", "Serra Angel", "Command Tower", "Cryptolith Rite");

    @Test(timeOut = 240_000)
    public void typesAndAbilitiesOtherCardsChanged() throws Exception {
        MyRandom.setRandom(new Random(7));
        Deck d = new Deck("Changes");
        d.getOrCreate(DeckSection.Commander).add("Kenrith, the Returned King", 1);
        d.getMain().add("Forest", 91);
        for (String extra : List.of("Grizzly Bears", "Serra Angel", "Command Tower", "Cryptolith Rite",
                "Opalescence", "Blood Moon", "Maskwood Nexus", "Humility")) {
            d.getMain().add(extra, 1);
        }
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        Deck ai = new Deck("Ezuri");
        ai.getOrCreate(DeckSection.Commander).add("Ezuri, Renegade Leader", 1);
        ai.getMain().add("Forest", 99);
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", d, browser),
                new GameSession.Seat("AI 1", ai, null)));
        try {
            PlayerView meView = PaymentTest.untilMyMain(session, browser);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            ObjectMapper json = new ObjectMapper();
            for (String name : CARDS) {
                put(g, me, name);
            }
            // Nothing changed yet: nothing to say.
            for (String name : CARDS) {
                Assert.assertTrue(changes(g, me, name, json).isEmpty(), name + " is as printed");
            }

            put(g, me, "Opalescence");
            put(g, me, "Blood Moon");
            put(g, me, "Maskwood Nexus");

            ObjectNode rite = changes(g, me, "Cryptolith Rite", json);
            Assert.assertTrue(rite.path("typeLine").asText().contains("Creature"), "Opalescence makes it a creature: " + rite);
            Assert.assertTrue(rite.path("typeNew").toString().contains("Creature"), rite.toString());
            Assert.assertFalse(rite.has("abilityText"), "it keeps its abilities: " + rite);

            ObjectNode tower = changes(g, me, "Command Tower", json);
            Assert.assertEquals(tower.path("typeLine").asText(), "Land — Mountain", tower.toString());
            Assert.assertEquals(tower.path("typeNew").toString(), "[\"Mountain\"]");
            Assert.assertTrue(tower.path("abilityText").asText().contains("Add {R}"), "it taps for red now: " + tower);
            Assert.assertFalse(tower.path("abilityText").asText().contains("commander"), "not for its commander's colors: " + tower);
            Assert.assertTrue(tower.path("changedBy").toString().contains("Blood Moon"), tower.toString());

            ObjectNode bears = changes(g, me, "Grizzly Bears", json);
            Assert.assertTrue(bears.path("typeNew").toString().contains("All creature types"), "Maskwood Nexus: " + bears);
            Assert.assertEquals(bears.path("typeLine").asText(), "Creature — every creature type", bears.toString());
            Assert.assertTrue(bears.path("changedBy").toString().contains("Maskwood Nexus"), bears.toString());
            Assert.assertFalse(bears.has("abilityText"), "it had no abilities to lose: " + bears);

            put(g, me, "Humility");
            ObjectNode angel = changes(g, me, "Serra Angel", json);
            Assert.assertTrue(angel.has("abilityText"), "Humility takes its flying and vigilance: " + angel);
            Assert.assertEquals(angel.path("abilityText").asText(), "", angel.toString());
            Assert.assertTrue(angel.path("changedBy").toString().contains("Humility"), angel.toString());
        } finally {
            session.abort();
        }
    }

    private static void put(Game g, Player me, String name) throws InterruptedException {
        CountDownLatch done = new CountDownLatch(1);
        Assert.assertTrue(new ManualActions().run(g, me, named(me, name), "toBattlefield", null, done::countDown), name);
        Assert.assertTrue(done.await(10, TimeUnit.SECONDS), name + " in play");
    }

    private static ObjectNode changes(Game g, Player me, String name, ObjectMapper json) throws Exception {
        return onGameThread(g, () -> {
            ObjectNode out = json.createObjectNode();
            Changed.of(g.getCardState(named(me, name)), Changed.staticHosts(g), out, json);
            return out;
        });
    }
}
