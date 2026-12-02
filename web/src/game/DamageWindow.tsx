// Assigning an attacker's combat damage (ask kind "damage"): its blockers as cards, in a line you
// can reorder, each with the damage it gets; the player (with trample) at the end of the line.
//
// It opens filled in the way Forge suggests: lethal to each blocker in Forge's order, the rest to
// the player. Drag a blocker (or a box around several, or Shift-click them) to a new spot in the
// line: when the damage can't kill them all, it refills in the new order (lethal to the first,
// then the next, what's left on the next one in line). Click a card for +1, right-click for −1;
// "Lethal" sets it to exactly lethal. Reset goes back to Forge's order and suggestion.
import { useMemo, useState } from "react";
import { CardBadges, CardFace, previewFor, usePreview } from "./cards";
import { ChoiceWindow, placeIn, useCardMoves } from "./ChoiceWindow";
import { defenderOpen, type DamageSpec, fill, killsAll, problem, reordered } from "./damage";
import type { WindowProps } from "./DecisionWindow";
import { fromOf } from "./PilesWindow";

export function DamageWindow(props: WindowProps) {
  const { ask, onAnswer, onHide, viewer, nameOf, colorOf } = props;
  const opts = ask.options ?? [];
  const spec: DamageSpec = useMemo(() => ({
    lethal: opts.map((o) => o.lethal ?? 0),
    defender: opts.findIndex((o) => o.defender),
    amount: ask.amount ?? 0,
    trample: !!ask.trample,
    free: !!ask.free,
    ordered: !!ask.ordered,
  }), [ask]);
  const forgeOrder = useMemo(() => opts.map((_, i) => i).filter((i) => i !== spec.defender), [ask]);
  const [order, setOrder] = useState(forgeOrder);
  const [n, setN] = useState(() => fill(spec, forgeOrder));
  const setPreview = usePreview();

  const moves = useCardMoves<"line">({
    move: (ids, _z, at) => {
      const next = placeIn(order, ids, at);
      setOrder(next);
      setN((cur) => reordered(spec, next, cur));
    },
    ordered: () => true,
    movable: () => !spec.ordered && order.length > 1,
  });

  const sum = n.reduce((a, b) => a + b, 0);
  const left = spec.amount - sum;
  const d = spec.defender;
  const defName = d >= 0 ? (opts[d].playerId ? (opts[d].playerId === viewer ? "you" : nameOf(opts[d].playerId!)) : opts[d].label) : "the player";
  const issue = problem(spec, n, order, defName);
  const open = defenderOpen(spec, n, order);
  const set = (i: number, v: number) => setN((cur) => cur.map((x, j) => (j === i ? Math.max(0, v) : x)));
  const add = (i: number, by: number) => {
    if (by > 0 && (left <= 0 || (i === d && !open))) return;
    set(i, n[i] + by);
  };
  const lethal = (i: number) => set(i, n[i] >= spec.lethal[i] ? spec.lethal[i] : Math.min(spec.lethal[i], n[i] + left));
  const reset = () => {
    setOrder(forgeOrder);
    setN(fill(spec, forgeOrder));
    moves.clear();
  };

  const short = order.filter((i) => n[i] < spec.lethal[i]);
  const tip = order.length > 1 && !spec.ordered
    ? killsAll(spec, order)
      ? "There's enough to kill every blocker."
      : "Drag the blockers to choose which ones die first: the damage refills in that order."
    : "";
  const sub = [
    spec.free ? "Assign it among the blockers and the player as you like (as though it weren't blocked)."
      : spec.trample ? `Trample: damage can go to ${defName} once every blocker has lethal damage.` : "",
    tip,
  ].filter(Boolean).join(" ");

  const at = moves.over?.index;
  const tile = (i: number, pos: number) => {
    const o = opts[i];
    const card = o.card;
    const dead = n[i] >= spec.lethal[i];
    const m = moves.card(i);
    return (
      <div key={i} className="dmg-tile">
        {at === pos && <span className="dmg-drop" aria-hidden />}
        <figure
          {...m}
          className={`cw-card${moves.selected.has(i) ? " sel" : ""}`}
          title="Click: +1. Right-click: −1. Drag to change the order; Shift-click or drag a box to move several."
          onClick={(e) => {
            m.onClick(e);
            if (!(e.shiftKey || e.metaKey || e.ctrlKey)) add(i, 1);
          }}
          onContextMenu={(e) => {
            e.preventDefault();
            add(i, -1);
          }}
          onMouseEnter={() => card && setPreview(previewFor(card, viewer, nameOf))}
          onMouseLeave={() => setPreview(null)}
        >
          <div className={`cw-img${dead ? " dmg-dead" : ""}`}>
            {card ? <CardFace card={card} /> : null}
            {card && <CardBadges card={card} />}
            {order.length > 1 && <span className="dmg-ord">{pos + 1}</span>}
            <span className={`dmg-n${n[i] ? "" : " zero"}`}>{n[i]}</span>
          </div>
          <figcaption>{o.label}</figcaption>
        </figure>
        <span className={`dmg-tag${dead ? " lethal" : ""}`}>
          {dead ? `Lethal (${spec.lethal[i]})${n[i] > spec.lethal[i] ? ` +${n[i] - spec.lethal[i]}` : ""}` : `Lethal is ${spec.lethal[i]} · ${spec.lethal[i] - n[i]} more`}
        </span>
        <div className="cw-ctrls">
          <button className="cw-nudge" aria-label={`Less to ${o.label}`} disabled={n[i] <= 0} onClick={() => add(i, -1)}>−</button>
          <button className="cw-nudge" aria-label={`More to ${o.label}`} disabled={left <= 0} onClick={() => add(i, 1)}>+</button>
          <button className="cw-nudge dmg-wide" disabled={n[i] === spec.lethal[i] || (n[i] < spec.lethal[i] && left <= 0)} onClick={() => lethal(i)}>Lethal</button>
        </div>
      </div>
    );
  };

  const defenderTile = () => {
    if (d < 0) return null;
    const o = opts[d];
    const locked = !open && n[d] === 0;
    const waiting = short.map((i) => opts[i].label);
    return (
      <div className="dmg-tile">
        <div className={`dmg-player${locked ? " locked" : ""}`}>
          {o.card ? (
            <div className="cw-img"><CardFace card={o.card} /></div>
          ) : (
            <span className="dmg-ava" style={{ background: o.playerId ? colorOf(o.playerId) : undefined }}>{initials(o.label)}</span>
          )}
          <span className="dmg-life">
            {o.label} · {n[d] ? <><s>{spec.lethal[d]}</s> {Math.max(0, spec.lethal[d] - n[d])}</> : spec.lethal[d]} {o.card ? "" : "life"}
          </span>
          {locked && waiting.length > 0 && <span className="dmg-lock">Locked until {waiting.length === 1 ? waiting[0] : "every blocker"} has lethal</span>}
          {n[d] > 0 && <span className="dmg-n">{n[d]}</span>}
        </div>
        <span className="dmg-cap" aria-hidden>&nbsp;</span>
        <span className="dmg-tag">&nbsp;</span>
        <div className="cw-ctrls">
          <button className="cw-nudge" aria-label={`Less to ${o.label}`} disabled={n[d] <= 0} onClick={() => add(d, -1)}>−</button>
          <button className="cw-nudge" aria-label={`More to ${o.label}`} disabled={left <= 0 || !open} onClick={() => add(d, 1)}>+</button>
          <button className="cw-nudge dmg-wide" disabled={left <= 0 || !open} onClick={() => set(d, n[d] + left)}>All</button>
        </div>
      </div>
    );
  };

  return (
    <ChoiceWindow
      title={ask.message || "Assign combat damage"}
      sub={sub || undefined}
      source={ask.card}
      from={fromOf(props)}
      onHide={onHide}
      className="decision-window"
      buttons={
        <>
          <span className={`dmg-left${!issue ? " ok" : issue.endsWith("left to assign") ? "" : " bad"}`}>
            {issue ?? `All ${spec.amount} assigned`}
          </span>
          <button className="btn small ghost" onClick={onHide}>Look at the table</button>
          <button className="btn small ghost" onClick={reset}>Reset</button>
          <button className="btn small" disabled={!!issue} onClick={() => onAnswer(n)}>OK</button>
        </>
      }
    >
      <div className="dmg-body" onPointerDown={moves.onPointerDown}>
        <div className="dmg-line" {...moves.zone("line")}>
          {order.map((i, pos) => tile(i, pos))}
          {at === order.length && <span className="dmg-drop end" aria-hidden />}
        </div>
        {defenderTile()}
      </div>
      {moves.marquee}
    </ChoiceWindow>
  );
}

const initials = (name: string) => name.split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w[0]!.toUpperCase()).join("") || "?";
