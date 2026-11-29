// Exiled cards you may play (impulse draw, Light Up the Stage, Gonti…), in a window like your hand's
// but plainly not your hand: a violet "From exile" window with an EXILE band on each card, how long
// you have and what let you play it. It starts on top of your hand at the right; drag it by its
// title, resize it from the corner (both remembered). "Hide" tucks it away until a new card comes.
// Cards act like they do on the table: click to play, right-click for the menu, green glow when
// you can use them right now.
import { CardBadges, CardFace, usePreview } from "./cards";
import { isMarkClick, useMarks } from "./marks";
import type { TableCards } from "./TableBoard";
import { type Area, useFloatingBox } from "./floatingBox";
import type { CardView, ExilePlay } from "./view";

export interface ExileEntry extends ExilePlay {
  card: CardView;
}

const KEY = "cq.exile.box";
/** First time: on top of your hand, at the right. */
const place = (area: Area) => {
  const w = Math.min(430, area.w - 32);
  const h = 300;
  const hand = document.querySelector(".hand-bar")?.getBoundingClientRect();
  const bottom = hand ? hand.top + 24 : area.h - 200;
  const right = hand ? hand.right : area.w - 16;
  return { x: Math.max(0, right - w - 8), y: Math.max(0, bottom - h), w, h };
};

export function ExileWindow({ entries, table, viewer, nameOf, colorOf, onHide }: {
  entries: ExileEntry[];
  table: TableCards;
  viewer: string;
  nameOf: (playerId: string) => string;
  colorOf: (playerId: string) => string;
  onHide: () => void;
}) {
  const { box, ref, startDrag, onResizeEnd } = useFloatingBox(KEY, place);
  return (
    <div
      ref={ref}
      className="reveal-window exile-window"
      style={{ left: box.x, top: box.y, width: box.w, height: box.h }}
      onPointerUp={onResizeEnd}
      role="dialog"
      aria-label="Exiled cards you may play"
    >
      <header className="stk-head" onPointerDown={startDrag} title="Drag to move. Resize from the bottom-right corner.">
        <span className="xw-icon" aria-hidden>✦</span>
        <h3>From exile <small>you may play these · not in your hand</small></h3>
        <span className="stk-count">{entries.length}</span>
        <button className="xw-hide" onClick={onHide} title="Hide until a new card is exiled for you to play. The rail has a button to bring it back.">Hide</button>
      </header>
      <div className="rw-body">
        <div className="zv-grid">
          {entries.map((e) => <Tile key={e.id} entry={e} table={table} viewer={viewer} nameOf={nameOf} colorOf={colorOf} />)}
        </div>
      </div>
    </div>
  );
}

function Tile({ entry, table, viewer, nameOf, colorOf }: { entry: ExileEntry; table: TableCards; viewer: string; nameOf: (id: string) => string; colorOf: (id: string) => string }) {
  const setPreview = usePreview();
  const marks = useMarks();
  const { card } = entry;
  const id = card.id;
  const theirs = card.owner !== viewer;
  const className = [table.playable?.has(id) && "playable", table.selectable?.has(id) && "selectable", table.chosen?.has(id) && "chosen", marks.marked.has(id) && "marked"].filter(Boolean).join(" ") || undefined;
  const note = [entry.until, entry.from && `from ${entry.from}`].filter(Boolean).join(" · ");
  return (
    <figure
      className={className}
      data-card-ids={id}
      onMouseEnter={() => setPreview({ card, note: note || undefined })}
      onMouseLeave={() => setPreview(null)}
      onContextMenu={(e) => table.onMenu(e, { kind: "card", card, where: "zone" })}
      onClick={(e) => {
        if (isMarkClick(e)) return marks.toggle([id]);
        if (table.onCardClick && (table.playable?.has(id) || table.selectable?.has(id) || table.chosen?.has(id))) table.onCardClick(id);
      }}
    >
      <div className="zv-card xw-card">
        <CardFace card={card} knownFaceDown={card.faceDown && !card.hidden} />
        <CardBadges card={card} />
        <span className="xw-band" aria-hidden>Exile</span>
      </div>
      <figcaption>
        {entry.until && <span className={entry.soon ? "xw-chip soon" : "xw-chip"}>{entry.until}</span>}
        {entry.from && <small className="xw-from">from {entry.from}</small>}
        {theirs && (
          <small className="xw-owner">
            <span className="rw-dot" style={{ background: colorOf(card.owner) }} aria-hidden />
            {nameOf(card.owner)}'s card
          </small>
        )}
      </figcaption>
    </figure>
  );
}
