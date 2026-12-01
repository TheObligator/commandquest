package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.game.CardTraitBase;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardTraitChanges;
import forge.game.card.CounterType;
import forge.game.card.ICardTraitChanges;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.keyword.KeywordsChange;
import forge.game.staticability.StaticAbility;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * What a permanent has gained in this game and isn't printed on it: keywords and abilities other
 * effects gave it (equipment, auras, anthems, "gains flying until end of turn"…). Forge keeps
 * these apart from the card's own (layer 6 changes, {@link Card#getChangedCardKeywords()} and
 * {@link Card#getChangedCardTraits()}), so this reads them from there and keeps the ones the card
 * still has.
 *
 * <p>Each entry: {@code text}, and for a keyword its {@code keyword} (Forge's name, "Flying") and
 * {@code reminder} (what it does); {@code source} is the card that gave it, when Forge knows.
 * Read it on the game thread, like the rest of the view.
 */
final class Gained {
    private Gained() {
    }

    /** The zones of a player in a view that can hold cards: hand (only the viewer's is sent with cards), graveyard, exile... */
    private static final String[] ZONES = {"battlefield", "hand", "graveyard", "exile", "command"};

    /**
     * Adds {@code keywords} ({@link #own}) and {@code gained} to each card of a view ({@link ViewJson#game}) whose face its viewer can see:
     * permanents, and cards elsewhere that gained something there (cycling in your hand, flashback in a graveyard).
     */
    static void annotate(Game g, ObjectNode view, ObjectMapper json) {
        if (g == null) {
            return;
        }
        Map<Long, Card> statics = null;
        for (JsonNode p : view.path("players")) {
            for (String zone : ZONES) {
                for (JsonNode c : p.path(zone)) {
                    if (c.path("hidden").asBoolean()) {
                        continue;   // a card you can't see keeps what it gained hidden too
                    }
                    Card card = g.findById(c.path("id").asInt());
                    if (card == null) {
                        continue;
                    }
                    ArrayNode own = own(card, zone, json);
                    if (!own.isEmpty()) {
                        ((ObjectNode) c).set("keywords", own);
                    }
                    if (card.getChangedCardKeywords().isEmpty() && card.getChangedCardTraits().isEmpty()) {
                        continue;
                    }
                    if (statics == null) {
                        statics = staticHosts(g);
                    }
                    ArrayNode list = of(card, statics, json);
                    if (!list.isEmpty()) {
                        ((ObjectNode) c).set("gained", list);
                    }
                }
            }
        }
    }

    /** Keywords that do something from a hand: cycling, ninjutsu, alternative and extra costs to cast it. */
    private static final Set<Keyword> FROM_HAND = java.util.EnumSet.of(
            Keyword.CYCLING, Keyword.TYPECYCLING, Keyword.NINJUTSU, Keyword.SNEAK, Keyword.FORETELL, Keyword.PLOT,
            Keyword.SUSPEND, Keyword.MADNESS, Keyword.MIRACLE, Keyword.EVOKE, Keyword.DASH, Keyword.BLITZ,
            Keyword.TRANSMUTE, Keyword.REINFORCE, Keyword.SPLICE, Keyword.EMERGE, Keyword.SURGE, Keyword.SPECTACLE,
            Keyword.PROWL, Keyword.MORPH, Keyword.MEGAMORPH, Keyword.DISGUISE, Keyword.BESTOW, Keyword.OVERLOAD,
            Keyword.WARP, Keyword.WEB_SLINGING, Keyword.IMPENDING, Keyword.MUTATE, Keyword.PROTOTYPE, Keyword.AWAKEN,
            Keyword.KICKER, Keyword.BUYBACK, Keyword.OFFSPRING, Keyword.SQUAD, Keyword.CASUALTY, Keyword.ENTWINE);
    /** Keywords that do something from a graveyard. */
    private static final Set<Keyword> FROM_GRAVEYARD = java.util.EnumSet.of(
            Keyword.FLASHBACK, Keyword.UNEARTH, Keyword.ESCAPE, Keyword.EMBALM, Keyword.ETERNALIZE, Keyword.DISTURB,
            Keyword.JUMP_START, Keyword.RETRACE, Keyword.AFTERMATH, Keyword.ENCORE, Keyword.SCAVENGE, Keyword.DREDGE,
            Keyword.HARMONIZE, Keyword.MAYHEM, Keyword.RECOVER);
    /** Keywords that do something from exile. */
    private static final Set<Keyword> FROM_EXILE = java.util.EnumSet.of(
            Keyword.FORETELL, Keyword.PLOT, Keyword.SUSPEND, Keyword.WARP);

    /**
     * Keywords that do nothing once the card is on the battlefield and that no card looks for there:
     * the ones above (they work from a hand, a graveyard or exile) and ones that only matter while
     * it's cast. Not flash, morph or unearth: some cards care about a permanent with those
     * ("creatures you control with flash", turning a creature with morph face down).
     */
    private static final Set<Keyword> NOT_ON_BATTLEFIELD = notOnBattlefield();

    private static Set<Keyword> notOnBattlefield() {
        Set<Keyword> s = java.util.EnumSet.noneOf(Keyword.class);
        s.addAll(FROM_HAND);
        s.addAll(FROM_GRAVEYARD);
        s.addAll(FROM_EXILE);
        s.addAll(java.util.EnumSet.of(Keyword.AFFINITY, Keyword.ASSIST, Keyword.BARGAIN, Keyword.CASCADE,
                Keyword.CONSPIRE, Keyword.CONVOKE, Keyword.DELVE, Keyword.DEMONSTRATE, Keyword.ESCALATE,
                Keyword.FREERUNNING, Keyword.FUSE, Keyword.GIFT, Keyword.GRAVESTORM, Keyword.IMPROVISE,
                Keyword.MULTIKICKER, Keyword.REPLICATE, Keyword.RIPPLE, Keyword.SPLIT_SECOND, Keyword.SPREE,
                Keyword.STORM, Keyword.TIERED));
        s.removeAll(java.util.EnumSet.of(Keyword.MORPH, Keyword.MEGAMORPH, Keyword.UNEARTH));
        return s;
    }

    /**
     * The card's own keywords worth marking where it is ({@code keywords}): on the battlefield the
     * ones that matter there (not cycling or flashback, see {@link #NOT_ON_BATTLEFIELD}); elsewhere
     * the ones that work from there (cycling in a hand, flashback in a graveyard).
     * Ones another effect gave it (and keyword counters) aren't here: they're in {@code gained} or
     * shown by the counter.
     */
    static ArrayNode own(Card card, String zone, ObjectMapper json) {
        ArrayNode out = json.createArrayNode();
        Set<Keyword> wanted = switch (zone) {
            case "battlefield" -> null;
            case "hand" -> FROM_HAND;
            case "graveyard" -> FROM_GRAVEYARD;
            case "exile" -> FROM_EXILE;
            default -> Set.of();
        };
        if (wanted != null && wanted.isEmpty()) {
            return out;
        }
        Set<KeywordInterface> changed = Collections.newSetFromMap(new IdentityHashMap<>());
        for (KeywordsChange kc : card.getChangedCardKeywords().values()) {
            if (kc.getKeywords() != null) {
                changed.addAll(kc.getKeywords());
            }
        }
        Set<String> seen = new LinkedHashSet<>();
        for (KeywordInterface ki : card.getUnhiddenKeywords(card.getCurrentState()).getValues()) {
            Keyword k = ki.getKeyword();
            if (changed.contains(ki) || k == Keyword.UNDEFINED || wanted != null && !wanted.contains(k)
                    || wanted == null && NOT_ON_BATTLEFIELD.contains(k)) {
                continue;
            }
            String title;
            String reminder;
            try {
                title = ki.getTitle();
                reminder = ki.getReminderText();
            } catch (RuntimeException e) {
                title = ki.getOriginal();
                reminder = null;
            }
            add(out, seen, card, title, k.toString(), reminder, null);
        }
        return out;
    }

    /** The card behind each static ability in the game, by the ability's id. */
    static Map<Long, Card> staticHosts(Game g) {
        Map<Long, Card> hosts = new java.util.HashMap<>();
        for (Card c : g.getCardsInGame()) {
            for (StaticAbility st : c.getStaticAbilities()) {
                hosts.put((long) st.getId(), c);
            }
        }
        return hosts;
    }

    static ArrayNode of(Card card, Map<Long, Card> statics, ObjectMapper json) {
        ArrayNode out = json.createArrayNode();
        Set<String> seen = new LinkedHashSet<>();

        // Keywords: the gained instances still in the card's keyword list (a keyword it already
        // had, or one another effect removed, isn't there).
        Set<KeywordInterface> has = Collections.newSetFromMap(new IdentityHashMap<>());
        has.addAll(card.getUnhiddenKeywords(card.getCurrentState()).getValues());
        // A keyword counter (a flying counter) gives its keyword through the card's own static
        // ability; the counter badge shows that, so it isn't listed as gained too.
        Set<String> counterKeywords = new java.util.HashSet<>();
        for (CounterType t : card.getCounters().elementSet()) {
            if (t.isKeywordCounter()) {
                counterKeywords.add(t.toString());
            }
        }
        for (var cell : card.getChangedCardKeywords().cellSet()) {
            KeywordsChange kc = cell.getValue();
            if (kc.getKeywords() == null) {
                continue;
            }
            for (KeywordInterface ki : kc.getKeywords()) {
                if (!has.contains(ki)) {
                    continue;
                }
                Card source = source(card, ki.getStatic(), cell.getColumnKey(), statics);
                if (source == card && counterKeywords.contains(ki.getOriginal())) {
                    continue;
                }
                if (ki.getKeyword() == Keyword.UNDEFINED) {
                    // Not a real keyword ("CARDNAME can't block."): show its words, unless it's an internal marker.
                    String t = ki.getOriginal();
                    if (t != null && !t.contains(":") && !t.isBlank()) {
                        add(out, seen, card, t, null, null, source);
                    }
                    continue;
                }
                String title;
                String reminder;
                try {
                    title = ki.getTitle();
                    reminder = ki.getReminderText();
                } catch (RuntimeException e) {
                    title = ki.getOriginal();
                    reminder = null;
                }
                add(out, seen, card, title, ki.getKeyword().toString(), reminder, source);
            }
        }

        // Other abilities: triggered, activated (mana too), static and replacement.
        Set<Object> present = Collections.newSetFromMap(new IdentityHashMap<>());
        card.getSpellAbilities().forEach(present::add);
        card.getTriggers().forEach(present::add);
        card.getStaticAbilities().forEach(present::add);
        card.getReplacementEffects().forEach(present::add);
        for (var cell : card.getChangedCardTraits().cellSet()) {
            ICardTraitChanges ch = cell.getValue();
            if (!(ch instanceof CardTraitChanges t)) {
                continue;
            }
            Card source = source(card, null, cell.getColumnKey(), statics);
            traits(out, seen, card, t.getTriggers(), present, source);
            traits(out, seen, card, t.getAbilities(), present, source);
            traits(out, seen, card, t.getStaticAbilities(), present, source);
            traits(out, seen, card, t.getReplacements(), present, source);
        }
        return out;
    }

    private static void traits(ArrayNode out, Set<String> seen, Card card, Collection<? extends CardTraitBase> list,
                               Set<Object> present, Card source) {
        if (list == null) {
            return;
        }
        for (CardTraitBase t : list) {
            if (t == null || !present.contains(t) || t.isSecondary() || t.getKeyword() != null) {
                continue;   // keyword parts are listed as their keyword
            }
            String text;
            try {
                text = t.toString();
            } catch (RuntimeException e) {
                continue;
            }
            if (text != null && !text.isBlank()) {
                add(out, seen, card, text, null, null, source);
            }
        }
    }

    private static void add(ArrayNode out, Set<String> seen, Card card, String text, String keyword, String reminder, Card source) {
        text = title(text.replace("CARDNAME", card.getName()).replace("NICKNAME", card.getName()).replace("\\r\\n", "\n").replace("\r\n", "\n").trim());
        if (text.isEmpty() || !seen.add(text)) {
            return;
        }
        ObjectNode o = out.addObject();
        o.put("text", text);
        if (keyword != null) {
            o.put("keyword", keyword);
        }
        if (reminder != null && !reminder.isBlank()) {
            o.put("reminder", reminder.replace("CARDNAME", card.getName()).trim());
        }
        if (source != null && source != card) {
            o.put("source", source.getName());
        }
    }

    /**
     * A keyword's title as the card says it. Forge titles a printed "Protection from red" as
     * "Protection from from red" (its type already starts with "from").
     */
    static String title(String text) {
        return text.replace(" from from ", " from ");
    }

    /** The card that gave it: the static ability's host, or for an effect (a resolved spell's "until end of turn") the card that made it. */
    static Card source(Card card, StaticAbility st, Long staticId, Map<Long, Card> statics) {
        Card host = st != null ? st.getHostCard() : staticId != null && staticId != 0 ? statics.get(staticId) : null;
        if (host != null && host.getEffectSource() != null) {
            host = host.getEffectSource();
        }
        return host;
    }
}
