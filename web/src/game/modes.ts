// Choosing a modal spell's modes (and a spell's optional costs) in one window (ModesWindow in
// DecisionWindow.tsx): what clicking, + and −, and Max do to the picks, and the total cost. No React
// here, so `npm test` covers it.

/** The rules of one modes question (LiveAsk kind "modes"). */
export interface ModeRules {
  min: number;
  /** The most modes, or with `weighted` the most pawprints. */
  max: number;
  /** A mode may be chosen more than once (Mystic Confluence). */
  repeat: boolean;
  /** Each mode costs its `weight` in pawprints (Season of the Bold). */
  weighted: boolean;
  weights: number[];
}

const weightOf = (r: ModeRules, i: number) => (r.weighted ? r.weights[i] ?? 1 : 1);

/** How much of the limit these picks use: modes, or pawprints. */
export const used = (r: ModeRules, picks: number[]) => picks.reduce((n, i) => n + weightOf(r, i), 0);

/** How many times mode `i` is picked. */
export const countOf = (picks: number[], i: number) => picks.filter((p) => p === i).length;

/**
 * One more of mode `i` (a click, or +). Picks are kept oldest first. When that goes over the limit,
 * the oldest pick of another mode makes room, one at a time; if only `i` itself is left, nothing
 * changes. A mode that can't repeat and is already picked: a click takes it off again (`toggle`).
 */
export function addMode(r: ModeRules, picks: number[], i: number, toggle = true): number[] {
  if (!r.repeat && picks.includes(i)) return toggle ? picks.filter((p) => p !== i) : picks;
  if (weightOf(r, i) > r.max) return picks;
  const next = [...picks, i];
  while (used(r, next) > r.max) {
    const oldest = next.findIndex((p) => p !== i);
    if (oldest < 0) return picks;
    next.splice(oldest, 1);
  }
  return next;
}

/** One fewer of mode `i` (−): the latest pick of it. */
export function removeMode(picks: number[], i: number): number[] {
  const at = picks.lastIndexOf(i);
  return at < 0 ? picks : [...picks.slice(0, at), ...picks.slice(at + 1)];
}

/** Max: as many of mode `i` as the limit allows, and nothing else. */
export function maxMode(r: ModeRules, i: number): number[] {
  const n = r.repeat ? Math.floor(r.max / weightOf(r, i)) : Math.min(1, Math.floor(r.max / weightOf(r, i)));
  return Array.from({ length: n }, () => i);
}

/** Can these picks be answered? At least `min` modes, within the limit. */
export const picksOk = (r: ModeRules, picks: number[]) => picks.length >= r.min && used(r, picks) <= r.max;

const ORDER = "WUBRG";

/**
 * Mana costs added together ("{W}" + "{1}" + "{3}{W}{W}" = "{4}{W}{W}{W}"): generic summed, X first,
 * colored symbols in W U B R G order, any others (hybrid, Phyrexian, {C}) after, as they come.
 */
export function sumMana(costs: (string | undefined | null)[]): string {
  let generic = 0;
  let xs = 0;
  const colored: string[] = [];
  const other: string[] = [];
  for (const c of costs) {
    for (const m of (c ?? "").matchAll(/\{([^}]+)\}/g)) {
      const s = m[1].toUpperCase();
      if (/^\d+$/.test(s)) generic += Number(s);
      else if (s === "X") xs++;
      else if (ORDER.includes(s) && s.length === 1) colored.push(s);
      else other.push(s);
    }
  }
  colored.sort((a, b) => ORDER.indexOf(a) - ORDER.indexOf(b));
  const parts = [...Array.from({ length: xs }, () => "X"), ...(generic > 0 || (!colored.length && !other.length && !xs) ? [String(generic)] : []), ...colored, ...other];
  return parts.map((p) => `{${p}}`).join("");
}

/** The total for these picks: the spell's cost, each picked mode's cost, and escalate for each mode after the first. */
export function totalCost(base: string | undefined, costs: (string | undefined)[], picks: number[], escalate?: string): string | null {
  const parts = [base, ...picks.map((i) => costs[i]), ...(escalate ? picks.slice(1).map(() => escalate) : [])];
  return parts.some(Boolean) ? sumMana(parts) : null;
}
