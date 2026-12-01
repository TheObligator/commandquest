package forge.web.engine;

import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CounterType;
import forge.game.player.Player;
import forge.game.player.PlayerView;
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

/** Casting into a sure counter (Chalice of the Void on the spell's mana value) warns first, unless the spell can't be countered. */
public class CounterWarningTest {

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
        return out.get(10, TimeUnit.SECONDS);
    }

    private static Card named(Player p, String name) {
        return p.getAllCards().stream().filter(c -> c.getName().equals(name)).findFirst().orElseThrow(() -> new AssertionError("no " + name));
    }

    private static Card nth(Player p, String name, int i) {
        return p.getAllCards().stream().filter(c -> c.getName().equals(name)).skip(i).findFirst().orElseThrow(() -> new AssertionError("no " + name + " #" + i));
    }

    private static String warn(Game g, Player me, String name) throws Exception {
        return onGameThread(g, () -> {
            Card c = named(me, name);
            return CounterWarning.counteredBy(c, c.getFirstSpellAbility(), me);
        });
    }

    @Test(timeOut = 240_000)
    public void warnsBeforeASureCounter() throws Exception {
        MyRandom.setRandom(new Random(11));
        List<String> mine = List.of("Lightning Bolt", "Overrun", "Llanowar Elves", "Destiny Spinner", "Carnage Tyrant", "Wurmcoil Engine");
        Deck d = new Deck("Mine");
        d.getOrCreate(DeckSection.Commander).add("Kenrith, the Returned King", 1);
        d.getMain().add("Forest", 99 - mine.size());
        mine.forEach(n -> d.getMain().add(n, 1));
        Deck ai = new Deck("Them");
        ai.getOrCreate(DeckSection.Commander).add("Ezuri, Renegade Leader", 1);
        ai.getMain().add("Forest", 97);
        ai.getMain().add("Chalice of the Void", 2);
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", d, browser),
                new GameSession.Seat("AI 1", ai, null)));
        try {
            PlayerView meView = PaymentTest.untilMyMain(session, browser);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Player them = g.getPlayers().stream().filter(p -> p != me).findFirst().orElseThrow();
            ManualActions manual = new ManualActions();
            for (int i = 0; i < 2; i++) {
                CountDownLatch done = new CountDownLatch(1);
                Assert.assertTrue(manual.run(g, them, nth(them, "Chalice of the Void", i), "toBattlefield", null, done::countDown));
                Assert.assertTrue(done.await(10, TimeUnit.SECONDS), "Chalice in play");
            }
            CounterType charge = CounterType.getType("CHARGE");
            onGameThread(g, () -> {
                nth(them, "Chalice of the Void", 0).setCounters(charge, 1);
                nth(them, "Chalice of the Void", 1).setCounters(charge, 6);
                return null;
            });

            String bolt = warn(g, me, "Lightning Bolt");
            Assert.assertNotNull(bolt, "Chalice on 1 counters Lightning Bolt");
            Assert.assertTrue(bolt.startsWith("Chalice of the Void has 1 charge counter, so it will counter Lightning Bolt (mana value 1) as soon as you cast it."), bolt);
            Assert.assertNull(warn(g, me, "Overrun"), "nothing on 5");
            String wurm = warn(g, me, "Wurmcoil Engine");
            Assert.assertNotNull(wurm, "Chalice on 6 counters a 6-drop");
            Assert.assertTrue(wurm.startsWith("Chalice of the Void has 6 charge counters, so it will counter Wurmcoil Engine (mana value 6)"), wurm);
            Assert.assertNull(warn(g, me, "Carnage Tyrant"), "Carnage Tyrant can't be countered");
            Assert.assertNotNull(warn(g, me, "Llanowar Elves"), "a 1-drop creature is countered too");

            // Destiny Spinner: your creature spells can't be countered, so no warning for the Elves.
            CountDownLatch spinner = new CountDownLatch(1);
            Assert.assertTrue(manual.run(g, me, named(me, "Destiny Spinner"), "toBattlefield", null, spinner::countDown));
            Assert.assertTrue(spinner.await(10, TimeUnit.SECONDS));
            Assert.assertNull(warn(g, me, "Llanowar Elves"), "Destiny Spinner keeps creature spells from being countered");
            Assert.assertNotNull(warn(g, me, "Lightning Bolt"), "but not instants");
        } finally {
            session.abort();
        }
    }
}
