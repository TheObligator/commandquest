// The counters on a permanent: +1/+1 (and other P/T counters) at its bottom left, loyalty large at
// its bottom right where a planeswalker prints it (above the P/T box when it's also a creature), the rest down
// its left edge and, when that's full, up its right edge; any that still don't fit become "+N". Each shows the Mana font's symbol when it has one, and says what it does on hover.
// A small card has no room for that: it shows one counter at its top left, and a "+N" that lists
// them all on hover.
import { useState } from "react";
import { counterIcon, counterInfo, counterSlots } from "./counterInfo";
import { HoverTip } from "./GainedMarks";

const isPT = (kind: string) => /^[+-]\d+\/[+-]\d+$/.test(kind);
const isLoyalty = (kind: string) => kind.trim().toLowerCase() === "loyalty";

type Entry = [kind: string, n: number];

function Line({ kind, n }: { kind: string; n: number }) {
  const icon = counterIcon(kind);
  const info = counterInfo(kind, n);
  return (
    <>
      <strong>{icon && <i className={icon} />}{info.title}</strong>
      <p>{info.text}</p>
    </>
  );
}

/**
 * {@code rightRows}: how many gained keyword icons are down the card's right edge. {@code ptShown}:
 * the P/T box is at its bottom right, so loyalty sits above it.
 */
export function CounterBadges({ counters, rightRows = 0, ptShown = false }: { counters?: Record<string, number>; rightRows?: number; ptShown?: boolean }) {
  const [tip, setTip] = useState<{ entries: Entry[]; at: DOMRect } | null>(null);
  const nonzero = Object.entries(counters ?? {}).filter(([, n]) => n > 0);
  if (!nonzero.length) return null;
  const loyalty = nonzero.find(([k]) => isLoyalty(k));
  const all = nonzero.filter(([k]) => !isLoyalty(k));
  const pt = all.filter(([k]) => isPT(k));
  const others = all.filter(([k]) => !isPT(k));
  const ordered = [...pt, ...others];
  // Loyalty above the P/T box pushes the right-hand column up by its height.
  const slots = counterSlots(others.length, pt.length, rightRows + (loyalty ? (ptShown ? 1.8 : 0.5) : 0));
  const left = others.slice(0, slots.left);
  const right = others.slice(slots.left, slots.left + slots.right);
  const rest = others.slice(slots.left + slots.right);
  const hover = (entries: Entry[]) => ({
    onPointerEnter: (e: React.PointerEvent<HTMLElement>) => setTip({ entries, at: e.currentTarget.getBoundingClientRect() }),
    onPointerLeave: () => setTip(null),
  });
  const badge = ([kind, n]: Entry) => {
    const icon = counterIcon(kind);
    const info = counterInfo(kind, n);
    const tone = isPT(kind) ? (kind.startsWith("-") ? " down" : "") : " other";
    return (
      <span key={kind} className={`ctr${tone}`} aria-label={`${info.title}. ${info.text}`} {...hover([[kind, n]])}>
        {icon ? <><i className={icon} />{n}</> : <>{n} <span className="ctr-name">{kind}</span><span className="ctr-short">{kind.slice(0, 2)}</span></>}
      </span>
    );
  };
  const more = rest.length > 0 && (
    <span className="ctr other" aria-label={`${rest.length} more kinds of counters`} {...hover(rest)}>+{rest.length}</span>
  );
  return (
    <>
      {loyalty && (
        <span className={`ctr-loyalty${ptShown ? " lifted" : ""}`} aria-label={`${counterInfo(loyalty[0], loyalty[1]).title}. ${counterInfo(loyalty[0], loyalty[1]).text}`} {...hover([loyalty])}>
          <i className="ms ms-counter-loyalty" />{loyalty[1]}
        </span>
      )}
      {pt.length > 0 && <span className="ctr-pt">{pt.map(badge)}</span>}
      {(left.length > 0 || slots.moreSide === "left") && (
        <span className="ctr-list">{left.map(badge)}{slots.moreSide === "left" && more}</span>
      )}
      {(right.length > 0 || slots.moreSide === "right") && (
        <span className="ctr-right">{right.map(badge)}{slots.moreSide === "right" && more}</span>
      )}
      {ordered.length > 0 && (
        <span className="ctr-compact">
          {badge(ordered[0])}
          {ordered.length > 1 && <span className="ctr other" aria-hidden {...hover(ordered)}>+{ordered.length - 1}</span>}
        </span>
      )}
      {tip && (
        <HoverTip at={tip.at}>
          {tip.entries.map(([kind, n]) => <Line key={kind} kind={kind} n={n} />)}
        </HoverTip>
      )}
    </>
  );
}
