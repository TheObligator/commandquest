package forge.web.engine;

import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.zone.ZoneType;
import forge.gui.FThreads;
import forge.interfaces.IGameController;
import forge.model.FModel;
import forge.util.MyRandom;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/**
 * Paying mana from the browser in a real game: Auto-pay taps a basic before a dual land, and free
 * play pays a spell's mana cost with nothing.
 */
public class PaymentTest {

    @BeforeClass
    public void startEngine() {
        ForgeEngine.start();
    }

    private static Deck deck(String commander, String basic) {
        Deck d = new Deck(commander);
        d.getOrCreate(DeckSection.Commander).add(commander, 1);
        d.getMain().add(basic, 99);
        return d;
    }

    private static <T> T onGameThread(Game g, Supplier<T> f) throws Exception {
        CompletableFuture<T> r = new CompletableFuture<>();
        g.getAction().invoke(() -> {
            try {
                r.complete(f.get());
            } catch (RuntimeException e) {
                r.completeExceptionally(e);
            }
        });
        return r.get(10, TimeUnit.SECONDS);
    }

    static <T> T onUiThread(Supplier<T> f) throws Exception {
        CompletableFuture<T> r = new CompletableFuture<>();
        FThreads.invokeInEdtLater(() -> {
            try {
                r.complete(f.get());
            } catch (RuntimeException e) {
                r.completeExceptionally(e);
            }
        });
        return r.get(10, TimeUnit.SECONDS);
    }

    static void waitFor(BooleanSupplier cond, String what) throws InterruptedException {
        long end = System.currentTimeMillis() + 15_000;
        while (!cond.getAsBoolean()) {
            if (System.currentTimeMillis() > end) {
                Assert.fail("timed out waiting for " + what);
            }
            Thread.sleep(50);
        }
    }

    private static Card make(Player p, String name, ZoneType zone) {
        Card c = Card.fromPaperCard(FModel.getMagicDb().getCommonCards().getCard(name), p);
        Game g = p.getGame();
        return zone == ZoneType.Battlefield
                ? g.getAction().moveToPlay(c, p, null, AbilityKey.newMap())
                : g.getAction().moveTo(zone, c, null, AbilityKey.newMap());
    }

    /** Passes (and keeps the opening hand) until it's your first main phase with priority and an empty stack. */
    static PlayerView untilMyMain(GameSession session, GameSessionTest.ScriptedBrowser browser) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 120_000;
        while (System.currentTimeMillis() < deadline) {
            Object[] prompt = browser.buttonPrompts.poll(5, TimeUnit.SECONDS);
            var gv = session.view();
            if (prompt == null || browser.me == null || !browser.me.contains((PlayerView) prompt[0]) || gv == null) {
                continue;
            }
            PlayerView me = (PlayerView) prompt[0];
            IGameController ctl = session.controller("You", me);
            if (me.equals(gv.getPlayerTurn()) && gv.getPhase() == PhaseType.MAIN1 && "OK".equals(prompt[1])
                    && session.game().getStack().isEmpty()) {
                return me;
            }
            GameSessionTest.pass(ctl);
        }
        Assert.fail("never reached your main phase");
        return null;
    }

    @Test(timeOut = 240_000)
    public void autoPayPrefersBasicsAndFreePlayPaysNothing() throws Exception {
        MyRandom.setRandom(new Random(3));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            PlayerView meView = untilMyMain(session, browser);
            IGameController ctl = session.controller("You", meView);
            Assert.assertNotNull(meView, "reached your main phase");
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            IGameController controller = ctl;

            Card[] cards = onGameThread(g, () -> new Card[] {
                make(me, "Forest", ZoneType.Battlefield),
                make(me, "Savannah", ZoneType.Battlefield),
                make(me, "Llanowar Elves", ZoneType.Hand),
                make(me, "Llanowar Elves", ZoneType.Hand),
            });
            Card forest = cards[0];
            Card savannah = cards[1];
            int otherUntapped = (int) me.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.isLand() && !c.isTapped()).count() - 2;
            Assert.assertEquals(otherUntapped, 0, "only the two test lands are untapped");

            // Cast the first Elves: Forge asks for mana, and the browser would show the pay dialog.
            browser.buttonPrompts.clear();
            onUiThread(() -> controller.selectCard(cards[2].getView(), null, null));
            waitFor(() -> Payment.info(controller, me) != null, "the mana payment");
            Payment.Info info = Payment.info(controller, me);
            Assert.assertEquals(info.card(), "Llanowar Elves");
            Assert.assertEquals(info.kind(), "spell");
            Assert.assertTrue(info.cost().contains("G"), "cost " + info.cost());

            onUiThread(() -> {
                AutoPay.run(controller, me, controller::selectButtonOk); // the Auto-pay button
                return null;
            });
            waitFor(() -> Payment.info(controller, me) == null && !g.getStack().isEmpty(), "the Elves on the stack");
            Assert.assertTrue(forest.isTapped(), "Auto-pay taps the basic Forest");
            Assert.assertFalse(savannah.isTapped(), "and keeps the dual land untapped");

            // Let it resolve (you get priority back with the Elves on the stack).
            onUiThread(() -> {
                controller.selectButtonOk();
                return null;
            });
            waitFor(() -> g.getStack().isEmpty() && me.getCardsIn(ZoneType.Battlefield).anyMatch(c -> c.getName().equals("Llanowar Elves")), "the Elves resolving");

            // Free play: cast the second Elves without tapping the Savannah.
            waitFor(() -> controller instanceof forge.player.PlayerControllerHuman h
                    && h.getInputProxy().getInput() instanceof forge.gamemodes.match.input.InputPassPriority, "priority again");
            onUiThread(() -> controller.selectCard(cards[3].getView(), null, null));
            waitFor(() -> Payment.info(controller, me) != null, "the second payment");
            Assert.assertTrue(onUiThread(() -> Payment.payFree(controller, g, me)), "paid for free");
            waitFor(() -> !g.getStack().isEmpty(), "the second Elves on the stack");
            Assert.assertFalse(savannah.isTapped(), "free play taps nothing");
            Assert.assertTrue(g.getGameLog().getAllEntries().stream().anyMatch(e -> e.message().contains("without paying its mana cost (by hand)")), "logged");
            Assert.assertNull(Payment.info(controller, me), "nothing left to pay");
        } finally {
            session.abort();
        }
    }

    @Test(timeOut = 240_000)
    public void autoPayAvoidsSourcesWithDrawbacks() throws Exception {
        MyRandom.setRandom(new Random(5));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            PlayerView meView = untilMyMain(session, browser);
            IGameController controller = session.controller("You", meView);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Card[] cards = onGameThread(g, () -> {
                Card[] made = {
                    make(me, "Talisman of Creativity", ZoneType.Battlefield),
                    make(me, "Mystic Monastery", ZoneType.Battlefield),
                    make(me, "Furycalm Snarl", ZoneType.Battlefield),
                    make(me, "Plains", ZoneType.Battlefield),
                    make(me, "Mantis Rider", ZoneType.Hand),
                };
                for (Card c : made) {
                    if (c.isTapped()) {
                        c.untap(); // Mystic Monastery enters tapped
                    }
                }
                return made;
            });
            int life = me.getLife();
            onUiThread(() -> controller.selectCard(cards[4].getView(), null, null));
            waitFor(() -> Payment.info(controller, me) != null, "the mana payment");
            onUiThread(() -> {
                AutoPay.run(controller, me, controller::selectButtonOk);
                return null;
            });
            waitFor(() -> Payment.info(controller, me) == null && !g.getStack().isEmpty(), "Mantis Rider on the stack");
            Assert.assertEquals(me.getLife(), life, "no Talisman damage");
            Assert.assertFalse(cards[0].isTapped(), "the Talisman stays untapped: the lands pay {U}{R}{W}");
            Assert.assertTrue(cards[1].isTapped() && cards[2].isTapped() && cards[3].isTapped(), "the three lands paid");
        } finally {
            session.abort();
        }
    }

    /** Your lands and rocks already in play are tapped, so only the ones a test makes can pay. */
    static void tapTheRest(Player me) {
        for (Card c : me.getCardsIn(ZoneType.Battlefield)) {
            if (c.isUntapped() && (c.isLand() || c.isArtifact())) {
                c.setTapped(true);
            }
        }
    }

    /** Cast {@code spell} from hand with Auto-pay, until it's on the stack. */
    private static void autoPayFor(Game g, IGameController controller, Player me, Card spell) throws Exception {
        onUiThread(() -> controller.selectCard(spell.getView(), null, null));
        waitFor(() -> Payment.info(controller, me) != null, "the mana payment");
        onUiThread(() -> {
            AutoPay.run(controller, me, controller::selectButtonOk);
            return null;
        });
        waitFor(() -> Payment.info(controller, me) == null && !g.getStack().isEmpty(), spell.getName() + " on the stack");
    }

    @Test(timeOut = 240_000)
    public void autoPayTapsAManaRockBeforeAFilterLand() throws Exception {
        MyRandom.setRandom(new Random(5));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            PlayerView meView = untilMyMain(session, browser);
            IGameController controller = session.controller("You", meView);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Card[] cards = onGameThread(g, () -> {
                tapTheRest(me);
                return new Card[] {
                    make(me, "Mystic Gate", ZoneType.Battlefield),
                    make(me, "Island", ZoneType.Battlefield),
                    make(me, "Plains", ZoneType.Battlefield),
                    make(me, "Mind Stone", ZoneType.Battlefield),
                    make(me, "Teferi, Time Raveler", ZoneType.Hand),
                };
            });
            autoPayFor(g, controller, me, cards[4]);
            Assert.assertTrue(cards[1].isTapped() && cards[2].isTapped(), "the Island and the Plains pay {W}{U}");
            Assert.assertTrue(cards[3].isTapped(), "Mind Stone pays the {1}");
            Assert.assertFalse(cards[0].isTapped(), "the filter land stays up");
        } finally {
            session.abort();
        }
    }

    @Test(timeOut = 240_000)
    public void autoPayKeepsUpTheColorYourHandNeeds() throws Exception {
        MyRandom.setRandom(new Random(5));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            PlayerView meView = untilMyMain(session, browser);
            IGameController controller = session.controller("You", meView);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Card[] cards = onGameThread(g, () -> {
                tapTheRest(me);
                return new Card[] {
                    make(me, "Plains", ZoneType.Battlefield),   // made first: without the hand, it would pay
                    make(me, "Island", ZoneType.Battlefield),
                    make(me, "Sol Ring", ZoneType.Hand),
                    make(me, "Swords to Plowshares", ZoneType.Hand),
                };
            });
            autoPayFor(g, controller, me, cards[2]);
            Assert.assertTrue(cards[1].isTapped(), "the Island pays for Sol Ring");
            Assert.assertFalse(cards[0].isTapped(), "the Plains stays up for Swords to Plowshares");
        } finally {
            session.abort();
        }
    }

    /** Lands and a Talisman for a Jeskai commander, then Guinan ({2}{W}) and {@code hand} in hand. */
    private static void jeskaiPainTest(String[] lands, String hand, java.util.function.BiConsumer<Card[], Integer> check)
            throws Exception {
        MyRandom.setRandom(new Random(5));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Narset, Enlightened Master", "Mountain"), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            PlayerView meView = untilMyMain(session, browser);
            IGameController controller = session.controller("You", meView);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Card[] cards = onGameThread(g, () -> {
                tapTheRest(me);
                Card[] made = new Card[lands.length + 1];
                for (int i = 0; i < lands.length; i++) {
                    made[i] = make(me, lands[i], ZoneType.Battlefield);
                }
                make(me, hand, ZoneType.Hand);
                made[lands.length] = make(me, "Guinan, Ancient Advisor", ZoneType.Hand);
                return made;
            });
            int life = me.getLife();
            autoPayFor(g, controller, me, cards[lands.length]);
            check.accept(cards, life - me.getLife());
        } finally {
            session.abort();
        }
    }

    @Test(timeOut = 240_000)
    public void autoPayStaysPainlessWhenYourHandIsStillCastable() throws Exception {
        jeskaiPainTest(new String[] {"Command Tower", "Battlefield Forge", "Mountain", "Island", "Talisman of Conviction"},
                "Negate", (cards, damage) -> {
                    Assert.assertEquals((int) damage, 0, "no damage: the Island and the Talisman can still cast Negate");
                    Assert.assertTrue(cards[0].isTapped(), "Command Tower pays the {W}");
                    Assert.assertFalse(cards[3].isTapped(), "the Island stays up for Negate");
                });
    }

    @Test(timeOut = 240_000)
    public void autoPayTakesPainToKeepASpellCastable() throws Exception {
        jeskaiPainTest(new String[] {"Command Tower", "Battlefield Forge", "Mountain", "Mountain"}, "Opt", (cards, damage) -> {
            Assert.assertEquals((int) damage, 1, "Battlefield Forge pays the {W} for 1 damage");
            Assert.assertFalse(cards[0].isTapped(), "Command Tower stays up to make {U} for Opt");
            Assert.assertTrue(cards[1].isTapped() && cards[2].isTapped() && cards[3].isTapped(), "the Forge and both Mountains paid");
        });
    }

    @Test(timeOut = 240_000)
    public void autoPayWaitsForASecondPressAndCanBeUndone() throws Exception {
        MyRandom.setRandom(new Random(5));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Narset, Enlightened Master", "Mountain"), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            PlayerView meView = untilMyMain(session, browser);
            IGameController controller = session.controller("You", meView);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Card[] cards = onGameThread(g, () -> {
                tapTheRest(me);
                return new Card[] {
                    make(me, "Command Tower", ZoneType.Battlefield),
                    make(me, "Battlefield Forge", ZoneType.Battlefield),
                    make(me, "Mountain", ZoneType.Battlefield),
                    make(me, "Mountain", ZoneType.Battlefield),
                    make(me, "Guinan, Ancient Advisor", ZoneType.Hand),
                };
            });
            make(me, "Opt", ZoneType.Hand);   // so the Forge pays {W} with 1 damage, on the second press
            int life = me.getLife();
            onUiThread(() -> controller.selectCard(cards[4].getView(), null, null));
            waitFor(() -> Payment.info(controller, me) != null, "the mana payment");

            // First press: the painless part is tapped, its mana floats, nothing is paid yet.
            onUiThread(() -> {
                Payment.ok(controller, me);
                return null;
            });
            waitFor(() -> AutoPay.held(controller) != null, "the auto-paid mana");
            Assert.assertTrue(cards[2].isTapped() && cards[3].isTapped(), "both Mountains tapped");
            Assert.assertFalse(cards[1].isTapped(), "the pain land waits for the second press");
            Assert.assertEquals(me.getManaPool().totalMana(), 2, "their mana floats");
            Assert.assertEquals(Payment.info(controller, me).autoPaid(), "Mountain, Mountain");
            Assert.assertTrue(g.getStack().isEmpty(), "not cast yet");

            // Undo: untapped, the payment is as it was.
            onUiThread(() -> {
                Payment.cancel(controller, me);
                return null;
            });
            Assert.assertNull(AutoPay.held(controller), "nothing held");
            Assert.assertFalse(cards[2].isTapped() || cards[3].isTapped(), "the Mountains are untapped again");
            Assert.assertEquals(me.getManaPool().totalMana(), 0, "the mana is gone");
            Assert.assertNotNull(Payment.info(controller, me), "still paying");
            Assert.assertEquals(Payment.info(controller, me).cost(), "{2}{W}");

            // Press, then confirm.
            onUiThread(() -> {
                Payment.ok(controller, me);
                return null;
            });
            waitFor(() -> AutoPay.held(controller) != null, "the auto-paid mana again");
            Assert.assertEquals(me.getLife(), life, "no damage before confirming");
            onUiThread(() -> {
                Payment.ok(controller, me);
                return null;
            });
            waitFor(() -> Payment.info(controller, me) == null && !g.getStack().isEmpty(), "Guinan on the stack");
            Assert.assertEquals(me.getLife(), life - 1, "the Forge's damage on confirming");
            Assert.assertFalse(cards[0].isTapped(), "Command Tower stays up for Opt");
            Assert.assertEquals(me.getManaPool().totalMana(), 0, "all the floating mana was spent");
        } finally {
            session.abort();
        }
    }

    @Test(timeOut = 240_000)
    public void clickingOneAutoPaidLandUntapsJustThatOneToSwapIt() throws Exception {
        MyRandom.setRandom(new Random(5));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Narset, Enlightened Master", "Mountain"), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            PlayerView meView = untilMyMain(session, browser);
            IGameController controller = session.controller("You", meView);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Card[] cards = onGameThread(g, () -> {
                tapTheRest(me);
                return new Card[] {
                    make(me, "Plains", ZoneType.Battlefield),
                    make(me, "Mountain", ZoneType.Battlefield),
                    make(me, "Mountain", ZoneType.Battlefield),
                    make(me, "Mutavault", ZoneType.Battlefield),
                    make(me, "Guinan, Ancient Advisor", ZoneType.Hand),
                };
            });
            onUiThread(() -> controller.selectCard(cards[4].getView(), null, null));
            waitFor(() -> Payment.info(controller, me) != null, "the mana payment");
            onUiThread(() -> {
                Payment.ok(controller, me);
                return null;
            });
            waitFor(() -> AutoPay.held(controller) != null, "the auto-paid mana");
            Assert.assertEquals(AutoPay.held(controller).tapped().size(), 3, "three sources for {2}{W}");
            Card swap = AutoPay.held(controller).tapped().stream().filter(c -> c != cards[0]).findFirst().orElseThrow();
            Card other = java.util.Arrays.stream(cards, 1, 4).filter(c -> !c.isTapped()).findFirst().orElseThrow();

            // Click one of them: just that one untaps, the rest stays floating.
            Assert.assertTrue(onUiThread(() -> AutoPay.release(controller, me, swap)));
            Assert.assertFalse(swap.isTapped(), "the clicked one untapped");
            Assert.assertEquals(me.getManaPool().totalMana(), 2, "the other two's mana still floats");
            Assert.assertNotNull(AutoPay.held(controller), "still waiting to confirm");
            Assert.assertEquals(AutoPay.held(controller).tapped().size(), 2);

            // Pay that part with the land left over instead, then confirm.
            onUiThread(() -> controller.selectCard(other.getView(), null, null));
            waitFor(other::isTapped, "the other land tapped");
            onUiThread(() -> {
                Payment.ok(controller, me);
                return null;
            });
            waitFor(() -> Payment.info(controller, me) == null && !g.getStack().isEmpty(), "Guinan on the stack");
            Assert.assertFalse(swap.isTapped(), "the swapped-out one stays untapped");
            Assert.assertEquals(me.getManaPool().totalMana(), 0, "all the floating mana was spent");
        } finally {
            session.abort();
        }
    }

    @Test(timeOut = 240_000)
    public void autoPayFloatsCommandTowersColorAndConfirms() throws Exception {
        MyRandom.setRandom(new Random(5));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Narset, Enlightened Master", "Mountain"), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            PlayerView meView = untilMyMain(session, browser);
            IGameController controller = session.controller("You", meView);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Card[] cards = onGameThread(g, () -> {
                tapTheRest(me);
                return new Card[] {
                    make(me, "Command Tower", ZoneType.Battlefield),
                    make(me, "Battlefield Forge", ZoneType.Battlefield),
                    make(me, "Mountain", ZoneType.Battlefield),
                    make(me, "Island", ZoneType.Battlefield),
                    make(me, "Talisman of Conviction", ZoneType.Battlefield),
                    make(me, "Guinan, Ancient Advisor", ZoneType.Hand),
                };
            });
            onUiThread(() -> controller.selectCard(cards[5].getView(), null, null));
            waitFor(() -> Payment.info(controller, me) != null, "the mana payment");
            onUiThread(() -> {
                Payment.ok(controller, me);
                return null;
            });
            waitFor(() -> AutoPay.held(controller) != null, "the auto-paid mana");
            Assert.assertEquals(me.getManaPool().getAmountOfColor(forge.card.MagicColor.WHITE), 1, "Command Tower made {W}");
            onUiThread(() -> {
                Payment.ok(controller, me);
                return null;
            });
            waitFor(() -> Payment.info(controller, me) == null && !g.getStack().isEmpty(), "Guinan on the stack");
            Assert.assertEquals(me.getManaPool().totalMana(), 0, "all the floating mana was spent");
        } finally {
            session.abort();
        }
    }

    @Test(timeOut = 240_000)
    public void autoPayTapsSolRingForGenericAndKeepsColorsUp() throws Exception {
        MyRandom.setRandom(new Random(5));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Narset, Enlightened Master", "Mountain"), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            PlayerView meView = untilMyMain(session, browser);
            IGameController controller = session.controller("You", meView);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Card[] cards = onGameThread(g, () -> {
                tapTheRest(me);
                return new Card[] {
                    make(me, "Furycalm Snarl", ZoneType.Battlefield),
                    make(me, "Talisman of Conviction", ZoneType.Battlefield),
                    make(me, "Island", ZoneType.Battlefield),
                    make(me, "Sol Ring", ZoneType.Battlefield),
                    make(me, "Seven of Nine, Tertiary Adjunct", ZoneType.Hand),
                };
            });
            onUiThread(() -> controller.selectCard(cards[4].getView(), null, null));
            waitFor(() -> Payment.info(controller, me) != null, "the mana payment");
            onUiThread(() -> {
                Payment.ok(controller, me);
                return null;
            });
            waitFor(() -> AutoPay.held(controller) != null, "the auto-paid mana");
            Assert.assertTrue(cards[2].isTapped() && cards[3].isTapped(), "the Island and Sol Ring pay {2}{U}");
            Assert.assertFalse(cards[0].isTapped() || cards[1].isTapped(), "the Snarl and the Talisman stay up");
            onUiThread(() -> {
                Payment.ok(controller, me);
                return null;
            });
            waitFor(() -> Payment.info(controller, me) == null && !g.getStack().isEmpty(), "Seven of Nine on the stack");
            Assert.assertEquals(me.getManaPool().totalMana(), 0, "all the floating mana was spent");
        } finally {
            session.abort();
        }
    }

    /** Starts a game and runs {@code body} on your first main phase with every other land and artifact tapped. */
    private interface Body {
        void run(Game g, IGameController controller, Player me) throws Exception;
    }

    private static void inMyMain(String commander, String basic, Body body) throws Exception {
        MyRandom.setRandom(new Random(5));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck(commander, basic), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            PlayerView meView = untilMyMain(session, browser);
            IGameController controller = session.controller("You", meView);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            onGameThread(g, () -> {
                tapTheRest(me);
                return null;
            });
            body.run(g, controller, me);
        } finally {
            session.abort();
        }
    }

    /** Presses Auto-pay for {@code spell} and waits for its mana to float. */
    private static void pressAutoPay(IGameController controller, Player me, Card spell) throws Exception {
        onUiThread(() -> controller.selectCard(spell.getView(), null, null));
        waitFor(() -> Payment.info(controller, me) != null, "the mana payment");
        onUiThread(() -> {
            Payment.ok(controller, me);
            return null;
        });
        waitFor(() -> AutoPay.held(controller) != null, "the auto-paid mana");
    }

    @Test(timeOut = 240_000)
    public void autoPayTapsASignetBeforeASecondLandAndFeedsItTheColorYourHandDoesntNeed() throws Exception {
        inMyMain("Ezuri, Renegade Leader", "Forest", (g, controller, me) -> {
            Card[] cards = onGameThread(g, () -> new Card[] {
                make(me, "Plains", ZoneType.Battlefield),
                make(me, "Plains", ZoneType.Battlefield),
                make(me, "Island", ZoneType.Battlefield),
                make(me, "Azorius Signet", ZoneType.Battlefield),
                make(me, "Wall of Omens", ZoneType.Hand),
                make(me, "Swords to Plowshares", ZoneType.Hand),
            });
            pressAutoPay(controller, me, cards[4]);
            Assert.assertTrue(cards[3].isTapped(), "the Signet makes {W} and the {1}");
            Assert.assertTrue(cards[2].isTapped(), "the Island pays for the Signet");
            Assert.assertFalse(cards[0].isTapped() || cards[1].isTapped(), "both Plains stay up for Swords to Plowshares");
            Assert.assertEquals(me.getManaPool().totalMana(), 2, "the Signet's {W}{U} floats");
            onUiThread(() -> {
                Payment.ok(controller, me);
                return null;
            });
            waitFor(() -> Payment.info(controller, me) == null && !g.getStack().isEmpty(), "Wall of Omens on the stack");
            Assert.assertEquals(me.getManaPool().totalMana(), 0, "all the floating mana was spent");
        });
    }

    @Test(timeOut = 240_000)
    public void undoingAutoPayUntapsTheSignetAndItsLand() throws Exception {
        inMyMain("Ezuri, Renegade Leader", "Forest", (g, controller, me) -> {
            Card[] cards = onGameThread(g, () -> new Card[] {
                make(me, "Plains", ZoneType.Battlefield),
                make(me, "Plains", ZoneType.Battlefield),
                make(me, "Azorius Signet", ZoneType.Battlefield),
                make(me, "Wall of Omens", ZoneType.Hand),
            });
            pressAutoPay(controller, me, cards[3]);
            Assert.assertTrue(cards[2].isTapped(), "the Signet is used");
            onUiThread(() -> {
                Payment.cancel(controller, me);
                return null;
            });
            Assert.assertNull(AutoPay.held(controller), "nothing held");
            for (int i = 0; i < 3; i++) {
                Assert.assertFalse(cards[i].isTapped(), cards[i].getName() + " untapped again");
            }
            Assert.assertEquals(me.getManaPool().totalMana(), 0, "the mana is gone");
            Assert.assertEquals(Payment.info(controller, me).cost(), "{1}{W}");
        });
    }

    @Test(timeOut = 240_000)
    public void autoPayFiltersThroughAFilterLandBeforeTappingASecondLand() throws Exception {
        inMyMain("Ezuri, Renegade Leader", "Forest", (g, controller, me) -> {
            Card[] cards = onGameThread(g, () -> new Card[] {
                make(me, "Plains", ZoneType.Battlefield),
                make(me, "Plains", ZoneType.Battlefield),
                make(me, "Mystic Gate", ZoneType.Battlefield),
                make(me, "Mind Stone", ZoneType.Hand),
                make(me, "Swords to Plowshares", ZoneType.Hand),
            });
            pressAutoPay(controller, me, cards[3]);
            Assert.assertTrue(cards[2].isTapped(), "Mystic Gate makes the {2}");
            Assert.assertEquals((cards[0].isTapped() ? 1 : 0) + (cards[1].isTapped() ? 1 : 0), 1, "one Plains pays for it, one stays up");
            onUiThread(() -> {
                Payment.ok(controller, me);
                return null;
            });
            waitFor(() -> Payment.info(controller, me) == null && !g.getStack().isEmpty(), "Mind Stone on the stack");
            Assert.assertEquals(me.getManaPool().totalMana(), 0, "all the floating mana was spent");
        });
    }

    @Test(timeOut = 240_000)
    public void autoPayPaysGenericWithTheColorYourHandDoesntNeed() throws Exception {
        inMyMain("Ezuri, Renegade Leader", "Forest", (g, controller, me) -> {
            Card[] cards = onGameThread(g, () -> new Card[] {
                make(me, "Plains", ZoneType.Battlefield),
                make(me, "Plains", ZoneType.Battlefield),
                make(me, "Swamp", ZoneType.Battlefield),
                make(me, "Swamp", ZoneType.Battlefield),
                make(me, "Mind Stone", ZoneType.Hand),
                make(me, "Serra Angel", ZoneType.Hand),   // can't be cast with what's left either way
            });
            pressAutoPay(controller, me, cards[4]);
            Assert.assertTrue(cards[2].isTapped() && cards[3].isTapped(), "the Swamps pay {2}");
            Assert.assertFalse(cards[0].isTapped() || cards[1].isTapped(), "the Plains stay up for the white spells");
        });
    }

    /** The newest pay prompt the browser got after {@code from} messages, once {@code ok} holds for it. */
    private static com.fasterxml.jackson.databind.JsonNode payPrompt(CombosTest.Person p, int from,
            java.util.function.Predicate<com.fasterxml.jackson.databind.JsonNode> ok, String what) throws InterruptedException {
        long end = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < end) {
            List<com.fasterxml.jackson.databind.JsonNode> got = p.got;
            for (int i = got.size() - 1; i >= from; i--) {
                com.fasterxml.jackson.databind.JsonNode m = got.get(i);
                if ("prompt".equals(m.path("t").asText()) && m.has("pay")) {
                    if (ok.test(m)) {
                        return m;
                    }
                    break;
                }
            }
            Thread.sleep(10);
        }
        throw new AssertionError("the browser never got " + what + ": " + p.got.subList(from, p.got.size()));
    }

    @Test(timeOut = 240_000)
    public void theBrowserGetsConfirmAfterAutoPayAndAutoPayAfterUndo() throws Exception {
        CombosTest.Person p = CombosTest.table(5, 0);
        try {
            Player me = p.me();
            Card[] cards = onGameThread(p.game(), () -> {
                tapTheRest(me);
                return new Card[] {make(me, "Forest", ZoneType.Battlefield), make(me, "Llanowar Elves", ZoneType.Hand)};
            });
            int from = p.got.size();
            CombosTest.edt(() -> p.ctl().selectCard(cards[1].getView(), null, null));
            payPrompt(p, from, m -> !m.path("pay").has("autoPaid"), "the pay window");

            from = p.got.size();
            CombosTest.edt(() -> Payment.ok(p.ctl(), me));
            var held = payPrompt(p, from, m -> m.path("pay").has("autoPaid"), "Confirm after Auto-pay");
            Assert.assertEquals(held.path("pay").path("autoPaid").asText(), "Forest");
            Assert.assertEquals(held.path("ok").path("label").asText(), "Confirm");
            Assert.assertEquals(held.path("cancel").path("label").asText(), "Undo auto-pay");

            from = p.got.size();
            CombosTest.edt(() -> Payment.cancel(p.ctl(), me));
            var back = payPrompt(p, from, m -> !m.path("pay").has("autoPaid"), "the pay window again after Undo");
            Assert.assertTrue(back.path("ok").path("enabled").asBoolean(), "Auto-pay can be pressed again");
            Assert.assertNotEquals(back.path("ok").path("label").asText(), "Confirm");
            Assert.assertFalse(cards[0].isTapped(), "the Forest untapped");

            from = p.got.size();
            CombosTest.edt(() -> Payment.ok(p.ctl(), me));
            payPrompt(p, from, m -> m.path("pay").has("autoPaid"), "Confirm after the second Auto-pay");
            CombosTest.edt(() -> Payment.ok(p.ctl(), me));
            waitFor(() -> !p.game().getStack().isEmpty(), "Llanowar Elves on the stack");
        } finally {
            p.session.abort();
        }
    }
}
