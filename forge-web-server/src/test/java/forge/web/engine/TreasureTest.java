package forge.web.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.StaticData;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.card.CardFactory;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.input.InputPassPriority;
import forge.gamemodes.match.input.InputPayMana;
import forge.gui.FThreads;
import forge.util.MyRandom;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/**
 * Treasures: a click goes straight to "which color?" (no "sacrifice it?"), a tapped one clicked while
 * paying says why instead of an empty "Choose an ability", and Auto-pay uses one when it's needed.
 */
public class TreasureTest {

    private static final ObjectMapper JSON = new ObjectMapper();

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

    private static void waitFor(String what, BooleanSupplier cond) throws InterruptedException {
        long end = System.currentTimeMillis() + 30_000;
        while (!cond.getAsBoolean()) {
            Assert.assertTrue(System.currentTimeMillis() < end, "timed out waiting: " + what);
            Thread.sleep(5);
        }
    }

    private static Card treasure(Game g, Player me) throws Exception {
        return UseLaterTest.onGameThread(g, () -> {
            Card t = CardFactory.getCard(StaticData.instance().getAllTokens().getToken("c_a_treasure_sac"), me, g);
            return g.getAction().moveToPlay(t, me, null, AbilityKey.newMap());
        });
    }

    @Test(timeOut = 240_000)
    public void treasures() throws Exception {
        MyRandom.setRandom(new Random(11));
        List<String> sent = new CopyOnWriteArrayList<>();
        BrowserSeat seat = new BrowserSeat(JSON, sent::add);
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), seat),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            BooleanSupplier ready = () -> seat.openAsk() != null || (seat.webController() != null
                    && seat.webController().getInputQueue().getInput() != null && seat.shownInput() == seat.webController().getInputQueue().getInput());
            long end = System.currentTimeMillis() + 60_000;
            while (true) {
                Assert.assertTrue(System.currentTimeMillis() < end, "never reached my main phase");
                if (ready.getAsBoolean()) {
                    var ctl = seat.webController();
                    Game g = session.game();
                    if (seat.openAsk() == null && ctl.getInputQueue().getInput() instanceof InputPassPriority
                            && g.getPhaseHandler().isPlayerTurn(ctl.getPlayer()) && g.getPhaseHandler().getPhase() == PhaseType.MAIN1
                            && g.getStack().isEmpty()) {
                        break;
                    }
                    if (seat.openAsk() != null) {
                        seat.answerOpenWithDefaults();
                    } else {
                        GameSessionTest.pass(ctl);
                    }
                }
                Thread.sleep(30);
            }
            Game g = session.game();
            Player me = seat.webController().getPlayer();
            var ctl = seat.webController();

            // Clicked with priority: straight to which color, then it's gone and the mana is there.
            Card first = treasure(g, me);
            FThreads.invokeInEdtLater(() -> ctl.selectCard(first.getView(), null, null)); // blocks until answered
            waitFor("which color", () -> seat.openAsk() != null);
            ObjectNode ask = seat.openAsk();
            Assert.assertTrue(ask.path("mana").asBoolean() && ask.path("options").size() == 5, "which color, not sacrifice it?: " + ask);
            seat.answerOpenWithDefaults();
            waitFor("the mana", () -> me.getManaPool().totalMana() == 1);
            Assert.assertEquals(first.getZone().getZoneType(), ZoneType.Graveyard);
            waitFor("priority again", () -> seat.openAsk() == null && ctl.getInputQueue().getInput() instanceof InputPassPriority
                    && seat.shownInput() == ctl.getInputQueue().getInput());
            UseLaterTest.onGameThread(g, () -> {
                me.getManaPool().resetPool();
                for (Card c : me.getCardsIn(ZoneType.Battlefield)) {
                    if (c.isLand()) {
                        c.tap(true, null, null);
                    }
                }
                return null;
            });

            // Paying for Grizzly Bears with a Forest and a Treasure: Auto-pay uses the Treasure.
            Card forest = UseLaterTest.onGameThread(g, () -> UseLaterTest.make(me, "Forest", ZoneType.Battlefield));
            Card second = treasure(g, me);
            Card tapped = treasure(g, me);
            UseLaterTest.onGameThread(g, () -> {
                tapped.tap(true, null, null);
                return null;
            });
            Card bears = UseLaterTest.onGameThread(g, () -> UseLaterTest.make(me, "Grizzly Bears", ZoneType.Hand));
            FThreads.invokeInEdtLater(() -> ctl.selectCard(bears.getView(), null, null));
            waitFor("paying", () -> ctl.getInputQueue().getInput() instanceof InputPayMana && seat.shownInput() == ctl.getInputQueue().getInput());

            // A tapped Treasure clicked while paying: a notice, no empty "Choose an ability" left open.
            int before = sent.size();
            FThreads.invokeInEdtLater(() -> ctl.selectCard(tapped.getView(), null, null));
            waitFor("a notice", () -> sent.subList(before, sent.size()).stream().anyMatch(m -> m.contains("\"notice\"") && m.contains("is tapped")));
            Assert.assertNull(seat.openAsk(), "no question left open");

            FThreads.invokeInEdtLater(() -> Payment.ok(ctl, me));
            waitFor("bears paid for", () -> ctl.getInputQueue().getInput() instanceof InputPassPriority);
            Assert.assertEquals(bears.getZone().getZoneType(), ZoneType.Stack);
            Assert.assertTrue(forest.isTapped());
            Assert.assertEquals(second.getZone().getZoneType(), ZoneType.Graveyard);
        } finally {
            session.abort();
        }
    }

    /** Gets to my first main phase with priority, nothing open. */
    private static void untilMyMain(GameSession session, BrowserSeat seat) throws Exception {
        BooleanSupplier ready = () -> seat.openAsk() != null || (seat.webController() != null
                && seat.webController().getInputQueue().getInput() != null && seat.shownInput() == seat.webController().getInputQueue().getInput());
        long end = System.currentTimeMillis() + 60_000;
        while (true) {
            Assert.assertTrue(System.currentTimeMillis() < end, "never reached my main phase");
            if (ready.getAsBoolean()) {
                var ctl = seat.webController();
                Game g = session.game();
                if (seat.openAsk() == null && ctl.getInputQueue().getInput() instanceof InputPassPriority
                        && g.getPhaseHandler().isPlayerTurn(ctl.getPlayer()) && g.getPhaseHandler().getPhase() == PhaseType.MAIN1
                        && g.getStack().isEmpty()) {
                    return;
                }
                if (seat.openAsk() != null) {
                    seat.answerOpenWithDefaults();
                } else {
                    GameSessionTest.pass(ctl);
                }
            }
            Thread.sleep(30);
        }
    }

    /** A new priority (as after the spell that made a Treasure resolving), and wait until it's shown. */
    private static void newPriority(BrowserSeat seat) throws Exception {
        var ctl = seat.webController();
        if (ctl.getInputQueue().getInput() instanceof InputPassPriority inp) {
            FThreads.invokeInEdtLater(inp::restartPrompt);
        }
        Thread.sleep(300);
        waitFor("priority", () -> seat.openAsk() == null && ctl.getInputQueue().getInput() instanceof InputPassPriority
                && seat.shownInput() == ctl.getInputQueue().getInput());
    }

    /** Clicks {@code t} for mana the way the browser does (saving the game first), and picks the first color. */
    private static void sacrifice(Game g, BrowserSeat seat, Player me, Card t, Rewind rewind) throws Exception {
        ObjectNode look = seat.cardJson(t);
        UseLaterTest.onGameThread(g, () -> {
            SacUndo.capture(g, me, t, look, rewind);
            return null;
        });
        FThreads.invokeInEdtLater(() -> seat.webController().selectCard(t.getView(), null, null));
        waitFor("which color", () -> seat.openAsk() != null);
        seat.answerOpenWithDefaults();
        waitFor("the mana", () -> me.getManaPool().totalMana() == 1);
        newPriority(seat);
    }

    private static Card treasureOnTable(Player me) {
        return me.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.getName().equals("Treasure Token")).findFirst().orElse(null);
    }

    /** Rewinding off: a Treasure sacrificed for mana that set nothing off comes back while its mana is unspent. */
    @Test(timeOut = 240_000)
    public void takeBackATreasure() throws Exception {
        MyRandom.setRandom(new Random(11));
        BrowserSeat seat = new BrowserSeat(JSON, s -> { });
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), seat),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            untilMyMain(session, seat);
            Game g = session.game();
            Player me = seat.webController().getPlayer();
            Assert.assertNull(session.rewind(), "rewinding is off");
            Card t = treasure(g, me);
            newPriority(seat);
            sacrifice(g, seat, me, t, null);
            Assert.assertNull(treasureOnTable(me), "sacrificed");
            Assert.assertEquals(SacUndo.how(g, me, null), "free");
            Assert.assertTrue(SacUndo.isIt(g, me, t.getId(), null));
            ObjectNode view = JSON.createObjectNode();
            ObjectNode mine = view.putArray("players").addObject().put("id", ViewJson.id(me.getView()));
            mine.putArray("battlefield");
            SacUndo.annotate(g, me, view, null);
            Assert.assertEquals(mine.path("battlefield").get(0).path("ghost").asText(), "free", "the faded copy: " + view);

            String why = UseLaterTest.onGameThread(g, () -> SacUndo.undo(g, me, null));
            Assert.assertNull(why);
            Card back = treasureOnTable(me);
            Assert.assertNotNull(back, "back on the table");
            Assert.assertFalse(back.isTapped());
            Assert.assertEquals(back.getManaAbilities().size(), 1);
            Assert.assertEquals(me.getManaPool().totalMana(), 0, "its mana taken back");
            Assert.assertNull(SacUndo.how(g, me, null), "nothing more to take back");

            // and it still works: sacrifice it again, then spend the mana: no taking back
            newPriority(seat);
            sacrifice(g, seat, me, back, null);
            UseLaterTest.onGameThread(g, () -> {
                me.getManaPool().resetPool();
                return null;
            });
            Assert.assertNull(SacUndo.how(g, me, null), "its mana is gone");
        } finally {
            session.abort();
        }
    }

    /** It set something off (Mirkwood Bats): taking it back is a rewind, there when the game allows rewinding. */
    @Test(timeOut = 240_000)
    public void takeBackATreasureThatSetSomethingOff() throws Exception {
        MyRandom.setRandom(new Random(11));
        BrowserSeat seat = new BrowserSeat(JSON, s -> { });
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), seat),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)), 1);
        try {
            untilMyMain(session, seat);
            Game g = session.game();
            Player me = seat.webController().getPlayer();
            Player ai = g.getPlayers().stream().filter(p -> p != me).findFirst().orElseThrow();
            Rewind rewind = session.rewind();
            UseLaterTest.onGameThread(g, () -> UseLaterTest.make(me, "Mirkwood Bats", ZoneType.Battlefield));
            Card t = treasure(g, me);
            newPriority(seat);
            int life = ai.getLife();
            sacrifice(g, seat, me, t, rewind);
            Assert.assertFalse(g.getStack().isEmpty(), "the Bats' trigger: " + g.getStack());
            Assert.assertEquals(SacUndo.how(g, me, rewind), "rewind", "undo last action covers it: " + rewind.options(me));

            String why = UseLaterTest.onGameThread(g, () -> SacUndo.undo(g, me, rewind));
            Assert.assertNull(why, "nobody else to ask");
            waitFor("the Treasure back", () -> treasureOnTable(me) != null);
            Assert.assertTrue(g.getStack().isEmpty(), "the trigger taken back too");
            Assert.assertEquals(me.getManaPool().totalMana(), 0);
            Assert.assertEquals(ai.getLife(), life);
            Assert.assertFalse(treasureOnTable(me).isTapped());
        } finally {
            session.abort();
        }
    }
}
