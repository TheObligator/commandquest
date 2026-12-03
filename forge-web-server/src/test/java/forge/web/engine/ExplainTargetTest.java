package forge.web.engine;

import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.spellability.SpellAbility;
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

/** A target you can't pick says why: the keyword that stops it, and the card that gave it. */
public class ExplainTargetTest {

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

    @Test(timeOut = 240_000)
    public void saysWhatStopsTheTarget() throws Exception {
        MyRandom.setRandom(new Random(7));
        Deck d = new Deck("Bolt");
        d.getOrCreate(DeckSection.Commander).add("Kenrith, the Returned King", 1);
        d.getMain().add("Mountain", 96);
        d.getMain().add("Overrun", 1);
        d.getMain().add("Shock", 1);
        d.getMain().add("Lightning Bolt", 1);
        List<String> theirs = List.of("Silver Knight", "Troll Ascetic", "Grizzly Bears", "Akroma's Memorial", "Leyline of Sanctity", "Gaddock Teeg");
        Deck ai = new Deck("Them");
        ai.getOrCreate(DeckSection.Commander).add("Ezuri, Renegade Leader", 1);
        ai.getMain().add("Forest", 99 - theirs.size());
        theirs.forEach(n -> ai.getMain().add(n, 1));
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
            for (String name : theirs) {
                if (named(them, name).isInPlay()) {
                    continue;   // the AI drew and played it already
                }
                CountDownLatch done = new CountDownLatch(1);
                Assert.assertTrue(manual.run(g, them, named(them, name), "toBattlefield", null, done::countDown), name);
                Assert.assertTrue(done.await(10, TimeUnit.SECONDS), name + " in play");
            }
            Supplier<SpellAbility> bolt = () -> {
                SpellAbility sa = named(me, "Lightning Bolt").getFirstSpellAbility();
                sa.setActivatingPlayer(me);
                return sa;
            };
            String knight = onGameThread(g, () -> Explain.whyNotTarget(bolt.get(), named(them, "Silver Knight"), me));
            Assert.assertEquals(knight, "Silver Knight has protection from red, so Lightning Bolt can't target it.");
            String troll = onGameThread(g, () -> Explain.whyNotTarget(bolt.get(), named(them, "Troll Ascetic"), me));
            Assert.assertEquals(troll, "Troll Ascetic has hexproof, so Lightning Bolt can't target it.");
            String bears = onGameThread(g, () -> Explain.whyNotTarget(bolt.get(), named(them, "Grizzly Bears"), me));
            Assert.assertNotNull(bears);
            Assert.assertTrue(bears.startsWith("Grizzly Bears has protection from"), bears);
            Assert.assertTrue(bears.contains("red"), bears);
            Assert.assertTrue(bears.contains("(from Akroma's Memorial)"), bears);
            String player = onGameThread(g, () -> Explain.whyNotTarget(bolt.get(), them, me));
            Assert.assertEquals(player, "AI 1 has hexproof (from Leyline of Sanctity), so Lightning Bolt can't target it.");
            // Not something it can target at all (an artifact): just says so.
            Assert.assertEquals(onGameThread(g, () -> Explain.whyNotTarget(bolt.get(), named(them, "Akroma's Memorial"), me)),
                    "Lightning Bolt can't target Akroma's Memorial.");
            Assert.assertNull(onGameThread(g, () -> Explain.whyNotTarget(bolt.get(), me, me)), "nor targeting yourself");

            // Another card's rule against casting it names the card and says the rule.
            String teeg = onGameThread(g, () -> Explain.blockedBy(g, named(me, "Overrun"), me, forge.game.staticability.StaticAbilityMode.CantBeCast));
            Assert.assertNotNull(teeg, "Gaddock Teeg stops a 5-mana sorcery");
            Assert.assertTrue(teeg.startsWith("Gaddock Teeg: "), teeg);
            Assert.assertTrue(teeg.contains("4 or greater"), teeg);
            Assert.assertNull(onGameThread(g, () -> Explain.blockedBy(g, named(me, "Shock"), me, forge.game.staticability.StaticAbilityMode.CantBeCast)), "but not Shock");
        } finally {
            session.abort();
        }
    }
}
