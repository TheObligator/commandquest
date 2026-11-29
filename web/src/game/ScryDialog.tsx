// Scry or surveil: the top cards of your library, each kept on top (in the order shown, left is
// the top card) or put away (to the bottom for scry, the graveyard for surveil). By hand (free
// play) the server does it as Forge's own scry or surveil, so triggers on them happen. When a
// card's scry or surveil asks (`forced`), it has to be answered: no Cancel, and closing the
// window only hides it until the rail brings it back.
//
// A ChoiceWindow: click a card to send it to the other row, drag cards to reorder or move them,
// or drag a box around several and move them together. The ◀ ▶ buttons also reorder.
import { useState } from "react";
import { CardFace, usePreview } from "./cards";
import { type ChoiceFrom, ChoiceWindow, placeIn, useCardMoves } from "./ChoiceWindow";
import type { CardView } from "./view";

export type ArrangeKind = "scry" | "surveil";

export function ScryDialog({ kind, cards, onClose, onApply, forced, source, from }: {
  kind: ArrangeKind;
  /** The top cards of your library, top first. */
  cards: CardView[];
  onClose: () => void;
  onApply: (top: number[], away: number[]) => void;
  /** The game is waiting on this: no Cancel; closing only hides the window. */
  forced?: boolean;
  /** The card doing it, and whose it is (the title bar). */
  source?: CardView;
  from?: ChoiceFrom;
}) {
  const [top, setTop] = useState<number[]>(() => cards.map((c) => c.id));
  const [away, setAway] = useState<number[]>([]);
  const setPreview = usePreview();
  const byId = new Map(cards.map((c) => [c.id, c]));
  const moves = useCardMoves<"top" | "away">({
    move: (ids, z, at) => {
      if (z === "top") {
        setTop((t) => placeIn(t, ids, at));
        setAway((a) => a.filter((x) => !ids.includes(x)));
      } else {
        setAway((a) => placeIn(a, ids, at));
        setTop((t) => t.filter((x) => !ids.includes(x)));
      }
    },
    clickTo: (id) => (top.includes(id) ? "away" : "top"),
    ordered: () => true,
  });
  const nudge = (id: number, d: -1 | 1) => setTop((t) => {
    const i = t.indexOf(id);
    const j = i + d;
    if (j < 0 || j >= t.length) return t;
    const n = [...t];
    [n[i], n[j]] = [n[j], n[i]];
    return n;
  });
  const tile = (id: number, controls?: React.ReactNode) => {
    const c = byId.get(id);
    if (!c) return null;
    return (
      <figure key={id} className={`cw-card${moves.selected.has(id) ? " sel" : ""}`} {...moves.card(id)} onMouseEnter={() => setPreview({ card: c })} onMouseLeave={() => setPreview(null)}
        title={top.includes(id) ? `Click to put it ${kind === "scry" ? "on the bottom" : "into the graveyard"}, or drag it` : "Click to keep it on top, or drag it"}>
        <div className="cw-img"><CardFace card={c} /></div>
        <figcaption>{c.name}</figcaption>
        {controls && <div className="cw-ctrls" onClick={(e) => e.stopPropagation()}>{controls}</div>}
      </figure>
    );
  };
  const title = `${kind === "scry" ? "Scry" : "Surveil"} ${cards.length}`;
  const zone = (z: "top" | "away", label: React.ReactNode, ids: number[], body: React.ReactNode) => (
    <section className={`cw-pile${moves.over?.zone === z ? " over" : ""}`} {...moves.zone(z)}>
      <h4>{label}</h4>
      <div className="cw-row">
        {body}
        {!ids.length && <p className="cw-empty">Nothing: drag cards here.</p>}
      </div>
    </section>
  );
  return (
    <ChoiceWindow
      title={source?.name ? `${title} · ${source.name}` : title}
      sub="Click a card to move it to the other row, drag to reorder, or drag a box around several and move them together."
      source={source}
      from={from}
      onHide={onClose}
      buttons={
        <>
          <button className="btn small ghost" onClick={onClose}>{forced ? "Look at the table" : "Cancel"}</button>
          <button className="btn small" onClick={() => (onApply(top, away), onClose())}>Done</button>
        </>
      }
    >
      <div className="cw-piles" onPointerDown={moves.onPointerDown}>
        {zone("top", <>On top {top.length > 1 && <span>· left is the top card</span>}</>, top,
          top.map((id, i) => tile(id, top.length > 1 && <>
            <button className="cw-nudge" aria-label="Move up (nearer the top)" disabled={i === 0} onClick={() => nudge(id, -1)}>◀</button>
            <button className="cw-nudge" aria-label="Move down" disabled={i === top.length - 1} onClick={() => nudge(id, 1)}>▶</button>
          </>)))}
        {zone("away", kind === "scry" ? <>On the bottom {away.length > 1 && <span>· left goes first</span>}</> : "Into the graveyard", away, away.map((id) => tile(id)))}
      </div>
      {moves.marquee}
    </ChoiceWindow>
  );
}
