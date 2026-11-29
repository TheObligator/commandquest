import assert from "node:assert/strict";
import { test } from "node:test";
import { counterIcon, counterInfo, counterSlots } from "../src/game/counterInfo.ts";

test("P/T counters get the plus and minus symbols", () => {
  assert.equal(counterIcon("+1/+1"), "ms ms-counter-plus");
  assert.equal(counterIcon("-1/-1"), "ms ms-counter-minus");
  assert.equal(counterIcon("+1/+0"), "ms ms-counter-plus-uneven");
  assert.equal(counterIcon("-0/-1"), "ms ms-counter-minus-uneven");
});

test("named counters use the font's symbol when it has one", () => {
  assert.equal(counterIcon("Loyalty"), "ms ms-counter-loyalty");
  assert.equal(counterIcon("Charge"), "ms ms-counter-charge");
  assert.equal(counterIcon("Acorn"), undefined);
  assert.equal(counterIcon("Flying"), "ms ms-ability-flying");
});

test("descriptions", () => {
  assert.deepEqual(counterInfo("+1/+1", 3), {
    title: "3 +1/+1 counters",
    text: "Each gives it +1/+1, +3/+3 in all. When it has both +1/+1 and −1/−1 counters, they're removed in pairs.",
  });
  assert.equal(counterInfo("-1/-1", 1).title, "1 −1/−1 counter");
  assert.match(counterInfo("Stun", 1).text, /remove a stun counter instead/);
  assert.equal(counterInfo("Flying", 1).text, "It has flying while it has a flying counter.");
  assert.equal(counterInfo("Acorn", 2).text, "Acorn counters do nothing by themselves. Cards that mention acorn counters use them.");
});

test("counters fill the left edge, then the right, then become +N", () => {
  assert.deepEqual(counterSlots(3, 1, 0), { left: 3, right: 0, more: 0 });
  assert.deepEqual(counterSlots(6, 1, 0), { left: 4, right: 2, more: 0 });
  assert.deepEqual(counterSlots(9, 1, 0), { left: 4, right: 5, more: 0 });
  assert.deepEqual(counterSlots(12, 1, 0), { left: 4, right: 4, more: 4, moreSide: "right" });
  assert.deepEqual(counterSlots(6, 0, 0), { left: 5, right: 1, more: 0 });
  // Gained keyword icons down the right leave less room there.
  assert.deepEqual(counterSlots(8, 1, 3), { left: 4, right: 1, more: 3, moreSide: "right" });
  assert.deepEqual(counterSlots(6, 1, 5), { left: 3, right: 0, more: 3, moreSide: "left" });
});
