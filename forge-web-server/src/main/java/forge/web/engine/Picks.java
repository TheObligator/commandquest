package forge.web.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.gamemodes.match.input.Input;
import forge.interfaces.IGameController;
import forge.player.PlayerControllerHuman;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Picks made on the table and confirmed together (the browser's {@code picks} message): targets,
 * cards to discard or sacrifice. Each is {@code {card|player|stack: id}}, applied in order as a click
 * on Forge's prompt (so one already chosen comes back out), then OK.
 *
 * <p>All of them go to the prompt that was open when they arrived. Once it closes (Forge finishes
 * targeting as soon as it has enough) or asks a question, the rest are dropped, so none lands on the
 * next prompt (a land clicked while paying mana would tap it). Runs on the UI thread, like a click.
 */
public final class Picks {
    private Picks() {
    }

    /**
     * @param openAsk the seat's open question, if any (a pick that asks something stops the rest)
     * @param ok      presses OK afterwards while the prompt is still open; null: don't
     * @param note    each pick as the single move it stands for ({@code card}, {@code player}, {@code ok}), for combo recording
     */
    public static void apply(Game g, IGameController ctl, Supplier<?> openAsk, JsonNode picks, Runnable ok, Consumer<JsonNode> note) {
        if (!(ctl instanceof PlayerControllerHuman h)) {
            return;
        }
        Input input = h.getInputQueue().getInput();
        if (input == null) {
            return;
        }
        Supplier<Boolean> open = () -> h.getInputQueue().getInput() == input && openAsk.get() == null;
        JsonNodeFactory f = JsonNodeFactory.instance;
        for (JsonNode p : picks) {
            if (!open.get()) {
                return;
            }
            if (p.has("card")) {
                Card card = g.findById(p.path("card").asInt());
                if (card != null) {
                    note.accept(f.objectNode().put("t", "card").put("id", card.getId()));
                    ctl.selectCard(card.getView(), null, null);
                }
            } else if (p.has("player")) {
                Player pl = g.getPlayer(p.path("player").asInt());
                if (pl != null) {
                    note.accept(f.objectNode().put("t", "player").put("id", pl.getId()));
                    ctl.selectPlayer(pl.getView(), null);
                }
            } else if (p.has("stack")) {
                int id = p.path("stack").asInt();
                for (SpellAbilityStackInstance si : g.getStack()) {
                    if (si.getId() == id) {
                        ctl.selectStackItem(si.getView());
                        break;
                    }
                }
            }
        }
        if (ok != null && open.get()) {
            note.accept(f.objectNode().put("t", "ok"));
            ok.run();
        }
    }
}
