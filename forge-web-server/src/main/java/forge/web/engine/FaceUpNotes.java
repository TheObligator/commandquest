package forge.web.engine;

import com.google.common.eventbus.Subscribe;
import forge.game.Game;
import forge.game.GameLogEntryType;
import forge.game.card.Card;
import forge.game.event.GameEventAddLog;
import forge.game.zone.ZoneType;
import forge.item.IPaperCard;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Says what a face-down card really was when it turns face up as a copy of something. Forge logs
 * "AI 2 has unmorphed Jean-Luc Picard, Luminary" after Vesuvan Shapeshifter has already become the
 * copy, so nobody learns a Shapeshifter was there. This adds the line "Vesuvan Shapeshifter was
 * turned face up as a copy of Jean-Luc Picard, Luminary." right after it.
 */
final class FaceUpNotes {
    private static final Pattern TURNED_UP =
            Pattern.compile(" has (?:unmorphed|unmanifested|undisguised|uncloaked) (.+)$");

    private final Game game;

    FaceUpNotes(Game game) {
        this.game = game;
    }

    @Subscribe
    public void on(GameEventAddLog ev) {
        if (ev.message() == null) {
            return;
        }
        Matcher m = TURNED_UP.matcher(ev.message());
        if (!m.find()) {
            return;
        }
        String shown = m.group(1);
        for (Card c : game.getCardsIn(ZoneType.Battlefield)) {
            if (c.wasTurnedFaceUpThisTurn() && shown.equals(c.getDisplayName()) && note(c) != null) {
                // Fired from inside a handler, Guava's event bus delivers it once every subscriber
                // (the game log among them) has this event, so the note lands after Forge's line.
                game.fireEvent(new GameEventAddLog(GameLogEntryType.INFORMATION, note(c), c.getView()));
                return;
            }
        }
    }

    /** "Vesuvan Shapeshifter was turned face up as a copy of X.", or null when {@code c} is what it says it is. */
    static String note(Card c) {
        IPaperCard printed = c.getPaperCard();
        String real = printed == null ? null : printed.getName();
        String shown = c.getDisplayName();
        if (real == null || real.isEmpty() || shown == null || real.equals(shown) || !c.isCloned()) {
            return null;
        }
        return real + " was turned face up as a copy of " + shown + ".";
    }
}
