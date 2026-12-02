package forge.web.engine;

import forge.game.Game;
import forge.game.GameEntityView;
import forge.game.card.Card;
import forge.game.card.CardView;
import forge.game.card.CounterEnumType;
import forge.game.keyword.Keyword;
import forge.game.player.PlayerView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Forge's "assign combat damage" question (an attacker blocked by several creatures, a trampler, or a
 * creature that may assign its damage as though it weren't blocked; also a blocker blocking several
 * attackers): who can take damage, how much is lethal for each, the split Forge would suggest, and
 * whether an answer follows the rules.
 * <p>
 * The rules (CR 510.1c-d, without damage assignment order): damage may be split among the blockers
 * as you like. With trample, damage goes to the player or permanent it's attacking only once every
 * blocker has been assigned lethal damage (counting deathtouch, and damage already marked or
 * assigned this step). "As though it weren't blocked" lets you put it anywhere. With Forge's old
 * ordered-combatants rule, a blocker gets damage only once each one before it has lethal.
 * <p>
 * Forge reads a null answer as "assign another attacker's damage first" and asks again, so the
 * browser never gets to return null: no answer, or a bad one, gets the suggestion.
 */
final class CombatDamage {

    /** Something that can be assigned damage: a blocker (or attacker, for a blocker), or the defender (view null in the answer map). */
    record Target(GameEntityView view, int lethal, boolean defender) { }

    final CardView source;
    final List<Target> targets;
    final int amount;
    /** Damage may go to the defender only once every blocker has lethal (trample). */
    final boolean trample;
    /** "As though it weren't blocked": any split at all. */
    final boolean free;
    /** Forge's old ordered-combatants rule: in order, each blocker lethal before the next gets any. */
    final boolean ordered;

    private CombatDamage(CardView source, List<Target> targets, int amount, boolean trample, boolean free, boolean ordered) {
        this.source = source;
        this.targets = targets;
        this.amount = amount;
        this.trample = trample;
        this.free = free;
        this.ordered = ordered;
    }

    static final String DIVIDE_KEYWORD = "You may assign CARDNAME's combat damage divided as you choose among "
            + "defending player and/or any number of creatures they control.";

    /** The question in Forge's assignCombatDamage arguments: source, blockers, damage, defender, overrideOrder, maySkip. */
    @SuppressWarnings("unchecked")
    static CombatDamage of(Game game, Object[] a) {
        CardView source = (CardView) a[0];
        List<CardView> blockers = (List<CardView>) a[1];
        int amount = (Integer) a[2];
        GameEntityView defender = (GameEntityView) a[3];
        boolean overrideOrder = Boolean.TRUE.equals(a[4]);
        Card live = card(game, source);
        boolean deathtouch = live != null ? live.hasKeyword(Keyword.DEATHTOUCH) : source.getCurrentState().hasDeathtouch();
        boolean infect = live != null ? live.hasKeyword(Keyword.INFECT) : source.getCurrentState().hasInfect();
        boolean divide = live != null && live.hasKeyword(DIVIDE_KEYWORD) && overrideOrder && !blockers.isEmpty();
        boolean trample = defender != null && (live != null
                ? live.hasKeyword(Keyword.TRAMPLE) || (live.hasKeyword("Trample:Planeswalker") && defender instanceof CardView)
                : source.getCurrentState().hasTrample());
        List<Target> targets = new ArrayList<>();
        for (CardView b : blockers) {
            targets.add(new Target(b, lethalFor(game, b, deathtouch), false));
        }
        if (defender != null && (trample || divide)) {
            targets.add(new Target(defender, defenderLethal(game, defender, infect), true));
        }
        return new CombatDamage(source, targets, amount, trample && !divide, divide, !overrideOrder && !divide);
    }

    private static Card card(Game game, CardView v) {
        return game == null || v == null ? null : game.findById(v.getId());
    }

    /** Damage it takes to destroy this blocker now: what's left of its toughness (1 with deathtouch). */
    private static int lethalFor(Game game, CardView v, boolean deathtouch) {
        Card c = card(game, v);
        int lethal;
        if (c != null) {
            lethal = c.isPlaneswalker() ? c.getCurrentLoyalty() : Math.max(0, c.getLethalDamage());
        } else {
            lethal = Math.max(0, v.getCurrentState().getToughness() - v.getDamage());
        }
        return deathtouch && lethal > 0 ? 1 : lethal;
    }

    /** What would finish off the defender: life (poison left with infect), loyalty, or defense. Only shown, never enforced. */
    private static int defenderLethal(Game game, GameEntityView d, boolean infect) {
        if (d instanceof PlayerView p) {
            if (infect) {
                int lose = game == null ? 10 : game.getRules().getPoisonCountersToLose();
                return Math.max(0, lose - p.getCounters(CounterEnumType.POISON));
            }
            return Math.max(0, p.getLife());
        }
        if (d instanceof CardView v) {
            Card c = card(game, v);
            if (c != null) {
                return c.isBattle() ? c.getCounters(CounterEnumType.DEFENSE) : c.getCurrentLoyalty();
            }
        }
        return 0;
    }

    /** Is there anything to decide? A lone blocker that can't take more than lethal just takes it all. */
    boolean hasChoice() {
        long blockers = targets.stream().filter(t -> !t.defender()).count();
        boolean toDefender = targets.stream().anyMatch(Target::defender);
        if (amount <= 0 || targets.isEmpty()) {
            return false;
        }
        if (!toDefender) {
            return blockers > 1;
        }
        return free || blockers != 1 || amount > targets.get(0).lethal();
    }

    /** Lethal to each blocker in Forge's order (the last one short if it runs out), the rest to the defender (else the last blocker). */
    int[] suggestion() {
        int[] n = new int[targets.size()];
        int left = amount;
        int last = -1;
        int defender = -1;
        for (int i = 0; i < targets.size(); i++) {
            if (targets.get(i).defender()) {
                defender = i;
                continue;
            }
            int give = Math.min(targets.get(i).lethal(), left);
            n[i] = give;
            left -= give;
            last = i;
        }
        if (left > 0) {
            int to = defender >= 0 ? defender : last >= 0 ? last : 0;
            if (n.length > 0) {
                n[to] += left;
            }
        }
        return n;
    }

    /** Does this split (one number per target, in order) follow the rules? */
    boolean legal(int[] n) {
        if (n == null || n.length != targets.size()) {
            return false;
        }
        int sum = 0;
        for (int x : n) {
            if (x < 0) {
                return false;
            }
            sum += x;
        }
        if (sum != amount) {
            return false;
        }
        if (free) {
            return true;
        }
        boolean allLethal = true;
        for (int i = 0; i < n.length; i++) {
            Target t = targets.get(i);
            if (t.defender()) {
                if (n[i] > 0 && (!trample || !allLethal)) {
                    return false;
                }
                continue;
            }
            if (ordered && !allLethal && n[i] > 0) {
                return false;
            }
            allLethal &= n[i] >= t.lethal();
        }
        return true;
    }

    /** Forge's answer for a split: the blockers' views, and null for the defender. */
    Map<CardView, Integer> answer(int[] n) {
        Map<CardView, Integer> m = new HashMap<>();
        for (int i = 0; i < n.length; i++) {
            Target t = targets.get(i);
            if (t.defender()) {
                if (n[i] > 0) {
                    m.put(null, n[i]);
                }
            } else {
                m.put((CardView) t.view(), n[i]);
            }
        }
        return m;
    }
}
