package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.zone.ZoneType;
import forge.model.FModel;
import forge.util.MyRandom;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/** Exiled cards say why they're there (suspended, foretold, plotted, castable, exiled with…) and keep their counters. */
public class ExileStatusTest {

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

    private static Card make(Player p, String name, ZoneType zone) {
        Card c = Card.fromPaperCard(FModel.getMagicDb().getCommonCards().getCard(name), p);
        Game g = p.getGame();
        return zone == ZoneType.Battlefield
                ? g.getAction().moveToPlay(c, p, null, AbilityKey.newMap())
                : g.getAction().moveTo(zone, c, null, AbilityKey.newMap());
    }

    private static Card inExile(Player p, String name) {
        return p.getCardsIn(ZoneType.Exile).stream().filter(c -> c.getName().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("no " + name + " in exile"));
    }

    private static void run(ManualActions manual, Game g, Player me, Card c, String action) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        Assert.assertTrue(manual.run(g, me, c, action, null, done::countDown), action + " " + c.getName());
        Assert.assertTrue(done.await(10, TimeUnit.SECONDS), action + " done");
    }

    private static JsonNode cardIn(JsonNode view, int id) {
        for (JsonNode p : view.path("players")) {
            for (JsonNode c : p.path("exile")) {
                if (c.path("id").asInt() == id) {
                    return c;
                }
            }
        }
        throw new AssertionError("card " + id + " not in the view's exile");
    }

    private static List<String> kinds(JsonNode card) {
        List<String> out = new java.util.ArrayList<>();
        card.path("exileStatus").forEach(s -> out.add(s.path("kind").asText()));
        return out;
    }

    @Test(timeOut = 240_000)
    public void exiledCardsSayWhy() throws Exception {
        MyRandom.setRandom(new Random(7));
        Deck d = new Deck("Islands");
        d.getOrCreate(DeckSection.Commander).add("Talrand, Sky Summoner", 1);
        d.getMain().add("Island", 99);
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
            Player opp = g.getPlayers().stream().filter(p -> p != me).findFirst().orElseThrow();
            Card[] hand = onGameThread(g, () -> new Card[] {
                make(me, "Ancestral Vision", ZoneType.Hand),
                make(me, "Saw It Coming", ZoneType.Hand),
                make(me, "Slickshot Show-Off", ZoneType.Hand),
                make(me, "Sol Ring", ZoneType.Exile),
                make(me, "Oblivion Ring", ZoneType.Battlefield),
                make(opp, "Grizzly Bears", ZoneType.Exile),
                make(opp, "Llanowar Elves", ZoneType.Battlefield),
                make(me, "Bonesplitter", ZoneType.Battlefield),
                make(me, "Bojuka Bog", ZoneType.Battlefield),
                make(opp, "Hill Giant", ZoneType.Exile),
                make(me, "Banisher Priest", ZoneType.Battlefield),
                make(opp, "Elvish Mystic", ZoneType.Exile),
            });
            ManualActions manual = new ManualActions();
            run(manual, g, me, hand[0], "suspend:3");
            run(manual, g, me, hand[1], "foretell");
            run(manual, g, me, hand[2], "plot");
            run(manual, g, me, hand[3], "cast:free");
            Card bears = hand[5];
            onGameThread(g, () -> {
                bears.setExiledWith(hand[4]);
                hand[9].setExiledWith(hand[8]);     // Bojuka Bog only exiles the graveyard
                hand[11].setExiledWith(hand[10]);   // Banisher Priest returns it when it leaves
                hand[10].addUntilLeavesBattlefield(hand[11]);
                hand[7].attachToEntity(hand[6], null); // my equipment on the opponent's creature
                return null;
            });

            ObjectMapper json = new ObjectMapper();
            ViewJson views = new ViewJson(json);
            int vision = onGameThread(g, () -> inExile(me, "Ancestral Vision").getId());
            int foretold = hand[1].getId(); // face down: no name to find it by
            int plotted = onGameThread(g, () -> inExile(me, "Slickshot Show-Off").getId());
            int ring = onGameThread(g, () -> inExile(me, "Sol Ring").getId());
            // What the opponent sees.
            ObjectNode view = onGameThread(g, () -> {
                ObjectNode v = views.game(g.getView(), opp.getView());
                ExileStatus.annotate(g, v, json);
                return v;
            });

            JsonNode av = cardIn(view, vision);
            Assert.assertEquals(av.path("counters").path("Time").asInt(), 3, "time counters show in exile: " + av);
            Assert.assertEquals(av.path("exileStatus").get(0).path("kind").asText(), "suspended", av.toString());
            Assert.assertEquals(av.path("exileStatus").get(0).path("time").asInt(), 3);

            JsonNode fd = cardIn(view, foretold);
            Assert.assertTrue(fd.path("hidden").asBoolean(), "the opponent can't see a foretold card");
            Assert.assertEquals(kinds(fd), List.of("foretold"), fd.toString());
            Assert.assertFalse(fd.toString().contains("Saw It Coming"), "nothing names it: " + fd);

            Assert.assertTrue(kinds(cardIn(view, plotted)).contains("plotted"));

            JsonNode sol = cardIn(view, ring);
            JsonNode play = sol.path("exileStatus").get(0);
            Assert.assertEquals(play.path("kind").asText(), "play", sol.toString());
            Assert.assertEquals(play.path("players").get(0).asText(), String.valueOf(me.getId()));
            Assert.assertTrue(play.path("free").asBoolean(), "cast free: " + play);
            Assert.assertTrue(play.path("source").isMissingNode(), "a permission given by hand names no card: " + play);

            JsonNode b = cardIn(view, bears.getId());
            JsonNode with = b.path("exileStatus").get(0);
            Assert.assertEquals(with.path("kind").asText(), "with", b.toString());
            Assert.assertEquals(with.path("source").asText(), "Oblivion Ring");
            Assert.assertEquals(with.path("sourceController").asText(), String.valueOf(me.getId()));
            // Oblivion Ring is on the battlefield: the table tucks the exiled card under it.
            Assert.assertEquals(with.path("sourceId").asInt(), hand[4].getId(), with.toString());

            // A source that does nothing more with what it exiled doesn't hold it.
            JsonNode giant = cardIn(view, hand[9].getId());
            Assert.assertFalse(kinds(giant).contains("with"), "Bojuka Bog doesn't hold the graveyard: " + giant);
            JsonNode elf = cardIn(view, hand[11].getId());
            Assert.assertEquals(kinds(elf), List.of("with"), elf.toString());
            Assert.assertEquals(elf.path("exileStatus").get(0).path("sourceId").asInt(), hand[10].getId(), elf.toString());

            // Attachments say what they're on, across players.
            JsonNode splitter = null;
            for (JsonNode p : view.path("players")) {
                for (JsonNode c : p.path("battlefield")) {
                    if (c.path("id").asInt() == hand[7].getId()) {
                        splitter = c;
                    }
                    if (c.path("id").asInt() == hand[6].getId()) {
                        Assert.assertTrue(c.path("attachedTo").isMissingNode(), "the creature isn't attached: " + c);
                    }
                }
            }
            Assert.assertNotNull(splitter, "Bonesplitter on the battlefield");
            Assert.assertEquals(splitter.path("attachedTo").asInt(), hand[6].getId(), splitter.toString());
        } finally {
            session.abort();
        }
    }
}
