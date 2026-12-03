import { test } from "node:test";
import assert from "node:assert/strict";
import { addMode, maxMode, picksOk, removeMode, sumMana, totalCost, type ModeRules } from "../src/game/modes.ts";

const rules = (o: Partial<ModeRules>): ModeRules => ({ min: 1, max: 2, repeat: false, weighted: false, weights: [], ...o });

test("choose two: a third click drops the oldest pick; clicking a picked mode takes it off", () => {
  const r = rules({ min: 2, max: 2 });
  let p = addMode(r, [], 0);
  p = addMode(r, p, 1);
  assert.deepEqual(p, [0, 1]);
  assert.deepEqual(addMode(r, p, 2), [1, 2]);
  assert.deepEqual(addMode(r, p, 0), [1]);
  assert.equal(picksOk(r, [1]), false);
  assert.equal(picksOk(r, [1, 2]), true);
});

test("same mode more than once: clicks count up; at the limit another mode takes one from the oldest", () => {
  const r = rules({ min: 3, max: 3, repeat: true });
  let p = [0, 0, 1];
  p = addMode(r, p, 2);
  assert.deepEqual(p, [0, 1, 2]);
  assert.deepEqual(addMode(r, [2, 2, 2], 2), [2, 2, 2], "only that mode left: no change");
  assert.deepEqual(removeMode([0, 1, 0], 0), [0, 1]);
  assert.deepEqual(maxMode(r, 1), [1, 1, 1]);
});

test("pawprints: modes weigh their pawprints", () => {
  const r = rules({ min: 1, max: 5, repeat: true, weighted: true, weights: [1, 2, 3] });
  let p = addMode(r, [], 2);
  p = addMode(r, p, 1);
  assert.deepEqual(p, [2, 1]);
  assert.deepEqual(addMode(r, p, 0), [1, 0], "a third mode over 5 drops the oldest (3 pawprints)");
  assert.deepEqual(maxMode(r, 1), [1, 1]);
});

test("costs add up", () => {
  assert.equal(sumMana(["{W}", "{1}", "{3}{W}{W}"]), "{4}{W}{W}{W}");
  assert.equal(sumMana(["{X}{G}", "{2}"]), "{X}{2}{G}");
  assert.equal(sumMana(["{G}{U}", "{W/U}"]), "{U}{G}{W/U}");
  assert.equal(totalCost("{W}", ["{1}", "{1}", "{3}{W}{W}"], [0, 2]), "{4}{W}{W}{W}");
  assert.equal(totalCost("{2}{R}", [undefined, undefined], [0, 1], "{1}"), "{3}{R}", "escalate for the second mode");
  assert.equal(totalCost(undefined, [undefined], [0]), null);
});
