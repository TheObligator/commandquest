package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.collect.Table;
import forge.card.CardTypeView;
import forge.card.ICardChangedType;
import forge.game.CardTraitBase;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardState;
import forge.game.card.CardTraitChanges;
import forge.game.card.ICardTraitChanges;
import forge.game.keyword.KeywordInterface;
import forge.game.keyword.KeywordsChange;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * What other cards changed about a card's type line and abilities in this game: Opalescence makes an
 * enchantment a creature, Blood Moon makes a land a Mountain (and takes its abilities), Kenrith's
 * Transformation makes a creature an Elk with no abilities.
 *
 * <p>Adds to a card in the view:
 * <ul>
 * <li>{@code typeLine}: its type line now ("Creature — Elk"), when another card changed it;</li>
 * <li>{@code typeNew}: the words of it that aren't printed ("Elk"; "All creature types");</li>
 * <li>{@code abilityText}: when it lost abilities it printed, the abilities it has now ("" for none);</li>
 * <li>{@code changedBy}: the cards that did it, when Forge knows.</li>
 * </ul>
 * Read it on the game thread, like the rest of the view.
 */
final class Changed {
    private Changed() {
    }

    private static final String[] ZONES = {"battlefield", "hand", "graveyard", "exile", "command"};

    /** Adds the fields above to each card of a view ({@link ViewJson#game}) whose face its viewer can see. */
    static void annotate(Game g, ObjectNode view, ObjectMapper json) {
        if (g == null) {
            return;
        }
        Map<Long, Card> statics = null;
        for (JsonNode p : view.path("players")) {
            for (String zone : ZONES) {
                for (JsonNode c : p.path(zone)) {
                    if (c.path("hidden").asBoolean()) {
                        continue;
                    }
                    Card card = g.findById(c.path("id").asInt());
                    if (card == null || !mayHaveChanged(card)) {
                        continue;
                    }
                    if (statics == null) {
                        statics = staticHosts(g);
                    }
                    of(card, statics, (ObjectNode) c, json);
                }
            }
        }
    }

    /**
     * The card behind each static ability in the game, by the ability's id, including abilities their
     * own card has lost (Humility under Opalescence takes its own abilities, and still did the taking).
     */
    static Map<Long, Card> staticHosts(Game g) {
        Map<Long, Card> hosts = Gained.staticHosts(g);
        Field statics = null;
        for (Field f : TRAIT_LISTS) {
            if (f.getName().equals("staticAbilities")) {
                statics = f;
            }
        }
        if (statics != null) {
            for (Card c : g.getCardsInGame()) {
                try {
                    for (Object o : (Collection<?>) statics.get(c.getCurrentState())) {
                        if (o instanceof forge.game.staticability.StaticAbility st) {
                            hosts.putIfAbsent((long) st.getId(), c);
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    // see TRAIT_LISTS
                }
            }
        }
        return hosts;
    }

    /** Cheap check first: whether anything changed its types, abilities or keywords at all. */
    private static boolean mayHaveChanged(Card card) {
        return card.getChangedCardTypes().iterator().hasNext()
                || !card.getChangedCardTraits().isEmpty()
                || !card.getChangedCardKeywords().isEmpty();
    }

    /** Puts what changed about {@code card} on {@code out} (nothing when nothing did). */
    static void of(Card card, Map<Long, Card> statics, ObjectNode out, ObjectMapper json) {
        Set<String> by = new LinkedHashSet<>();

        // Types: the changes other cards made (a card's own, like a changeling's, is what's printed).
        boolean typesByOthers = false;
        for (Long id : typeChangers(card)) {
            Card source = source(id, statics);
            if (source == card) {
                continue;
            }
            typesByOthers = true;
            if (source != null) {
                by.add(source.getName());
            }
        }
        CardTypeView now = card.getType();
        CardTypeView printed = card.getOriginalType();
        if (typesByOthers && !line(now).equals(line(printed))) {
            out.put("typeLine", line(now));
            ArrayNode added = out.putArray("typeNew");
            if (now.hasAllCreatureTypes() && !printed.hasAllCreatureTypes()) {
                added.add("All creature types");
            }
            for (String w : words(now)) {
                if (!words(printed).contains(w)) {
                    added.add(w);
                }
            }
        }

        // Abilities: printed ones it doesn't have any more.
        Set<String> takers = new LinkedHashSet<>();
        if (lostAbilities(card, statics, takers)) {
            out.put("abilityText", abilityText(card));
            by.addAll(takers);
        }

        if (!out.has("typeLine") && !out.has("abilityText")) {
            return;
        }
        if (!by.isEmpty()) {
            ArrayNode list = out.putArray("changedBy");
            by.forEach(list::add);
        }
    }

    /** A type line the way it's printed: "Legendary Creature — Elf Druid". */
    static String line(CardTypeView t) {
        String before = String.join(" ", words(t).subList(0, t.getSupertypes().size() + t.getCoreTypes().size()));
        if (t.hasAllCreatureTypes()) {
            return before + " — every creature type";
        }
        return t.getSubtypes().iterator().hasNext() ? before + " — " + String.join(" ", t.getSubtypes()) : before;
    }

    private static List<String> words(CardTypeView t) {
        List<String> out = new ArrayList<>();
        t.getSupertypes().forEach(s -> out.add(s.name()));
        t.getCoreTypes().forEach(c -> out.add(c.name()));
        t.getSubtypes().forEach(out::add);
        return out;
    }

    /**
     * Whether a card lost abilities it printed, and which cards took them ({@code takers}). Only
     * counts a loss an effect caused: Blood Moon's land type, Humility's "loses all abilities",
     * "loses flying".
     */
    private static boolean lostAbilities(Card card, Map<Long, Card> statics, Set<String> takers) {
        CardState state = card.getCurrentState();
        boolean lost = false;

        // Keywords: a printed keyword no longer among its keywords.
        Set<KeywordInterface> has = Collections.newSetFromMap(new IdentityHashMap<>());
        has.addAll(card.getUnhiddenKeywords(state).getValues());
        boolean keywordGone = false;
        for (KeywordInterface k : state.getIntrinsicKeywords()) {
            if (!has.contains(k) && !hiddenKeyword(k)) {
                keywordGone = true;
            }
        }
        if (keywordGone) {
            for (var cell : card.getChangedCardKeywords().cellSet()) {
                KeywordsChange kc = cell.getValue();
                if (kc.isRemoveAllKeywords() || !kc.getRemovedKeywordInstances().isEmpty() || kc.getRemoveKeywords() != null && !kc.getRemoveKeywords().isEmpty()) {
                    lost = true;
                    addTaker(card, cell.getColumnKey(), statics, takers);
                }
            }
        }

        // Other abilities: a printed one that one of the changes removes and it doesn't have now.
        List<CardTraitBase> printed = printedTraits(state);
        Set<Object> present = Collections.newSetFromMap(new IdentityHashMap<>());
        card.getSpellAbilities().forEach(present::add);
        card.getTriggers().forEach(present::add);
        card.getStaticAbilities().forEach(present::add);
        card.getReplacementEffects().forEach(present::add);
        List<CardTraitBase> gone = new ArrayList<>();
        for (CardTraitBase t : printed) {
            if (!present.contains(t)) {
                gone.add(t);
            }
        }
        if (!gone.isEmpty()) {
            for (var cell : card.getChangedCardTraits().cellSet()) {
                ICardTraitChanges ch = cell.getValue();
                if (ch instanceof CardTraitChanges t && t.remove() != null && removesAny(t.remove(), gone)) {
                    lost = true;
                    addTaker(card, cell.getColumnKey(), statics, takers);
                }
            }
        }
        if ((keywordGone || !gone.isEmpty()) && card.hasRemoveIntrinsic()) {
            // Becoming a basic land type (Blood Moon) takes its other abilities (CR 305.7).
            lost = true;
            for (Long id : typeChangers(card)) {
                addTaker(card, id, statics, takers);
            }
        }
        return lost;
    }

    private static boolean removesAny(Predicate<CardTraitBase> remove, List<CardTraitBase> gone) {
        for (CardTraitBase t : gone) {
            try {
                if (remove.test(t)) {
                    return true;
                }
            } catch (RuntimeException e) {
                // a predicate that can't judge this trait: not evidence either way
            }
        }
        return false;
    }

    private static boolean hiddenKeyword(KeywordInterface k) {
        String t = k.getOriginal();
        return t == null || t.isBlank() || t.startsWith("Hidden");
    }

    private static void addTaker(Card card, Long staticId, Map<Long, Card> statics, Set<String> takers) {
        Card source = source(staticId, statics);
        if (source != null && source != card) {
            takers.add(source.getName());
        }
    }

    /** The card behind a change, by the static ability that made it (0: a resolved effect, unknown). */
    private static Card source(Long staticId, Map<Long, Card> statics) {
        Card host = staticId != null && staticId != 0 ? statics.get(staticId) : null;
        if (host != null && host.getEffectSource() != null) {
            host = host.getEffectSource();
        }
        return host;
    }

    private static final Map<String, String> BASIC_MANA = Map.of(
            "Plains", "{W}", "Island", "{U}", "Swamp", "{B}", "Mountain", "{R}", "Forest", "{G}");

    /** What it can do now, as plain text: its abilities as Forge writes them. */
    static String abilityText(Card card) {
        String text = card.getAbilityText();
        text = text == null ? "" : text;
        // A basic land type's mana ability isn't in Forge's text (the type says it); a Mountain from
        // Blood Moon is still worth saying taps for red.
        StringBuilder basics = new StringBuilder();
        for (String sub : card.getType().getSubtypes()) {
            String mana = BASIC_MANA.get(sub);
            if (mana != null && !text.contains("Add " + mana)) {
                basics.append("{T}: Add ").append(mana).append(".\n");
            }
        }
        text = basics + text;
        return text.replaceAll("<[^>]+>", "")
                .replace("CARDNAME", card.getName())
                .replace("\r\n", "\n")
                .replaceAll("\n{3,}", "\n\n")
                .trim();
    }

    // Forge keeps the printed abilities and the type changes' sources in private fields (no getter
    // gives the static ability behind a type change, nor the abilities before effects). Read them
    // here instead of changing Forge; if a field is renamed upstream these quietly give nothing.

    private static final Field[] TYPE_TABLES = fields(Card.class, "changedCardTypes", "changedCardTypesCharacterDefining");
    private static final Field[] TRAIT_LISTS = fields(CardState.class, "abilities", "triggers", "staticAbilities", "replacementEffects");

    private static Field[] fields(Class<?> c, String... names) {
        List<Field> out = new ArrayList<>();
        for (String n : names) {
            try {
                Field f = c.getDeclaredField(n);
                f.setAccessible(true);
                out.add(f);
            } catch (ReflectiveOperationException | RuntimeException e) {
                // not there in this Forge version
            }
        }
        return out.toArray(new Field[0]);
    }

    /** Each type change on the card, by the static ability that made it (0 for a resolved effect). */
    @SuppressWarnings("unchecked")
    private static Set<Long> typeChangers(Card card) {
        Set<Long> out = new LinkedHashSet<>();
        for (Field f : TYPE_TABLES) {
            try {
                Table<Long, Long, ICardChangedType> t = (Table<Long, Long, ICardChangedType>) f.get(card);
                for (Table.Cell<Long, Long, ICardChangedType> cell : t.cellSet()) {
                    out.add(cell.getColumnKey());
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                // see above
            }
        }
        return out;
    }

    /** The abilities printed on the card's face (its script), before any effect. */
    private static List<CardTraitBase> printedTraits(CardState state) {
        List<CardTraitBase> out = new ArrayList<>();
        for (Field f : TRAIT_LISTS) {
            try {
                for (Object o : (Collection<?>) f.get(state)) {
                    if (o instanceof CardTraitBase t && t.isIntrinsic() && !t.isSecondary() && !isCastSpell(t)) {
                        out.add(t);
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                // see above
            }
        }
        return out;
    }

    /** A permanent's "cast this spell" ability isn't a rules ability it can lose. */
    private static boolean isCastSpell(CardTraitBase t) {
        return t instanceof forge.game.spellability.SpellAbility sa && sa.isSpell();
    }
}
