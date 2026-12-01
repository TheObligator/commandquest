// The order of your hand on your screen. You can drag cards in your hand to sort it (only your view
// changes, like card positions on your board); cards you haven't sorted keep the server's order,
// after the ones you have, so a card you draw goes on the right end.

/** The cards in your order: the ones in `order` first, as ordered, then the rest as they come. */
export function orderHand<T extends { id: number }>(cards: T[], order: readonly number[]): T[] {
  const byId = new Map(cards.map((c) => [c.id, c]));
  const sorted = order.map((id) => byId.get(id)).filter((c): c is T => !!c);
  const placed = new Set(sorted.map((c) => c.id));
  return [...sorted, ...cards.filter((c) => !placed.has(c.id))];
}

/**
 * Moves cards in the hand (shown in order `hand`, as ids) as one block, keeping their order, so they
 * sit before the `index`th of the other cards (at the end, past the last).
 */
export function moveInHand(hand: readonly number[], ids: readonly number[], index: number): number[] {
  const moving = new Set(ids);
  const rest = hand.filter((id) => !moving.has(id));
  const block = hand.filter((id) => moving.has(id));
  const at = Math.max(0, Math.min(rest.length, index));
  return [...rest.slice(0, at), ...block, ...rest.slice(at)];
}
