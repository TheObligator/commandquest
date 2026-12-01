// Zone lists in sections (the command zone: commander, dungeon and designations, emblems) and
// identical cards stacked into one pile, like tokens on the battlefield.
import type { CardView } from "./view";

/** The cards in their sections (empty ones left out, the rest last as "Other"), or one untitled section. */
export function sectioned(cards: CardView[], sections?: { title: string; has: (c: CardView) => boolean }[]) {
  if (!sections) return [{ title: "", cards }];
  const out = sections.map((s) => ({ title: s.title, cards: [] as CardView[] }));
  const other: CardView[] = [];
  for (const c of cards) {
    const i = sections.findIndex((s) => s.has(c));
    (i >= 0 ? out[i].cards : other).push(c);
  }
  out.push({ title: "Other", cards: other });
  return out.filter((s) => s.cards.length);
}

/** Identical stackable cards (same name and printing) in one pile; every other card on its own. */
export function pilesOf(cards: CardView[], stacks?: (c: CardView) => boolean): CardView[][] {
  const piles: CardView[][] = [];
  const byKey = new Map<string, CardView[]>();
  for (const c of cards) {
    if (!stacks?.(c) || c.hidden) {
      piles.push([c]);
      continue;
    }
    const key = JSON.stringify([c.name, c.tokenKey ?? null, c.counters ?? null]);
    const pile = byKey.get(key);
    if (pile) pile.push(c);
    else {
      const fresh = [c];
      byKey.set(key, fresh);
      piles.push(fresh);
    }
  }
  return piles;
}
