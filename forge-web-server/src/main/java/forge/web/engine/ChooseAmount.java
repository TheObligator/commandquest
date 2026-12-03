package forge.web.engine;

import forge.ai.ComputerUtilMana;
import forge.card.mana.ManaCost;
import forge.game.cost.Cost;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import org.tinylog.Logger;

/**
 * Choosing X (and other numbers) in one window with a stepper (kind {@code number}). For an X in a
 * mana cost it also works out "Max": the biggest X the player could pay right now with every
 * source they can tap plus their floating mana, after the rest of the cost.
 */
final class ChooseAmount {

    private ChooseAmount() {
    }

    /** The biggest affordable value searched for: no real board makes more mana than this. */
    static final int CAP = 999;

    /** How many X shards the ability's mana cost has ({X}{X} → 2), 0 for none. */
    static int xShards(SpellAbility sa) {
        Cost cost = sa == null ? null : sa.getPayCosts();
        if (cost == null || !cost.hasManaCost()) {
            return 0;
        }
        ManaCost mana = cost.getTotalMana();
        return mana == null ? 0 : mana.countX();
    }

    /** The ability's mana cost with its X shards, as symbols ("{X}{R}"), or null. */
    static String manaCost(SpellAbility sa) {
        Cost cost = sa == null ? null : sa.getPayCosts();
        if (cost == null || !cost.hasManaCost()) {
            return null;
        }
        ManaCost mana = cost.getTotalMana();
        return mana == null ? null : mana.getSimpleString();
    }

    /**
     * The biggest X in {@code [min, max]} this player can pay for {@code sa} now, using Forge's own
     * payment check (sources, floating mana, cost changes; nothing is tapped). {@code min - 1} when
     * even the smallest X can't be paid; null when it can't tell.
     */
    static Integer mostX(SpellAbility sa, Player p, int min, int max) {
        try {
            SpellAbility root = sa.getRootAbility();
            int hi = Math.min(max, CAP);
            int lo = Math.max(min, 0);
            if (!canPay(root, p, lo)) {
                return lo - 1;
            }
            // affordable for lo; find the last affordable value (paying more never gets easier)
            while (lo < hi) {
                int mid = lo + (hi - lo + 1) / 2;
                if (canPay(root, p, mid)) {
                    lo = mid;
                } else {
                    hi = mid - 1;
                }
            }
            return lo;
        } catch (RuntimeException e) {
            Logger.warn(e, "Couldn't work out the most X for {}", sa);
            return null;
        }
    }

    private static boolean canPay(SpellAbility root, Player p, int x) {
        if (x == 0) {
            // extraMana 0 means "the X already chosen" to Forge's check; ask with X as 0 explicitly
            Integer was = root.getXManaCostPaid();
            root.setXManaCostPaid(0);
            try {
                return Explain.quietly(() -> ComputerUtilMana.canPayManaCost(root, p, 0, false));
            } finally {
                root.setXManaCostPaid(was);
            }
        }
        return Explain.quietly(() -> ComputerUtilMana.canPayManaCost(root, p, x, false));
    }
}
