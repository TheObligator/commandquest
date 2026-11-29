// Dragging your cards between your zones by hand: out of a zone window (graveyard, exile, the top
// of your library) onto your battlefield, hand or another zone, and from your board or hand into
// one. The table moves them with `onMoveCards` (free play); without it nothing is a drop target.
import { useState } from "react";
import { getDrag, type DragData } from "./drag.ts";
import { isPermanentCard } from "./view.ts";

/** Where cards can be dropped. */
export type MoveTo = "battlefield" | "hand" | "graveyard" | "exile" | "library";

export type MoveCards = (ids: number[], to: MoveTo) => void;

/** Can this drag be dropped into `to` on `seat`'s side? Only your own cards, and not where they already are. */
export function canDrop(d: DragData | null, to: MoveTo, seat: string, onMove?: MoveCards): boolean {
  if (!d || !onMove || d.seat !== seat || d.from === to) return false;
  if (to === "battlefield") return d.from !== "hand" && isPermanentCard(d);
  return true;
}

/** Props for a drop target (a zone tile, a zone window, your hand) and whether a card is over it. */
export function useZoneDrop(to: MoveTo, seat: string, onMove?: MoveCards) {
  const [over, setOver] = useState(false);
  if (!onMove) return { over: false, dropProps: {} };
  return {
    over,
    dropProps: {
      onDragOver: (e: React.DragEvent) => {
        if (!canDrop(getDrag(), to, seat, onMove)) return;
        e.preventDefault();
        e.dataTransfer.dropEffect = "move";
        if (!over) setOver(true);
      },
      onDragLeave: (e: React.DragEvent) => {
        if (!e.currentTarget.contains(e.relatedTarget as Node)) setOver(false);
      },
      onDrop: (e: React.DragEvent) => {
        setOver(false);
        const d = getDrag();
        if (!d || !canDrop(d, to, seat, onMove)) return;
        e.preventDefault();
        e.stopPropagation();
        onMove(d.ids, to);
      },
    },
  };
}
