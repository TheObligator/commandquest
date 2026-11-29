// Counters on a card: a Mana font symbol ("ms-counter-*") and a short description of what they
// do, for the counter badges and their hover. Keys are Forge's counter names ("+1/+1", "Charge",
// "Flying" for a keyword counter). Pure logic (no DOM), so node --test can run it.
import { keywordIcon } from "./gained.ts";

/** Counters the font has a symbol for, by their lowercase name (ms-counter-<name>). */
const ICONS = new Set("arrow brick charge deathtouch devotion doom echo finality flame flood fungus gold ki loyalty lore mining muster paw pin rad scream shield skeleton skull slime stun time verse void vortex".split(" "));

/** Keywords that come as counters (rule 122.1b). */
const KEYWORD_COUNTERS = new Set("flying first strike double strike deathtouch decayed exalted haste hexproof indestructible lifelink menace reach shadow trample vigilance".split(" "));

/** "+1/+0" → [1, 0]; undefined for anything else. */
function ptCounter(kind: string): [number, number] | undefined {
  const m = /^([+-]\d+)\/([+-]\d+)$/.exec(kind.trim());
  return m ? [Number(m[1]), Number(m[2])] : undefined;
}

const signed = (n: number) => (n < 0 ? `−${-n}` : `+${n}`);

/** The Mana font class for a kind of counter, or undefined when the font has none. */
export function counterIcon(kind: string): string | undefined {
  const pt = ptCounter(kind);
  if (pt) {
    const [p, t] = pt;
    if (p === t) return p > 0 ? "ms ms-counter-plus" : "ms ms-counter-minus";
    return p + t >= 0 ? "ms ms-counter-plus-uneven" : "ms ms-counter-minus-uneven";
  }
  const k = kind.toLowerCase().trim();
  if (KEYWORD_COUNTERS.has(k)) return keywordIcon(kind, kind);
  return ICONS.has(k) ? `ms ms-counter-${k}` : undefined;
}

/** What these counters do, in a sentence or two (rules, not a specific card's text). */
const RULES: Record<string, string> = {
  loyalty:
    "A planeswalker's loyalty. Its abilities add or remove loyalty counters, and damage dealt to it removes them. With none, it goes to the graveyard.",
  defense: "A battle's defense. Damage dealt to it removes them. With none, it's defeated.",
  lore: "A Saga gets one as it enters and after your draw step. Each one triggers the chapter with that number; after the last chapter, it's sacrificed.",
  time: "Suspend and vanishing remove one each upkeep. Suspend casts the card when the last is removed; vanishing sacrifices the permanent.",
  fade: "Fading: at your upkeep, remove one. If you can't, sacrifice it.",
  age: "Cumulative upkeep: at your upkeep it gets one, then you pay the upkeep cost once for each, or sacrifice it.",
  stun: "If it would become untapped, remove a stun counter instead.",
  shield: "If it would be dealt damage or destroyed, remove a shield counter instead.",
  finality: "If it would die, it's exiled instead.",
  level: "Level up: its abilities and power/toughness change as it reaches the levels printed on it.",
  incarnation: "Its abilities count these.",
};

/** A title and a description for {@code n} counters of {@code kind}, for the hover. */
export function counterInfo(kind: string, n: number): { title: string; text: string } {
  const pt = ptCounter(kind);
  const plural = n === 1 ? "counter" : "counters";
  if (pt) {
    const [p, t] = pt;
    const each = `Each gives it ${signed(p)}/${signed(t)}`;
    const total = n > 1 ? `, ${signed(p * n)}/${signed(t * n)} in all` : "";
    const cancel =
      kind === "+1/+1" || kind === "-1/-1"
        ? " When it has both +1/+1 and −1/−1 counters, they're removed in pairs."
        : "";
    return { title: `${n} ${kind.replace(/-/g, "−")} ${plural}`, text: `${each}${total}.${cancel}` };
  }
  const k = kind.toLowerCase().trim();
  const name = k.charAt(0).toUpperCase() + k.slice(1);
  if (KEYWORD_COUNTERS.has(k)) {
    return { title: `${n} ${k} ${plural}`, text: `It has ${k} while it has a ${k} counter.` };
  }
  return {
    title: `${n} ${name.toLowerCase()} ${plural}`,
    text: RULES[k] ?? `${name} counters do nothing by themselves. Cards that mention ${k} counters use them.`,
  };
}

/**
 * How a full-size card's counters (other than P/T ones) fit: how many go down its left edge and how
 * many up its right edge (above the P/T box, under any gained keyword icons), and how many are left
 * over for a "+N" badge, which then takes the last slot (on the right, or on the left when the
 * right has no room). {@code ptRows} is how many P/T counter badges sit at its bottom left,
 * {@code rightRows} how many gained keyword icons are down its right. Each badge is about .18 of
 * the card's width tall; the card is 1.4 widths tall.
 */
export function counterSlots(
  count: number,
  ptRows: number,
  rightRows: number,
): { left: number; right: number; more: number; moreSide?: "left" | "right" } {
  const leftMax = ptRows === 0 ? 5 : Math.max(1, 5 - ptRows);
  const rightMax = Math.max(0, Math.min(5, Math.floor((0.97 - 0.19 * rightRows) / 0.18)));
  if (count <= leftMax + rightMax) {
    const left = Math.min(count, leftMax);
    return { left, right: count - left, more: 0 };
  }
  if (rightMax === 0) return { left: leftMax - 1, right: 0, more: count - leftMax + 1, moreSide: "left" };
  return { left: leftMax, right: rightMax - 1, more: count - leftMax - rightMax + 1, moreSide: "right" };
}
