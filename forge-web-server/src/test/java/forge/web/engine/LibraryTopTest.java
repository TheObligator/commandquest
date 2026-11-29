package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.zone.ZoneType;
import forge.util.MyRandom;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/** The top of a library is in the view only for players a card lets look at it: you with Lens of Clarity, everyone with Future Sight. */
public class LibraryTopTest {

    @BeforeClass
    public void startEngine() {
        ForgeEngine.start();
    }

    private static <T> T onGameThread(Game g, Supplier<T> f) throws Exception {
        CompletableFuture<T> out = new CompletableFuture<>();
        g.getAction().invoke(() -> {
            try {
                out.complete(f.get());
            } catch (RuntimeException | AssertionError e) {
                out.completeExceptionally(e);
            }
        });
        return out.get(10, TimeUnit.SECONDS);
    }

    private static JsonNode seat(ObjectNode view, Player p) {
        for (JsonNode s : view.path("players")) {
            if (s.path("id").asText().equals(String.valueOf(p.getId()))) {
                return s;
            }
        }
        throw new AssertionError("no seat for " + p + " in " + view.path("players"));
    }

    private static void put(Game g, Player me, String name) throws Exception {
        Card c = me.getAllCards().stream().filter(x -> x.getName().equals(name)).findFirst().orElseThrow();
        CountDownLatch done = new CountDownLatch(1);
        Assert.assertTrue(new ManualActions().run(g, me, c, "toBattlefield", null, done::countDown), name);
        Assert.assertTrue(done.await(10, TimeUnit.SECONDS), name);
        onGameThread(g, () -> {
            g.getAction().checkStaticAbilities();
            return null;
        });
    }

    @Test(timeOut = 240_000)
    public void futureSightShowsYouYourTopCard() throws Exception {
        MyRandom.setRandom(new Random(7));
        Deck d = new Deck("Sight");
        d.getOrCreate(DeckSection.Commander).add("Kenrith, the Returned King", 1);
        d.getMain().add("Island", 97);
        d.getMain().add("Future Sight", 1);
        d.getMain().add("Lens of Clarity", 1);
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
            ViewJson views = new ViewJson(new ObjectMapper());

            ObjectNode before = onGameThread(g, () -> views.game(g.getView(), me.getView()));
            Assert.assertTrue(seat(before, me).path("libraryTop").isMissingNode(), "no peeking without Future Sight");

            put(g, me, "Lens of Clarity");
            int top = onGameThread(g, () -> me.getCardsIn(ZoneType.Library).get(0).getId());
            ObjectNode mine = onGameThread(g, () -> views.game(g.getView(), me.getView()));
            JsonNode shown = seat(mine, me).path("libraryTop");
            Assert.assertEquals(shown.path("id").asInt(), top, "Lens of Clarity: you see your top card: " + shown);
            Assert.assertEquals(shown.path("name").asText(), "Island");
            Assert.assertFalse(shown.path("hidden").asBoolean());
            ObjectNode theirs = onGameThread(g, () -> views.game(g.getView(), opp.getView()));
            Assert.assertTrue(seat(theirs, me).path("libraryTop").isMissingNode(), "the opponent doesn't");

            put(g, me, "Future Sight");
            ObjectNode revealed = onGameThread(g, () -> views.game(g.getView(), opp.getView()));
            Assert.assertEquals(seat(revealed, me).path("libraryTop").path("id").asInt(), top, "Future Sight reveals it to everyone");
        } finally {
            session.abort();
        }
    }
}
