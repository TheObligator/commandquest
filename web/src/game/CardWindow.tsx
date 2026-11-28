// Windows over the table that show cards themselves, big enough to read:
//
// - ShownWindow: cards revealed to you (an opponent's hand, a card someone revealed, a library
//   you searched and found nothing in), in a small window you can move and resize. The game
//   doesn't wait; close it when you've looked. Each reveal is its own window, so several can be
//   open, moved and closed in any order; reveals from one effect share a window, a section per
//   player (shownQueue).
//
// Choosing cards from a library you're searching, a graveyard or exile is the pick window
// (PickDialog).
import { CardBadges, CardFace, usePreview } from "./cards";
import { type Area, useFloatingBox } from "./floatingBox";
import type { ShownSection } from "./shownQueue";
import type { CardView } from "./view";

function Tile({ card, className, onClick, caption }: { card: CardView; className?: string; onClick?: () => void; caption?: React.ReactNode }) {
  const setPreview = usePreview();
  return (
    <figure
      className={className}
      onClick={onClick}
      onMouseEnter={() => setPreview({ card })}
      onMouseLeave={() => setPreview(null)}
    >
      <div className="zv-card">
        <CardFace card={card} knownFaceDown={card.faceDown && !card.hidden} />
        <CardBadges card={card} />
      </div>
      <figcaption>{card.hidden ? <em>Hidden card</em> : card.name}{caption}</figcaption>
    </figure>
  );
}

const REVEAL_KEY = "cq.reveal.box";
/** First time: a small window at the top right, clear of the stack window in the middle. */
const revealDefault = (area: Area) => {
  const w = 300;
  return { x: Math.max(0, area.w - w - 24), y: 80, w, h: 340 };
};

/**
 * Revealed cards in a small window floating over the table: drag it by its title bar, resize it
 * from the corner (both remembered for the next one). The table stays usable while it's open. One
 * section per player whose cards are shown. `cascade`: how many reveal windows were open when this
 * one appeared, so it opens a little down and right of them. `onFocus`: brings it to the front.
 */
export function ShownWindow({ title, sections, cascade, front, onFocus, onClose, nameOf, colorOf }: {
  title: string;
  sections: ShownSection[];
  cascade: number;
  front: boolean;
  onFocus: () => void;
  onClose: () => void;
  nameOf: (playerId: string) => string;
  colorOf: (playerId: string) => string;
}) {
  const { box, ref, startDrag, onResizeEnd } = useFloatingBox(REVEAL_KEY, revealDefault, (cascade % 8) * 28);
  const count = sections.reduce((n, s) => n + s.cards.length, 0);
  return (
    <div
      ref={ref}
      className={front ? "reveal-window rw-front" : "reveal-window"}
      style={{ left: box.x, top: box.y, width: box.w, height: box.h }}
      onPointerDown={onFocus}
      onPointerUp={onResizeEnd}
      role="dialog"
      aria-label={title || "Revealed"}
    >
      <header className="stk-head" onPointerDown={startDrag} title="Drag to move. Resize from the bottom-right corner.">
        <span className="stk-grip" aria-hidden>⠿</span>
        <h3 title={title}>{title || "Revealed"}</h3>
        {count > 1 && <span className="stk-count">{count}</span>}
        <button className="rw-close" aria-label="Close" onClick={onClose}>×</button>
      </header>
      <div className="rw-body">
        {sections.map((s, i) => (
          <section key={s.owner ?? i} className="rw-section">
            {s.owner && (
              <h4 className="rw-owner">
                <span className="rw-dot" style={{ background: colorOf(s.owner) }} aria-hidden />
                {capitalize(nameOf(s.owner))}
                {s.zone && <small>{s.zone}</small>}
              </h4>
            )}
            {s.note && <p className="muted small">{s.note}</p>}
            {s.cards.length > 0 && (
              <div className="zv-grid">
                {s.cards.map((c) => <Tile key={c.id} card={c} />)}
              </div>
            )}
          </section>
        ))}
      </div>
    </div>
  );
}

const capitalize = (s: string) => s.charAt(0).toUpperCase() + s.slice(1);
