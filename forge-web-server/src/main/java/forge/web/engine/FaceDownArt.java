package forge.web.engine;

import forge.ImageKeys;
import forge.StaticData;
import forge.card.CardEdition;
import forge.game.card.Card;
import forge.game.spellability.SpellAbility;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The token a face-down permanent is pictured as: a Morph, Manifest or cloaked (disguise and cloak)
 * token. Forge takes it from the set of the card that turned it face down (the disguised card's
 * own printing, the manifesting spell's), and when that set has none, from whichever set it finds
 * first: Kaust's precon (MKC) disguising a creature showed Assassin's Creed's token. Here a set
 * without one borrows the token of a set released with it (MKC: Murders at Karlov Manor), and
 * failing that the mechanic's own set (Khans of Tarkir, Fate Reforged, Murders at Karlov Manor).
 */
final class FaceDownArt {
    private FaceDownArt() {}

    private static final Set<String> KINDS = Set.of(ImageKeys.MORPH_IMAGE, ImageKeys.MANIFEST_IMAGE, ImageKeys.CLOAKED_IMAGE);
    /** "kind|SET" to the token key picked for it (Forge picks among a set's copies at random: pick once). */
    private static final Map<String, String> PICKED = new ConcurrentHashMap<>();

    /** The token key ("t:cloaked|MKM|21") for a face-down permanent, or Forge's own when there's nothing better. */
    static String key(Card c, String forgeKey) {
        if (c == null || forgeKey == null || !forgeKey.startsWith(ImageKeys.TOKEN_PREFIX)) {
            return forgeKey;
        }
        String kind = forgeKey.substring(ImageKeys.TOKEN_PREFIX.length()).split("\\|")[0];
        String set = KINDS.contains(kind) ? startSet(c) : null;
        if (set == null) {
            return forgeKey;
        }
        String picked = PICKED.computeIfAbsent(kind + "|" + set, k -> {
            String key = pick(kind, set);
            return key != null ? key : "";
        });
        return picked.isEmpty() ? forgeKey : picked;
    }

    /** The set Forge starts from: the manifesting or cloaking spell's, else the card cast face down. */
    private static String startSet(Card c) {
        SpellAbility sa = c.isManifested() ? c.getManifestedSA() : c.isCloaked() ? c.getCloakedSA() : c.getCastSA();
        return sa == null || sa.getCardState() == null ? null : sa.getCardState().getSetCode();
    }

    static String pick(String kind, String set) {
        StaticData data = StaticData.instance();
        CardEdition ed = data.getCardEdition(set);
        if (ed == null || ed == CardEdition.UNKNOWN) {
            return null;
        }
        CardEdition from = null;
        String own = ed.getOtherSet(kind); // its own token, or its token fallback set's
        if (own != null) {
            from = data.getCardEdition(own);
        }
        if (from == null) { // a set released with it: a Commander precon's main set
            for (CardEdition e : data.getEditions()) {
                if (e.getDate().equals(ed.getDate()) && e.findOther(kind) != null
                        && (from == null || e.getCode().compareTo(from.getCode()) < 0)) {
                    from = e;
                }
            }
        }
        if (from == null) { // the mechanic's own set: the first with its token
            for (CardEdition e : data.getEditions()) {
                if (e.findOther(kind) != null && (from == null || e.compareTo(from) < 0)) {
                    from = e;
                }
            }
        }
        if (from == null) {
            return null;
        }
        CardEdition.EditionEntry ee = from.findOther(kind);
        return ee == null ? null : ImageKeys.getTokenKey(String.format("%s|%s|%s", kind, from.getCode(), ee.collectorNumber()));
    }
}
