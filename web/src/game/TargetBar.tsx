// A bar over the top of the table while you choose things that are on it: targets for a spell or
// ability, a permanent to sacrifice, cards to discard from your hand, a player. The choosable
// cards and players glow on the board, and you click them there; the bar says what you're choosing
// and has the buttons. It doesn't cover the board, so it isn't a blocking window.
import { useEffect, useState } from "react";
import { PressButton } from "./PressButton";
import type { Sent } from "./sending";

export function TargetBar(props: {
  /** What you're choosing ("Select targets for Lightning Bolt"), Forge's wording. */
  message: string;
  /** "1 of 2 chosen" and the like. */
  status?: string;
  /** How many you've chosen of how many you need (shown as a count; "1 / 2"). */
  count?: { picked: number; min: number; max: number };
  ok?: { label: string; enabled: boolean; onClick: () => void };
  cancel?: { label: string; enabled: boolean; onClick: () => void };
  /** The button the game server hasn't answered yet. */
  sent: Sent | null;
  /** Players you've clicked but not sent yet: arrows point at their boards, and without a `count`
   *  (choosing targets) the bar asks "Target …?". */
  picked?: { ids: string[]; names: string[] };
}) {
  const [el, setEl] = useState<HTMLDivElement | null>(null);
  const [title, ...rest] = props.message.split("\n");
  const c = props.count;
  // Everything you need is chosen: the bar turns green and asks you to confirm. Nothing is sent
  // until you press the button, so you can still change your mind.
  const confirming = !c && !!props.picked?.ids.length && !!props.ok?.enabled;
  const ready = confirming || !!c && !!props.ok?.enabled && c.picked > 0 && (c.picked === c.max || (c.min > 0 && c.picked >= c.min));
  const need = c ? (c.min === c.max ? `${c.max}` : c.min ? `${c.min}–${c.max}` : `${c.max}`) : "";
  const detail = confirming
    ? `${title} · click another board to switch, or the same one to take it back`
    : ready
    ? c!.picked === c!.max
      ? "Click a chosen card again to swap it"
      : `You can choose up to ${c!.max}, or confirm now`
    : [rest.join(" ").trim(), props.status].filter(Boolean).join(" · ");
  return (
    <div ref={setEl} className={`target-bar${ready ? " ready" : ""}${ready && c!.max > 1 && c!.picked === c!.max ? " full" : ""}`} role="status">
      <span className="tb-icon" aria-hidden>{ready ? "✓" : "◎"}</span>
      <div className="tb-text">
        <b>{confirming ? `Target ${listNames(props.picked!.names)}?` : ready ? (c!.picked === c!.max && c!.max > 1 ? `All ${c!.picked} chosen — press ${props.ok!.label}` : `${c!.picked} chosen — press ${props.ok!.label}`) : title || "Choose"}</b>
        {detail && <span>{detail}</span>}
      </div>
      {props.picked && <PlayerArrows from={el} ids={props.picked.ids} />}
      {c && c.max > 1 && (
        <span className="tb-count" aria-label={`${c.picked} of ${need} chosen`}>
          {c.picked} / {need}
          {ready && " ✓"}
        </span>
      )}
      {props.ok && (confirming || props.ok.label) && (
        <PressButton what="ok" sent={props.sent} className="btn small tb-ok" disabled={!props.ok.enabled} onClick={props.ok.onClick}>{confirming ? "Confirm" : props.ok.label}</PressButton>
      )}
      {props.cancel?.label && (
        <PressButton what="cancel" sent={props.sent} className="btn small ghost" disabled={!props.cancel.enabled} onClick={props.cancel.onClick}>{props.cancel.label}</PressButton>
      )}
    </div>
  );
}

function listNames(names: string[]) {
  return names.length < 2 ? names.join("") : `${names.slice(0, -1).join(", ")} and ${names[names.length - 1]}`;
}

interface Line {
  key: string;
  d: string;
}

/** Arrows from the bar to the boards of the players you've picked, following them every frame. */
function PlayerArrows({ from, ids }: { from: HTMLElement | null; ids: string[] }) {
  const [lines, setLines] = useState<Line[]>([]);
  const key = ids.join(",");
  useEffect(() => {
    if (!from || !ids.length) {
      setLines([]);
      return;
    }
    let raf = 0;
    let last = "";
    const tick = () => {
      const bar = from.getBoundingClientRect();
      const next: Line[] = [];
      for (const id of ids) {
        // An enlarged board covers the table: point at that one when it's this player's.
        const boards = [...document.querySelectorAll<HTMLElement>(`.seat-board[data-seat="${CSS.escape(id)}"]`)];
        const el = boards.find((b) => b.closest(".focus-overlay")) ?? boards[0];
        if (!el) continue;
        const r = el.getBoundingClientRect();
        const cx = r.left + r.width / 2;
        const above = r.top + r.height / 2 < bar.top + bar.height / 2;
        // From the bar's edge facing the board, toward the middle of the board's near half.
        const a = { x: Math.min(Math.max(cx, bar.left + 24), bar.right - 24), y: above ? bar.top : bar.bottom };
        const b = { x: cx, y: above ? Math.max(r.top + 28, r.bottom - r.height * 0.45) : Math.min(r.bottom - 28, r.top + r.height * 0.45) };
        // Curving out sideways from the bar, then straight into the board.
        next.push({ key: id, d: `M${a.x},${a.y} Q${b.x},${a.y} ${b.x},${b.y}` });
      }
      const k = next.map((l) => l.d).join("|");
      if (k !== last) {
        last = k;
        setLines(next);
      }
      raf = requestAnimationFrame(tick);
    };
    raf = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(raf);
  }, [from, key]); // eslint-disable-line react-hooks/exhaustive-deps

  if (!lines.length) return null;
  return (
    <svg className="player-arrows" aria-hidden>
      <defs>
        <marker id="pa-head" viewBox="0 0 10 10" refX="5" refY="5" markerWidth="4" markerHeight="4" orient="auto-start-reverse">
          <path d="M0,0 L10,5 L0,10 z" />
        </marker>
      </defs>
      {lines.map((l) => (
        <g key={l.key}>
          <path className="pa-glow" d={l.d} />
          <path className="pa-line" d={l.d} markerEnd="url(#pa-head)" />
        </g>
      ))}
    </svg>
  );
}
