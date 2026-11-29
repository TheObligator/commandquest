// The card being dragged on the table, for drop targets to read while it's over them (a
// dragover can't read dataTransfer's contents).

/** Data on a drag that started on a card. */
export interface DragData {
  from: "hand" | "battlefield" | "graveyard" | "exile" | "library";
  seat: string;
  ids: number[];
  /** Several selected cards dragged together off the battlefield: the one grabbed, which goes where it's dropped. */
  grab?: number;
  /** The card's types, so a drop can tell whether it may go onto the battlefield (first card's, for several). */
  types?: string[];
}
export const DRAG_TYPE = "application/x-commandquest-card";
let currentDrag: DragData | null = null;
export const setDrag = (d: DragData | null) => (currentDrag = d);
export const getDrag = () => currentDrag;
