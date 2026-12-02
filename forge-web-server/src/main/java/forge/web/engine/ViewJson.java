package forge.web.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.ImageKeys;
import forge.StaticData;
import forge.card.CardEdition;
import forge.card.CardType.CoreType;
import forge.game.GameEntityView;
import forge.game.GameLogEntry;
import forge.game.GameView;
import forge.game.card.Card;
import forge.game.card.CardView;
import forge.game.card.CardView.CardStateView;
import forge.game.card.CounterEnumType;
import forge.game.card.CounterType;
import forge.game.combat.CombatView;
import forge.game.player.PlayerView;
import forge.game.spellability.StackItemView;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Forge's game view as one player sees it, in the JSON shape of the client's {@code GameView}
 * (web/src/game/view.ts). Hidden information is removed here, on the server, so a browser never
 * receives what its player can't see: other hands and every library are counts only, and a
 * face-down card keeps only its public facts unless Forge lets this player look at it
 * ({@code CardView.canBeShownTo} / {@code canFaceDownBeShownTo}).
 *
 * <p>Read Forge's views on the game thread (as {@link BrowserSeat} does) so the snapshot is consistent.
 */
public final class ViewJson {

    /** Seat colors in seating order, matching the client's simulated table. */
    static final String[] SEAT_COLORS = {"#e0a84f", "#6aa9ff", "#d46ad8", "#58c98a", "#e06a6a", "#5fd3d3", "#c9b458", "#9a8cff"};
    private static final int LOG_LINES = 80;

    private final ObjectMapper json;
    /** Everything face up, every hand shown: for replays, watched once the game is over. */
    private final boolean seeAll;

    /** A player's token art (identity -> Scryfall id), from their deck. */
    private java.util.function.Function<PlayerView, Map<String, String>> tokenArt = p -> null;

    public ViewJson(ObjectMapper json) {
        this(json, false);
    }

    /** {@code seeAll}: show every card face up, whoever the viewer is (replays, after the game). */
    public ViewJson(ObjectMapper json, boolean seeAll) {
        this(json, seeAll, false);
    }

    /**
     * {@code publicOnly}: a spectator's view. A card's face shows only when every player may see it
     * (the battlefield, graveyards, revealed cards), whoever the viewer it's laid out for is.
     */
    public ViewJson(ObjectMapper json, boolean seeAll, boolean publicOnly) {
        this.json = json;
        this.seeAll = seeAll;
        this.publicOnly = publicOnly;
    }

    /** Spectators: see {@link #ViewJson(ObjectMapper, boolean, boolean)}. */
    private final boolean publicOnly;
    /** The game's players, for {@link #publicOnly} (set by {@link #game}). */
    private volatile List<PlayerView> everyone = List.of();

    /** May {@code viewer} see this card's face? */
    private boolean sees(CardView c, PlayerView viewer) {
        if (seeAll) {
            return true;
        }
        if (publicOnly) {
            for (PlayerView p : everyone) {
                if (!(c.canBeShownTo(p) && (!c.isFaceDown() || c.canFaceDownBeShownTo(p)))) {
                    return false;
                }
            }
            return !everyone.isEmpty();
        }
        return c.canBeShownTo(viewer) && (!c.isFaceDown() || c.canFaceDownBeShownTo(viewer));
    }

    void setTokenArt(java.util.function.Function<PlayerView, Map<String, String>> tokenArt) {
        this.tokenArt = tokenArt;
    }

    /**
     * Public states of a permanent that Forge keeps on the card, not its view: phased out, goaded
     * (by whom), suspected, saddled, exerted, and a mutated creature's merged cards ({@code merged},
     * the cards under the top one, top to bottom; the creature's own card, when a mutating creature
     * went on top of it, as {@code self}).
     */
    private void states(GameView gv, CardView c, ObjectNode o, PlayerView viewer) {
        forge.game.Game g;
        Card live;
        try {
            g = gv.getGame();
            live = g == null ? null : g.findById(c.getId());
        } catch (RuntimeException e) {
            return;
        }
        if (live == null) {
            return;
        }
        if (live.isPhasedOut()) {
            o.put("phasedOut", true);
        }
        if (live.isGoaded()) {
            ArrayNode by = o.putArray("goadedBy");
            for (forge.game.player.Player p : live.getGoaded()) {
                by.add(String.valueOf(p.getId()));
            }
        }
        if (live.isSuspected()) {
            o.put("suspected", true);
        }
        if (live.isSaddled()) {
            o.put("saddled", true);
        }
        if (live.getExertedThisTurn() > 0) {
            o.put("exerted", true);
        }
        if (live.isMutated() && live.getMergedCards().size() > 1) {
            ArrayNode merged = o.putArray("merged");
            boolean first = true;
            for (Card m : live.getMergedCards()) {
                if (first) {
                    first = false;   // the top card: the permanent shows it
                    continue;
                }
                if (m == live) {
                    // The creature's own card, under the one that mutated onto it.
                    forge.game.card.CardState own = live.getOriginalState(forge.card.CardStateName.Original);
                    ObjectNode self = merged.addObject();
                    self.put("id", live.getId());
                    self.put("owner", id(c.getOwner()));
                    self.put("controller", id(c.getController() != null ? c.getController() : c.getOwner()));
                    self.put("zone", "battlefield");
                    self.put("name", own.getName());
                    ArrayNode types = self.putArray("types");
                    for (CoreType t : own.getType().getCoreTypes()) {
                        types.add(t.name());
                    }
                    String art = cardArt(tokenArt.apply(c.getOwner()), own.getName(), own.getSetCode());
                    if (art != null) {
                        self.put("art", art);
                    }
                    self.put("self", true);
                } else {
                    ObjectNode under = card(gv, m.getView(), viewer);
                    under.put("zone", "battlefield");   // Forge's Merged zone: it's part of the permanent
                    merged.add(under);
                }
            }
        }
    }

    public static String id(PlayerView p) {
        return p == null ? null : String.valueOf(p.getId());
    }

    public ObjectNode game(GameView gv, PlayerView viewer) {
        ObjectNode o = json.createObjectNode();
        List<PlayerView> seating = new ArrayList<>();
        gv.getPlayers().forEach(seating::add);
        int me = Math.max(0, seating.indexOf(viewer));
        if (publicOnly) {
            everyone = List.copyOf(seating);
        }

        o.put("viewer", id(viewer));
        ArrayNode players = o.putArray("players");
        for (int i = 0; i < seating.size(); i++) { // turn order, starting with the viewer
            int seat = (me + i) % seating.size();
            players.add(player(gv, seating.get(seat), viewer, seating, seat));
        }

        ArrayNode stack = o.putArray("stack"); // bottom first, like the client's (top is last)
        List<StackItemView> items = new ArrayList<>();
        if (gv.getStack() != null) {
            gv.getStack().forEach(items::add); // Forge lists the top first
        }
        for (int i = items.size() - 1; i >= 0; i--) {
            stack.add(stackItem(gv, items.get(i), viewer));
        }

        o.put("turn", gv.getTurn());
        o.put("active", id(gv.getPlayerTurn()));
        o.put("step", gv.getPhase() == null ? "UNTAP" : gv.getPhase().name());
        o.put("gameOver", gv.isGameOver());
        ArrayNode log = o.putArray("log"); // oldest first
        if (gv.getGameLog() != null) {
            List<GameLogEntry> entries = gv.getGameLog().getLogEntries(null); // newest first
            // Read further back than we send, so a resolving spell finds how it was put on the stack.
            List<GameLogEntry> oldestFirst = new ArrayList<>(entries.subList(0, Math.min(entries.size(), LOG_LINES * 3)));
            java.util.Collections.reverse(oldestFirst);
            List<String> lines = LogLines.render(oldestFirst);
            lines.subList(Math.max(0, lines.size() - LOG_LINES), lines.size()).forEach(log::add);
        }
        return o;
    }

    private ObjectNode player(GameView gv, PlayerView p, PlayerView viewer, List<PlayerView> seating, int seat) {
        ObjectNode o = json.createObjectNode();
        o.put("id", id(p));
        o.put("name", p.getName());
        if (p.getHasLost()) {
            o.put("lost", true);   // out of the game (conceded, or lost) but still in Forge's seating
        }
        o.put("color", SEAT_COLORS[seat % SEAT_COLORS.length]);
        o.put("life", p.getLife());
        o.put("poison", p.getCounters(CounterEnumType.POISON));
        // The player's other counters (energy, experience, rad, tickets…), by Forge's name.
        if (p.getCounters() != null) {
            ObjectNode counters = json.createObjectNode();
            for (CounterType t : p.getCounters().elementSet()) {
                int n = p.getCounters().count(t);
                if (n > 0 && !t.is(CounterEnumType.POISON)) {
                    counters.put(t.getName(), n);
                }
            }
            if (!counters.isEmpty()) {
                o.set("counters", counters);
            }
        }
        ObjectNode cmdDmg = o.putObject("commanderDamage");
        for (PlayerView owner : seating) {
            int total = 0;
            for (CardView c : commanders(owner)) {
                total += p.getCommanderDamage(c);
            }
            if (total > 0) {
                cmdDmg.put(id(owner), total);
            }
        }
        // The same, per commander (partners count separately toward 21), with its name.
        ArrayNode cmdFrom = null;
        for (PlayerView owner : seating) {
            for (CardView c : commanders(owner)) {
                int n = p.getCommanderDamage(c);
                if (n > 0) {
                    ObjectNode e = (cmdFrom == null ? cmdFrom = o.putArray("commanderDamageFrom") : cmdFrom).addObject();
                    e.put("owner", id(owner));
                    e.put("card", c.getId());
                    e.put("name", c.getCurrentState() == null ? c.getName() : c.getCurrentState().getOracleName());
                    e.put("damage", n);
                }
            }
        }
        int casts = 0;
        for (CardView c : commanders(p)) {
            casts += p.getCommanderCast(c);
        }
        o.put("commanderCasts", casts);
        // Mana in their pool (floating), by symbol: W U B R G C. Public, like at a paper table.
        ObjectNode pool = json.createObjectNode();
        for (byte b : forge.card.mana.ManaAtom.MANATYPES) {
            int n = p.getMana(b);
            if (n > 0) {
                pool.put(forge.card.MagicColor.toShortString(b), n);
            }
        }
        if (!pool.isEmpty()) {
            o.set("mana", pool);
        }
        o.put("libraryCount", p.getZoneSize(ZoneType.Library));
        // The top of the library, when Forge lets this viewer see it (Future Sight, Courser of
        // Kruphix, Bolas's Citadel…). Not in replays' see-everything mode: that's no reason to show it.
        CardView libTop = topOfLibrary(p);
        if (libTop != null && viewer != null && libTop.canBeShownTo(viewer) && !libTop.isFaceDown()) {
            o.set("libraryTop", card(gv, libTop, viewer));
        }
        o.put("handCount", p.getZoneSize(ZoneType.Hand));
        o.set("hand", cards(gv, p.equals(viewer) || seeAll ? p.getHand() : null, viewer));
        o.set("battlefield", cards(gv, p.getBattlefield(), viewer));
        o.set("graveyard", cards(gv, p.getGraveyard(), viewer));
        o.set("exile", cards(gv, p.getExile(), viewer));
        o.set("command", cards(gv, p.getCommand(), viewer));
        return o;
    }

    /** The top card of a player's library (Forge keeps it first), or null. */
    private static CardView topOfLibrary(PlayerView p) {
        var lib = p.getLibrary();
        return lib == null || lib.isEmpty() ? null : lib.get(0);
    }

    /** Empty (not null) before Forge has set up the commanders. */
    private static List<CardView> commanders(PlayerView p) {
        List<CardView> c = p.getCommanders();
        return c == null ? List.of() : c;
    }

    private ArrayNode cards(GameView gv, Iterable<CardView> cards, PlayerView viewer) {
        ArrayNode a = json.createArrayNode();
        if (cards != null) {
            for (CardView c : cards) {
                a.add(card(gv, c, viewer));
            }
        }
        return a;
    }

    public ObjectNode card(GameView gv, CardView c, PlayerView viewer) {
        return card(gv, c, viewer, false);
    }

    /** {@code revealed}: show its face to {@code viewer} anyway (your own library while you search it). */
    public ObjectNode card(GameView gv, CardView c, PlayerView viewer, boolean revealed) {
        ObjectNode o = json.createObjectNode();
        o.put("id", c.getId());
        o.put("owner", id(c.getOwner()));
        o.put("controller", id(c.getController() != null ? c.getController() : c.getOwner()));
        o.put("zone", zone(c.getZone()));
        boolean onBattlefield = c.getZone() == ZoneType.Battlefield;
        if (c.isFaceDown()) {
            o.put("faceDown", true);
            // Who may look at it (a face-down exiled card: foretell, hideaway, or exiled so by hand). Public.
            ArrayNode lookers = null;
            for (PlayerView p : gv.getPlayers()) {
                if (c.mayPlayerLook(p)) {
                    (lookers == null ? lookers = o.putArray("visibleTo") : lookers).add(id(p));
                }
            }
        }
        CardStateView state = c.getCurrentState();
        boolean seen = revealed || sees(c, viewer);
        if (seen) {
            CardStateView face = c.isFaceDown() && c.getAlternateState() != null ? c.getAlternateState() : state;
            o.put("name", face.getOracleName()); // not a flavor name: Scryfall finds the card (and its art) by its real name
            ArrayNode types = o.putArray("types");
            for (CoreType t : face.getType().getCoreTypes()) {
                types.add(t.name());
            }
            String key = face.getImageKey();
            // A copy (a token copy, a clone) keeps the image key of the card it copies: "c:<name>|<SET>|<art>".
            // Name that card, so the client shows its art even when the copy has another name
            // (Mishra's Warform) or is a token (Myriad's copies of Caller of the Pack).
            String copied = copiedCard(key);
            if (copied != null && (c.isToken() || c.isCloned() && !copied.equals(face.getOracleName()))) {
                o.put("copyOf", copied);
            }
            if (c.isToken()) {
                o.put("token", true);
            }
            // A card that's a copy of another (Clone as Caller of the Pack): the card it really is,
            // to show beside the one it copies.
            CardView real = c.isCloned() && !c.isToken() ? c.getBackup() : null;
            if (real != null && real.getCurrentState() != null) {
                CardStateView rs = real.getCurrentState();
                ObjectNode orig = o.putObject("original");
                orig.put("name", rs.getOracleName());
                String art = cardArt(tokenArt.apply(c.getOwner()), rs.getOracleName(), rs.getSetCode());
                if (art != null) {
                    orig.put("art", art);
                }
            }
            if (copied == null && (c.isToken() || key != null && key.startsWith(ImageKeys.TOKEN_PREFIX))) {
                // Forge's token image key, e.g. "t:r_1_1_goblin|M19|12": the token script (colors,
                // base P/T, name) and, when known, the printing. The client finds its Scryfall art.
                // (Also on a nontoken copy of a token, a Clone copying a Goblin, so it shows the token's art.)
                if (key != null) {
                    o.put("tokenKey", key);
                    String art = pickedArt(tokenArt.apply(c.getOwner()), identity(face, key));
                    if (art != null) {
                        o.put("tokenArt", art);
                    }
                    String[] print = tokenPrinting(key);
                    if (print != null) {
                        o.put("tokenSet", print[0]);
                        o.put("tokenNumber", print[1]);
                    }
                }
            }
            if (!c.isToken() && !c.isCloned() && (key == null || !key.startsWith(ImageKeys.TOKEN_PREFIX))) {
                // The printing its owner's deck shows it in (a precon's own art), not Scryfall's default.
                String art = cardArt(tokenArt.apply(c.getOwner()), face.getOracleName(), face.getSetCode());
                if (art != null) {
                    o.put("art", art);
                }
            }
            if (c.isCommander()) {
                o.put("commander", true);
            }
        } else {
            o.put("hidden", true);
        }
        if (onBattlefield && c.isFaceDown()) {
            // A face-down permanent is what its face-down state says (a 2/2 creature for morph,
            // manifest, disguise and cloak; CR 708.2), for everyone. Its controller also sees the
            // face it hides (the name and art above), but the types it has now are these.
            ArrayNode types = o.putArray("types");
            for (CoreType t : state.getType().getCoreTypes()) {
                types.add(t.name());
            }
            // The token Forge pictures it as (a Morph, Manifest or cloaked token, by set), which
            // tells nothing more than how it was turned face down: public.
            String fdKey = c.getFacedownImageKey();
            try {
                forge.game.Game g = gv.getGame();
                fdKey = FaceDownArt.key(g == null ? null : g.findById(c.getId()), fdKey);
            } catch (RuntimeException e) {
                // the game changed under us: Forge's own pick
            }
            String[] fdPrint = fdKey != null && fdKey.startsWith(ImageKeys.TOKEN_PREFIX) ? tokenPrinting(fdKey) : null;
            if (fdPrint != null) {
                o.put("faceDownKey", fdKey);
                o.put("faceDownSet", fdPrint[0]);
                o.put("faceDownNumber", fdPrint[1]);
            }
        }
        // Counters are public wherever the card is (time counters on a suspended card in exile).
        if (c.getCounters() != null && !c.getCounters().isEmpty()) {
            ObjectNode counters = o.putObject("counters");
            for (CounterType t : c.getCounters().elementSet()) {
                counters.put(t.getName(), c.getCounters().count(t));
            }
        }
        if (!onBattlefield) {
            return o;
        }
        // Public facts about a permanent, even a face-down one (a face-down permanent's 2/2 is public).
        if (c.isTapped()) {
            o.put("tapped", true);
        }
        if (state.getType().isCreature() || c.isFaceDown()) {
            o.put("power", state.getPower());
            o.put("toughness", state.getToughness());
            // Damage marked on it this turn (cleared in cleanup).
            if (c.getDamage() > 0) {
                o.put("damage", c.getDamage());
            }
        }
        if (c.isRingBearer()) {
            o.put("ringBearer", true);   // public: whoever the Ring tempted chose it
        }
        states(gv, c, o, viewer);
        if (c.isSick() && state.getType().isCreature()) {
            o.put("sick", true);
        }
        // An aura, equipment or fortification: the permanent it's attached to (public).
        CardView host = c.getAttachedTo();
        if (host != null && host.getZone() == ZoneType.Battlefield) {
            o.put("attachedTo", host.getId());
        }
        CombatView combat = gv.getCombat();
        if (combat != null) {
            GameEntityView defender = combat.getDefender(c);
            if (defender instanceof PlayerView pd) {
                o.put("attacking", id(pd));
            } else if (defender instanceof CardView cd && cd.getController() != null) {
                o.put("attacking", id(cd.getController()));
                o.put("attackingCard", cd.getId());   // the planeswalker or battle it attacks
            }
            // Blocking (also while blockers are being declared): the attacker it blocks, by name, and
            // every attacker it blocks by id (for the block arrows; a few creatures block several).
            ArrayNode blockingIds = null;
            // Planned blockers: Forge fills in getBlockers only once blocks are declared (the band is
            // marked blocked), so while you're still declaring them only the planned ones list them.
            for (CardView attacker : combat.getAttackers()) {
                var blockers = combat.getPlannedBlockers(attacker);
                if (blockers != null && blockers.contains(c)) {
                    if (blockingIds == null) {
                        boolean attackerSeen = seeAll || attacker.canBeShownTo(viewer) && !attacker.isFaceDown();
                        o.put("blocking", attackerSeen ? attacker.getCurrentState().getOracleName() : "a creature");
                        blockingIds = o.putArray("blockingIds");
                    }
                    blockingIds.add(attacker.getId());
                }
            }
        }
        return o;
    }

    private ObjectNode stackItem(GameView gv, StackItemView s, PlayerView viewer) {
        ObjectNode o = json.createObjectNode();
        o.put("id", s.getId());
        o.put("controller", id(s.getActivatingPlayer()));
        CardView source = s.getSourceCard();
        o.put("name", source != null && (seeAll || source.canBeShownTo(viewer)) ? source.getCurrentState().getOracleName() : "Hidden");
        o.put("kind", s.isTrigger() ? "Triggered ability" : s.isAbility() ? "Activated ability" : "Spell");
        o.put("text", s.getText());
        ArrayNode targets = o.putArray("targets");
        if (stepTargets(gv, s, viewer, targets)) {
            // every step's targets, with what each is for
        } else if (s.getTargetCards() != null) {
            for (CardView t : s.getTargetCards()) {
                boolean seen = sees(t, viewer);
                targets.addObject().put("cardId", t.getId()).put("label", seen ? t.getCurrentState().getOracleName() : "Face-down card");
            }
        }
        if (s.getTargetPlayers() != null) {
            for (PlayerView t : s.getTargetPlayers()) {
                targets.addObject().put("playerId", id(t)).put("label", t.getName());
            }
        }
        if (source != null) {
            if (!s.isAbility()) {
                o.put("cardId", source.getId());
            }
            o.set("card", card(gv, source, viewer));
        }
        return o;
    }

    /**
     * The targets of a spell that chooses them in several steps (Decimate: an artifact, a creature,
     * an enchantment and a land), each with what it's targeted as ({@code roles}: one card can be
     * Decimate's artifact and its enchantment both). False, adding nothing, for a spell with one
     * step: Forge's own list says it all.
     */
    private boolean stepTargets(GameView gv, StackItemView s, PlayerView viewer, ArrayNode targets) {
        try {
            forge.game.Game g = gv.getGame();
            if (g == null) {
                return false;
            }
            forge.game.spellability.SpellAbility sa = null;
            for (forge.game.spellability.SpellAbilityStackInstance si : g.getStack()) {
                if (si.getId() == s.getId()) {
                    sa = si.getSpellAbility();
                    break;
                }
            }
            if (sa == null || AutoTarget.targetingSteps(sa) < 2) {
                return false;
            }
            java.util.Map<String, ObjectNode> byTarget = new java.util.LinkedHashMap<>();
            for (forge.game.spellability.SpellAbility step = sa; step != null; step = step.getSubAbility()) {
                if (!step.usesTargeting()) {
                    continue;
                }
                String role = AutoTarget.role(step);
                for (forge.game.GameEntity e : step.getTargets().getTargetEntities()) {
                    ObjectNode t;
                    if (e instanceof forge.game.card.Card c) {
                        CardView cv = c.getView();
                        t = byTarget.computeIfAbsent("c" + cv.getId(), k -> json.createObjectNode().put("cardId", cv.getId())
                                .put("label", sees(cv, viewer) ? cv.getCurrentState().getOracleName() : "Face-down card"));
                    } else if (e instanceof forge.game.player.Player p) {
                        PlayerView pv = p.getView();
                        t = byTarget.computeIfAbsent("p" + pv.getId(), k -> json.createObjectNode().put("playerId", id(pv)).put("label", pv.getName()));
                    } else {
                        continue;
                    }
                    if (role != null) {
                        ArrayNode roles = t.has("roles") ? (ArrayNode) t.get("roles") : t.putArray("roles");
                        boolean dup = false;
                        for (com.fasterxml.jackson.databind.JsonNode r : roles) {
                            dup |= r.asText().equals(role);
                        }
                        if (!dup) {
                            roles.add(role);
                        }
                    }
                }
            }
            byTarget.values().forEach(targets::add);
            return true;
        } catch (RuntimeException e) {
            targets.removeAll();
            return false;   // the stack changed under us: Forge's own list
        }
    }

    /**
     * The card a copy's image key names ("c:<name>|<SET>|<art index>", the copied card's key), by its
     * real name (Forge strips accents from keys), or null for any other key (a token's "t:…").
     */
    static String copiedCard(String key) {
        if (key == null || !key.startsWith(ImageKeys.CARD_PREFIX)) {
            return null;
        }
        boolean back = key.endsWith(ImageKeys.BACKFACE_POSTFIX);
        String[] parts = key.substring(ImageKeys.CARD_PREFIX.length()).split("\\|");
        String name = parts[0];
        int special = name.indexOf('$');
        if (special >= 0) {
            name = name.substring(0, special);
        }
        if (name.isEmpty()) {
            return null;
        }
        PaperCard pc = StaticData.instance().getCommonCards().getCard(name, parts.length > 1 ? parts[1] : null);
        if (pc == null) {
            pc = StaticData.instance().getCommonCards().getCard(name);
        }
        if (pc == null) {
            return name;
        }
        // A copy of a transformed card shows its back face ("…$alt").
        if (back && pc.getRules().getOtherPart() != null) {
            return pc.getRules().getOtherPart().getName();
        }
        return pc.getName();
    }

    /**
     * A token's identity, matching the client's {@code tokenIdentity} (web/src/tokens.ts):
     * "name|colors|power/toughness", e.g. "goblin|R|1/1", "treasure||-". The base P/T comes from
     * Forge's token script name in the image key ("t:r_1_1_goblin|…"), so pumps don't change it.
     */
    static String identity(CardStateView face, String key) {
        StringBuilder colors = new StringBuilder();
        forge.card.ColorSet cs = face.getColors();
        if (cs != null) {
            if (cs.hasWhite()) colors.append('W');
            if (cs.hasBlue()) colors.append('U');
            if (cs.hasBlack()) colors.append('B');
            if (cs.hasRed()) colors.append('R');
            if (cs.hasGreen()) colors.append('G');
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^t:[a-z]+_(\\d+|x)_(\\d+|x)_").matcher(key == null ? "" : key);
        String pt = m.find() ? m.group(1) + "/" + m.group(2) : "-";
        String name = face.getName().replaceAll("(?i) token$", "").trim().toLowerCase();
        return name + "|" + colors + "|" + pt;
    }

    /** The owner's printing of this card ({@link Decks#cardArt}): the one in its set, else any. */
    static String cardArt(Map<String, String> art, String name, String set) {
        if (art == null || name == null) {
            return null;
        }
        String exact = set == null ? null : art.get(Decks.CARD_ART + name + "|" + set);
        return exact != null ? exact : art.get(Decks.CARD_ART + name);
    }

    /** The owner's art for this token: an exact match, else the only one with the same name and colors. */
    static String pickedArt(Map<String, String> art, String identity) {
        if (art == null || art.isEmpty()) {
            return null;
        }
        String exact = art.get(identity);
        if (exact != null) {
            return exact;
        }
        String nameColors = identity.substring(0, identity.lastIndexOf('|') + 1);
        List<String> close = art.entrySet().stream().filter(e -> e.getKey().startsWith(nameColors)).map(Map.Entry::getValue).toList();
        return close.size() == 1 ? close.get(0) : null;
    }

    /**
     * A token's printing on Scryfall, {set code, collector number}, from Forge's token image key
     * "t:<script>|<SET>|<number>|<n>", or null when Forge doesn't know the printing. The set is the
     * one of the card that made the token (Forge lists a set's tokens with it), and Scryfall files
     * those tokens under "t" + the set's code: Krenko's 10E Goblin is t10e #4.
     */
    public static String[] tokenPrinting(String key) {
        String[] parts = key.substring(key.indexOf(':') + 1).split("\\|");
        if (parts.length < 3 || parts[2].isEmpty()) {
            return null;
        }
        CardEdition ed = StaticData.instance().getCardEdition(parts[1]);
        return ed == null || ed == CardEdition.UNKNOWN ? null : new String[] {"t" + ed.getScryfallCode(), parts[2]};
    }

    static String zone(ZoneType z) {
        if (z == null) {
            return "command";
        }
        return switch (z) {
            case Hand -> "hand";
            case Library -> "library";
            case Battlefield -> "battlefield";
            case Graveyard -> "graveyard";
            case Exile -> "exile";
            case Stack -> "stack";
            default -> "command";
        };
    }
}
