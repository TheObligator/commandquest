// Your hand: upright cards in a row from the left. Drag one onto your board or double-click it to
// play it. While choosing cards to put on the bottom after a mulligan, clicking selects instead.
// Drag cards along the hand to sort it (several selected cards move as a block); while you drag,
// see-through copies show where they'll go.
import { useRef, useState } from "react";
import { CardFace, CostOverlay, PTOverlay, previewFor, usePreview } from "./cards";
import { GainedMarks } from "./GainedMarks";
import { isMarkClick, useMarks, useMarquee } from "./marks";
import { DRAG_TYPE, getDrag, setDrag, stackDragImage, type DragData } from "./drag";
import { moveInHand, orderHand } from "./handOrder";
import type { OpenMenu } from "./TableBoard";
import { type MoveCards, useZoneDrop } from "./zoneDrop";
import type { CardView } from "./view";

export function HandBar(props: {
  cards: CardView[];
  viewer: string;
  nameOf: (id: string) => string;
  selecting: boolean;
  selected: number[];
  onToggleSelect: (id: number) => void;
  onPlay: (id: number) => void;
  /** Single click (live games: Forge decides what it does, e.g. play or choose the card). */
  onClick?: (id: number) => void;
  /** Cards that can be picked right now. */
  selectable?: Set<number>;
  /** Cards chosen so far for the current prompt (e.g. to put on the bottom after a mulligan). */
  chosen?: Set<number>;
  /** Cards you can use right now. */
  playable?: Set<number>;
  onMenu?: OpenMenu;
  /** Free play: cards dragged here from your board or a zone window go to your hand. */
  onMoveCards?: MoveCards;
  /** Your order for the hand (card ids), and a new one after you drag cards along it. */
  order: number[];
  onReorder: (order: number[]) => void;
}) {
  const setPreview = usePreview();
  const { over, dropProps } = useZoneDrop("hand", props.viewer, props.onMoveCards);
  const marks = useMarks();
  const { onMouseDown, marquee } = useMarquee();
  const cardsRef = useRef<HTMLDivElement>(null);
  const shown = orderHand(props.cards, props.order);
  /** While cards from your hand are dragged over it: where they'd go, before the nth other card. */
  const [insertAt, setInsertAt] = useState<number | null>(null);
  const drag = insertAt !== null ? getDrag() : null;
  const moving = new Set(drag?.ids ?? []);
  const rest = shown.filter((c) => !moving.has(c.id));
  const sorting = (d: DragData | null) => !!d && d.from === "hand" && d.seat === props.viewer && !props.selecting;
  /** The place among the cards not being moved that the pointer is at: past the middle of how many. */
  const placeAt = (x: number) => {
    let n = 0;
    for (const el of cardsRef.current?.querySelectorAll<HTMLElement>("[data-card-ids]") ?? []) {
      if (moving.has(Number(el.dataset.cardIds)) || getDrag()?.ids.includes(Number(el.dataset.cardIds))) continue;
      const r = el.getBoundingClientRect();
      if (x > r.left + r.width / 2) n++;
    }
    return n;
  };
  const dragProps = {
    onDragOver: (e: React.DragEvent) => {
      if (!sorting(getDrag())) return dropProps.onDragOver?.(e);
      e.preventDefault();
      e.dataTransfer.dropEffect = "move";
      const at = placeAt(e.clientX);
      if (at !== insertAt) setInsertAt(at);
    },
    onDragLeave: (e: React.DragEvent) => {
      if (!e.currentTarget.contains(e.relatedTarget as Node)) setInsertAt(null);
      dropProps.onDragLeave?.(e);
    },
    onDrop: (e: React.DragEvent) => {
      const d = getDrag();
      if (!sorting(d) || !d) return dropProps.onDrop?.(e);
      e.preventDefault();
      setInsertAt(null);
      props.onReorder(moveInHand(shown.map((c) => c.id), d.ids, placeAt(e.clientX)));
    },
  };
  const ghosts = insertAt === null ? [] : shown.filter((c) => moving.has(c.id));
  return (
    <div className={`hand-bar${over ? " drop" : ""}`} aria-label={`Your hand, ${props.cards.length} cards`} onMouseDown={onMouseDown} {...dropProps} {...dragProps}>
      {marquee}
      <span className="hand-label">Hand · {props.cards.length}</span>
      <div className="hand-cards" ref={cardsRef}>
        {/* Where the dragged cards would go: flex order puts them before the nth other card. */}
        {ghosts.map((c) => (
          <div key={`ghost-${c.id}`} className="hand-card hand-ghost" style={{ order: 2 * insertAt! + 1 }} aria-hidden>
            <CardFace card={c} />
          </div>
        ))}
        {shown.map((c) => {
          const selected = props.selected.includes(c.id);
          // Which pick this card is (1, 2, ...), shown on it when you're choosing several.
          const pick = props.chosen?.has(c.id) && props.chosen.size > 1 ? [...props.chosen].indexOf(c.id) + 1 : 0;
          return (
            <button
              key={c.id}
              style={insertAt === null ? undefined : { order: moving.has(c.id) ? 0 : 2 * rest.indexOf(c) + 2 }}
              className={`hand-card${insertAt !== null && moving.has(c.id) ? " leaving" : ""}${selected ? " selected" : ""}${props.selectable?.has(c.id) ? " selectable" : ""}${props.chosen?.has(c.id) ? " chosen" : ""}${!props.selecting && props.playable?.has(c.id) ? " playable" : ""}${marks.marked.has(c.id) ? " marked" : ""}`}
              data-card-ids={c.id}
              data-pick={pick || undefined}
              draggable={!props.selecting}
              aria-pressed={props.selecting ? selected : undefined}
              aria-label={props.selecting ? "Put this on the bottom" : props.onClick ? `${c.name}: click or drag to your board to play it, right-click for more` : `${c.name}: drag to your board or double-click to play`}
              onDragStart={(e) => {
                // A selected card takes the rest of the selected cards in your hand with it.
                const group = marks.marked.has(c.id) ? shown.filter((x) => marks.marked.has(x.id)) : [];
                const d: DragData = group.length > 1
                  ? { from: "hand", seat: props.viewer, ids: group.map((x) => x.id), grab: c.id, types: c.types }
                  : { from: "hand", seat: props.viewer, ids: [c.id], types: c.types };
                setDrag(d);
                if (group.length > 1) {
                  const others = [...(cardsRef.current?.querySelectorAll<HTMLElement>("[data-card-ids]") ?? [])]
                    .filter((el) => el !== e.currentTarget && d.ids.includes(Number(el.dataset.cardIds)));
                  stackDragImage(e, e.currentTarget, others, d.ids.length);
                }
                e.dataTransfer.setData(DRAG_TYPE, JSON.stringify(d));
                e.dataTransfer.effectAllowed = "move";
                setPreview(null);
              }}
              onDragEnd={() => (setDrag(null), setInsertAt(null))}
              onClick={(e) => {
                if (props.selecting) return props.onToggleSelect(c.id);
                if (isMarkClick(e)) return marks.toggle([c.id]); // select several for one right-click menu
                props.onClick?.(c.id);
              }}
              onDoubleClick={() => !props.selecting && !props.onClick && props.onPlay(c.id)}
              onContextMenu={props.onMenu && !props.selecting ? (e) => props.onMenu!(e, { kind: "card", card: c, where: "hand" }) : undefined}
              onMouseEnter={() => setPreview(previewFor(c, props.viewer, props.nameOf))}
              onMouseLeave={() => setPreview(null)}
            >
              <CardFace card={c} />
              <CostOverlay card={c} />
              <PTOverlay card={c} />
              <GainedMarks gained={c.gained} own={c.keywords} battlefield={false} />
            </button>
          );
        })}
      </div>
    </div>
  );
}
