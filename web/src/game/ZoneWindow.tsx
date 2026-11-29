// A graveyard, an exile or the top of a library in a window of its own over the table, open while
// you play (⧉ on the zone, its right-click menu, or "Pop out" in the full list). Several can be
// open; drag one by its title, resize it from the corner (remembered per kind of zone, yours or
// someone else's). It follows the game: the top-of-library window shows whatever the top card is
// now. Cards work as on the table (click to use, right-click, Shift-click, hover to zoom), and in
// free play your own drag out onto your board, hand or another zone, and other cards drag in.
import { useMarquee } from "./marks";
import type { PopZone } from "./SeatBoard";
import type { TableCards } from "./TableBoard";
import { type Area, useFloatingBox } from "./floatingBox";
import { useCardFilter, ZoneCard } from "./ZoneViewer";
import type { CardView } from "./view";
import { type MoveCards, useZoneDrop } from "./zoneDrop";

const title = (zone: PopZone, whose: string) =>
  zone === "library" ? `${whose} top card` : `${whose} ${zone}`;

/**
 * First time: next to the zone's tile on the table (above it, or below when there's no room), so
 * it opens where you clicked; later windows of the same kind cascade (`shift`).
 */
const place = (owner: string, zone: PopZone) => (area: Area) => {
  const w = zone === "library" ? 210 : Math.min(400, area.w - 32);
  const h = zone === "library" ? 300 : 330;
  const tile = document.querySelector(`[data-zone-tile="${CSS.escape(`${owner}:${zone}`)}"]`)?.getBoundingClientRect();
  if (!tile) return { x: Math.max(0, area.w - w - 300), y: Math.max(0, Math.round(area.h * 0.18)), w, h };
  const x = Math.min(Math.max(8, tile.right - w), area.w - w - 8);
  const y = tile.top - h - 8 >= 8 ? tile.top - h - 8 : Math.min(tile.bottom + 8, area.h - h - 8);
  return { x, y: Math.max(8, y), w, h };
};

export function ZoneWindow(props: {
  owner: string;
  zone: PopZone;
  /** "Your" / "Bob's". */
  whose: string;
  /** Top last for graveyard and exile; the top card alone (or none) for a library. */
  cards: CardView[];
  viewer: string;
  nameOf: (id: string) => string;
  table: TableCards;
  /** Cascade: how many windows were opened before this one. */
  index: number;
  front: boolean;
  onFocus: () => void;
  onClose: () => void;
  /** Back to the full-screen list. */
  onExpand?: () => void;
  onMoveCards?: MoveCards;
}) {
  const { owner, zone, table } = props;
  const mine = owner === props.viewer;
  const { box, ref, startDrag, onResizeEnd } = useFloatingBox(`cq.zonewin.${zone}.${mine ? "mine" : "theirs"}`, place(owner, zone), props.index * 24);
  const all = zone === "library" ? props.cards : [...props.cards].reverse(); // top first
  const { query, setQuery, filter, cards } = useCardFilter(all);
  const { onMouseDown, marquee } = useMarquee();
  const move = mine ? props.onMoveCards : undefined;
  const { over, dropProps } = useZoneDrop(zone, owner, move);
  const group = all.map((c) => c.id);
  return (
    <div
      ref={ref}
      className={`reveal-window zone-window zw-${zone}${props.front ? " rw-front" : ""}${over ? " drop" : ""}`}
      style={{ left: box.x, top: box.y, width: box.w, height: box.h }}
      onPointerUp={onResizeEnd}
      onPointerDown={props.onFocus}
      role="dialog"
      aria-label={title(zone, props.whose)}
      {...dropProps}
    >
      <header className="stk-head" onPointerDown={startDrag} title="Drag to move. Resize from the bottom-right corner.">
        <span className="stk-grip" aria-hidden>⋮⋮</span>
        <h3>{title(zone, props.whose)}</h3>
        {zone !== "library" && <span className="stk-count">{props.cards.length}</span>}
        {props.onExpand && <button className="rw-close" onClick={props.onExpand} title="Open the full list" aria-label="Open the full list">⤢</button>}
        <button className="rw-close" onClick={props.onClose} title="Close" aria-label="Close">×</button>
      </header>
      {all.length > 8 && (
        <div className="zw-filter">
          <input type="search" value={query} onChange={(e) => setQuery(e.target.value)} placeholder="Find a card…" aria-label="Filter these cards by name or Scryfall search" />
          {typeof filter !== "function" && <small className="zv-error">{filter.error}</small>}
        </div>
      )}
      <div className="rw-body" onMouseDown={onMouseDown}>
        {marquee}
        {cards.length ? (
          <div className="zv-grid">
            {cards.map((c) => (
              <ZoneCard key={c.id} card={c} viewer={props.viewer} nameOf={props.nameOf} onCardClick={table.onCardClick}
                playable={table.playable} selectable={table.selectable} chosen={table.chosen} onMenu={table.onMenu}
                drag={move ? { from: zone, seat: owner, group } : undefined} />
            ))}
          </div>
        ) : (
          <p className="muted small">
            {zone === "library" ? "You can't see the top card right now. It shows here whenever you can." : query.trim() && all.length ? "No cards match." : "Empty."}
          </p>
        )}
      </div>
    </div>
  );
}
