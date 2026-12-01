// A bar over the top of the table while you choose things that are on it: targets for a spell or
// ability, a permanent to sacrifice, cards to discard from your hand, a player. The choosable
// cards and players glow on the board, and you click them there; the bar says what you're choosing
// and has the buttons. It doesn't cover the board, so it isn't a blocking window.
import { useEffect, useState } from "react";
import { createPortal } from "react-dom";
import { CardFace, usePreview, type Preview } from "./cards";
import { findCardEl } from "./locate";
import { PressButton } from "./PressButton";
import { Kbd, useHotkeys } from "./useHotkeys";
import type { Sent } from "./sending";
import type { StepChip } from "./targetSteps";
import type { CardView } from "./view";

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
  /** The card asking (the spell choosing targets, the card making you discard): shown at the left,
   *  and the arrows to your picks start from it. `preview`: its hover zoom. */
  card?: CardView;
  preview?: Preview;
  /** What you've picked and not sent yet: the bar asks "<verb> <names>?" and points at them. */
  picks?: { verb: string; names: string[]; to: ArrowTo[] };
  /** A spell with several targets (Decimate): each one, what it chose, and the one you're choosing now. */
  steps?: StepChip[];
  /** What was chosen for you ("Target chosen for you: …"), shown whatever else the bar says. */
  note?: string | null;
}) {
  const [el, setEl] = useState<HTMLElement | null>(null);
  const setPreview = usePreview();
  const [title, ...rest] = props.message.split("\n");
  const c = props.count;
  const n = props.picks?.names.length ?? c?.picked ?? 0;
  // Something's chosen and OK can be pressed: the bar turns green and asks you to confirm. Nothing
  // is sent until you press it, so you can still change your mind.
  const ready = !!props.ok?.enabled && n > 0 && (!c || c.picked === c.max || c.picked >= Math.max(c.min, 1));
  const full = !!c && c.max > 1 && c.picked === c.max;
  const need = c ? (c.min === c.max ? `${c.max}` : c.min ? `${c.min}–${c.max}` : `${c.max}`) : "";
  const shown = props.picks?.names ?? [];
  const head = !ready
    ? title || "Choose"
    : props.picks
      ? `${props.picks.verb} ${shown.length > 3 ? `these ${shown.length}` : listNames(shown)}?`
      : full ? `All ${c!.picked} chosen — press ${props.ok!.label}` : `${c!.picked} chosen — press ${props.ok!.label}`;
  const detail = ready
    ? full
      ? "Click another to swap out the one you picked first, or a chosen one to take it back"
      : c && c.max > c.picked
        ? `You can choose up to ${c.max}, or confirm now`
        : "Click another to switch, or a chosen one to take it back"
    : [rest.join(" ").trim(), props.status].filter(Boolean).join(" · ");
  const okLabel = props.picks ? "Confirm" : props.ok?.label;
  // Your OK key (Space) confirms once something's chosen; Cancel's key cancels.
  useHotkeys({
    ok: () => (ready && props.ok ? props.ok.onClick() : false),
    cancel: () => (props.cancel?.enabled && props.cancel.label ? props.cancel.onClick() : false),
  });
  return (
    <div className={`target-bar${ready ? " ready" : ""}${ready && full ? " full" : ""}`} role="status">
      {props.card ? (
        <div
          ref={setEl}
          className="tb-card"
          onMouseEnter={() => props.preview && setPreview(props.preview)}
          onMouseLeave={() => setPreview(null)}
        >
          <CardFace card={props.card} size="small" />
        </div>
      ) : (
        <span ref={setEl} className="tb-icon" aria-hidden>{ready ? "✓" : "◎"}</span>
      )}
      <div className="tb-text">
        <b>{head}</b>
        {detail && <span>{detail}</span>}
      </div>
      {props.picks && <PickArrows from={el} to={props.picks.to} />}
      {c && c.max > 1 && (
        <span className="tb-count" aria-label={`${c.picked} of ${need} chosen`}>
          {c.picked} / {need}
          {ready && " ✓"}
        </span>
      )}
      {props.ok && okLabel && (
        <PressButton what="ok" sent={props.sent} className="btn small tb-ok" disabled={!props.ok.enabled} onClick={props.ok.onClick} hint={ready ? <Kbd action="ok" /> : undefined}>{okLabel}</PressButton>
      )}
      {props.cancel?.label && (
        <PressButton what="cancel" sent={props.sent} className="btn small ghost" disabled={!props.cancel.enabled} onClick={props.cancel.onClick} hint={<Kbd action="cancel" />}>{props.cancel.label}</PressButton>
      )}
      {!!props.steps?.length && (
        <div className="tb-steps">
          {props.steps.map((s) => (
            <span key={s.key} className={`tb-step${s.current ? " now" : s.done ? " done" : ""}`}>
              {s.current ? "●" : s.done ? <i>✓</i> : "○"} {s.label}
              {s.auto && <em>{s.auto}</em>}
            </span>
          ))}
        </div>
      )}
      {props.note && <p className="tb-note">⚡ {props.note}</p>}
    </div>
  );
}

function listNames(names: string[]) {
  return names.length < 2 ? names.join("") : `${names.slice(0, -1).join(", ")} and ${names[names.length - 1]}`;
}

/** Where an arrow goes: a player's board, or a card on the table. */
export type ArrowTo = { player: string } | { card: number };

interface Line {
  key: string;
  d: string;
}

function targetEl(to: ArrowTo): HTMLElement | null {
  if ("card" in to) return findCardEl(to.card);
  // An enlarged board covers the table: point at that one when it's this player's.
  const boards = [...document.querySelectorAll<HTMLElement>(`.seat-board[data-seat="${CSS.escape(to.player)}"]`)];
  return boards.find((b) => b.closest(".focus-overlay")) ?? boards[0] ?? null;
}

/** Arrows from the asking card (or the bar's icon) to what you've picked, following them every frame. */
function PickArrows({ from, to }: { from: HTMLElement | null; to: ArrowTo[] }) {
  const [lines, setLines] = useState<Line[]>([]);
  const key = to.map((t) => ("card" in t ? `c${t.card}` : `p${t.player}`)).join(",");
  useEffect(() => {
    if (!from || !to.length) {
      setLines([]);
      return;
    }
    let raf = 0;
    let last = "";
    const tick = () => {
      const src = from.getBoundingClientRect();
      const next: Line[] = [];
      for (const t of to) {
        const el = targetEl(t);
        if (!el) continue;
        const r = el.getBoundingClientRect();
        const cx = r.left + r.width / 2;
        const above = r.top + r.height / 2 < src.top + src.height / 2;
        const a = { x: src.left + src.width / 2, y: above ? src.top + 4 : src.bottom - 4 };
        // A board: into the middle of its near half. A card: its middle.
        const b = "card" in t
          ? { x: cx, y: r.top + r.height / 2 }
          : { x: cx, y: above ? Math.max(r.top + 28, r.bottom - r.height * 0.45) : Math.min(r.bottom - 28, r.top + r.height * 0.45) };
        // Up (or down) out of the card, then curving over to the pick.
        next.push({ key: "card" in t ? `c${t.card}` : `p${t.player}`, d: `M${a.x},${a.y} Q${a.x},${b.y} ${b.x},${b.y}` });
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
  // On the page itself: inside the bar, which is moved with a transform, "fixed" would be measured
  // from the bar instead of the window and every arrow would land off by the bar's position.
  return createPortal(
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
    </svg>,
    document.body,
  );
}
