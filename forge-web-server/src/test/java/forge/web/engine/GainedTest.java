package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.util.MyRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/** Keywords and abilities a permanent gains from other cards are listed apart from its own. */
public class GainedTest {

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

    @Test(timeOut = 240_000)
    public void gainedFromOtherCards() throws Exception {
        MyRandom.setRandom(new Random(5));
        Deck d = new Deck("Bears");
        d.getOrCreate(DeckSection.Commander).add("Kenrith, the Returned King", 1);
        d.getMain().add("Forest", 95);
        for (String extra : List.of("Grizzly Bears", "Serra Angel", "Cryptolith Rite", "Concordant Crossroads", "Think Twice", "Krosan Tusker", "Ambush Viper")) {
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
            ManualActions manual = new ManualActions();
            for (String name : List.of("Grizzly Bears", "Serra Angel", "Cryptolith Rite", "Concordant Crossroads", "Krosan Tusker", "Ambush Viper")) {
                CountDownLatch done = new CountDownLatch(1);
                Assert.assertTrue(manual.run(g, me, named(me, name), "toBattlefield", null, done::countDown), name);
                Assert.assertTrue(done.await(10, TimeUnit.SECONDS), name + " in play");
            }
            ObjectMapper json = new ObjectMapper();
            JsonNode bears = onGameThread(g, () -> Gained.of(g.getCardState(named(me, "Grizzly Bears")), Gained.staticHosts(g), json));
            JsonNode angel = onGameThread(g, () -> Gained.of(g.getCardState(named(me, "Serra Angel")), Gained.staticHosts(g), json));
            JsonNode rite = onGameThread(g, () -> Gained.of(g.getCardState(named(me, "Cryptolith Rite")), Gained.staticHosts(g), json));

            JsonNode haste = find(bears, "Haste");
            Assert.assertNotNull(haste, "Bears gain haste: " + bears);
            Assert.assertEquals(haste.path("keyword").asText(), "Haste");
            Assert.assertEquals(haste.path("source").asText(), "Concordant Crossroads");
            Assert.assertFalse(haste.path("reminder").asText().isEmpty(), "haste says what it does");
            JsonNode mana = null;
            for (JsonNode e : bears) {
                if (e.path("text").asText().contains("Add one mana of any color")) {
                    mana = e;
                }
            }
            Assert.assertNotNull(mana, "the Rite's mana ability: " + bears);
            Assert.assertFalse(mana.has("keyword"));
            Assert.assertEquals(mana.path("source").asText(), "Cryptolith Rite");

            Assert.assertNull(find(angel, "Flying"), "the Angel's own flying isn't gained: " + angel);
            Assert.assertNull(find(angel, "Vigilance"), "nor its vigilance");
            Assert.assertNotNull(find(angel, "Haste"), "but haste is");
            Assert.assertTrue(rite.isEmpty(), "an enchantment gains nothing: " + rite);

            // Its own keywords, on the battlefield: not the gained ones.
            JsonNode angelOwn = onGameThread(g, () -> Gained.own(g.getCardState(named(me, "Serra Angel")), "battlefield", json));
            Assert.assertNotNull(find(angelOwn, "Flying"), "the Angel's flying: " + angelOwn);
            Assert.assertNotNull(find(angelOwn, "Vigilance"), "and vigilance");
            Assert.assertNull(find(angelOwn, "Haste"), "haste is gained, not its own");
            Assert.assertFalse(find(angelOwn, "Flying").path("reminder").asText().isEmpty(), "says what flying does");
            // Cycling does nothing on the battlefield, so it isn't marked there; flash is, since some
            // cards care about a creature with flash.
            JsonNode tusker = onGameThread(g, () -> Gained.own(g.getCardState(named(me, "Krosan Tusker")), "battlefield", json));
            Assert.assertTrue(tusker.isEmpty(), "no cycling on the battlefield: " + tusker);
            JsonNode viper = onGameThread(g, () -> Gained.own(g.getCardState(named(me, "Ambush Viper")), "battlefield", json));
            Assert.assertNotNull(find(viper, "Flash"), "flash stays: " + viper);
            Assert.assertNotNull(find(viper, "Deathtouch"), "and deathtouch");
            // In a graveyard, only what works from there.
            CountDownLatch binned = new CountDownLatch(1);
            Assert.assertTrue(manual.run(g, me, named(me, "Think Twice"), "toGraveyard", null, binned::countDown));
            Assert.assertTrue(binned.await(10, TimeUnit.SECONDS));
            JsonNode twice = onGameThread(g, () -> Gained.own(g.getCardState(named(me, "Think Twice")), "graveyard", json));
            Assert.assertEquals(twice.size(), 1, "flashback: " + twice);
            Assert.assertEquals(twice.get(0).path("keyword").asText(), "Flashback");
            Assert.assertTrue(twice.get(0).path("text").asText().startsWith("Flashback"), twice.toString());
            JsonNode angelInHand = onGameThread(g, () -> Gained.own(g.getCardState(named(me, "Serra Angel")), "hand", json));
            Assert.assertTrue(angelInHand.isEmpty(), "flying doesn't matter from a hand");

            // A flying counter's flying is shown by the counter, not listed as gained.
            JsonNode countered = onGameThread(g, () -> {
                Card bear = g.getCardState(named(me, "Grizzly Bears"));
                bear.addCounterInternal(forge.game.card.CounterType.getType("Flying"), 1, me, false, null, null);
                g.getAction().checkStaticAbilities();
                Assert.assertTrue(bear.hasKeyword(forge.game.keyword.Keyword.FLYING), "the counter gives it flying");
                return Gained.of(bear, Gained.staticHosts(g), json);
            });
            Assert.assertNull(find(countered, "Flying"), "flying from its counter isn't gained: " + countered);
            Assert.assertNotNull(find(countered, "Haste"), "haste from the Crossroads still is");
        } finally {
            session.abort();
        }
    }

    @Test(timeOut = 240_000)
    public void gainedInYourHand() throws Exception {
        MyRandom.setRandom(new Random(6));
        Deck d = new Deck("Lands");
        d.getOrCreate(DeckSection.Commander).add("Kenrith, the Returned King", 1);
        d.getMain().add("Mountain", 98);
        d.getMain().add("Tectonic Reformation", 1);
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
            CountDownLatch done = new CountDownLatch(1);
            Assert.assertTrue(new ManualActions().run(g, me, named(me, "Tectonic Reformation"), "toBattlefield", null, done::countDown));
            Assert.assertTrue(done.await(10, TimeUnit.SECONDS));
            Card land = me.getCardsIn(forge.game.zone.ZoneType.Hand).stream().filter(c -> c.getName().equals("Mountain")).findFirst()
                    .orElseThrow(() -> new AssertionError("no Mountain in hand"));

            // Through the view, as the browser gets it: your hand's Mountain gained cycling.
            ObjectMapper json = new ObjectMapper();
            com.fasterxml.jackson.databind.node.ObjectNode view = json.createObjectNode();
            view.putArray("players").addObject().putArray("hand").addObject().put("id", land.getId());
            onGameThread(g, () -> {
                Gained.annotate(g, view, json);
                return null;
            });
            JsonNode gained = view.path("players").get(0).path("hand").get(0).path("gained");
            JsonNode cycling = gained.size() == 1 ? gained.get(0) : null;
            Assert.assertNotNull(cycling, "cycling: " + gained);
            Assert.assertEquals(cycling.path("keyword").asText(), "Cycling");
            Assert.assertEquals(cycling.path("source").asText(), "Tectonic Reformation");
            Assert.assertTrue(cycling.path("text").asText().startsWith("Cycling"), cycling.toString());
            Assert.assertTrue(view.path("players").get(0).path("hand").get(0).path("keywords").isMissingNode(),
                    "gained cycling isn't listed as its own too");
        } finally {
            session.abort();
        }
    }

    private static JsonNode find(JsonNode list, String text) {
        List<JsonNode> hits = new ArrayList<>();
        list.forEach(e -> {
            if (e.path("text").asText().equals(text)) {
                hits.add(e);
            }
        });
        return hits.isEmpty() ? null : hits.get(0);
    }
}
