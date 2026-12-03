package forge.web.engine;

import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.input.InputSelectTargets;
import forge.interfaces.IGameController;
import forge.util.MyRandom;
import java.util.List;
import java.util.Random;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/**
 * Targets with only one legal choice are chosen for you, a spell missing any of its targets
 * (Decimate's creature) can't be started, and each target says what it's targeted as.
 */
public class AutoTargetTest {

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

    private static Object input0(IGameController ctl) {
        return ((WebPlayerController) ctl).getInputProxy().getInput();
    }

    private static SpellAbility spell(Card c, Player me) {
        SpellAbility sa = c.getFirstSpellAbility();
        sa.setActivatingPlayer(me);
        return sa;
    }

    @Test(timeOut = 240_000)
    public void loneTargetsAreChosenAndDecimateNeedsAllFour() throws Exception {
        MyRandom.setRandom(new Random(7));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Kenrith, the Returned King", "Mountain"), browser),
                new GameSession.Seat("AI 1", deck("Ezuri, Renegade Leader", "Forest"), null)));
        try {
            PlayerView meView = PaymentTest.untilMyMain(session, browser);
            IGameController ctl = session.controller("You", meView);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Player them = g.getPlayers().stream().filter(p -> p != me).findFirst().orElseThrow();
            Card[] cards = UseLaterTest.onGameThread(g, () -> {
                PaymentTest.tapTheRest(me);
                for (int i = 0; i < 4; i++) {
                    UseLaterTest.make(me, "Mountain", ZoneType.Battlefield);
                    UseLaterTest.make(me, "Forest", ZoneType.Battlefield);
                }
                return new Card[] {
                    UseLaterTest.make(them, "Bident of Thassa", ZoneType.Battlefield),
                    UseLaterTest.make(me, "Shatter", ZoneType.Hand),
                    UseLaterTest.make(me, "Decimate", ZoneType.Hand),
                };
            });
            Card bident = cards[0];
            Card shatter = cards[1];
            Card decimate = cards[2];

            // No creature out: Decimate can't be started, and says which target it's missing.
            Assert.assertFalse(UseLaterTest.onGameThread(g, () -> Explain.hasTargets(spell(decimate, me), me)), "Decimate needs a creature");
            Assert.assertEquals(UseLaterTest.onGameThread(g, () -> Explain.noTargetsReason(decimate, me, null, null)),
                    "Decimate also needs a target creature, and there's none it can target.");
            Assert.assertTrue(UseLaterTest.onGameThread(g, () -> Explain.hasTargets(spell(shatter, me), me)), "Shatter has Bident");

            // What each step is for.
            Assert.assertEquals(UseLaterTest.onGameThread(g, () -> {
                StringBuilder roles = new StringBuilder();
                for (SpellAbility s = spell(decimate, me); s != null; s = s.getSubAbility()) {
                    if (s.usesTargeting()) {
                        roles.append(AutoTarget.role(s)).append('|');
                    }
                }
                return roles.toString();
            }), "artifact|creature|enchantment|land|");

            // The only artifact: Shatter goes straight to paying, Bident already targeted.
            PaymentTest.onUiThread(() -> ctl.selectCard(shatter.getView(), null, null));
            PaymentTest.waitFor(() -> Payment.info(ctl, me) != null, "Shatter's payment, with no target prompt");
            SpellAbility shatterSa = UseLaterTest.onGameThread(g, () -> {
                for (SpellAbility s : shatter.getSpellAbilities()) {
                    if (!s.getTargets().isEmpty()) {
                        return s;
                    }
                }
                return null;
            });
            Assert.assertNotNull(shatterSa, "Shatter has its target");
            Assert.assertTrue(shatterSa.getTargets().contains(bident), "Shatter targets Bident");
            PaymentTest.onUiThread(() -> {
                ctl.selectButtonCancel();
                return null;
            });
            PaymentTest.waitFor(() -> input0(ctl) instanceof forge.gamemodes.match.input.InputPassPriority, "Shatter called off");

            // A creature arrives: Decimate's artifact, creature and enchantment have one choice each
            // (Bident is both its artifact and its enchantment); the land is asked for.
            Card bears = UseLaterTest.onGameThread(g, () -> UseLaterTest.make(them, "Grizzly Bears", ZoneType.Battlefield));
            Assert.assertTrue(UseLaterTest.onGameThread(g, () -> Explain.hasTargets(spell(decimate, me), me)), "now it can");
            PaymentTest.onUiThread(() -> ctl.selectCard(decimate.getView(), null, null));
            java.util.function.Supplier<Object> input = () -> input0(ctl);
                PaymentTest.waitFor(() -> input.get() instanceof InputSelectTargets, "Decimate's land prompt");
            SpellAbility asking = Explain.targeting(input.get());
            Assert.assertEquals(AutoTarget.role(asking), "land", "only the land is asked for");
            SpellAbility root = asking.getRootAbility();
            Assert.assertTrue(root.getTargets().contains(bident), "Bident as the artifact");
            Assert.assertTrue(root.getSubAbility().getTargets().contains(bears), "Grizzly Bears as the creature");
            Assert.assertTrue(root.getSubAbility().getSubAbility().getTargets().contains(bident), "Bident as the enchantment too");
            PaymentTest.onUiThread(() -> {
                ctl.selectButtonCancel();
                return null;
            });
        } finally {
            session.abort();
        }
    }

    @Test(timeOut = 240_000)
    public void upToTargetsAreSuggestedAndProliferateStartsWithTheGoodPicks() throws Exception {
        MyRandom.setRandom(new Random(7));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Kenrith, the Returned King", "Island"), browser),
                new GameSession.Seat("AI 1", deck("Ezuri, Renegade Leader", "Forest"), null)));
        try {
            PlayerView meView = PaymentTest.untilMyMain(session, browser);
            IGameController ctl = session.controller("You", meView);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Player them = g.getPlayers().stream().filter(p -> p != me).findFirst().orElseThrow();
            Card[] cards = UseLaterTest.onGameThread(g, () -> {
                PaymentTest.tapTheRest(me);
                for (int i = 0; i < 3; i++) {
                    UseLaterTest.make(me, "Island", ZoneType.Battlefield);
                }
                return new Card[] {
                    UseLaterTest.make(me, "Jean-Luc Picard, Luminary", ZoneType.Battlefield),
                    UseLaterTest.make(me, "Grizzly Bears", ZoneType.Battlefield),
                    UseLaterTest.make(me, "Steady Progress", ZoneType.Hand),
                };
            });
            Card picard = cards[0];
            Card bears = cards[1];

            // Picard's "+1/+1 counter on up to one other target creature": your one other creature is suggested.
            java.util.function.Supplier<SpellAbility> seekOut = () -> {
                SpellAbility sa = picard.getTriggers().stream().map(t -> t.ensureAbility()).filter(java.util.Objects::nonNull)
                        .filter(a -> a.getApi() == forge.game.ability.ApiType.PutCounter).findFirst().orElseThrow();
                sa.setActivatingPlayer(me);
                return sa;
            };
            Assert.assertEquals(UseLaterTest.onGameThread(g, () -> AutoTarget.suggested(seekOut.get(), me)), List.of(bears));
            Assert.assertNull(UseLaterTest.onGameThread(g, () -> AutoTarget.forced(seekOut.get())), "up to: never forced");

            // An opponent's creature could be picked too: no suggestion.
            Card elves = UseLaterTest.onGameThread(g, () -> UseLaterTest.make(them, "Craw Wurm", ZoneType.Battlefield));
            Assert.assertNull(UseLaterTest.onGameThread(g, () -> AutoTarget.suggested(seekOut.get(), me)));

            // Proliferate: your Bears with +1/+1 and their Elves with -1/-1 start chosen; your Picard with
            // -1/-1 doesn't, nor you with nothing.
            UseLaterTest.onGameThread(g, () -> {
                bears.setCounters(forge.game.card.CounterEnumType.P1P1, 1);
                elves.setCounters(forge.game.card.CounterEnumType.M1M1, 1);
                picard.setCounters(forge.game.card.CounterEnumType.M1M1, 1);
                return null;
            });
            PaymentTest.onUiThread(() -> ctl.selectCard(cards[2].getView(), null, null));
            PaymentTest.waitFor(() -> Payment.info(ctl, me) != null, "Steady Progress's payment");
            PaymentTest.onUiThread(() -> {
                AutoPay.run(ctl, me, ctl::selectButtonOk);
                return null;
            });
            PaymentTest.waitFor(() -> g.getStack().size() == 1, "Steady Progress on the stack");
            PaymentTest.onUiThread(() -> {
                ctl.selectButtonOk();   // pass priority: it resolves
                return null;
            });
            PaymentTest.waitFor(() -> input0(ctl) instanceof forge.gamemodes.match.input.InputSelectEntitiesFromList<?>, "proliferate's picks");
            java.util.Collection<?> picked = ((forge.gamemodes.match.input.InputSelectEntitiesFromList<?>) input0(ctl)).getSelected();
            Assert.assertEquals(new java.util.HashSet<>(picked), java.util.Set.of(bears, elves), "the good picks");
            Assert.assertNotNull(((WebPlayerController) ctl).pickNote(), "says they were chosen for you");
            PaymentTest.onUiThread(() -> {
                ctl.selectButtonOk();
                return null;
            });
            PaymentTest.waitFor(() -> bears.getCounters(forge.game.card.CounterEnumType.P1P1) == 2, "Bears proliferated");
            // (one card at a time on the game thread: the Elves' counter may come a moment after the Bears')
            PaymentTest.waitFor(() -> elves.getCounters(forge.game.card.CounterEnumType.M1M1) == 2, "Elves proliferated");
            Assert.assertEquals(picard.getCounters(forge.game.card.CounterEnumType.M1M1), 1, "Picard left alone");
        } finally {
            session.abort();
        }
    }

    @Test(timeOut = 240_000)
    public void upToOpponentsThingsAreSuggestedOneFromEachOpponent() throws Exception {
        MyRandom.setRandom(new Random(7));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Kenrith, the Returned King", "Island"), browser),
                new GameSession.Seat("AI 1", deck("Ezuri, Renegade Leader", "Forest"), null),
                new GameSession.Seat("AI 2", deck("Ezuri, Renegade Leader", "Forest"), null)));
        try {
            PlayerView meView = PaymentTest.untilMyMain(session, browser);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            List<Player> opps = g.getPlayers().stream().filter(p -> p != me).toList();
            Card[] cards = UseLaterTest.onGameThread(g, () -> new Card[] {
                UseLaterTest.make(opps.get(0), "Craw Wurm", ZoneType.Battlefield),
                UseLaterTest.make(opps.get(0), "Bident of Thassa", ZoneType.Battlefield),
                UseLaterTest.make(opps.get(1), "Grizzly Bears", ZoneType.Battlefield),
                UseLaterTest.make(opps.get(1), "Llanowar Elves", ZoneType.Battlefield),
                UseLaterTest.make(me, "Mass Mutiny", ZoneType.Hand),
                UseLaterTest.make(me, "Dismantling Wave", ZoneType.Hand),
                UseLaterTest.make(me, "Grizzly Bears", ZoneType.Battlefield),
            });
            // Each opponent's creature: AI 1's lone Craw Wurm is suggested; AI 2 has two, so none of theirs.
            Assert.assertEquals(UseLaterTest.onGameThread(g, () -> AutoTarget.suggested(spell(cards[4], me), me)), List.of(cards[0]));
            // Not just creatures: the one artifact or enchantment AI 1 controls.
            Assert.assertEquals(UseLaterTest.onGameThread(g, () -> AutoTarget.suggested(spell(cards[5], me), me)), List.of(cards[1]));
            Assert.assertTrue(AutoTarget.opponentsOnly(spell(cards[5], me)));
            Assert.assertFalse(AutoTarget.opponentsOnly(UseLaterTest.onGameThread(g, () -> spell(UseLaterTest.make(me, "Shatter", ZoneType.Hand), me))));
        } finally {
            session.abort();
        }
    }
}
