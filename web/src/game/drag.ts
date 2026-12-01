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

/**
 * The picture under the pointer while dragging several cards: the grabbed card on top of up to two
 * of the others, with how many cards are moving. `grabbed` and `others` are card images to copy.
 */
export function stackDragImage(e: React.DragEvent, grabbed: HTMLElement, others: HTMLElement[], count: number) {
  const rect = grabbed.getBoundingClientRect();
  // Its unturned size (a tapped card is turned sideways on the board, but not in the picture).
  const [w, h] = [grabbed.offsetWidth, grabbed.offsetHeight];
  const box = document.createElement("div");
  box.className = "drag-stack";
  box.style.width = `${w}px`;
  box.style.height = `${h}px`;
  [...others.slice(0, 2).reverse(), grabbed].forEach((el, i, all) => {
    const copy = el.cloneNode(true) as HTMLElement;
    const off = (all.length - 1 - i) * 4;
    Object.assign(copy.style, { position: "absolute", left: `${off}px`, top: `${off}px`, width: `${w}px`, height: `${h}px`, transform: "none", opacity: "1", outline: "none" });
    box.append(copy);
  });
  const badge = document.createElement("span");
  badge.className = "drag-count";
  badge.textContent = `${count} cards`;
  box.append(badge);
  document.body.append(box);
  e.dataTransfer.setDragImage(box, Math.min(w, e.clientX - rect.left), Math.min(h, e.clientY - rect.top));
  setTimeout(() => box.remove(), 0);
}
