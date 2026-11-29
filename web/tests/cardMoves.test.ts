import { test } from "node:test";
import assert from "node:assert/strict";
import { placeIn } from "../src/game/cardMoves.ts";

test("placeIn: moves cards to a spot in a pile, counting only the cards that stay", () => {
  // Into another pile: at the end, or before the card at an index.
  assert.deepEqual(placeIn([1, 2, 3], [9]), [1, 2, 3, 9]);
  assert.deepEqual(placeIn([1, 2, 3], [9, 8], 1), [1, 9, 8, 2, 3]);
  assert.deepEqual(placeIn([], [4, 5], 0), [4, 5]);
  // Within the same pile: dropping card 1 before card 3 (index 2) puts it between 2 and 3.
  assert.deepEqual(placeIn([1, 2, 3], [1], 2), [2, 1, 3]);
  // To the front, and to the end.
  assert.deepEqual(placeIn([1, 2, 3], [3], 0), [3, 1, 2]);
  assert.deepEqual(placeIn([1, 2, 3], [1], 3), [2, 3, 1]);
  // Several at once keep the order they're given in.
  assert.deepEqual(placeIn([1, 2, 3, 4], [4, 2], 0), [4, 2, 1, 3]);
});
