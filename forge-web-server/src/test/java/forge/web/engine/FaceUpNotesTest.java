package forge.web.engine;

import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.GameLogEntry;
import forge.game.GameLogEntryType;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.event.GameEventAddLog;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.model.FModel;
import forge.util.MyRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/** A face-down clone turned face up says what it really was, not just what it copied. */
public class FaceUpNotesTest {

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

    private static Card play(Player p, String name) {
        Card c = Card.fromPaperCard(FModel.getMagicDb().getCommonCards().getCard(name), p);
        return p.getGame().getAction().moveToPlay(c, p, null, AbilityKey.newMap());
    }

    @Test(timeOut = 240_000)
    public void anUnmorphedShapeshifterIsNamed() throws Exception {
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
            Card angel = onGameThread(g, () -> play(me, "Serra Angel"));
            Card shifter = onGameThread(g, () -> {
                Card c = play(opp, "Vesuvan Shapeshifter");
                c.turnFaceDown(true);
                return c;
            });
            String shown = onGameThread(g, () -> {
                Assert.assertTrue(shifter.isFaceDown(), "face down to start");
                shifter.turnFaceUp(null);
                if (!shifter.isCloned()) { // what its "as it's turned face up" copy does, whatever the AI chose
                    shifter.addCloneState(forge.game.card.CardFactory.getCloneStates(angel, shifter,
                                    forge.game.ability.AbilityFactory.getAbility(shifter, "DBCopy")),
                            g.getNextTimestamp());
                    shifter.updateStateForView();
                }
                String name = shifter.getDisplayName();
                g.fireEvent(new GameEventAddLog(GameLogEntryType.STACK_RESOLVE, opp + " has unmorphed " + name));
                return name;
            });
            Assert.assertNotEquals(shown, "Vesuvan Shapeshifter", "it is a copy");
            List<String> log = onGameThread(g, () -> {
                List<String> out = new ArrayList<>();
                for (GameLogEntry e : g.getGameLog().getLogEntries(null)) {
                    out.add(0, e.message()); // oldest first
                }
                return out;
            });
            int unmorphed = log.indexOf(opp + " has unmorphed " + shown);
            Assert.assertTrue(unmorphed >= 0, "Forge's line is there: " + log);
            Assert.assertEquals(log.get(unmorphed + 1),
                    "Vesuvan Shapeshifter was turned face up as a copy of " + shown + ".", log.toString());

            // A card that isn't a copy gets no note.
            Card bear = onGameThread(g, () -> play(me, "Grizzly Bears"));
            Assert.assertNull(onGameThread(g, () -> FaceUpNotes.note(bear)));
        } finally {
            session.abort();
        }
    }
}
