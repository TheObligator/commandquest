package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import forge.game.card.Card;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

/** A card's activated abilities are in its menu, keyed the way Forge auto-yields them on the stack. */
public class ActivatedYieldTest {

    @BeforeClass
    public void startEngine() {
        ForgeEngine.start();
    }

    @Test(timeOut = 240_000)
    public void activatedAbilitiesListedWithTheStacksKey() throws Exception {
        CombosTest.Person p = CombosTest.table(7, 0);
        try {
            Card monolith = CombosTest.make(p, "Basalt Monolith");
            JsonNode list = AbilitySettings.list(monolith, p.me(), new ObjectMapper());
            Assert.assertEquals(list.size(), 1, "the untap ability, not the mana ability: " + list);
            JsonNode untap = list.get(0);
            Assert.assertTrue(untap.path("activated").asBoolean(), list.toString());
            Assert.assertTrue(untap.path("text").asText().contains("Untap"), list.toString());

            p.move("ability", monolith.getId(), CombosTest.ability(monolith, p.me(), true));
            p.move("ability", monolith.getId(), CombosTest.ability(monolith, p.me(), false));
            if (!p.priority()) {
                p.move("ok", null, null); // Auto-pay, from the pool
            }
            PaymentTest.waitFor(() -> p.priority() && p.game().getStack().size() == 1, "the untap ability on the stack");
            Assert.assertEquals(p.game().getStack().peekAbility().yieldKey(), untap.path("key").asText(), "auto-yield matches it on the stack");
        } finally {
            p.session.abort();
        }
    }
}
