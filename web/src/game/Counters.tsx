// The counters on a permanent: +1/+1 (and other P/T counters) at its bottom left, the rest down
// its left edge. Each shows the Mana font's symbol when it has one, and says what it does on hover.
// A small card has no room for that: it shows one counter at its top left, and a "+N" that lists
// them all on hover.
import { useState } from "react";
import { counterIcon, counterInfo } from "./counterInfo";
import { HoverTip } from "./GainedMarks";

const isPT = (kind: string) => /^[+-]\d+\/[+-]\d+$/.test(kind);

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

export function CounterBadges({ counters }: { counters?: Record<string, number> }) {
  const [tip, setTip] = useState<{ entries: Entry[]; at: DOMRect } | null>(null);
  const all = Object.entries(counters ?? {}).filter(([, n]) => n > 0);
  if (!all.length) return null;
  const pt = all.filter(([k]) => isPT(k));
  const others = all.filter(([k]) => !isPT(k));
  const ordered = [...pt, ...others];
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
  return (
    <>
      {pt.length > 0 && <span className="ctr-pt">{pt.map(badge)}</span>}
      {others.length > 0 && <span className="ctr-list">{others.map(badge)}</span>}
      <span className="ctr-compact">
        {badge(ordered[0])}
        {ordered.length > 1 && <span className="ctr other" aria-hidden {...hover(ordered)}>+{ordered.length - 1}</span>}
      </span>
      {tip && (
        <HoverTip at={tip.at}>
          {tip.entries.map(([kind, n]) => <Line key={kind} kind={kind} n={n} />)}
        </HoverTip>
      )}
    </>
  );
}
