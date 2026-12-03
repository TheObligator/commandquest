package forge.web.engine;

import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.card.CardType;
import forge.game.card.Card;
import forge.game.keyword.Devour;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.SpellAbility;

/**
 * A question Forge asks as a permanent enters the battlefield, from one of its "as this enters"
 * replacement effects: Unleash, Riot, Devour, Clone's "you may have it enter as a copy"… Forge words
 * these as "Apply replacement effect of X?" or "Put 1 +1/+1 counter on X" (Riot's No is haste, which
 * it never says), so the browser gets which card is entering, the keyword and, for the ones we know,
 * the question in plain words with buttons that say what they do. The browser asks it in a window
 * (a pick on the table gets a bar that says what it's for).
 */
public record Entering(Card card, String title, String reminder, String question, String ok, String cancel, String pick, String heading) {

    public Entering(Card card, String title, String reminder, String question, String ok, String cancel, String pick) {
        this(card, title, reminder, question, ok, cancel, pick, null);
    }

    /**
     * A question about a card that isn't entering (Fabricate, "pay to stop it", tap or untap…), asked in
     * the same window: {@code heading} is the window's title instead of "… is entering". Null
     * {@code question}, {@code ok} and {@code cancel} keep Forge's.
     */
    static Entering about(Card card, String title, String reminder, String question, String ok, String cancel) {
        return card == null ? null : new Entering(card, title, reminder, question, ok, cancel, null, card.getName());
    }

    /** What an ability does, in words, for under the question: its text with the card's name in it. */
    static String abilityText(SpellAbility sa) {
        if (sa == null) {
            return "";
        }
        SpellAbility root = sa.getRootAbility();
        String d = root.isTrigger() && root.getTrigger() != null ? root.getTrigger().toString() : root.getDescription();
        if (d == null || d.isBlank()) {
            d = root.getStackDescription();
        }
        Card host = sa.getHostCard();
        return d == null ? "" : d.replace("CARDNAME", host == null ? "it" : host.getName()).trim();
    }

    /**
     * "Pay … or else" as an ability resolves ({@code payCostToPreventEffect}): Fabricate in its own
     * words (counters, or Servos), echo and cumulative upkeep (pay, or sacrifice it), anything else
     * as "Pay {1}?" under the ability's text (Rhystic Study, Smothering Tithe). Null for ones Forge
     * asks some other way.
     */
    static Entering unless(SpellAbility sa, forge.game.cost.Cost cost) {
        Card host = sa == null ? null : sa.getHostCard();
        if (host == null || cost == null) {
            return null;
        }
        KeywordInterface kw = sa.getKeyword();
        if (sa.isKeyword(Keyword.FABRICATE) && kw != null) {
            String[] parts = kw.getOriginal().split(":");
            int n = parts.length > 1 && parts[1].trim().matches("\\d+") ? Integer.parseInt(parts[1].trim()) : 1;
            String counters = n + " +1/+1 counter" + (n == 1 ? "" : "s");
            String servos = n == 1 ? "a 1/1 Servo" : forge.util.Lang.getNumeral(n) + " 1/1 Servos";
            return about(host, kw.getTitle(), kw.getReminderText(), "Put " + counters + " on " + host.getName() + ", or create " + servos + "?",
                    "Put " + counters + " on it", "Create " + servos);
        }
        String price = cost.toSimpleString();
        if (sa.isKeyword(Keyword.ECHO) || sa.isKeyword(Keyword.CUMULATIVE_UPKEEP)) {
            String title = kw != null ? kw.getTitle() : sa.isKeyword(Keyword.ECHO) ? "Echo" : "Cumulative upkeep";
            return about(host, title, kw != null ? kw.getReminderText() : "", "Pay " + price + " to keep " + host.getName() + "?",
                    "Pay " + price, "Sacrifice it");
        }
        boolean mana = cost.isOnlyManaCost();
        return about(host, "Pay to stop it?", abilityText(sa), (mana ? "Pay " : "") + price + "?",
                mana ? "Pay " + price : "Pay it", "Don't pay");
    }

    /** How Forge is asking. */
    enum Ask { APPLY, UNLESS, CONFIRM, SACRIFICE }

    /** The "as it enters" replacement this ability is part of, or null. */
    static ReplacementEffect replacement(SpellAbility sa) {
        ReplacementEffect re = sa == null ? null : sa.getReplacementEffect(); // a sub-ability asks its parent
        return re != null && entersBattlefield(re) ? re : null;
    }

    static boolean entersBattlefield(ReplacementEffect re) {
        String to = re.getParam("Destination");
        return re.getMode() == ReplacementType.Moved && to != null && to.contains("Battlefield");
    }

    /** What to tell the browser about this question, or null when it isn't asked as something enters. */
    static Entering of(ReplacementEffect re, Ask how, int max) {
        if (re == null || !entersBattlefield(re) || re.getHostCard() == null) {
            return null;
        }
        Card card = re.getHostCard();
        KeywordInterface kw = re.getKeyword();
        Keyword k = kw == null ? null : kw.getKeyword();
        String title = kw != null ? kw.getTitle() : card.getName();
        String reminder = kw != null ? kw.getReminderText() : description(re, card);
        if (k == Keyword.UNLEASH && how == Ask.APPLY) {
            return new Entering(card, title, reminder, "Enter with a +1/+1 counter? It can't block as long as it has a +1/+1 counter on it.",
                    "With counter", "No counter", null);
        }
        if (k == Keyword.RIOT && how == Ask.UNLESS) {
            return new Entering(card, title, reminder, "Enter with a +1/+1 counter, or with haste?", "+1/+1 counter", "Haste", null);
        }
        if (k == Keyword.DEVOUR && kw instanceof Devour d) {
            String things = "Creature".equals(d.getValidType()) ? "creatures" : CardType.getPluralType(d.getValidType());
            String each = d.getAmountString() + " +1/+1 counter" + ("1".equals(d.getAmountString()) ? "" : "s");
            if (how == Ask.CONFIRM) {
                return new Entering(card, title, reminder, "Sacrifice other " + things + " as it enters? It gets " + each + " for each one.",
                        "Choose " + things, "Don't sacrifice", null);
            }
            if (how == Ask.SACRIFICE) {
                return new Entering(card, title, reminder, null, null, null,
                        "Choose the " + things + " to sacrifice" + (max > 0 ? " (up to " + max + ")" : "") + ": " + each + " for each one.");
            }
        }
        SpellAbility copy = re.getOverridingAbility();
        if (copy != null && copy.getApi() == forge.game.ability.ApiType.Clone && (how == Ask.APPLY || how == Ask.CONFIRM)) {
            // Clone, Spark Double, Phyrexian Metamorph: "you may have it enter as a copy of …"
            return new Entering(card, "Enter as a copy", description(re, card), "Enter as a copy?", "Choose what to copy", "Enter as itself", null);
        }
        // Any other: Forge's own question and buttons, said to be about the card entering.
        return new Entering(card, title, reminder, how == Ask.APPLY ? reminder : null, null, null, null);
    }

    /** The replacement's text with the card's name in it, without a leading "Keyword (" … ")" wrapper. */
    private static String description(ReplacementEffect re, Card card) {
        String d = re.getDescription();
        return d == null ? "" : d.replace("CARDNAME", card.getName()).trim();
    }

    /** For the prompt: {@code entering: {card, player, name, title, reminder, question?, ok?, cancel?, pick?}}. */
    void into(ObjectNode o) {
        ObjectNode e = o.putObject("entering");
        e.put("card", card.getId());
        if (card.getController() != null) {
            e.put("player", ViewJson.id(card.getController().getView()));
        }
        e.put("name", card.getName());
        e.put("title", title);
        e.put("reminder", reminder == null ? "" : reminder);
        if (question != null) {
            e.put("question", question);
        }
        if (ok != null) {
            e.put("ok", ok);
            e.put("cancel", cancel);
        }
        if (pick != null) {
            e.put("pick", pick);
        }
        if (heading != null) {
            e.put("heading", heading);
        }
    }
}
