import { test } from "node:test";
import assert from "node:assert/strict";
import { moveInHand, orderHand } from "../src/game/handOrder.ts";

const ids = (cs: { id: number }[]) => cs.map((c) => c.id);
const hand = (...ns: number[]) => ns.map((id) => ({ id }));

test("the hand keeps your order; cards you haven't sorted follow in the server's order", () => {
  assert.deepEqual(ids(orderHand(hand(1, 2, 3), [])), [1, 2, 3]);
  assert.deepEqual(ids(orderHand(hand(1, 2, 3), [3, 1, 2])), [3, 1, 2]);
  // A card played is gone; a card drawn goes on the right end.
  assert.deepEqual(ids(orderHand(hand(1, 2, 4), [3, 1, 2])), [1, 2, 4]);
  assert.deepEqual(ids(orderHand(hand(4, 1, 2, 3, 5), [3, 1, 2])), [3, 1, 2, 4, 5]);
});

test("moving cards in the hand moves them as a block, in their order, before the nth other card", () => {
  // One card: 1 to the end, and back to the front.
  assert.deepEqual(moveInHand([1, 2, 3, 4], [1], 3), [2, 3, 4, 1]);
  assert.deepEqual(moveInHand([2, 3, 4, 1], [1], 0), [1, 2, 3, 4]);
  // Two apart (2 and 4) come together before 6: the others are 1 3 5 6, so before the 4th (index 3).
  assert.deepEqual(moveInHand([1, 2, 3, 4, 5, 6], [4, 2], 3), [1, 3, 5, 2, 4, 6]);
  // Out of range is clamped.
  assert.deepEqual(moveInHand([1, 2, 3], [2], 9), [1, 3, 2]);
  assert.deepEqual(moveInHand([1, 2, 3], [2], -1), [2, 1, 3]);
});
