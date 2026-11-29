// Moving cards between ordered piles in a choice window (ChoiceWindow). Pure, for `node --test`.

/** Moves `ids` within or into `list` before `index` (the end when undefined); the ids leave every other list. */
export function placeIn(list: number[], ids: number[], index?: number): number[] {
  const moving = new Set(ids);
  // The insertion point counts the cards before it that stay.
  const at = index === undefined ? Infinity : list.slice(0, index).filter((x) => !moving.has(x)).length;
  const rest = list.filter((x) => !moving.has(x));
  const i = Math.min(at, rest.length);
  return [...rest.slice(0, i), ...ids, ...rest.slice(i)];
}
