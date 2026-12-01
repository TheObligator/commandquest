package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.model.FModel;
import forge.util.MyRandom;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/** A face-down permanent (morph, manifest, cloak, disguise) is a 2/2 creature to everyone, its controller too. */
public class FaceDownViewTest {

    @BeforeClass
    public void startEngine() {
        ForgeEngine.start();
    }

    private static <T> T onGameThread(Game g, Supplier<T> f) throws Exception {
        CompletableFuture<T> out = new CompletableFuture<>();
        g.getAction().invoke(() -> {
            try {
                out.complete(f.get());
            } catch (RuntimeException e) {
                out.completeExceptionally(e);
            }
        });
        return out.get(30, TimeUnit.SECONDS);
    }

    private static JsonNode onBattlefield(JsonNode view, int id) {
        for (JsonNode p : view.path("players")) {
            for (JsonNode c : p.path("battlefield")) {
                if (c.path("id").asInt() == id) {
                    return c;
                }
            }
        }
        throw new AssertionError("card " + id + " not on the battlefield: " + view);
    }

    private static List<String> types(JsonNode card) {
        List<String> out = new java.util.ArrayList<>();
        card.path("types").forEach(t -> out.add(t.asText()));
        return out;
    }

    @Test
    public void theTokenComesFromTheCardsSetOrOneLikeIt() {
        // Its own set's token.
        Assert.assertEquals(FaceDownArt.pick("cloaked", "ACR"), "t:cloaked|ACR|8");
        Assert.assertEquals(FaceDownArt.pick("morph", "C19"), "t:morph|C19|27");
        // Kaust's precon (MKC) has no disguise token: Murders at Karlov Manor's, released with it, not Assassin's Creed's.
        Assert.assertEquals(FaceDownArt.pick("cloaked", "MKM"), "t:cloaked|MKM|21");
        Assert.assertEquals(FaceDownArt.pick("cloaked", "MKC"), "t:cloaked|MKM|21");
        // A set with none and none beside it: the mechanic's own set.
        Assert.assertEquals(FaceDownArt.pick("morph", "M21"), "t:morph|KTK|11");
        Assert.assertEquals(FaceDownArt.pick("manifest", "M21"), "t:manifest|FRF|4");
    }

    @Test(timeOut = 240_000)
    public void aFaceDownArtifactIsATwoTwoCreature() throws Exception {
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
            Card ring = onGameThread(g, () -> {
                Card c = Card.fromPaperCard(FModel.getMagicDb().getCommonCards().getCard("Sol Ring"), me);
                c = g.getAction().moveToPlay(c, me, null, AbilityKey.newMap());
                c.turnFaceDown(true); // as a manifested Sol Ring
                return c;
            });
            ViewJson views = new ViewJson(new ObjectMapper());
            JsonNode mine = onBattlefield(onGameThread(g, () -> views.game(g.getView(), me.getView())), ring.getId());
            JsonNode theirs = onBattlefield(onGameThread(g, () -> views.game(g.getView(), opp.getView())), ring.getId());

            Assert.assertEquals(mine.path("name").asText(), "Sol Ring", "its controller sees what it is: " + mine);
            Assert.assertEquals(types(mine), List.of("Creature"), "but it's a creature now: " + mine);
            Assert.assertEquals(mine.path("power").asInt(), 2, mine.toString());
            Assert.assertEquals(mine.path("toughness").asInt(), 2, mine.toString());

            Assert.assertTrue(theirs.path("hidden").asBoolean(), theirs.toString());
            Assert.assertFalse(theirs.toString().contains("Sol Ring"), "nothing names it: " + theirs);
            Assert.assertEquals(types(theirs), List.of("Creature"), "opponents see a creature too: " + theirs);
            Assert.assertEquals(theirs.path("power").asInt(), 2, theirs.toString());
            Assert.assertTrue(theirs.path("faceDownKey").isMissingNode(), "turned face down by hand: no token to show: " + theirs);

            // Manifested by Fate Reforged's Soul Summons: pictured as that set's Manifest token.
            Card manifested = onGameThread(g, () -> {
                Card summons = Card.fromPaperCard(FModel.getMagicDb().getCommonCards().getCard("Soul Summons", "FRF"), me);
                Card c = Card.fromPaperCard(FModel.getMagicDb().getCommonCards().getCard("Lightning Bolt"), me);
                g.getAction().moveToLibrary(c, null, AbilityKey.newMap());
                return c.manifest(me, summons.getFirstSpellAbility(), AbilityKey.newMap());
            });
            JsonNode m = onBattlefield(onGameThread(g, () -> views.game(g.getView(), opp.getView())), manifested.getId());
            Assert.assertEquals(types(m), List.of("Creature"), m.toString());
            Assert.assertTrue(m.path("faceDownKey").asText().startsWith("t:manifest|"), m.toString());
            Assert.assertEquals(m.path("faceDownSet").asText(), "tfrf", m.toString());
            Assert.assertEquals(m.path("faceDownNumber").asText(), "4", m.toString());
            Assert.assertFalse(m.toString().contains("Lightning Bolt"), "nothing names it: " + m);
        } finally {
            session.abort();
        }
    }
}
