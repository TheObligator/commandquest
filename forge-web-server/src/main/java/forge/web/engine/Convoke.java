package forge.web.engine;

import forge.card.MagicColor;
import forge.card.mana.ManaCostShard;
import forge.game.Game;
import forge.game.GameLogEntryType;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.input.InputPayMana;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.tinylog.Logger;

/**
 * Convoke, improvise and waterbend as part of paying the mana cost. Forge asks for these in a step of
 * their own before you pay ("choose creatures to tap for convoke"); here that step is skipped and,
 * while you pay for the spell, each untapped creature (convoke) or artifact (improvise; both for
 * waterbend) works like one more mana source: clicking it taps it and pays one symbol. A creature
 * pays a symbol of its own color when one is left, else generic; when two or more of its colors fit,
 * or it also has a mana ability of its own (Llanowar Elves, Sol Ring), it asks "which mana?" by the
 * card. Clicking it again takes it back. Cancelling the cast untaps them. Auto-pay taps lands first
 * and uses these only for what the lands can't pay ({@link #autoHelp}).
 *
 * <p>Each seat's controller keeps one of these. Forge's UI thread unless said otherwise.
 */
public final class Convoke {

    /** One symbol a helper can pay: {@code mask} for {@link ManaCostBeingPaid#payManaViaConvoke}, {@code symbol} for the browser ("G", "1"). */
    public record Pay(byte mask, String symbol) {
    }

    /** What can help pay for one spell, and what has. */
    static final class Offer {
        final SpellAbility sa;
        boolean creatures;
        boolean artifacts;
        Integer max;
        /** Helpers tapped so far and the symbol each paid, in order. */
        final Map<Card, ManaCostShard> paid = Collections.synchronizedMap(new LinkedHashMap<>());
        /** The ones Auto-pay tapped (undone with it). */
        final List<Card> auto = Collections.synchronizedList(new ArrayList<>());

        Offer(SpellAbility sa) {
            this.sa = sa;
        }

        String word() {
            return creatures && artifacts ? "Waterbend" : creatures ? "Convoke" : "Improvise";
        }
    }

    private final Map<SpellAbility, Offer> offers = Collections.synchronizedMap(new WeakHashMap<>());

    /** Forge's convoke / improvise step for {@code sa}: remember what may help pay instead of asking now. Game thread. */
    void offer(SpellAbility sa, boolean artifacts, boolean creatures, Integer max) {
        Offer o = offers.get(sa);
        // Convoke and improvise on one spell come one after the other; a new cast starts over.
        if (o == null || !o.paid.isEmpty() || (creatures && o.creatures) || (artifacts && o.artifacts)) {
            o = new Offer(sa);
            offers.put(sa, o);
        }
        o.creatures |= creatures;
        o.artifacts |= artifacts;
        if (max != null) {
            o.max = max;
        }
    }

    /** The cast of {@code sa} is over. Cancelled: untap what helped that Forge's rollback doesn't (improvise). Game thread. */
    void finished(SpellAbility sa, boolean played) {
        Offer o = offers.remove(sa);
        if (o == null || played) {
            return;
        }
        synchronized (o.paid) {
            for (Card c : o.paid.keySet()) {
                if (c.isTapped()) {
                    c.setTapped(false);
                }
            }
        }
        sa.clearTappedForConvoke();
    }

    /** What may help pay for what {@code me} is paying for right now, or null. */
    Offer current(Player me) {
        SpellAbility sa = me == null ? null : me.getPaidForSA();
        if (sa == null || sa.getManaCostBeingPaid() == null || sa.getManaCostBeingPaid().isPaid()) {
            return null;
        }
        return offers.get(sa);
    }

    /** "Convoke", "Improvise", "Waterbend" while those can help pay for what {@code me} is paying; else null. */
    public String word(Player me) {
        Offer o = current(me);
        return o == null ? null : o.word();
    }

    /** Can {@code c} help pay now (untapped, the right kind, yours)? */
    static boolean fits(Offer o, Card c, Player me) {
        if (c == null || c.isTapped() || c.getController() != me || !c.isInZone(ZoneType.Battlefield) || !c.canTap()) {
            return false;
        }
        if (o.paid.containsKey(c) || (o.max != null && o.paid.size() >= o.max)) {
            return false;
        }
        return (o.creatures && c.isCreature()) || (o.artifacts && c.isArtifact());
    }

    private static final byte[] WUBRG = {MagicColor.WHITE, MagicColor.BLUE, MagicColor.BLACK, MagicColor.RED, MagicColor.GREEN};

    /**
     * What {@code c} can pay of {@code cost}: a symbol of each of its colors still needed (convoke), else
     * one generic. Improvise and waterbend pay generic only.
     */
    static List<Pay> pays(Offer o, Card c, ManaCostBeingPaid cost) {
        List<Pay> out = new ArrayList<>();
        if (o.creatures && c.isCreature() && !(o.artifacts)) {
            byte colors = (byte) (c.getColor().getColor() & cost.getUnpaidColors());
            for (byte col : WUBRG) {
                if ((colors & col) != 0 && new ManaCostBeingPaid(cost).payManaViaConvoke(col) != null) {
                    out.add(new Pay(col, MagicColor.toShortString(col)));
                }
            }
            if (out.isEmpty()) {
                byte any = (byte) MagicColor.COLORLESS;
                if (new ManaCostBeingPaid(cost).payManaViaConvoke(any) != null) {
                    out.add(new Pay(any, "1"));
                }
            }
            return out;
        }
        byte colorless = (byte) MagicColor.COLORLESS;
        if (new ManaCostBeingPaid(cost).payManaViaConvoke(colorless) != null) {
            out.add(new Pay(colorless, "1"));
        }
        return out;
    }

    /** Your permanents that can help pay right now, for the table's highlight. */
    public List<Integer> sources(Player me) {
        Offer o = current(me);
        List<Integer> ids = new ArrayList<>();
        if (o == null) {
            return ids;
        }
        ManaCostBeingPaid cost = o.sa.getManaCostBeingPaid();
        for (Card c : me.getCardsIn(ZoneType.Battlefield)) {
            if (fits(o, c, me) && !pays(o, c, cost).isEmpty()) {
                ids.add(c.getId());
            }
        }
        return ids;
    }

    /** The helpers tapped so far, to mark on the table: card id → the symbol it paid. */
    public Map<Integer, String> paid(Player me) {
        Offer o = current(me);
        Map<Integer, String> out = new LinkedHashMap<>();
        if (o != null) {
            synchronized (o.paid) {
                o.paid.forEach((c, s) -> out.put(c.getId(), s.isGeneric() || s == ManaCostShard.GENERIC ? "1" : shardSymbol(s)));
            }
        }
        return out;
    }

    private static String shardSymbol(ManaCostShard s) {
        String t = s.toString();   // "{G}", "{G/W}", "{1}"
        return t.startsWith("{") && t.endsWith("}") ? t.substring(1, t.length() - 1) : t;
    }

    /**
     * {@code card} clicked while paying: if it can help pay, taps it for one symbol (asking which when it
     * could pay more than one, or also make mana its own way); if it already helped, takes it back. False:
     * not ours to handle (Forge's click goes ahead). Forge's UI thread.
     */
    public boolean click(WebPlayerController w, Card card) {
        Player me = w.getPlayer();
        InputPayMana in = Payment.input(w);
        Offer o = in == null ? null : current(me);
        if (o == null || card == null) {
            return false;
        }
        if (o.paid.containsKey(card)) {
            takeBack(me.getGame(), o, card);
            in.showMessage();
            return true;
        }
        if (!fits(o, card, me)) {
            return false;
        }
        ManaCostBeingPaid cost = o.sa.getManaCostBeingPaid();
        List<Pay> pays = pays(o, card, cost);
        if (pays.isEmpty()) {
            return false;
        }
        List<SpellAbility> own = InputPayMana.getAllManaAbilities(card, me);
        Object pick = own.isEmpty() && pays.size() == 1 ? pays.get(0)
                : w.seat() == null ? pays.get(0) : w.seat().chooseHelperMana(card, own, pays, o.word());
        if (pick instanceof SpellAbility ma) {
            return in.selectAbility(ma);
        }
        if (pick instanceof Pay p) {
            tap(me.getGame(), me, o, card, p);
            in.showMessage();   // paid in full: Forge finishes the payment
        }
        return true;
    }

    /** Taps {@code card} to pay {@code p}. Waits for the game thread. */
    private static boolean tap(Game g, Player me, Offer o, Card card, Pay p) {
        boolean[] done = {false};
        onGameThread(g, () -> {
            ManaCostBeingPaid cost = o.sa.getManaCostBeingPaid();
            if (cost == null || card.isTapped()) {
                return;
            }
            ManaCostShard shard = cost.payManaViaConvoke(p.mask());
            if (shard == null) {
                return;
            }
            if (!card.tap(o.sa, me)) {
                cost.increaseShard(shard, 1);
                return;
            }
            o.paid.put(card, shard);
            if (o.creatures && !o.artifacts) {
                o.sa.addTappedForConvoke(card);
            }
            CardCollection tapped = new CardCollection(card);
            Map<AbilityKey, Object> run = AbilityKey.newMap();
            run.put(AbilityKey.Cards, tapped);
            g.getTriggerHandler().runTrigger(TriggerType.TapAll, run, false);
            g.getGameLog().add(GameLogEntryType.MANA, me.getName() + " taps " + card.getName() + " to pay {" + p.symbol() + "} ("
                    + o.word().toLowerCase() + ") for " + o.sa.getHostCard().getName());
            done[0] = true;
        });
        return done[0];
    }

    /** Untaps a helper and puts back the symbol it paid. Waits for the game thread. */
    private static void takeBack(Game g, Offer o, Card card) {
        onGameThread(g, () -> {
            ManaCostShard shard = o.paid.remove(card);
            o.auto.remove(card);
            if (shard == null) {
                return;
            }
            card.setTapped(false);
            o.sa.getTappedForConvoke().remove(card);
            ManaCostBeingPaid cost = o.sa.getManaCostBeingPaid();
            if (cost != null) {
                cost.increaseShard(shard, 1);
            }
        });
    }

    /**
     * Auto-pay: when your mana sources can't pay what's left, taps helpers until they can (or none are
     * left): ones that pay a color still needed first, then those without a mana ability of their own,
     * summoning-sick creatures (they can't attack anyway), then the smallest. Returns how many it tapped.
     * Forge's UI thread.
     */
    public int autoHelp(WebPlayerController w, java.util.function.Predicate<ManaCostBeingPaid> sourcesCanPay) {
        Player me = w.getPlayer();
        Offer o = current(me);
        if (o == null) {
            return 0;
        }
        int n = 0;
        for (int guard = 0; guard < 40; guard++) {
            ManaCostBeingPaid cost = o.sa.getManaCostBeingPaid();
            if (cost == null || cost.isPaid() || sourcesCanPay.test(cost)) {
                break;
            }
            Card best = null;
            Pay bestPay = null;
            Comparator<Card> order = Comparator
                    .comparing((Card c) -> !InputPayMana.getAllManaAbilities(c, me).isEmpty())
                    .thenComparing(c -> !c.isSick())
                    .thenComparingInt(Card::getNetPower);
            List<Card> candidates = new ArrayList<>(me.getCardsIn(ZoneType.Battlefield));
            candidates.removeIf(c -> !fits(o, c, me));
            candidates.sort(order);
            for (boolean colored : new boolean[] {true, false}) {
                for (Card c : candidates) {
                    for (Pay p : pays(o, c, cost)) {
                        if (colored == !p.symbol().equals("1")) {
                            best = c;
                            bestPay = p;
                            break;
                        }
                    }
                    if (best != null) {
                        break;
                    }
                }
                if (best != null) {
                    break;
                }
            }
            if (best == null || !tap(me.getGame(), me, o, best, bestPay)) {
                break;
            }
            o.auto.add(best);
            n++;
        }
        return n;
    }

    /** Undo auto-pay: untaps the helpers it tapped. Forge's UI thread. */
    public void undoAuto(Player me) {
        Offer o = current(me);
        if (o == null) {
            return;
        }
        List<Card> auto;
        synchronized (o.auto) {
            auto = new ArrayList<>(o.auto);
        }
        for (int i = auto.size() - 1; i >= 0; i--) {
            takeBack(me.getGame(), o, auto.get(i));
        }
    }

    /**
     * Could the helpers pay enough that your sources pay the rest? For the Auto-pay button, which
     * Forge enables only for mana sources. Works on a copy of the cost; nothing is tapped.
     */
    public boolean couldHelp(Player me, java.util.function.Predicate<ManaCostBeingPaid> sourcesCanPay) {
        Offer o = current(me);
        if (o == null) {
            return false;
        }
        ManaCostBeingPaid cost = new ManaCostBeingPaid(o.sa.getManaCostBeingPaid());
        for (Card c : me.getCardsIn(ZoneType.Battlefield)) {
            if (cost.isPaid() || sourcesCanPay.test(cost)) {
                return true;
            }
            if (fits(o, c, me) && InputPayMana.getAllManaAbilities(c, me).isEmpty()) {
                List<Pay> pays = pays(o, c, cost);
                if (!pays.isEmpty()) {
                    cost.payManaViaConvoke(pays.get(0).mask());
                }
            }
        }
        return cost.isPaid() || sourcesCanPay.test(cost);
    }

    private static void onGameThread(Game g, Runnable r) {
        CountDownLatch done = new CountDownLatch(1);
        g.getAction().invoke(() -> {
            try {
                r.run();
            } catch (RuntimeException e) {
                Logger.warn(e, "Convoke");
            } finally {
                done.countDown();
            }
        });
        try {
            if (!done.await(10, TimeUnit.SECONDS)) {
                Logger.warn("Convoke: the game thread didn't answer");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
