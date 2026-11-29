package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.input.InputSelectTargets;
import forge.interfaces.IGameController;
import forge.util.MyRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/** Picks confirmed together in the browser (the "picks" message) go to the prompt they were made for, and no further. */
public class PicksTest {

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

    @Test(timeOut = 240_000)
    public void picksStopOnceTheTargetPromptCloses() throws Exception {
        MyRandom.setRandom(new Random(7));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Krenko, Mob Boss", "Mountain"), browser),
                new GameSession.Seat("AI 1", deck("Krenko, Mob Boss", "Mountain"), null)));
        try {
            PlayerView meView = PaymentTest.untilMyMain(session, browser);
            IGameController ctl = session.controller("You", meView);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Player ai = g.getPlayers().stream().filter(p -> p != me).findFirst().orElseThrow();
            Card[] cards = UseLaterTest.onGameThread(g, () -> {
                PaymentTest.tapTheRest(me);
                return new Card[] {
                    UseLaterTest.make(me, "Shock", ZoneType.Hand),
                    UseLaterTest.make(me, "Mountain", ZoneType.Battlefield),
                };
            });

            PaymentTest.onUiThread(() -> ctl.selectCard(cards[0].getView(), null, null));
            java.util.function.Supplier<Object> input = () -> ((WebPlayerController) ctl).getInputProxy().getInput();
            PaymentTest.waitFor(() -> input.get() instanceof InputSelectTargets, "Shock's target prompt");

            // The AI player, then a click meant for the same prompt that arrives after Forge has
            // its one target: it must not reach the mana payment (where it would tap the Mountain).
            JsonNode picks = new ObjectMapper().readTree(
                    "[{\"player\":" + ai.getId() + "},{\"card\":" + cards[1].getId() + "}]");
            List<String> noted = new ArrayList<>();
            boolean[] okPressed = {false};
            PaymentTest.onUiThread(() -> {
                Picks.apply(g, ctl, () -> null, picks, () -> okPressed[0] = true, m -> noted.add(m.path("t").asText()));
                return null;
            });

            PaymentTest.waitFor(() -> Payment.info(ctl, me) != null, "Shock's mana payment");
            Assert.assertTrue(cards[0].getSpellAbilities().get(0).getTargets().contains(ai) || shockTargets(g, cards[0], ai),
                    "Shock targets the AI player");
            Assert.assertFalse(cards[1].isTapped(), "the pick after targeting closed wasn't used on the payment");
            Assert.assertFalse(okPressed[0], "no OK once the prompt had closed");
            Assert.assertEquals(noted, List.of("player"), "only the pick that was used is recorded");
        } finally {
            session.abort();
        }
    }

    private static boolean shockTargets(Game g, Card shock, Player who) {
        return shock.getCastSA() != null && shock.getCastSA().getTargets().contains(who);
    }
}
