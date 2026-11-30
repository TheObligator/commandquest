package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.util.MyRandom;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/** Other cards' rules on a permanent (Pacifism, Moat, Claustrophobia) are listed on it. */
public class AffectedTest {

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

    private static void aura(Game g, Card aura, Card on, Player p) {
        aura.attachToEntity(g.getCardState(on), null);
        g.getAction().moveToPlay(aura, p, null, null);
    }

    private static JsonNode find(JsonNode list, String source) {
        for (JsonNode e : list) {
            if (e.path("source").asText().equals(source)) {
                return e;
            }
        }
        return null;
    }

    @Test(timeOut = 240_000)
    public void rulesFromOtherCards() throws Exception {
        MyRandom.setRandom(new Random(5));
        Deck d = new Deck("Mine");
        d.getOrCreate(DeckSection.Commander).add("Kenrith, the Returned King", 1);
        d.getMain().add("Plains", 94);
        for (String extra : List.of("Grizzly Bears", "Serra Angel", "Moat", "Pacifism", "Claustrophobia")) {
            d.getMain().add(extra, 1);
        }
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        Deck ai = new Deck("Theirs");
        ai.getOrCreate(DeckSection.Commander).add("Ezuri, Renegade Leader", 1);
        ai.getMain().add("Forest", 97);
        ai.getMain().add("Hill Giant", 1);
        ai.getMain().add("Indrik Umbra", 1);
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", d, browser),
                new GameSession.Seat("AI 1", ai, null)));
        try {
            PlayerView meView = PaymentTest.untilMyMain(session, browser);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Player them = g.getPlayers().stream().filter(p -> p != me).findFirst().orElseThrow();
            onGameThread(g, () -> {
                for (String n : List.of("Grizzly Bears", "Serra Angel", "Moat")) {
                    g.getAction().moveToPlay(named(me, n), me, null, null);
                }
                g.getAction().moveToPlay(named(them, "Hill Giant"), them, null, null);
                // Auras: attached first, so they enter on it. My Pacifism on their Hill Giant, my
                // Claustrophobia on my Serra Angel, their Indrik Umbra on my Grizzly Bears.
                aura(g, named(me, "Pacifism"), named(them, "Hill Giant"), me);
                aura(g, named(me, "Claustrophobia"), named(me, "Serra Angel"), me);
                aura(g, named(them, "Indrik Umbra"), named(me, "Grizzly Bears"), them);
                g.getAction().checkStaticAbilities();
                return null;
            });
            ObjectMapper json = new ObjectMapper();
            JsonNode giant = onGameThread(g, () -> Affected.of(g.getCardState(named(them, "Hill Giant")), Affected.rules(g), json));
            JsonNode angel = onGameThread(g, () -> Affected.of(g.getCardState(named(me, "Serra Angel")), Affected.rules(g), json));
            JsonNode bears = onGameThread(g, () -> Affected.of(g.getCardState(named(me, "Grizzly Bears")), Affected.rules(g), json));
            JsonNode moat = onGameThread(g, () -> Affected.of(g.getCardState(named(me, "Moat")), Affected.rules(g), json));

            JsonNode pacifism = find(giant, "Pacifism");
            Assert.assertNotNull(pacifism, "Pacifism on the Giant: " + giant);
            Assert.assertEquals(pacifism.path("text").asText(), "Enchanted creature can't attack or block.");
            Assert.assertTrue(pacifism.path("sourceId").asInt() > 0);
            Assert.assertNotNull(find(giant, "Moat"), "Moat stops the Giant (no flying) attacking too: " + giant);

            Assert.assertNull(find(angel, "Moat"), "the Angel flies over the Moat: " + angel);
            JsonNode claus = find(angel, "Claustrophobia");
            Assert.assertNotNull(claus, "Claustrophobia keeps the Angel tapped: " + angel);
            Assert.assertTrue(claus.path("text").asText().contains("doesn't untap"), claus.toString());

            JsonNode umbra = find(bears, "Indrik Umbra");
            Assert.assertNotNull(umbra, "the Umbra's lure: " + bears);
            Assert.assertEquals(umbra.path("text").asText(), "All creatures able to block it do so.");
            Assert.assertNotNull(find(bears, "Moat"), "and the Moat: " + bears);
            Assert.assertTrue(moat.isEmpty(), "Moat isn't a creature, nothing applies to it: " + moat);
        } finally {
            session.abort();
        }
    }

    @Test(timeOut = 240_000)
    public void cantAttackNamesWhom() throws Exception {
        MyRandom.setRandom(new Random(5));
        Deck d = new Deck("Mine");
        d.getOrCreate(DeckSection.Commander).add("Kenrith, the Returned King", 1);
        d.getMain().add("Plains", 96);
        d.getMain().add("Orzhov Advokist", 1);
        d.getMain().add("Spectral Grasp", 1);
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        Deck ai = new Deck("Theirs");
        ai.getOrCreate(DeckSection.Commander).add("Ezuri, Renegade Leader", 1);
        ai.getMain().add("Forest", 97);
        ai.getMain().add("Hill Giant", 1);
        ai.getMain().add("Grizzly Bears", 1);
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", d, browser),
                new GameSession.Seat("AI 1", ai, null)));
        try {
            PlayerView meView = PaymentTest.untilMyMain(session, browser);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Player them = g.getPlayers().stream().filter(p -> p != me).findFirst().orElseThrow();
            onGameThread(g, () -> {
                g.getAction().moveToPlay(named(me, "Orzhov Advokist"), me, null, null);
                g.getAction().moveToPlay(named(them, "Hill Giant"), them, null, null);
                g.getAction().moveToPlay(named(them, "Grizzly Bears"), them, null, null);
                aura(g, named(me, "Spectral Grasp"), named(them, "Grizzly Bears"), me);
                // The Advokist's upkeep trigger, after AI 1 put the counters on its Hill Giant.
                Card advokist = g.getCardState(named(me, "Orzhov Advokist"));
                advokist.setChosenCards(List.of(g.getCardState(named(them, "Hill Giant"))));
                forge.game.spellability.SpellAbility effect = forge.game.ability.AbilityFactory.getAbility(advokist.getSVar("DBEffect"), advokist);
                effect.setActivatingPlayer(me);
                forge.game.ability.AbilityUtils.resolve(effect);
                g.getAction().checkStaticAbilities();
                return null;
            });
            ObjectMapper json = new ObjectMapper();
            JsonNode mine = onGameThread(g, () -> Affected.of(g.getCardState(named(them, "Hill Giant")), Affected.rules(g), json, me));
            JsonNode theirs = onGameThread(g, () -> Affected.of(g.getCardState(named(them, "Hill Giant")), Affected.rules(g), json, them));
            JsonNode advokist = find(mine, "Orzhov Advokist");
            Assert.assertNotNull(advokist, "the Advokist's effect on the Giant: " + mine);
            Assert.assertEquals(advokist.path("text").asText(), "Can't attack you or your planeswalkers until your next turn.");
            Assert.assertTrue(advokist.path("rule").asText().startsWith("Creatures that player controls"), advokist.toString());
            Assert.assertEquals(find(theirs, "Orzhov Advokist").path("text").asText(), "Can't attack You or their planeswalkers until You's next turn.");

            JsonNode grasp = find(onGameThread(g, () -> Affected.of(g.getCardState(named(them, "Grizzly Bears")), Affected.rules(g), json, them)), "Spectral Grasp");
            Assert.assertNotNull(grasp, "Spectral Grasp on the Bears");
            Assert.assertTrue(grasp.path("text").asText().startsWith("Can't attack You or their planeswalkers"), grasp.toString());
        } finally {
            session.abort();
        }
    }
}
