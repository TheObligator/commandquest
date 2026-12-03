package forge.web.engine;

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

/** Each land says what mana it makes and whether it does more, so the board can group lands. */
public class LandKindsTest {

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

    private static final List<String> LANDS = List.of("Command Tower", "Simic Guildgate", "Yavimaya Coast", "Temple of Mystery",
            "Rogue's Passage", "Reliquary Tower", "Myriad Landscape", "City of Brass", "Exotic Orchard", "Island");

    @Test(timeOut = 240_000)
    public void manaAndMore() throws Exception {
        MyRandom.setRandom(new Random(7));
        Deck d = new Deck("Lands");
        d.getOrCreate(DeckSection.Commander).add("Tatyova, Benthic Druid", 1);
        d.getMain().add("Forest", 89);
        for (String land : LANDS) {
            d.getMain().add(land, 1);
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
            for (String name : LANDS) {
                CountDownLatch done = new CountDownLatch(1);
                Assert.assertTrue(new ManualActions().run(g, me, named(me, name), "toBattlefield", null, done::countDown), name);
                Assert.assertTrue(done.await(10, TimeUnit.SECONDS), name + " in play");
            }
            String[] kinds = onGameThread(g, () -> LANDS.stream()
                    .map(n -> { Card c = g.getCardState(named(me, n)); return LandKinds.mana(c) + (LandKinds.doesMore(c) ? "+" : ""); })
                    .toArray(String[]::new));
            String all = String.join(", ", kinds);
            Assert.assertEquals(kinds[0], "UG", "Command Tower makes its commander's colors: " + all);
            Assert.assertEquals(kinds[1], "UG", "Simic Guildgate: " + all);
            Assert.assertEquals(kinds[2], "UGC", "Yavimaya Coast: " + all);
            Assert.assertEquals(kinds[3], "UG", "a scry when it enters doesn't count: " + all);
            Assert.assertEquals(kinds[4], "C+", "Rogue's Passage does more: " + all);
            Assert.assertEquals(kinds[5], "C+", "Reliquary Tower does more: " + all);
            Assert.assertTrue(kinds[6].endsWith("+"), "Myriad Landscape does more: " + all);
            Assert.assertEquals(kinds[7], "WUBRG", "City of Brass: any color, and its damage doesn't count: " + all);
            Assert.assertFalse(kinds[8].isEmpty() || kinds[8].endsWith("+"), "Exotic Orchard makes mana and nothing else: " + all);
            Assert.assertEquals(kinds[9], "U", "Island: " + all);
        } finally {
            session.abort();
        }
    }
}
