package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.StaticData;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.card.CardFactory;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.zone.ZoneType;
import forge.model.FModel;
import forge.util.MyRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/** Each player's initiative, monarch, blessing, speed, Ring, dungeon (with its rooms) and emblems; day or night. */
public class DesignationsTest {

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

    private static JsonNode playerIn(JsonNode view, Player p) {
        for (JsonNode pj : view.path("players")) {
            if (pj.path("id").asText().equals(String.valueOf(p.getId()))) {
                return pj;
            }
        }
        throw new AssertionError("no player " + p.getName());
    }

    private static List<String> texts(JsonNode a) {
        List<String> out = new ArrayList<>();
        a.forEach(n -> out.add(n.asText()));
        return out;
    }

    @Test(timeOut = 240_000)
    public void designationsAndDungeonRooms() throws Exception {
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
            ObjectMapper json = new ObjectMapper();
            ViewJson views = new ViewJson(json);
            java.util.function.Supplier<ObjectNode> look = () -> {
                ObjectNode v = views.game(g.getView(), opp.getView());
                Designations.annotate(g, v, json);
                return v;
            };

            Card dungeon = onGameThread(g, () -> {
                g.setHasInitiative(me);
                g.getAction().becomeMonarch(opp, null);
                me.setBlessing(true, null);
                Card bears = Card.fromPaperCard(FModel.getMagicDb().getCommonCards().getCard("Grizzly Bears"), me);
                bears = g.getAction().moveToPlay(bears, me, null, AbilityKey.newMap());
                me.createTheRing(null);
                me.setNumRingTemptedYou(2);
                me.setRingBearer(bears);
                g.setDayTime(false);
                Card u = CardFactory.getCard(StaticData.instance().getAllTokens().getToken("undercity"), me, g);
                u.setGamePieceType(forge.card.GamePieceType.DUNGEON);
                g.getAction().moveToCommand(u, null);
                u = me.getCardsIn(ZoneType.Command).stream().filter(c -> c.getType().isDungeon()).findFirst().orElseThrow();
                u.setCurrentRoom("Secret Entrance");
                return u;
            });
            onGameThread(g, look);   // the first room, noted
            onGameThread(g, () -> {
                dungeon.setCurrentRoom("Lost Well");
                return null;
            });
            JsonNode view = onGameThread(g, look);

            Assert.assertEquals(view.path("dayNight").asText(), "day");
            JsonNode mine = playerIn(view, me).path("designations");
            JsonNode theirs = playerIn(view, opp).path("designations");
            Assert.assertTrue(mine.path("initiative").asBoolean(), mine.toString());
            Assert.assertTrue(mine.path("blessing").asBoolean(), mine.toString());
            Assert.assertFalse(mine.has("monarch"), mine.toString());
            Assert.assertTrue(theirs.path("monarch").asBoolean(), theirs.toString());
            Assert.assertFalse(theirs.has("initiative"), theirs.toString());

            Assert.assertEquals(mine.path("ring").path("level").asInt(), 2);
            Assert.assertEquals(mine.path("ring").path("bearerName").asText(), "Grizzly Bears");
            int bearer = mine.path("ring").path("bearer").asInt();
            boolean flagged = false;
            for (JsonNode c : playerIn(view, me).path("battlefield")) {
                if (c.path("id").asInt() == bearer) {
                    flagged = c.path("ringBearer").asBoolean();
                }
            }
            Assert.assertTrue(flagged, "the Ring-bearer is marked on the battlefield");

            JsonNode dj = mine.path("dungeon");
            Assert.assertEquals(dj.path("name").asText(), "Undercity");
            Assert.assertEquals(dj.path("room").asText(), "Lost Well");
            Assert.assertEquals(texts(dj.path("visited")), List.of("Secret Entrance", "Lost Well"));
            Assert.assertEquals(dj.path("rooms").size(), 9, dj.toString());
            JsonNode first = dj.path("rooms").get(0);
            Assert.assertEquals(first.path("name").asText(), "Secret Entrance");
            Assert.assertEquals(texts(first.path("next")), List.of("Forge", "Lost Well"));
            Assert.assertTrue(first.path("text").asText().startsWith("Search your library"), first.toString());

            // Forge asks for the next room with the rooms' wrapped abilities: each one maps back to its room.
            List<String> mapped = onGameThread(g, () -> {
                List<String> out = new ArrayList<>();
                for (forge.game.trigger.Trigger t : dungeon.getTriggers()) {
                    forge.game.spellability.SpellAbility roomSa = t.getOverridingAbility();
                    if (roomSa == null || roomSa.getParam("RoomName") == null) {
                        continue;
                    }
                    String text = new forge.game.trigger.WrappedAbility(t, roomSa, me).getView().getDescription();
                    out.add(roomSa.getParam("RoomName") + "=" + BrowserSeat.roomOf(dungeon, text));
                }
                return out;
            });
            Assert.assertEquals(mapped.size(), 9, mapped.toString());
            for (String m : mapped) {
                String[] kv = m.split("=");
                Assert.assertEquals(kv[1], kv[0], mapped.toString());
            }

            // Ezuri (2/2) in the command zone: 19 taken, its next hit is lethal; 18 taken, it isn't.
            Card ezuri = opp.getCommanders().get(0);
            onGameThread(g, () -> {
                me.addCommanderDamage(ezuri, 19);
                return null;
            });
            JsonNode hit = playerIn(onGameThread(g, look), me).path("commanderDamageFrom").get(0);
            Assert.assertEquals(hit.path("damage").asInt(), 19, hit.toString());
            Assert.assertEquals(hit.path("hit").asInt(), 2, hit.toString());
            Assert.assertFalse(hit.path("onField").asBoolean(), hit.toString());
            Assert.assertFalse(hit.has("double"), hit.toString());
        } finally {
            session.abort();
        }
    }
}
