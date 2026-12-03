package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import forge.game.Game;
import forge.game.GameLogEntryType;
import forge.game.card.Card;
import forge.game.cost.CostPart;
import forge.game.cost.CostSacrifice;
import forge.game.event.GameEventCardStatsChanged;
import forge.game.event.GameEventPlayerStatsChanged;
import forge.game.event.GameEventSnapshotRestored;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.undo.GameMemento;
import forge.game.zone.ZoneType;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import org.tinylog.Logger;

/**
 * Taking back a Treasure (Lotus Petal, Gold…) sacrificed for mana, like untapping a land whose mana is unspent
 * ({@link ManaUndo}). Clicking such a card at your priority saves the game first ({@link #capture}); while its mana
 * is still in your pool, the table shows it faded where it was ({@link #annotate}) and clicking that puts the game
 * back as it was ({@link #undo}):
 * <ul>
 * <li>{@code free}: nothing else happened because of it (nothing went on the stack), so it's simply undone, whatever
 * the game's rewind setting;</li>
 * <li>{@code rewind}: sacrificing it set something off ("whenever you sacrifice…"), so it's a rewind to just before
 * it: allowed by the game's rewind setting, and agreed by the other players like any rewind.</li>
 * </ul>
 */
public final class SacUndo {
    private SacUndo() {
    }

    /** The game just before {@code who} sacrificed {@code card} for mana. */
    private record Taken(Card card, SpellAbility ability, int index, ObjectNode json, GameMemento memento,
            Rewind.CombatState combat, int logSize, int stackSize, int turn, PhaseType phase, int rewindPoint) {
    }

    private static final Map<Player, Taken> TAKEN = Collections.synchronizedMap(new WeakHashMap<>());

    /** How the latest one can be taken back now: "free", "rewind", or null. */
    public static String how(Game g, Player me, Rewind rewind) {
        Taken t = me == null ? null : TAKEN.get(me);
        if (t == null || g == null) {
            return null;
        }
        var ph = g.getPhaseHandler();
        Card now = g.findById(t.card().getId());
        boolean gone = now == null || !now.isInZone(ZoneType.Battlefield);
        if (!gone || ph.getTurn() != t.turn() || ph.getPhase() != t.phase() || ph.getPriorityPlayer() != me
                || !ManaUndo.stillFloating(me.getManaPool(), t.ability().getManaPart())) {
            return null;
        }
        if (g.getStack().size() == t.stackSize() && !g.getStack().hasSimultaneousStackEntries()) {
            return "free";
        }
        if (rewind != null && t.rewindPoint() >= 0
                && rewind.options(me).stream().anyMatch(o -> o.point() == t.rewindPoint() && Rewind.TIMELINE.equals(o.kind()))) {
            return "rewind";
        }
        return null;
    }

    /**
     * It can't come back any more: the step moved on. (Not "its mana is spent": between the sacrifice and the mana
     * there's a moment the table is shown with neither.)
     */
    private static boolean stale(Game g, Player me, Taken t) {
        var ph = g.getPhaseHandler();
        return ph.getTurn() != t.turn() || ph.getPhase() != t.phase();
    }

    /** Its mana ability that sacrifices it, if {@code me} could use it now; else null. */
    public static boolean sacForManaNow(Card c, Player me) {
        return sacForMana(c, me) != null;
    }

    static SpellAbility sacForMana(Card c, Player me) {
        if (c == null || me == null || c.getController() != me || !c.isInZone(ZoneType.Battlefield) || c.isTapped()) {
            return null;
        }
        for (SpellAbility sa : c.getManaAbilities()) {
            if (sa.getPayCosts() == null) {
                continue;
            }
            for (CostPart part : sa.getPayCosts().getCostParts()) {
                if (part instanceof CostSacrifice && part.payCostFromSource()) {
                    sa.setActivatingPlayer(me);
                    if (sa.canPlay()) {
                        return sa;
                    }
                }
            }
        }
        return null;
    }

    /**
     * {@code me} is about to sacrifice {@code card} for mana at their priority: save the game as it is. Game thread,
     * while Forge waits on their priority. {@code json}: how the card looks on the table, for its faded copy.
     */
    public static void capture(Game g, Player me, Card card, ObjectNode json, Rewind rewind) {
        SpellAbility sa = sacForMana(card, me);
        if (sa == null || json == null) {
            return;
        }
        try {
            GameMemento m = new GameMemento.Recorder().captureStandalone(g);
            int index = me.getCardsIn(ZoneType.Battlefield).indexOf(card);
            int point = rewind == null ? -1 : rewind.newestPoint();
            TAKEN.put(me, new Taken(card, sa, index, json, m, Rewind.CombatState.of(g.getPhaseHandler().getCombat()),
                    g.getGameLog().size(), g.getStack().size(), g.getPhaseHandler().getTurn(), g.getPhaseHandler().getPhase(), point));
            if (rewind != null) {
                rewind.actedNow(me);   // "Undo last action" takes it back too
            }
        } catch (RuntimeException | OutOfMemoryError e) {
            Logger.warn(e, "Couldn't save the game before a sacrifice for mana");
            TAKEN.remove(me);
        }
    }

    /** Is {@code id} the card {@code me} can take back now? */
    public static boolean isIt(Game g, Player me, int id, Rewind rewind) {
        Taken t = me == null ? null : TAKEN.get(me);
        return t != null && t.card().getId() == id && how(g, me, rewind) != null;
    }

    /**
     * Takes it back. Free: puts the game back right away (game thread, while Forge waits on {@code me}'s priority) and
     * returns null. Rewind: asks for it, returning what {@link Rewind#request} says (null when it's under way).
     */
    public static String undo(Game g, Player me, Rewind rewind) {
        String how = how(g, me, rewind);
        Taken t = how == null ? null : TAKEN.remove(me);
        if (t == null) {
            return "It can't be taken back now.";
        }
        if ("rewind".equals(how)) {
            return rewind.request(me, t.rewindPoint());
        }
        g.fireEvent(new GameEventSnapshotRestored(true));
        boolean ok;
        try {
            ok = t.memento().restore();
        } catch (RuntimeException e) {
            Logger.error(e, "Taking back a sacrifice failed");
            ok = false;
        }
        if (ok) {
            if (t.combat() != null) {
                t.combat().restore(g);
            }
            g.getGameLog().truncateTo(t.logSize());
            g.getGameLog().add(GameLogEntryType.INFORMATION, me.getName() + " took back sacrificing " + t.card().getName() + ".");
            g.getTriggerHandler().resetActiveTriggers();
            for (Player p : g.getPlayers()) {
                p.updateAllZonesForView();
                p.updateManaForView();
            }
            g.updateStackForView();
            g.fireEvent(new GameEventCardStatsChanged(g.getCardsInGame()));
            g.fireEvent(new GameEventPlayerStatsChanged(g.getPlayers()));
        }
        g.fireEvent(new GameEventSnapshotRestored(false));
        if (ok && rewind != null) {
            rewind.forgetAfter(t.rewindPoint());   // the moments saved since are gone
        }
        return ok ? null : "It couldn't be taken back.";
    }

    /** Puts the faded copy back on {@code me}'s side of the table while it can be taken back, in a view from {@link ViewJson#game}. */
    static void annotate(Game g, Player me, ObjectNode view, Rewind rewind) {
        String how = how(g, me, rewind);
        Taken t = how == null ? null : TAKEN.get(me);
        if (t == null) {
            Taken old = me == null ? null : TAKEN.get(me);
            if (old != null && stale(g, me, old)) {
                TAKEN.remove(me);   // spent or moved on: let the saved game go
            }
            return;
        }
        for (JsonNode p : view.path("players")) {
            if (!p.path("id").asText().equals(ViewJson.id(me.getView())) || !(p.path("battlefield") instanceof ArrayNode bf)) {
                continue;
            }
            ObjectNode ghost = t.json().deepCopy();
            ghost.remove("tapped");
            ghost.put("ghost", how);
            bf.insert(Math.max(0, Math.min(t.index(), bf.size())), ghost);
        }
    }
}
