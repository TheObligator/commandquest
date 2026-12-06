package forge.web.engine;

import forge.card.MagicColor;
import forge.card.mana.ManaAtom;
import forge.card.mana.ManaCostShard;
import forge.game.ability.ApiType;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.cost.CostPart;
import forge.game.cost.CostTap;
import forge.game.mana.Mana;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.player.Player;
import forge.game.spellability.AbilityManaPart;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.input.InputPayMana;
import forge.gui.FThreads;
import forge.interfaces.IGameController;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.tinylog.Logger;

/**
 * The Auto-pay button: pays a mana cost the way a careful player taps lands. Among your untapped
 * sources that just tap for one mana (no damage, sacrifice or life), or for {C}{C} like Sol Ring, it picks the cheapest set (Sol Ring pays generic before any land, so colored sources stay up):
 * sources that can make fewer colors first (basics before dual and any-color lands, a mana rock
 * before a filter land), creatures last, and what's left untapped should still cast as many of the
 * spells in your hand as it can (keep a Plains up for the Swords to Plowshares). It only takes
 * damage from a pain land or talisman when tapping painlessly would leave a spell in your hand
 * uncastable that the damage keeps castable. Signets and filter lands ({@link Converter}) go before a second land when
 * both their mana go to the payment, fed by the land your hand needs least, unless the colors they make are what
 * keeps a spell in your hand castable. Between equal sources, the colors with the most pips in your hand stay
 * untapped. It taps them
 * through Forge's own payment, in an order where each tap's color is unambiguous. When it can't plan a payment (hybrid or Phyrexian
 * costs, floating mana, only sources with drawbacks left), Forge's own auto-payment does it.
 *
 * <p>From the browser's Auto-pay button ({@link #press}), the planned sources are first tapped with their mana left
 * floating, and the payment waits: pressing it again ({@link #confirm}) spends that mana (and taps any pain lands in
 * the plan, so no damage is taken before then); Undo ({@link #undo}) untaps them and the payment is back as it was.
 */
public final class AutoPay {

    private AutoPay() {
    }

    /**
     * One untapped source: the colors it can make for this payment, each with the ability that does
     * it; {@code painful}: the colors only an ability that deals you 1 damage makes; {@code amount}: how much one tap
     * makes (2 for Sol Ring, whose only mana is {C}; 1 for everything else).
     */
    record Source(Card card, Map<Byte, SpellAbility> byColor, int penalty, boolean anyColor, Set<Byte> painful, int amount) {
        Source(Card card, Map<Byte, SpellAbility> byColor, int penalty, boolean anyColor, Set<Byte> painful) {
            this(card, byColor, penalty, anyColor, painful, 1);
        }

        Source(Card card, Map<Byte, SpellAbility> byColor, int penalty, boolean anyColor) {
            this(card, byColor, penalty, anyColor, Set.of(), 1);
        }
    }

    /** A tap: this source's ability, making {@code color} (0 for generic). */
    record Tap(Source source, SpellAbility ability, byte color) {
    }

    /**
     * A source whose mana ability costs one mana besides {T} and makes two: a Signet ({1}, {T}: add {W}{U}) or a filter
     * land ({W/U}, {T}: add {W}{W}, {W}{U} or {U}{U}). {@code input}: the colors that can pay its cost (empty: generic);
     * {@code outputs}: the pairs it can make (ManaAtom colors, COLORLESS for {C}).
     */
    record Converter(Card card, SpellAbility ability, Set<Byte> input, List<byte[]> outputs, int penalty) {
    }

    /** A converter in a plan: paid with one {@code input} mana (0: any of the generic taps' mana), making {@code output}. */
    record ConvUse(Converter conv, byte input, byte[] output) {
    }

    /** A whole plan: plain taps, then the converters they feed. */
    record Plan(List<Tap> taps, List<ConvUse> convs) {
    }

    /**
     * What a converter costs a plan. It needs another source's mana to run, so it's best spent while that mana is
     * there: less than any land, so a Signet and a land pay two before two lands do.
     */
    static final int CONVERTER = 1;
    /** At most this many converters are tried together. */
    private static final int MAX_CONVERTERS = 4;

    /** Auto-paid mana floating for a payment, waiting for a second press or Undo. {@code helpers}: convoke's, say. */
    record Held(List<Card> tapped, List<Tap> later, List<String> helpers) {
        /** What auto-pay used, for the prompt: "Mountain, Mountain". */
        public String names() {
            List<String> all = new ArrayList<>(helpers);
            for (Card c : tapped) {
                all.add(c.getName());
            }
            return String.join(", ", all);
        }
    }

    private static final Map<InputPayMana, Held> HELD = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    /** Payments whose auto-paid mana is being tapped right now: presses wait for it. */
    private static final Set<InputPayMana> FLOATING = java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>()));

    /** The auto-paid mana waiting for this seat's payment, or null. */
    public static Held held(IGameController ctl) {
        InputPayMana input = Payment.input(ctl);
        return input == null ? null : HELD.get(input);
    }

    /**
     * The Auto-pay button. First press: taps the plan with the mana left floating, to be confirmed or undone (straight
     * through when a combo is recording or running, or nothing could float). Second press: {@link #confirm}. Forge's UI
     * thread.
     */
    public static void press(IGameController ctl, Player me, Runnable fallback) {
        if (held(ctl) != null) {
            confirm(ctl, me, fallback);
            return;
        }
        if (FLOATING.contains(Payment.input(ctl))) {
            return;   // the first press is still tapping
        }
        boolean combo = ctl instanceof WebPlayerController w && w.seat() != null && w.seat().combos().active();
        InputPayMana input = Payment.input(ctl);
        List<String> helpers = help(ctl, me);
        if (input == null || input.isPaid() || Payment.input(ctl) != input) {
            return;   // the creatures or artifacts paid it all
        }
        Plan full = combo ? null : planFull(ctl, me, input);
        List<Tap> now = new ArrayList<>();
        List<Tap> later = new ArrayList<>();
        List<ConvUse> convs = full == null ? List.of() : full.convs();
        if (full != null) {
            for (Tap t : full.taps()) {
                (painful(t) ? later : now).add(t);
            }
        }
        if (now.isEmpty()) {
            run(ctl, me, fallback);
            return;
        }
        Game g = me.getGame();
        List<Card> tapped = new ArrayList<>();
        FLOATING.add(input);
        g.getAction().invoke(() -> {   // on the game thread, like tapping for mana (tapForMana)
            try {
                List<Mana> generic = new ArrayList<>();   // the generic taps' mana: what a Signet's {1} is paid with
                for (Tap t : now) {
                    if (floatMana(g, me, t)) {
                        tapped.add(t.source().card());
                        if (t.color() == 0) {
                            generic.addAll(t.ability().getManaPart().getLastManaProduced());
                        }
                    }
                }
                // Then the Signets and filter lands, paid from that floating mana (each undoes before its feeder).
                for (ConvUse u : convs) {
                    if (floatConverter(g, me, u, generic)) {
                        tapped.add(u.conv().card());
                    }
                }
                if (tapped.size() < now.size() + convs.size()) {
                    Logger.warn("Auto-pay floated {} of {} taps", tapped.size(), now.size() + convs.size());
                }
                if (!tapped.isEmpty()) {
                    HELD.put(input, new Held(tapped, later, List.copyOf(helpers)));
                }
            } finally {
                FLOATING.remove(input);
                refresh(ctl);
            }
        });
    }

    /** Second press: spend the floating mana, tap what was left for now (pain lands), and finish. Forge's UI thread. */
    public static void confirm(IGameController ctl, Player me, Runnable fallback) {
        InputPayMana input = Payment.input(ctl);
        Held h = input == null ? null : HELD.remove(input);
        if (h == null) {
            return;
        }
        Payment.payPool(ctl, me, "all");
        if (input.isPaid() || Payment.input(ctl) != input) {
            return;
        }
        SpellAbility paidFor = me.getPaidForSA();
        ManaCostBeingPaid cost = paidFor == null ? null : paidFor.getManaCostBeingPaid();
        if (cost == null || cost.isPaid()) {
            return;
        }
        List<Tap> rest = h.later();
        Thread t = new Thread(() -> execute(input, me, cost, rest, fallback), "auto-pay");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Undo: untaps the auto-paid sources and takes their mana back; the payment is as it was. Returns once they're
     * untapped (false: there was nothing to undo). Forge's UI thread.
     */
    public static boolean undo(IGameController ctl, Player me) {
        InputPayMana input = Payment.input(ctl);
        Held h = input == null ? null : HELD.remove(input);
        if (h == null) {
            return false;
        }
        if (ctl instanceof WebPlayerController w) {
            w.convoke().undoAuto(me);   // the creatures or artifacts it tapped to help pay
        }
        Game g = me.getGame();
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        g.getAction().invoke(() -> {
            try {
                for (int i = h.tapped().size() - 1; i >= 0; i--) {
                    if (!ManaUndo.untap(g, me, h.tapped().get(i))) {
                        Logger.warn("Couldn't untap {} after auto-pay", h.tapped().get(i));
                    }
                }
            } finally {
                done.countDown();   // before refreshing: whoever waits may be on the thread a refresh needs
                refresh(ctl);
            }
        });
        try {
            done.await(5, java.util.concurrent.TimeUnit.SECONDS);   // a click right after acts on the untapped lands
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return true;
    }

    /**
     * Clicking one of the auto-paid sources: untaps just that one and takes its mana back, keeping the rest floating, so
     * you can pay that part another way (tap a different land). True if {@code card} was one of them. Forge's UI thread.
     */
    public static boolean release(IGameController ctl, Player me, Card card) {
        InputPayMana input = Payment.input(ctl);
        Held h = input == null ? null : HELD.get(input);
        if (h == null || card == null || !h.tapped().contains(card)) {
            return false;
        }
        Game g = me.getGame();
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        g.getAction().invoke(() -> {
            try {
                if (ManaUndo.untap(g, me, card)) {
                    List<Card> rest = new ArrayList<>(h.tapped());
                    rest.remove(card);
                    if (rest.isEmpty() && h.helpers().isEmpty()) {
                        HELD.remove(input);   // nothing auto-paid is left: back to Auto-pay
                    } else {
                        HELD.put(input, new Held(rest, h.later(), h.helpers()));
                    }
                } else {
                    Logger.warn("Couldn't untap {} after auto-pay", card);
                }
            } finally {
                done.countDown();
                refresh(ctl);
            }
        });
        try {
            done.await(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return true;
    }

    private static void refresh(IGameController ctl) {
        if (ctl instanceof WebPlayerController w && w.seat() != null) {
            w.seat().refresh();
            w.seat().repromptPayment();   // Confirm / Undo auto-pay, or back to Auto-pay
        }
    }

    /** Would this tap deal damage? */
    private static boolean painful(Tap t) {
        return t.source().painful().contains(t.color() == 0 ? (byte) ManaAtom.COLORLESS : t.color());
    }

    /** Taps for this mana, leaving it in the pool (not paying anything yet). Game thread. */
    private static boolean floatMana(Game g, Player me, Tap t) {
        SpellAbility sa = t.ability();
        Card c = t.source().card();
        if (c.isTapped() || !(clean(sa, c) || colorlessRock(sa, c))) {
            return false;
        }
        sa.setActivatingPlayer(me);
        AbilityManaPart mp = sa.getManaPart();
        if (mp.isComboMana() || mp.isAnyMana()) {
            byte color = t.color();
            if (color == 0) {   // generic: any color it makes
                for (byte col : COLORS) {
                    if (sa.canProduce(MagicColor.toShortString(col))) {
                        color = col;
                        break;
                    }
                }
            }
            if (color == 0) {
                return false;
            }
            mp.setExpressChoice(MagicColor.toShortString(color));
        }
        for (CostPart part : sa.getPayCosts().getCostParts()) {
            part.payAsDecided(me, null, sa, false);
        }
        g.getStack().add(sa); // a mana ability resolves right away
        g.getAction().checkStaticAbilities();
        return true;
    }

    /**
     * Activates a Signet or filter land, paying its one mana from the pool (for {1}, one of {@code generic}, the generic
     * taps' mana) and leaving what it makes floating. Its paid mana goes back to the pool if it's undone. Game thread.
     */
    private static boolean floatConverter(Game g, Player me, ConvUse u, List<Mana> generic) {
        SpellAbility sa = u.conv().ability();
        Card c = u.conv().card();
        if (c.isTapped()) {
            return false;
        }
        forge.game.cost.CostPartMana manaPart = null;
        for (CostPart part : sa.getPayCosts().getCostParts()) {
            if (part instanceof forge.game.cost.CostPartMana m) {
                manaPart = m;
            }
        }
        if (manaPart == null) {
            return false;
        }
        List<Mana> floating = new ArrayList<>();
        me.getManaPool().forEach(floating::add);
        Mana pay = null;
        if (u.input() == 0) {
            pay = generic.stream().filter(floating::contains).findFirst().orElse(null);
        } else {
            for (Mana m : floating) {
                if (m.getColor() == u.input()) {
                    pay = m;
                    break;
                }
            }
        }
        if (pay == null) {
            return false;
        }
        sa.setActivatingPlayer(me);
        ManaCostBeingPaid cost = new ManaCostBeingPaid(manaPart.getMana());
        if (!me.getManaPool().tryPayCostWithMana(sa, cost, pay, false)) {
            return false;
        }
        generic.remove(pay);
        sa.getPayingMana().add(pay);
        AbilityManaPart mp = sa.getManaPart();
        if (mp.isComboMana()) {
            mp.setExpressChoice(MagicColor.toShortString(u.output()[0]) + " " + MagicColor.toShortString(u.output()[1]));
        }
        for (CostPart part : sa.getPayCosts().getCostParts()) {
            if (part instanceof CostTap) {
                part.payAsDecided(me, null, sa, false);
            }
        }
        g.getStack().add(sa); // a mana ability resolves right away
        g.getAction().checkStaticAbilities();
        return true;
    }

    /** The plan for the Auto-pay button: {@link #plan(IGameController, Player, InputPayMana)} with Signets and filter lands too. */
    private static Plan planFull(IGameController ctl, Player me, InputPayMana input) {
        SpellAbility paidFor = me == null ? null : me.getPaidForSA();
        ManaCostBeingPaid cost = paidFor == null ? null : paidFor.getManaCostBeingPaid();
        try {
            if (input != null && cost != null && me.getManaPool().isEmpty() && !paidFor.tracksManaSpent()) {
                UseLater later = ctl instanceof WebPlayerController w ? w.later() : null;
                return plan(sources(me, paidFor, later), converters(me, paidFor, later), shards(cost), keep(me, paidFor, later));
            }
        } catch (RuntimeException e) {
            Logger.debug(e, "Couldn't plan the payment");
        }
        return null;
    }

    private static List<Tap> plan(IGameController ctl, Player me, InputPayMana input) {
        SpellAbility paidFor = me == null ? null : me.getPaidForSA();
        ManaCostBeingPaid cost = paidFor == null ? null : paidFor.getManaCostBeingPaid();
        try {
            if (input != null && cost != null && me.getManaPool().isEmpty() && !paidFor.tracksManaSpent()) {
                UseLater later = ctl instanceof WebPlayerController w ? w.later() : null;
                return plan(sources(me, paidFor, later), shards(cost), keep(me, paidFor, later));
            }
        } catch (RuntimeException e) {
            Logger.debug(e, "Couldn't plan the payment");
        }
        return null;
    }

    private static final byte[] COLORS = {MagicColor.WHITE, MagicColor.BLUE, MagicColor.BLACK, MagicColor.RED, MagicColor.GREEN};

    /** Pays what {@code me} is paying now; {@code fallback} is Forge's auto-pay. Call on Forge's UI thread. */
    public static void run(IGameController ctl, Player me, Runnable fallback) {
        help(ctl, me);
        InputPayMana input = Payment.input(ctl);
        if (input == null) {
            return;   // the creatures or artifacts paid it all
        }
        List<Tap> plan = plan(ctl, me, input);
        ManaCostBeingPaid cost = plan == null ? null : me.getPaidForSA().getManaCostBeingPaid();
        if (plan == null) {
            fallback.run();
            return;
        }
        List<Tap> taps = plan;
        Thread t = new Thread(() -> execute(input, me, cost, taps, fallback), "auto-pay");
        t.setDaemon(true);
        t.start();
    }

    /** What's left to pay, as single shards (W, U, B, R, G and generic), or null if it has others. */
    /**
     * Convoke, improvise: when your mana sources can't pay the rest, taps creatures or artifacts to help
     * ({@link Convoke#autoHelp}) and finishes the payment if they paid it all. Their names. Forge's UI thread.
     */
    private static List<String> help(IGameController ctl, Player me) {
        List<String> names = new ArrayList<>();
        InputPayMana input = Payment.input(ctl);
        if (!(ctl instanceof WebPlayerController w) || input == null || w.convoke().word(me) == null) {
            return names;
        }
        java.util.Set<Integer> before = new java.util.HashSet<>(w.convoke().paid(me).keySet());
        if (w.convoke().autoHelp(w, cost -> sourcesCanPay(ctl, me, cost)) == 0) {
            return names;
        }
        for (Integer id : w.convoke().paid(me).keySet()) {
            Card c = before.contains(id) ? null : me.getGame().findById(id);
            if (c != null) {
                names.add(c.getName());
            }
        }
        input.showMessage();   // paid in full: Forge finishes the payment
        return names;
    }

    /** Can your untapped mana sources pay {@code cost} by themselves? */
    static boolean sourcesCanPay(IGameController ctl, Player me, ManaCostBeingPaid cost) {
        if (cost.isPaid()) {
            return true;
        }
        try {
            Map<Byte, Integer> need = shards(cost);
            UseLater later = ctl instanceof WebPlayerController w ? w.later() : null;
            return need != null && plan(sources(me, me.getPaidForSA(), later), need) != null;
        } catch (RuntimeException e) {
            Logger.debug(e, "Couldn't plan the payment");
            return false;
        }
    }

    static Map<Byte, Integer> shards(ManaCostBeingPaid cost) {
        Map<Byte, Integer> need = new LinkedHashMap<>();
        for (ManaCostShard s : cost.getDistinctShards()) {
            int n = cost.getUnpaidShards(s);
            byte key = switch (s) {
                case WHITE -> MagicColor.WHITE;
                case BLUE -> MagicColor.BLUE;
                case BLACK -> MagicColor.BLACK;
                case RED -> MagicColor.RED;
                case GREEN -> MagicColor.GREEN;
                case GENERIC -> 0;
                default -> -1;
            };
            if (key == -1) {
                return null; // hybrid, Phyrexian, colorless-only, snow, X: Forge's auto-pay
            }
            need.merge(key, n, Integer::sum);
        }
        return need;
    }

    /** Your untapped permanents that tap for exactly one mana (or several {C}) with no other cost or effect. */
    static List<Source> sources(Player me, SpellAbility paidFor) {
        return sources(me, paidFor, null);
    }

    /** {@code later}: what's waiting to be used later, whose own cards are tapped last (null: none). */
    static List<Source> sources(Player me, SpellAbility paidFor, UseLater later) {
        Set<Integer> waiting = later == null ? Set.of() : later.waitingCards();
        List<Source> out = new ArrayList<>();
        for (Card c : me.getCardsIn(ZoneType.Battlefield)) {
            if (c.isTapped() || c.isPhasedOut()) {
                continue;
            }
            Map<Byte, SpellAbility> byColor = new HashMap<>();
            Set<Byte> painful = new HashSet<>();
            boolean anyColor = false;
            List<SpellAbility> abilities = InputPayMana.getAllManaAbilities(c, me);
            for (boolean pain : new boolean[] {false, true}) { // painless abilities first
                for (SpellAbility ma : abilities) {
                    if (pain ? !painful(ma, c) : !clean(ma, c)) {
                        continue;
                    }
                    AbilityManaPart mp = ma.getManaPart();
                    for (byte color : COLORS) {
                        if (ma.canProduce(MagicColor.toShortString(color)) && ma.isManaAbilityFor(paidFor, color)
                                && byColor.putIfAbsent(color, ma) == null) {
                            anyColor |= mp.isAnyMana();
                            if (pain) {
                                painful.add(color);
                            }
                        }
                    }
                    if (ma.canProduce("C") && ma.isManaAbilityFor(paidFor, (byte) ManaAtom.COLORLESS)
                            && byColor.putIfAbsent((byte) ManaAtom.COLORLESS, ma) == null && pain) {
                        painful.add((byte) ManaAtom.COLORLESS);
                    }
                }
            }
            int amount = 1;
            if (byColor.isEmpty()) {   // a rock that taps for more than one {C} (Sol Ring, Thran Dynamo)
                for (SpellAbility ma : abilities) {
                    if (colorlessRock(ma, c) && ma.isManaAbilityFor(paidFor, (byte) ManaAtom.COLORLESS)) {
                        byColor.put((byte) ManaAtom.COLORLESS, ma);
                        amount = ma.amountOfManaGenerated(true);
                        break;
                    }
                }
            }
            if (byColor.isEmpty()) {
                continue;
            }
            // every color it could make, its other mana abilities too (a filter land's {W/U}: add {W}{U})
            int colors = 0;
            for (byte color : COLORS) {
                if (byColor.containsKey(color) || InputPayMana.getAllManaAbilities(c, me).stream()
                        .anyMatch(ma -> ma.canProduce(MagicColor.toShortString(color)))) {
                    colors++;
                }
            }
            boolean otherAbilities = c.getSpellAbilities().stream().anyMatch(sa -> !sa.isManaAbility() && sa.isActivatedAbility());
            int penalty = 1 + 2 * colors + (c.isCreature() ? 20 : 0) + (otherAbilities ? 3 : 0) + (anyColor ? 1 : 0)
                    + (waiting.contains(c.getId()) ? 30 : 0);
            out.add(new Source(c, byColor, penalty, anyColor, painful, amount));
        }
        out.sort(Comparator.comparingInt(Source::penalty).thenComparingInt(s -> s.card().getId()));
        return out;
    }

    /** Your untapped Signets and filter lands ({@link Converter}) that can help pay for {@code paidFor}. */
    static List<Converter> converters(Player me, SpellAbility paidFor, UseLater later) {
        Set<Integer> waiting = later == null ? Set.of() : later.waitingCards();
        List<Converter> out = new ArrayList<>();
        for (Card c : me.getCardsIn(ZoneType.Battlefield)) {
            if (c.isTapped() || c.isPhasedOut() || (c.isCreature() && c.isSick())) {
                continue;
            }
            for (SpellAbility ma : InputPayMana.getAllManaAbilities(c, me)) {
                Converter conv = converter(ma, c, paidFor, CONVERTER + (c.isCreature() ? 20 : 0) + (waiting.contains(c.getId()) ? 30 : 0));
                if (conv != null) {
                    out.add(conv);
                    break;
                }
            }
        }
        out.sort(Comparator.comparingInt(Converter::penalty).thenComparingInt(v -> v.card().getId()));
        return out;
    }

    /** {@code ma} as a converter: {T} and one mana, nothing else happens, and it makes exactly two mana. Else null. */
    private static Converter converter(SpellAbility ma, Card c, SpellAbility paidFor, int penalty) {
        AbilityManaPart mp = ma.getManaPart();
        if (mp == null || ma.getSubAbility() != null || mp.isAnyMana() || mp.isSpecialMana() || ma.amountOfManaGenerated(true) != 2) {
            return null;
        }
        boolean tap = false;
        forge.card.mana.ManaCost cost = null;
        for (CostPart p : ma.getPayCosts().getCostParts()) {
            if (p instanceof CostTap) {
                tap = true;
            } else if (p instanceof forge.game.cost.CostPartMana m && cost == null) {
                cost = m.getMana();
            } else {
                return null;
            }
        }
        if (!tap || cost == null || cost.getCMC() != 1 || cost.countX() > 0) {
            return null;
        }
        Set<Byte> input = new HashSet<>();
        if (cost.getGenericCost() != 1) {
            for (ManaCostShard s : cost) {
                if (s.isPhyrexian() || s.isSnow() || s.isOr2Generic() || s.isColorless()) {
                    return null;
                }
                for (byte color : COLORS) {
                    if ((s.getColorMask() & color) != 0) {
                        input.add(color);
                    }
                }
            }
            if (input.isEmpty()) {
                return null;
            }
        }
        // What it makes: "W U" (a Signet), or "Combo W U" with two to choose (a filter land).
        List<byte[]> outputs = new ArrayList<>();
        List<Byte> made = new ArrayList<>();
        String produced = mp.isComboMana() ? mp.getComboColors(ma) : mp.mana(ma);
        for (String s : produced.trim().split(" ")) {
            byte b = "C".equals(s) ? (byte) ManaAtom.COLORLESS : MagicColor.fromName(s);
            if (b == 0) {
                return null;
            }
            made.add(b);
        }
        if (mp.isComboMana()) {
            for (int i = 0; i < made.size(); i++) {
                for (int j = i; j < made.size(); j++) {
                    outputs.add(new byte[] {made.get(i), made.get(j)});
                }
            }
        } else if (made.size() == 2) {
            outputs.add(new byte[] {made.get(0), made.get(1)});
        } else if (made.size() == 1) {
            outputs.add(new byte[] {made.get(0), made.get(0)});
        } else {
            return null;
        }
        for (byte[] o : outputs) {
            for (byte b : o) {
                if (!ma.isManaAbilityFor(paidFor, b)) {
                    return null;
                }
            }
        }
        return new Converter(c, ma, input, outputs, penalty);
    }

    /** Only {T}, one mana, nothing else happens, and the source can tap now. */
    private static boolean clean(SpellAbility ma, Card c) {
        return ma.getSubAbility() == null && tapsForOne(ma, c);
    }

    /** Like {@link #clean}, except it also deals you 1 damage (pain lands, talismans). */
    private static boolean painful(SpellAbility ma, Card c) {
        SpellAbility sub = ma.getSubAbility();
        return sub != null && sub.getApi() == ApiType.DealDamage && sub.getSubAbility() == null
                && "You".equals(sub.getParam("Defined")) && "1".equals(sub.getParam("NumDmg")) && tapsForOne(ma, c);
    }

    /** Only {T}, nothing else happens, and it makes two or more {C} and nothing else. */
    private static boolean colorlessRock(SpellAbility ma, Card c) {
        AbilityManaPart mp = ma.getManaPart();
        return ma.getSubAbility() == null && mp != null && "C".equals(mp.getOrigProduced()) && !mp.isComboMana()
                && !mp.isAnyMana() && ma.amountOfManaGenerated(true) > 1 && onlyTaps(ma, c);
    }

    private static boolean tapsForOne(SpellAbility ma, Card c) {
        return ma.amountOfManaGenerated(true) == 1 && ma.getManaPart() != null && onlyTaps(ma, c);
    }

    private static boolean onlyTaps(SpellAbility ma, Card c) {
        boolean tap = false;
        for (CostPart p : ma.getPayCosts().getCostParts()) {
            if (!(p instanceof CostTap)) {
                return false;
            }
            tap = true;
        }
        return tap && !(c.isCreature() && c.isSick());
    }

    /** A spell in your hand, by what it costs: colored shards (color -> count) and generic. */
    record HandSpell(Map<Byte, Integer> colored, int generic) {
    }

    /**
     * What it's worth (in source penalties) to leave one more spell in hand castable: more than a
     * dual land over a basic, less than tapping a creature.
     */
    static final int KEEP_CASTABLE = 6;

    /** The spells in {@code me}'s hand with plain costs (no hybrid, Phyrexian or X), not the one being paid for. */
    static List<HandSpell> hand(Player me, SpellAbility paidFor) {
        List<HandSpell> out = new ArrayList<>();
        Card paying = paidFor == null ? null : paidFor.getHostCard();
        for (Card c : me.getCardsIn(ZoneType.Hand)) {
            if (c == paying || c.isLand()) {
                continue;
            }
            HandSpell spell = spell(c.getManaCost());
            if (spell != null) {
                out.add(spell);
            }
        }
        return out;
    }

    /** What to keep mana for: your hand, and the abilities you've put off until later. */
    static List<HandSpell> keep(Player me, SpellAbility paidFor, UseLater later) {
        List<HandSpell> out = new ArrayList<>(hand(me, paidFor));
        if (later != null) {
            for (SpellAbility sa : later.waiting(me.getGame(), me)) {
                HandSpell cost = sa.getPayCosts() == null ? null : spell(sa.getPayCosts().getTotalMana());
                if (cost != null && sa.getHostCard() != paidFor.getHostCard()) {
                    out.add(cost);
                }
            }
        }
        return out;
    }

    /** A plain mana cost (no hybrid, Phyrexian, X or {C}); else null. */
    private static HandSpell spell(forge.card.mana.ManaCost mc) {
        if (mc == null || mc.isNoCost() || mc.hasHybrid() || mc.hasPhyrexian() || mc.countX() > 0) {
            return null;
        }
        Map<Byte, Integer> colored = new LinkedHashMap<>();
        for (byte color : COLORS) {
            ManaCostShard shard = switch (color) {
                case MagicColor.WHITE -> ManaCostShard.WHITE;
                case MagicColor.BLUE -> ManaCostShard.BLUE;
                case MagicColor.BLACK -> ManaCostShard.BLACK;
                case MagicColor.RED -> ManaCostShard.RED;
                default -> ManaCostShard.GREEN;
            };
            int n = mc.getShardCount(shard);
            if (n > 0) {
                colored.put(color, n);
            }
        }
        if (mc.getShardCount(ManaCostShard.COLORLESS) > 0) {
            return null;   // {C}: rare, leave it out
        }
        return new HandSpell(colored, mc.getGenericCost());
    }

    /**
     * Could these sources (the ones not {@code used}), with {@code extras} (untapped Signets and filter lands, each
     * counted as one more mana of the colors it makes), pay for this spell?
     */
    static boolean canPay(List<Source> sources, boolean[] used, List<Source> extras, HandSpell spell) {
        if (extras.isEmpty()) {
            return canPay(sources, used, spell);
        }
        List<Source> all = new ArrayList<>(sources);
        all.addAll(extras);
        return canPay(all, java.util.Arrays.copyOf(used, all.size()), spell);
    }

    /** Could these sources (the ones not {@code used}) pay for this spell? */
    static boolean canPay(List<Source> sources, boolean[] used, HandSpell spell) {
        List<Byte> colored = new ArrayList<>();
        spell.colored().forEach((col, n) -> {
            for (int i = 0; i < n; i++) {
                colored.add(col);
            }
        });
        int free = 0;
        for (int k = 0; k < used.length; k++) {
            free += used[k] ? 0 : sources.get(k).amount();
        }
        if (colored.size() + spell.generic() > free) {
            return false;
        }
        return match(sources, used.clone(), colored, 0);
    }

    private static boolean match(List<Source> sources, boolean[] used, List<Byte> colored, int i) {
        if (i == colored.size()) {
            return true;
        }
        for (int k = 0; k < sources.size(); k++) {
            if (!used[k] && sources.get(k).byColor().containsKey(colored.get(i))) {
                used[k] = true;
                if (match(sources, used, colored, i + 1)) {
                    return true;
                }
                used[k] = false;
            }
        }
        return false;
    }

    static List<Tap> plan(List<Source> sources, Map<Byte, Integer> need) {
        return plan(sources, need, List.of());
    }

    /** In the plan that may take damage: a spell left castable outweighs any damage and source penalties. */
    private static final int LOST_SPELL_WITH_PAIN = 100_000;
    private static final int PAIN = 1_000;

    /**
     * The best painless plan; but when one that takes damage leaves more spells in {@code hand}
     * castable (or it's the only way to pay), the one of those that takes the least damage.
     */
    static List<Tap> plan(List<Source> sources, Map<Byte, Integer> need, List<HandSpell> hand) {
        return plan(sources, need, hand, List.of());
    }

    /** {@code extras}: as in {@link #canPay(List, boolean[], List, HandSpell)}. */
    private static List<Tap> plan(List<Source> sources, Map<Byte, Integer> need, List<HandSpell> hand, List<Source> extras) {
        List<Tap> painless = plan(sources, need, hand, extras, false);
        List<Tap> pain = plan(sources, need, hand, extras, true);
        if (pain == null || damage(pain) == 0) {
            return painless;
        }
        if (painless == null || lost(sources, pain, hand, extras) < lost(sources, painless, hand, extras)) {
            return pain;
        }
        return painless;
    }

    /**
     * The best plan using Signets and filter lands too: each set of them (up to {@link #MAX_CONVERTERS}) makes what it
     * can of the cost, plain sources pay the rest and feed them, and the plans compare by spells in {@code hand} left
     * uncastable (an untapped converter counts toward casting them), then damage, then cost. A converter is only used
     * when both its mana go to this payment, and never fed by a painful tap.
     */
    static Plan plan(List<Source> sources, List<Converter> convs, Map<Byte, Integer> need, List<HandSpell> hand) {
        List<Converter> cands = convs.subList(0, Math.min(convs.size(), MAX_CONVERTERS));
        List<Tap> base = plan(sources, need, hand, extras(cands, List.of()));
        Plan best = base == null ? null : new Plan(base, List.of());
        long bestScore = base == null ? Long.MAX_VALUE : score(sources, base, need, hand, extras(cands, List.of()), 0);
        if (need == null) {
            return best;
        }
        for (int mask = 1; mask < (1 << cands.size()); mask++) {
            List<Converter> use = new ArrayList<>();
            for (int i = 0; i < cands.size(); i++) {
                if ((mask & (1 << i)) != 0) {
                    use.add(cands.get(i));
                }
            }
            Map<Byte, Integer> left = new LinkedHashMap<>(need);
            List<byte[]> outs = new ArrayList<>();
            for (Converter v : use) {
                byte[] o = bestOutput(v, left);
                if (o == null) {
                    break;
                }
                outs.add(o);
            }
            if (outs.size() < use.size()) {
                continue;   // some of the mana would go to waste
            }
            Set<Card> used = new HashSet<>();
            int penalties = 0;
            for (Converter v : use) {
                used.add(v.card());
                penalties += v.penalty();
            }
            List<Source> plain = sources.stream().filter(s -> !used.contains(s.card())).toList();
            List<Source> extras = extras(cands, use);
            for (byte[] inputs : inputChoices(use)) {
                Map<Byte, Integer> need2 = new LinkedHashMap<>(left);
                for (byte b : inputs) {
                    need2.merge(b, 1, Integer::sum);
                }
                need2.values().removeIf(n -> n <= 0);
                List<Tap> taps = need2.isEmpty() ? null : plan(plain, need2, hand, extras, false);
                if (taps == null) {
                    continue;
                }
                long sc = score(plain, taps, need2, hand, extras, penalties);
                if (sc < bestScore) {
                    bestScore = sc;
                    List<ConvUse> cu = new ArrayList<>();
                    for (int i = 0; i < use.size(); i++) {
                        cu.add(new ConvUse(use.get(i), inputs[i], outs.get(i)));
                    }
                    best = new Plan(taps, cu);
                }
            }
        }
        return best;
    }

    /**
     * The pair {@code v} makes that this payment uses best (colors it still needs first, then generic), taken off
     * {@code left}; null if every pair would leave some of its mana unused.
     */
    private static byte[] bestOutput(Converter v, Map<Byte, Integer> left) {
        byte[] best = null;
        int bestColored = -1;
        for (byte[] o : v.outputs()) {
            Map<Byte, Integer> t = new HashMap<>(left);
            int colored = 0;
            boolean fits = true;
            for (byte b : o) {
                if (t.getOrDefault(b, 0) > 0) {
                    t.merge(b, -1, Integer::sum);
                    colored++;
                } else if (t.getOrDefault((byte) 0, 0) > 0) {
                    t.merge((byte) 0, -1, Integer::sum);
                } else {
                    fits = false;
                }
            }
            if (fits && colored > bestColored) {
                best = o;
                bestColored = colored;
            }
        }
        if (best != null) {
            for (byte b : best) {
                left.merge(left.getOrDefault(b, 0) > 0 ? b : (byte) 0, -1, Integer::sum);
            }
        }
        return best;
    }

    /** Every way to pay these converters' costs: one color each from its input (0 for generic). */
    private static List<byte[]> inputChoices(List<Converter> use) {
        List<byte[]> out = new ArrayList<>();
        out.add(new byte[use.size()]);
        for (int i = 0; i < use.size(); i++) {
            Set<Byte> in = use.get(i).input();
            if (in.isEmpty()) {
                continue;
            }
            List<byte[]> next = new ArrayList<>();
            for (byte[] o : out) {
                for (byte b : in) {
                    byte[] c = o.clone();
                    c[i] = b;
                    next.add(c);
                }
            }
            out = next;
        }
        return out;
    }

    /** The converters in {@code all} not in {@code use}, each as a one-mana source of its colors (for {@link #canPay}). */
    private static List<Source> extras(List<Converter> all, List<Converter> use) {
        List<Source> out = new ArrayList<>();
        for (Converter v : all) {
            if (use.contains(v)) {
                continue;
            }
            Map<Byte, SpellAbility> byColor = new HashMap<>();
            for (byte[] o : v.outputs()) {
                for (byte b : o) {
                    byColor.put(b, v.ability());
                }
            }
            out.add(new Source(v.card(), byColor, v.penalty(), false));
        }
        return out;
    }

    /** How a plan compares: spells left uncastable, then damage, then what its taps cost (as {@link Search} counts it). */
    private static long score(List<Source> sources, List<Tap> taps, Map<Byte, Integer> need, List<HandSpell> hand, List<Source> extras, int convPenalties) {
        Map<Byte, Integer> demand = demand(hand);
        long cost = (long) convPenalties * SCALE;
        int made = 0;
        for (Tap t : taps) {
            cost += (long) t.source().penalty() * SCALE + demand(t.source(), demand);
            made += t.source().amount();
        }
        int needed = need.values().stream().mapToInt(Integer::intValue).sum();
        cost += (long) WASTED * SCALE * Math.max(0, made - needed);
        return lost(sources, taps, hand, extras) * 1_000_000_000L + damage(taps) * 1_000_000L + cost;
    }

    /** Damage these taps deal you. */
    static int damage(List<Tap> taps) {
        int n = 0;
        for (Tap t : taps) {
            n += t.source().painful().contains(t.color() == 0 ? (byte) ManaAtom.COLORLESS : t.color()) ? 1 : 0;
        }
        return n;
    }

    /** How many spells in {@code hand} what's left untapped after {@code taps} couldn't pay for. */
    static int lost(List<Source> sources, List<Tap> taps, List<HandSpell> hand) {
        return lost(sources, taps, hand, List.of());
    }

    private static int lost(List<Source> sources, List<Tap> taps, List<HandSpell> hand, List<Source> extras) {
        boolean[] used = new boolean[sources.size()];
        for (Tap t : taps) {
            used[sources.indexOf(t.source())] = true;
        }
        int n = 0;
        for (HandSpell h : hand) {
            n += canPay(sources, used, extras, h) ? 0 : 1;
        }
        return n;
    }

    /** The colored pips of the spells in {@code hand}, by color. */
    static Map<Byte, Integer> demand(List<HandSpell> hand) {
        Map<Byte, Integer> out = new HashMap<>();
        for (HandSpell h : hand) {
            h.colored().forEach((col, n) -> out.merge(col, n, Integer::sum));
        }
        return out;
    }

    /**
     * A tiebreak between sources that cost the same (two Plains and two Swamps for {2}): the pips in your hand of the
     * colors this source makes, so the colors your spells want stay untapped. Under {@link #SCALE}, so it never
     * outweighs a real difference.
     */
    static int demand(Source src, Map<Byte, Integer> demand) {
        int n = 0;
        for (byte col : src.byColor().keySet()) {
            if (!src.painful().contains(col)) {
                n += demand.getOrDefault(col, 0);
            }
        }
        return Math.min(SCALE - 1, n);
    }

    /** {@link Search} costs are source penalties times this, plus the {@link #demand(Source, Map)} tiebreak. */
    static final int SCALE = 10;

    /**
     * The cheapest taps that pay {@code need} (color -> count, 0 = generic), or null. The cost of a
     * plan is its sources' penalties, plus {@link #KEEP_CASTABLE} for each spell in {@code hand}
     * the sources left untapped couldn't pay for. Colored shards are assigned by search (fewest
     * candidates first), then generic. Any-color sources only pay colored shards (for generic Forge
     * would ask which color).
     */
    private static List<Tap> plan(List<Source> sources, Map<Byte, Integer> need, List<HandSpell> hand, List<Source> extras, boolean allowPain) {
        if (need == null || need.isEmpty()) {
            return null;
        }
        List<Byte> colored = new ArrayList<>();
        int generic = 0;
        for (Map.Entry<Byte, Integer> e : need.entrySet()) {
            if (e.getKey() == 0) {
                generic += e.getValue();
            } else {
                for (int i = 0; i < e.getValue(); i++) {
                    colored.add(e.getKey());
                }
            }
        }
        if (colored.size() + generic > sources.stream().mapToInt(Source::amount).sum()) {
            return null;
        }
        colored.sort(Comparator.comparingLong(col -> sources.stream().filter(s -> s.byColor().containsKey(col)).count()));
        Search s = new Search(sources, colored, generic, hand, extras, allowPain);
        s.go(0, new boolean[sources.size()], new ArrayList<>(), 0);
        return s.best;
    }

    /**
     * Each mana a tap makes that this payment doesn't use (Sol Ring for a single {1}): a basic land pays it instead,
     * but Sol Ring still goes before a dual land or a talisman.
     */
    static final int WASTED = 3;

    private static final class Search {
        final List<Source> sources;
        final List<Byte> colored;
        final int generic;
        final List<HandSpell> hand;
        final List<Source> extras;
        final Map<Byte, Integer> demand;
        final boolean allowPain;
        final int lostSpell;
        List<Tap> best;
        int bestCost = Integer.MAX_VALUE;
        int nodes;

        Search(List<Source> sources, List<Byte> colored, int generic, List<HandSpell> hand, List<Source> extras, boolean allowPain) {
            this.sources = sources;
            this.colored = colored;
            this.generic = generic;
            this.hand = hand;
            this.extras = extras;
            this.demand = AutoPay.demand(hand);
            this.allowPain = allowPain;
            this.lostSpell = (allowPain ? LOST_SPELL_WITH_PAIN : KEEP_CASTABLE) * SCALE;
        }

        /** What tapping {@code src} for {@code color} (0: generic) costs, or -1 if this search can't. */
        int cost(Source src, byte color) {
            boolean pain = src.painful().contains(color == 0 ? (byte) ManaAtom.COLORLESS : color);
            if (pain && !allowPain) {
                return -1;
            }
            return (src.penalty() + (pain ? PAIN : 0)) * SCALE + AutoPay.demand(src, demand);
        }

        /** Generic: the cheapest sources left first, trying other sets too (each set once, in source order). */
        void generic(int from, int left, boolean[] used, List<Tap> taps, int cost) {
            if (++nodes > 50_000 || cost >= bestCost) {
                return;
            }
            if (left == 0) {
                int total = cost;
                for (HandSpell h : hand) {
                    if (!canPay(sources, used, extras, h)) {
                        total += lostSpell;
                    }
                }
                if (total < bestCost) {
                    bestCost = total;
                    best = new ArrayList<>(taps);
                }
                return;
            }
            for (int k = from; k < sources.size(); k++) {
                Source src = sources.get(k); // cheapest first
                if (used[k] || src.anyColor()) {
                    continue;
                }
                SpellAbility ab = genericAbility(src);
                int c = ab == null ? -1 : cost(src, (byte) 0);
                if (c < 0) {
                    continue;
                }
                int use = Math.min(src.amount(), left);
                used[k] = true;
                taps.add(new Tap(src, ab, (byte) 0));
                generic(k + 1, left - use, used, taps, cost + c + WASTED * SCALE * (src.amount() - use));
                taps.remove(taps.size() - 1);
                used[k] = false;
            }
        }

        void go(int i, boolean[] used, List<Tap> taps, int cost) {
            if (++nodes > 50_000 || cost >= bestCost) {
                return;
            }
            if (i == colored.size()) {
                generic(0, generic, used, taps, cost);
                return;
            }
            byte col = colored.get(i);
            for (int k = 0; k < sources.size(); k++) {
                Source src = sources.get(k);
                SpellAbility ab = src.byColor().get(col);
                int c = ab == null ? -1 : cost(src, col);
                if (used[k] || c < 0) {
                    continue;
                }
                used[k] = true;
                taps.add(new Tap(src, ab, col));
                go(i + 1, used, taps, cost + c);
                taps.remove(taps.size() - 1);
                used[k] = false;
            }
        }
    }

    /** The ability a generic tap uses: its {C} (painful or not), else a painless color; null if neither. */
    private static SpellAbility genericAbility(Source src) {
        SpellAbility c = src.byColor().get((byte) ManaAtom.COLORLESS);
        if (c != null) {
            return c;
        }
        for (Map.Entry<Byte, SpellAbility> e : src.byColor().entrySet()) {
            if (!src.painful().contains(e.getKey())) {
                return e.getValue();
            }
        }
        return null; // only painful colors: not used for generic
    }

    /**
     * Taps the plan through Forge's payment input, one at a time (each waits for the last to
     * finish). A colored tap goes when its color is the only one it could make that's still
     * needed, so Forge picks that color; generic taps go last. Anything unexpected: Forge's
     * auto-pay finishes the payment.
     */
    private static void execute(InputPayMana input, Player me, ManaCostBeingPaid cost, List<Tap> plan, Runnable fallback) {
        List<Tap> left = new ArrayList<>(plan);
        try {
            while (!left.isEmpty() && !input.isPaid() && !cost.isPaid()) {
                Tap next = null;
                byte needed = 0;
                for (byte color : COLORS) {
                    if (cost.needsColor(color, me.getManaPool())) {
                        needed |= color;
                    }
                }
                for (Tap t : left) {
                    if (t.color() != 0 && (makes(t) & needed) == t.color()) {
                        next = t;
                        break;
                    }
                }
                if (next == null && needed == 0) {
                    next = left.stream().filter(t -> t.color() == 0).findFirst().orElse(null);
                }
                if (next == null) {
                    break;
                }
                left.remove(next);
                Tap tap = next;
                boolean[] ok = {false};
                FThreads.invokeInEdtAndWait(() -> ok[0] = input.selectAbility(tap.ability()));
                if (!ok[0]) {
                    break;
                }
                long end = System.currentTimeMillis() + 5000;
                Thread.sleep(30);
                while (input.isActivatingManaAbility() && System.currentTimeMillis() < end) {
                    Thread.sleep(20);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            Logger.warn(e, "Auto-pay stopped");
        }
        if (!input.isPaid() && !cost.isPaid()) {
            FThreads.invokeInEdtLater(fallback); // Forge's auto-pay does the rest
        }
    }

    /** The colors this tap's ability could make (W U B R G mask). */
    private static byte makes(Tap t) {
        byte m = 0;
        for (byte color : COLORS) {
            if (t.ability().canProduce(MagicColor.toShortString(color))) {
                m |= color;
            }
        }
        return m;
    }
}
