package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import forge.card.MagicColor;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.mana.Mana;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.model.FModel;
import forge.util.MyRandom;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/** Choosing X: the number window's answers, and Max (the most X your mana sources and floating mana pay for). */
public class ChooseAmountTest {

    @BeforeClass
    public void startEngine() {
        ForgeEngine.start();
    }

    @Test
    public void numberWindowAnswers() throws Exception {
        ObjectMapper json = new ObjectMapper();
        List<String> sent = new CopyOnWriteArrayList<>();
        BrowserSeat seat = new BrowserSeat(json, sent::add);
        BrowserSeat.AmountInfo info = new BrowserSeat.AmountInfo(null, null, true, "{X}{R}", 1, 6, 2);
        CompletableFuture<Integer> x = CompletableFuture.supplyAsync(() -> seat.chooseNumber("Choose X for Blaze", 0, 20, info));
        JsonNode ask = ask(json, sent);
        Assert.assertEquals(ask.path("kind").asText(), "number");
        Assert.assertEquals(ask.path("cost").asText(), "{X}{R}");
        Assert.assertEquals(ask.path("most").asInt(), 6);
        Assert.assertEquals(ask.path("floating").asInt(), 2);
        Assert.assertTrue(ask.path("cancel").asBoolean());
        seat.answer(ask.path("id").asInt(), json.readTree("[21]"), null); // out of range: still waiting
        Thread.sleep(100);
        Assert.assertFalse(x.isDone());
        seat.answer(ask.path("id").asInt(), json.readTree("[9]"), null); // over Max is allowed
        Assert.assertEquals(x.get(3, TimeUnit.SECONDS), Integer.valueOf(9));

        sent.clear();
        CompletableFuture<Integer> cancelled = CompletableFuture.supplyAsync(() -> seat.chooseNumber("Choose X for Blaze", 0, 20, info));
        ask = ask(json, sent);
        seat.answer(ask.path("id").asInt(), json.readTree("[]"), null);
        Assert.assertNull(cancelled.get(3, TimeUnit.SECONDS), "[] cancels");

        sent.clear();
        BrowserSeat.AmountInfo plain = new BrowserSeat.AmountInfo(null, null, false, null, 0, null, 0);
        CompletableFuture<Integer> mustAnswer = CompletableFuture.supplyAsync(() -> seat.chooseNumber("Choose a number", 1, 5, plain));
        ask = ask(json, sent);
        Assert.assertFalse(ask.has("most"));
        seat.answer(ask.path("id").asInt(), json.readTree("[]"), null); // can't cancel: still waiting
        Thread.sleep(100);
        Assert.assertFalse(mustAnswer.isDone());
        seat.answer(ask.path("id").asInt(), json.readTree("[3]"), null);
        Assert.assertEquals(mustAnswer.get(3, TimeUnit.SECONDS), Integer.valueOf(3));
        seat.close();
    }

    private static JsonNode ask(ObjectMapper json, List<String> sent) throws Exception {
        long end = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < end) {
            for (String m : sent) {
                JsonNode n = json.readTree(m);
                if (n.path("t").asText().equals("ask")) {
                    return n;
                }
            }
            Thread.sleep(20);
        }
        Assert.fail("not asked");
        return null;
    }

    private static Deck deck(String commander, String basic) {
        Deck d = new Deck(commander);
        d.getOrCreate(DeckSection.Commander).add(commander, 1);
        d.getMain().add(basic, 99);
        return d;
    }

    private static Card make(Player p, String name, ZoneType zone) {
        Card c = Card.fromPaperCard(FModel.getMagicDb().getCommonCards().getCard(name), p);
        Game g = p.getGame();
        return zone == ZoneType.Battlefield
                ? g.getAction().moveToPlay(c, p, null, AbilityKey.newMap())
                : g.getAction().moveTo(zone, c, null, AbilityKey.newMap());
    }

    @Test(timeOut = 240_000)
    public void maxCountsSourcesAndFloatingMana() throws Exception {
        MyRandom.setRandom(new Random(3));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Krenko, Mob Boss", "Mountain"), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            PlayerView meView = PaymentTest.untilMyMain(session, browser);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            CompletableFuture<int[]> r = new CompletableFuture<>();
            g.getAction().invoke(() -> {
                try {
                    Card first = null;
                    for (int i = 0; i < 5; i++) {
                        Card m = make(me, "Mountain", ZoneType.Battlefield);
                        first = first == null ? m : first;
                    }
                    int untapped = (int) me.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.isLand() && !c.isTapped()).count();
                    me.getManaPool().addMana(new Mana(MagicColor.RED, first, null, me), new Mana(MagicColor.RED, first, null, me));
                    SpellAbility blaze = spell(me, "Blaze");
                    SpellAbility crackle = spell(me, "Crackle with Power");
                    r.complete(new int[] {
                        untapped,
                        ChooseAmount.mostX(blaze, me, 0, Integer.MAX_VALUE),
                        ChooseAmount.mostX(crackle, me, 0, Integer.MAX_VALUE),
                        ChooseAmount.xShards(crackle),
                        ChooseAmount.mostX(blaze, me, 0, 3),
                    });
                } catch (RuntimeException e) {
                    r.completeExceptionally(e);
                }
            });
            int[] n = r.get(20, TimeUnit.SECONDS);
            Assert.assertEquals(n[0], 5, "only the test Mountains are untapped");
            Assert.assertEquals(n[1], 6, "Blaze {X}{R}: 5 Mountains + 2 floating pay X = 6");
            Assert.assertEquals(n[2], 1, "Crackle {X}{X}{X}{R}{R}: 7 mana pays X = 1");
            Assert.assertEquals(n[3], 3);
            Assert.assertEquals(n[4], 3, "never past Forge's own limit");
        } finally {
            session.abort();
        }
    }

    private static SpellAbility spell(Player me, String name) {
        Card c = make(me, name, ZoneType.Hand);
        SpellAbility sa = c.getFirstSpellAbility();
        sa.setActivatingPlayer(me);
        return sa;
    }
}
