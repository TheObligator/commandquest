// Two piles of cards (Fact or Fiction and the like), in a ChoiceWindow:
// - SplitWindow (ask kind "split"): you split the cards into two piles for someone else's spell.
//   Click a card to send it to the other pile, drag it, or box-select several and drag them.
// - PickPileWindow (ask kind "piles"): someone split the cards; take one pile. A face-down pile
//   shows only how many cards it has.
import { useState } from "react";
import { CardBack, CardBadges, CardFace, previewFor, usePreview } from "./cards";
import { ChoiceWindow, placeIn, useCardMoves } from "./ChoiceWindow";
import type { WindowProps } from "./DecisionWindow";
import type { AskOption } from "./useLiveGame";
import type { CardView } from "./view";

/** An option's card (a stand-in with its name when the server sent none). */
const cardOf = (o: AskOption, i: number): CardView => o.card ?? ({ id: o.cardId ?? -1 - i, owner: "", controller: "", zone: "library", name: o.label } as CardView);

/** Who it's from: the player the server named, else the source card's controller. */
export const fromOf = (p: WindowProps) => {
  const player = p.ask.from ?? p.ask.card?.controller;
  return player ? { player, viewer: p.viewer, nameOf: p.nameOf, colorOf: p.colorOf } : undefined;
};

function Tile({ card, viewer, nameOf, extra }: { card: CardView; viewer: string; nameOf: (id: string) => string; extra?: React.HTMLAttributes<HTMLElement> & { [k: string]: unknown } }) {
  const setPreview = usePreview();
  const { className, ...rest } = extra ?? {};
  return (
    <figure className={`cw-card${className ? ` ${className}` : ""}`} onMouseEnter={() => setPreview(previewFor(card, viewer, nameOf))} onMouseLeave={() => setPreview(null)} {...rest}>
      <div className="cw-img">
        <CardFace card={card} knownFaceDown={card.faceDown && !card.hidden} />
        <CardBadges card={card} />
      </div>
      <figcaption>{card.hidden ? <em>Hidden card</em> : card.name}</figcaption>
    </figure>
  );
}

export function SplitWindow(props: WindowProps) {
  const { ask, viewer, nameOf } = props;
  const opts = ask.options ?? [];
  const cards = opts.map(cardOf);
  const index = new Map(cards.map((c, i) => [c.id, i]));
  // Everything starts in pile 1; move cards to pile 2.
  const [piles, setPiles] = useState<[number[], number[]]>(() => [cards.map((c) => c.id), []]);
  const moves = useCardMoves<"1" | "2">({
    move: (ids, z, at) => setPiles(([a, b]) => (z === "1" ? [placeIn(a, ids, at), b.filter((x) => !ids.includes(x))] : [a.filter((x) => !ids.includes(x)), placeIn(b, ids, at)])),
    clickTo: (id) => (piles[0].includes(id) ? "2" : "1"),
    ordered: () => true,
  });
  const chooser = ask.chooser ? (ask.chooser === viewer ? "You" : nameOf(ask.chooser)) : null;
  const pile = (z: "1" | "2", ids: number[]) => (
    <section className={`cw-pile${moves.over?.zone === z ? " over" : ""}`} {...moves.zone(z)}>
      <h4>Pile {z} <span>· {ids.length} card{ids.length === 1 ? "" : "s"}</span></h4>
      <div className="cw-row">
        {ids.map((id) => {
          const c = cards[index.get(id)!];
          const m = moves.card(id);
          return <Tile key={id} card={c} viewer={viewer} nameOf={nameOf} extra={{ ...m, className: moves.selected.has(id) ? "sel" : undefined, title: `Click to move it to pile ${z === "1" ? 2 : 1}, or drag it. Shift-click or drag a box to pick several.` }} />;
        })}
        {!ids.length && <p className="cw-empty">Drag cards here.</p>}
      </div>
    </section>
  );
  return (
    <ChoiceWindow
      title={ask.title || "Split into two piles"}
      sub={<>{chooser ? `${chooser} ${chooser === "You" ? "choose" : "chooses"} one pile. ` : ""}Click a card to move it to the other pile, drag it, or drag a box around several and move them together.</>}
      source={ask.card}
      from={fromOf(props)}
      onHide={props.onHide}
      wide
      buttons={
        <>
          <button className="btn small ghost" onClick={props.onHide}>Look at the table</button>
          <button className="btn small" onClick={() => props.onAnswer(piles[0].map((id) => index.get(id)!))}>Done</button>
        </>
      }
    >
      <div className="cw-piles two" onPointerDown={moves.onPointerDown}>
        {pile("1", piles[0])}
        {pile("2", piles[1])}
      </div>
      {moves.marquee}
    </ChoiceWindow>
  );
}

export function PickPileWindow(props: WindowProps) {
  const { ask, viewer, nameOf } = props;
  const opts = ask.options ?? [];
  const [n1, n2] = ask.sizes ?? [0, 0];
  const [show1, show2] = ask.shown ?? [true, true];
  const cards = opts.map(cardOf);
  const first = show1 ? cards.slice(0, n1) : [];
  const second = show2 ? cards.slice(show1 ? n1 : 0) : [];
  const pile = (i: 0 | 1, n: number, shown: boolean, list: CardView[]) => (
    <section className="cw-pile">
      <h4>Pile {i + 1} <span>· {n} card{n === 1 ? "" : "s"}{shown ? "" : " · face down"}</span></h4>
      <div className="cw-row">
        {shown
          ? list.map((c) => <Tile key={c.id} card={c} viewer={viewer} nameOf={nameOf} />)
          : Array.from({ length: n }, (_, k) => <figure key={k} className="cw-card"><div className="cw-img"><CardBack /></div></figure>)}
        {!n && <p className="cw-empty">No cards</p>}
      </div>
      <div className="cw-take">
        <button className="btn small" onClick={() => props.onAnswer([i])}>Take pile {i + 1}</button>
      </div>
    </section>
  );
  return (
    <ChoiceWindow
      title={ask.title || "Choose a pile"}
      sub={ask.message}
      source={ask.card}
      from={fromOf(props)}
      onHide={props.onHide}
      wide
      buttons={<button className="btn small ghost" onClick={props.onHide}>Look at the table</button>}
    >
      <div className="cw-piles two">
        {pile(0, n1, show1, first)}
        {pile(1, n2, show2, second)}
      </div>
    </ChoiceWindow>
  );
}
