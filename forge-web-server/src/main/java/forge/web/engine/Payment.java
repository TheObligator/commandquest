package forge.web.engine;

import forge.game.Game;
import forge.game.GameLogEntryType;
import forge.game.card.Card;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.gamemodes.match.input.Input;
import forge.gamemodes.match.input.InputPayMana;
import forge.interfaces.IGameController;
import forge.card.mana.ManaCostShard;
import forge.player.PlayerControllerHuman;
import java.util.ArrayList;
import java.util.List;

/**
 * Paying a mana cost from the browser. While Forge waits for you to pay (its InputPayMana), the
 * prompt carries what you're paying for, so the browser can offer Auto-pay (Forge's own auto
 * payment, which taps single-color sources such as basics before dual and any-color ones and keeps
 * the colors your hand needs), Cancel, and in free-play games "for free".
 */
public final class Payment {

    private Payment() {
    }

    /**
     * What you're paying for right now, or null when Forge isn't waiting for your mana. {@code pool}: the kinds of
     * floating mana (W U B R G C) that can pay some of it (colorless can't pay {W/U}, say).
     */
    public record Info(String cost, String card, int cardId, String kind, List<Integer> sources, List<String> pool, String autoPaid,
                       String helpers, java.util.Map<Integer, String> helped) {
        public Info(String cost, String card, int cardId, String kind, List<Integer> sources, List<String> pool, String autoPaid) {
            this(cost, card, cardId, kind, sources, pool, autoPaid, null, java.util.Map.of());
        }
    }

    /** Forge's current input for this seat, if it's a mana payment. */
    public static InputPayMana input(IGameController ctl) {
        if (ctl instanceof PlayerControllerHuman h) {
            Input in = h.getInputProxy().getInput();
            if (in instanceof InputPayMana pay && !pay.isPaid()) {
                return pay;
            }
        }
        return null;
    }

    /**
     * OK: while {@code me} is paying mana it's Auto-pay (our planner, else Forge's), which waits for a second press
     * to spend the mana it tapped ({@link AutoPay#press}); otherwise Forge's OK. Forge's UI thread.
     */
    public static void ok(IGameController ctl, Player me) {
        if (input(ctl) != null && me != null) {
            AutoPay.press(ctl, me, ctl::selectButtonOk);
        } else {
            ctl.selectButtonOk();
        }
    }

    /** Cancel: while auto-paid mana waits for a second press it's Undo, otherwise Forge's Cancel. Forge's UI thread. */
    public static void cancel(IGameController ctl, Player me) {
        if (me == null || !AutoPay.undo(ctl, me)) {
            ctl.selectButtonCancel();
        }
    }

    /**
     * While paying a cost, use mana from the pool: one of a color ({@code W U B R G C}), or
     * {@code all} for as much as it can pay. Forge's UI thread.
     */
    public static void payPool(IGameController ctl, Player me, String color) {
        InputPayMana pay = input(ctl);
        if (pay == null) {
            return;
        }
        List<Byte> colors = new ArrayList<>();
        for (byte b : forge.card.mana.ManaAtom.MANATYPES) {
            if (color.equals("all") || forge.card.MagicColor.toShortString(b).equals(color)) {
                colors.add(b);
            }
        }
        // Colored mana first, so colorless pays generic only once the colors are covered.
        for (int guard = 0; guard < 50 && input(ctl) == pay; guard++) {
            boolean used = false;
            for (byte b : colors) {
                if (me.getManaPool().getAmountOfColor(b) > 0 && input(ctl) == pay) {
                    int before = me.getManaPool().totalMana();
                    pay.useManaFromPool(b);
                    used |= me.getManaPool().totalMana() < before;
                    if (!color.equals("all")) {
                        break;
                    }
                }
            }
            if (!used || !color.equals("all")) {
                break;
            }
        }
    }

    /** The spell or ability {@code me} is paying mana for, with its unpaid cost; null if none. */
    public static Info info(IGameController ctl, Player me) {
        if (me == null || input(ctl) == null) {
            return null;
        }
        SpellAbility sa = me.getPaidForSA();
        ManaCostBeingPaid cost = sa == null ? null : sa.getManaCostBeingPaid();
        if (cost == null || cost.isPaid()) {
            return null;
        }
        Card host = sa.getHostCard();
        String kind = sa.isSpell() ? "spell" : sa.isActivatedAbility() ? "ability" : "effect";
        // Your untapped permanents that can pay right now, for the table's highlight.
        List<Integer> sources = new ArrayList<>();
        for (Card c : me.getCardsIn(forge.game.zone.ZoneType.Battlefield)) {
            if (!c.isTapped() && !InputPayMana.getAllManaAbilities(c, me).isEmpty()) {
                sources.add(c.getId());
            }
        }
        List<String> pool = new ArrayList<>();
        for (forge.game.mana.Mana m : me.getManaPool()) {
            String sym = forge.card.MagicColor.toShortString(m.getColor());
            if (!pool.contains(sym) && cost.isNeeded(m, me.getManaPool()) && m.meetsManaRestrictions(sa)) {
                pool.add(sym);
            }
        }
        // Convoke, improvise: the creatures or artifacts that can help pay are sources too.
        String helpers = null;
        java.util.Map<Integer, String> helped = java.util.Map.of();
        if (ctl instanceof WebPlayerController w && (helpers = w.convoke().word(me)) != null) {
            for (Integer id : w.convoke().sources(me)) {
                if (!sources.contains(id)) {
                    sources.add(id);
                }
            }
            helped = w.convoke().paid(me);
        }
        AutoPay.Held held = AutoPay.held(ctl);
        return new Info(cost.toString(), host == null ? "" : host.getName(), host == null ? 0 : host.getId(), kind, sources, pool,
                held == null ? null : held.names(), helpers, helped);
    }

    /**
     * Free play: pays the rest of the mana cost being paid with nothing (for a card whose "without
     * paying its mana cost" isn't scripted right, say). Other costs (tapping, sacrificing, life)
     * are still asked for. The game log notes it "(by hand)". Run it on Forge's UI thread, like a
     * click. Returns false if Forge isn't waiting for this player's mana.
     */
    public static boolean payFree(IGameController ctl, Game g, Player me) {
        AutoPay.undo(ctl, me);   // auto-paid mana waiting: untap it, this pays with nothing instead
        Info info = info(ctl, me);
        if (info == null) {
            return false;
        }
        SpellAbility sa = me.getPaidForSA();
        ManaCostBeingPaid cost = sa.getManaCostBeingPaid();
        boolean partly = !sa.getPayingMana().isEmpty();
        for (int guard = 0; guard < 20 && !cost.isPaid(); guard++) {
            List<ManaCostShard> shards = new ArrayList<>();
            cost.getDistinctShards().forEach(shards::add);
            for (ManaCostShard shard : shards) {
                cost.decreaseShard(shard, cost.getUnpaidShards(shard));
            }
        }
        if (!cost.isPaid()) {
            return false;
        }
        String what = partly
                ? "paid the rest of " + info.card() + "'s mana cost (" + info.cost() + ") with no mana"
                : switch (info.kind()) {
                    case "spell" -> "cast " + info.card() + " without paying its mana cost";
                    case "ability" -> "activated " + info.card() + "'s ability without paying its mana cost";
                    default -> "paid " + info.cost() + " for " + info.card() + " with no mana";
                };
        g.getGameLog().add(GameLogEntryType.INFORMATION, me.getName() + " " + what + " (by hand)");
        // The cost is now paid: Forge's Auto button finds nothing left to tap and finishes the payment.
        ctl.selectButtonOk();
        return true;
    }
}
