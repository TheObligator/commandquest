import assert from "node:assert/strict";
import { test } from "node:test";
import { canDrop } from "../src/game/zoneDrop.ts";

const move = () => {};
const gy = { from: "graveyard" as const, seat: "me", ids: [1], types: ["Creature"] };

test("your cards drop into your other zones", () => {
  assert.equal(canDrop(gy, "hand", "me", move), true);
  assert.equal(canDrop(gy, "exile", "me", move), true);
  assert.equal(canDrop(gy, "battlefield", "me", move), true);
  assert.equal(canDrop({ from: "battlefield", seat: "me", ids: [2] }, "graveyard", "me", move), true);
});

test("not where they are, not someone else's side, not without free play", () => {
  assert.equal(canDrop(gy, "graveyard", "me", move), false);
  assert.equal(canDrop(gy, "hand", "bob", move), false);
  assert.equal(canDrop(gy, "hand", "me", undefined), false);
  assert.equal(canDrop(null, "hand", "me", move), false);
});

test("only permanents onto the battlefield; a hand card goes there by being played", () => {
  assert.equal(canDrop({ ...gy, types: ["Instant"] }, "battlefield", "me", move), false);
  assert.equal(canDrop({ from: "hand", seat: "me", ids: [3], types: ["Creature"] }, "battlefield", "me", move), false);
});
