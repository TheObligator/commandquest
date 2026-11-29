// What other cards changed about a card (Opalescence, Blood Moon, Kenrith's Transformation…), from
// the server's `typeLine` / `typeNew` / `abilityText` / `changedBy`: its type line now over the
// printed type bar, and when it lost abilities, a cover over its text box with what it can do now.
import { abilityShort, typeShort } from "./changed";
import { SymText } from "./GainedMarks";
import type { CardView } from "./view";

/** Whether a card has anything to show here. */
export function hasChanges(card: CardView): boolean {
  return !card.hidden && (card.typeLine !== undefined || card.abilityText !== undefined);
}

/** On a card (board, zoom): the type bar and text box covers. Positioned for the usual card frame. */
export function ChangedMarks({ card, source }: { card: CardView; source?: boolean }) {
  if (!hasChanges(card)) return null;
  const by = card.changedBy?.join(", ");
  return (
    <>
      {card.typeLine !== undefined && (
        <span className="ct-line" aria-label={`Type now: ${card.typeLine}`}>
          <span className="ct-full">{card.typeLine}</span>
          <span className="ct-short">{typeShort(card)}</span>
        </span>
      )}
      {card.abilityText !== undefined && (
        <span className="ct-text" aria-label={card.abilityText ? `Abilities now: ${card.abilityText}` : "No abilities"}>
          <span className="ct-full">
            {card.abilityText ? <span className="ct-rules"><SymText text={card.abilityText} /></span> : <span>No abilities</span>}
            {source && by && <i>{by}</i>}
          </span>
          <span className="ct-short"><SymText text={abilityShort(card.abilityText)} /></span>
        </span>
      )}
    </>
  );
}

/** "Changed by Blood Moon", under the hover zoom and in card details. */
export function ChangedBy({ card, className }: { card: CardView; className?: string }) {
  if (!hasChanges(card) || !card.changedBy?.length) return null;
  return <p className={className ?? "ct-by"}>Changed by <b>{card.changedBy.join(", ")}</b></p>;
}
