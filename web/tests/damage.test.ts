import { test } from "node:test";
import assert from "node:assert/strict";
import { defenderOpen, fill, killsAll, problem, reordered, type DamageSpec } from "../src/game/damage.ts";

// Ghalta-style: three blockers (lethal 4, 5, 1) and the player (index 3).
const spec = (amount: number, extra: Partial<DamageSpec> = {}): DamageSpec => ({
  lethal: [4, 5, 1, 34], defender: 3, amount, trample: true, free: false, ordered: false, ...extra,
});

test("fill: lethal in order, the next blocker gets what's left, extra tramples over", () => {
  assert.deepEqual(fill(spec(9), [0, 1, 2]), [4, 5, 0, 0]);
  // Elves moved ahead of Baneslayer: Elves die, Baneslayer takes the leftover 4.
  assert.deepEqual(fill(spec(9), [0, 2, 1]), [4, 4, 1, 0]);
  assert.deepEqual(fill(spec(13), [0, 1, 2]), [4, 5, 1, 3]);
  // No trample: extra stays on the last blocker in line.
  assert.deepEqual(fill({ lethal: [2, 2], defender: -1, amount: 6, trample: false, free: false, ordered: false }, [1, 0]), [4, 2]);
});

test("reordered: refills only when the damage can't kill every blocker", () => {
  assert.equal(killsAll(spec(9), [0, 1, 2]), false);
  assert.deepEqual(reordered(spec(9), [2, 0, 1], [4, 5, 0, 0]), [4, 4, 1, 0]); // Elves, Wall, then Baneslayer short
  // Enough to kill all three: the player's numbers stay.
  assert.deepEqual(reordered(spec(13), [2, 1, 0], [6, 5, 1, 1]), [6, 5, 1, 1]);
});

test("problem: totals, trample needs lethal on every blocker first, ordered rule", () => {
  assert.equal(problem(spec(9), [4, 4, 0, 0], [0, 1, 2]), "1 left to assign");
  assert.equal(problem(spec(9), [4, 5, 1, 0], [0, 1, 2]), "1 too many");
  assert.equal(problem(spec(9), [9, 0, 0, 0], [0, 1, 2]), null, "any split among blockers");
  assert.match(problem(spec(9), [4, 4, 0, 1], [0, 1, 2], "Mira")!, /before Mira gets any/);
  assert.equal(problem(spec(13), [4, 5, 1, 3], [0, 1, 2]), null);
  assert.equal(problem(spec(9, { free: true }), [0, 0, 0, 9], [0, 1, 2]), null, "as though it weren't blocked");
  assert.match(problem(spec(9, { ordered: true }), [3, 6, 0, 0], [0, 1, 2])!, /before the next/);
});

test("defenderOpen: once every blocker has lethal, or anything goes", () => {
  assert.equal(defenderOpen(spec(9), [4, 5, 0, 0], [0, 1, 2]), false);
  assert.equal(defenderOpen(spec(13), [4, 5, 1, 3], [0, 1, 2]), true);
  assert.equal(defenderOpen(spec(9, { free: true }), [0, 0, 0, 0], [0, 1, 2]), true);
  assert.equal(defenderOpen({ ...spec(9), defender: -1 }, [4, 5, 0], [0, 1, 2]), false);
});
