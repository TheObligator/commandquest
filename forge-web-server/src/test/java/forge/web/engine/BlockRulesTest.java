package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import forge.StaticData;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardFactory;
import forge.game.combat.Combat;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.zone.ZoneType;
import forge.util.MyRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/**
 * While you declare blockers, the browser is told which of your creatures may block each attacker,
 * so it doesn't let you drag a lone creature onto a creature with menace (Forge then refused the
 * block without saying why) or a ground creature onto a flyer.
 */
public class BlockRulesTest {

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

    private static Card put(Game g, Player p, String name) {
        Card c = CardFactory.getCard(StaticData.instance().getCommonCards().getCard(name), p, g);
        g.getAction().moveTo(ZoneType.Battlefield, c, null, null);
        return c;
    }

    private static JsonNode ruleFor(JsonNode rules, Card attacker) {
        for (JsonNode r : rules) {
            if (r.path("attacker").asInt() == attacker.getId()) {
                return r;
            }
        }
        throw new AssertionError("no rule for " + attacker + ": " + rules);
    }

    private static List<Integer> ids(JsonNode arr) {
        List<Integer> out = new ArrayList<>();
        arr.forEach(n -> out.add(n.asInt()));
        return out;
    }

    @Test(timeOut = 240_000)
    public void menaceNeedsTwoAbleBlockers() throws Exception {
        MyRandom.setRandom(new Random(5));
        GameSessionTest.ScriptedBrowser browser = new GameSessionTest.ScriptedBrowser();
        GameSession session = GameSession.startCommander(List.of(
                new GameSession.Seat("You", deck("Ezuri, Renegade Leader", "Forest"), browser),
                new GameSession.Seat("AI 1", deck("Talrand, Sky Summoner", "Island"), null)));
        try {
            PlayerView meView = PaymentTest.untilMyMain(session, browser);
            Game g = session.game();
            Player me = g.getPlayer(meView.getId());
            Player ai = g.getPlayers().stream().filter(p -> p != me).findFirst().orElseThrow();

            Card menace = put(g, ai, "Goblin Trailblazer");   // menace, no other abilities
            Card flyer = put(g, ai, "Serra Angel");
            Card bear = put(g, me, "Grizzly Bears");
            ObjectMapper json = new ObjectMapper();

            Combat combat = new Combat(ai);
            g.getPhaseHandler().setCombat(combat);
            try {
                combat.addAttacker(menace, me);
                combat.addAttacker(flyer, me);

                JsonNode rules = BrowserSeat.blockRules(json, combat, me);
                JsonNode m = ruleFor(rules, menace);
                Assert.assertEquals(m.path("min").asInt(), 2, "menace takes two: " + m);
                Assert.assertEquals(m.path("blockers").size(), 0, "one bear can't block it alone: " + m);
                Assert.assertEquals(ruleFor(rules, flyer).path("blockers").size(), 0, "a bear can't block a flyer: " + rules);

                Card bear2 = put(g, me, "Grizzly Bears");
                rules = BrowserSeat.blockRules(json, combat, me);
                Assert.assertEquals(ids(ruleFor(rules, menace).path("blockers")), List.of(bear.getId(), bear2.getId()),
                        "two bears can block it together: " + rules);
                Assert.assertEquals(ruleFor(rules, flyer).path("blockers").size(), 0, "still not the flyer: " + rules);
            } finally {
                g.getPhaseHandler().setCombat(null);
            }
        } finally {
            session.abort();
        }
    }
}
