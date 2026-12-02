package forge.web.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.zone.ZoneType;
import forge.util.MyRandom;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/**
 * Splitting an attacker's combat damage among its blockers (and the player, with trample) is asked in
 * the browser. It used to get no answer, which Forge reads as "assign another attacker first" and so
 * asked again forever.
 */
public class CombatDamageTest {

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
        long end = System.currentTimeMillis() + 20_000;
        while (!cond.getAsBoolean()) {
            Assert.assertTrue(System.currentTimeMillis() < end, "timed out waiting: " + what);
            Thread.sleep(5);
        }
    }

    private static void untilMyMain(BrowserSeat seat, GameSession session) throws InterruptedException {
        BooleanSupplier ready = () -> seat.openAsk() != null || (seat.webController() != null
                && seat.webController().getInputQueue().getInput() != null && seat.shownInput() == seat.webController().getInputQueue().getInput());
        long end = System.currentTimeMillis() + 60_000;
        while (true) {
            Assert.assertTrue(System.currentTimeMillis() < end, "never reached my main phase");
            if (ready.getAsBoolean()) {
                var ctl = seat.webController();
                Game g = session.game();
                if (seat.openAsk() == null && ctl.getInputQueue().getInput() instanceof forge.gamemodes.match.input.InputPassPriority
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

    /** Asks the controller to assign damage the way Combat does, off the game thread (it blocks on the browser). */
    private static CompletableFuture<Map<Card, Integer>> assign(BrowserSeat seat, Card attacker, List<Card> blockers, int damage, Player defender) {
        return CompletableFuture.supplyAsync(() -> seat.webController().assignCombatDamage(
                attacker, new CardCollection(blockers), null, damage, defender, true));
    }

    @Test(timeOut = 240_000)
    public void tramplerSplitsItsDamageInTheBrowser() throws Exception {
        MyRandom.setRandom(new Random(11));
        BrowserSeat seat = new BrowserSeat(JSON, s -> { });
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), seat),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            untilMyMain(seat, session);
            Game g = session.game();
            Player me = seat.webController().getPlayer();
            Player ai = g.getPlayers().stream().filter(p -> p != me).findFirst().orElseThrow();
            Card dreadmaw = UseLaterTest.onGameThread(g, () -> UseLaterTest.make(me, "Colossal Dreadmaw", ZoneType.Battlefield)); // 6/6 trample
            Card bears = UseLaterTest.onGameThread(g, () -> UseLaterTest.make(ai, "Grizzly Bears", ZoneType.Battlefield));       // 2/2
            Card wall = UseLaterTest.onGameThread(g, () -> UseLaterTest.make(ai, "Wall of Omens", ZoneType.Battlefield));        // 0/4

            // Two blockers and the player: asked, with each one's lethal damage.
            var result = assign(seat, dreadmaw, List.of(bears, wall), 6, ai);
            waitFor("the damage question", () -> seat.openAsk() != null);
            ObjectNode ask = seat.openAsk();
            Assert.assertEquals(ask.path("kind").asText(), "damage", ask.toString());
            Assert.assertEquals(ask.path("amount").asInt(), 6);
            Assert.assertTrue(ask.path("trample").asBoolean(), ask.toString());
            Assert.assertEquals(ask.path("options").size(), 3, ask.toString());
            Assert.assertEquals(ask.path("options").get(0).path("lethal").asInt(), 2);
            Assert.assertEquals(ask.path("options").get(1).path("lethal").asInt(), 4);
            Assert.assertTrue(ask.path("options").get(2).path("defender").asBoolean());
            Assert.assertEquals(ask.path("message").asText(), "Assign Colossal Dreadmaw's 6 combat damage");
            // All of it on the wall, none on the bears: allowed without damage assignment order.
            seat.answer(ask.path("id").asInt(), JSON.readTree("[0,6,0]"), null);
            Assert.assertEquals(result.get(5, TimeUnit.SECONDS), Map.of(bears, 0, wall, 6));

            // Damage to the player before every blocker has lethal breaks the trample rule: the suggestion instead.
            result = assign(seat, dreadmaw, List.of(bears, wall), 6, ai);
            waitFor("asked again", () -> seat.openAsk() != null);
            ask = seat.openAsk();
            seat.answer(ask.path("id").asInt(), JSON.readTree("[2,1,3]"), null);
            Assert.assertEquals(result.get(5, TimeUnit.SECONDS), Map.of(bears, 2, wall, 4));

            // Lethal to both, the rest tramples over.
            result = assign(seat, dreadmaw, List.of(bears, wall), 8, ai);
            waitFor("asked a third time", () -> seat.openAsk() != null);
            ask = seat.openAsk();
            seat.answer(ask.path("id").asInt(), JSON.readTree("[2,4,2]"), null);
            Map<Card, Integer> over = result.get(5, TimeUnit.SECONDS);
            Assert.assertEquals(over.get(bears), 2);
            Assert.assertEquals(over.get(wall), 4);
            Assert.assertEquals(over.get(null), 2, "trample damage to the player: " + over);

            // One blocker that can't take more than lethal: nothing to ask.
            Map<Card, Integer> lone = assign(seat, dreadmaw, List.of(bears), 2, ai).get(5, TimeUnit.SECONDS);
            Assert.assertEquals(lone, Map.of(bears, 2));
            Assert.assertNull(seat.openAsk());

            // The browser leaves while it's asked: the suggestion, never null (Forge would ask again forever).
            result = assign(seat, dreadmaw, List.of(bears, wall), 6, ai);
            waitFor("asked once more", () -> seat.openAsk() != null);
            seat.answerOpenWithDefaults();
            Assert.assertEquals(result.get(5, TimeUnit.SECONDS), Map.of(bears, 2, wall, 4));
        } finally {
            session.abort();
        }
    }
}
