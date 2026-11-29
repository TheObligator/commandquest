package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.model.FModel;
import forge.util.MyRandom;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/** The "From exile" window: exiled cards you may play, how long for, and what let you. */
public class ExilePlaysTest {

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

    private static Card make(Player p, String name, ZoneType zone) {
        Card c = Card.fromPaperCard(FModel.getMagicDb().getCommonCards().getCard(name), p);
        return p.getGame().getAction().moveTo(zone, c, null, AbilityKey.newMap());
    }

    /** Resolves {@code host}'s first spell (no stack, no costs) for {@code p}. */
    private static void resolve(Card host, Player p) {
        SpellAbility sa = host.getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        AbilityUtils.resolve(sa);
        p.getGame().getAction().checkStaticAbilities();
    }

    @Test(timeOut = 240_000)
    public void listsImpulseCardsWithDurationAndSource() throws Exception {
        MyRandom.setRandom(new Random(5));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            PlayerView meView = PaymentTest.untilMyMain(session, browser);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Player them = g.getPlayers().stream().filter(p -> p != me).findFirst().orElseThrow();
            CompletableFuture<Object[]> r = new CompletableFuture<>();
            g.getAction().invoke(() -> {
                try {
                    // Light Up the Stage: the top two of your library, "until the end of your next turn".
                    Card bolt = make(me, "Lightning Bolt", ZoneType.Library);
                    Card mountain = make(me, "Mountain", ZoneType.Library);
                    resolve(make(me, "Light Up the Stage", ZoneType.Hand), me);
                    // A cast-only permission (like "you may cast spells from among them") on an
                    // opponent's land and spell: the land isn't listed.
                    Card theirLand = make(them, "Island", ZoneType.Exile);
                    Card theirSpell = make(them, "Counterspell", ZoneType.Exile);
                    Card granter = make(me, "Grizzly Bears", ZoneType.Battlefield);
                    SpellAbility cast = AbilityFactory.getAbility("DB$ Effect | RememberObjects$ Remembered | StaticAbilities$ CastThem", granter);
                    cast.setSVar("CastThem", "Mode$ Continuous | Affected$ Card.IsRemembered+nonLand | AffectedZone$ Exile | MayPlay$ True"
                            + " | Description$ You may cast spells from among those cards this turn.");
                    granter.addRemembered(theirLand);
                    granter.addRemembered(theirSpell);
                    cast.setActivatingPlayer(me);
                    AbilityUtils.resolve(cast);
                    granter.clearRemembered();
                    g.getAction().checkStaticAbilities();
                    JsonNode list = ExilePlays.list(new ObjectMapper(), g, me);
                    r.complete(new Object[] {list, bolt.getId(), mountain.getId(), theirLand.getId(), theirSpell.getId()});
                } catch (RuntimeException e) {
                    r.completeExceptionally(e);
                }
            });
            Object[] out = r.get(10, TimeUnit.SECONDS);
            Map<Integer, JsonNode> byId = new HashMap<>();
            ((JsonNode) out[0]).forEach(e -> byId.put(e.get("id").asInt(), e));

            JsonNode bolt = byId.get((Integer) out[1]);
            Assert.assertNotNull(bolt, "Light Up the Stage's Lightning Bolt is listed: " + byId);
            Assert.assertEquals(bolt.path("until").asText(), "Until the end of your next turn");
            Assert.assertFalse(bolt.has("soon"), "it lasts past this turn");
            Assert.assertEquals(bolt.path("from").asText(), "Light Up the Stage");
            Assert.assertTrue(byId.containsKey((Integer) out[2]), "Light Up the Stage lets you play the Mountain");

            JsonNode spell = byId.get((Integer) out[4]);
            Assert.assertNotNull(spell, "an opponent's Counterspell you may cast is listed");
            Assert.assertEquals(spell.path("until").asText(), "This turn");
            Assert.assertTrue(spell.path("soon").asBoolean(), "it ends this turn");
            Assert.assertEquals(spell.path("from").asText(), "Grizzly Bears");
            Assert.assertFalse(byId.containsKey((Integer) out[3]), "a land under a cast-only permission isn't listed");
        } finally {
            session.abort();
        }
    }
}
