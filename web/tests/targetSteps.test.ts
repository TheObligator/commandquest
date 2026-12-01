import { test } from "node:test";
import assert from "node:assert/strict";
import { autoNote, stepChips, targetRoles } from "../src/game/targetSteps.ts";
import type { TargetStep } from "../src/game/view.ts";

const NAMES: Record<string, string> = { c1: "Bident of Thassa", c2: "Grizzly Bears", c3: "Forest" };
const name = (k: string) => NAMES[k] ?? k;

// Decimate choosing its land: the other three were the only choices.
const DECIMATE: TargetStep[] = [
  { role: "artifact", targets: ["c1"], auto: "only" },
  { role: "creature", targets: ["c2"], auto: "only" },
  { role: "enchantment", targets: ["c1"], auto: "only" },
  { role: "land", targets: [], current: true },
];

test("targetRoles: one card can be two of Decimate's targets", () => {
  const roles = targetRoles(DECIMATE);
  assert.deepEqual(roles.get(1), ["artifact", "enchantment"]);
  assert.deepEqual(roles.get(2), ["creature"]);
  assert.equal(roles.has(3), false);
});

test("stepChips: what each step chose, which were the only choice, and the one being chosen", () => {
  const chips = stepChips(DECIMATE, name);
  assert.deepEqual(chips.map((c) => c.label), ["Artifact: Bident of Thassa", "Creature: Grizzly Bears", "Enchantment: Bident of Thassa", "Land: click one"]);
  assert.deepEqual(chips.map((c) => c.auto), ["only choice", "only choice", "only choice", undefined]);
  assert.deepEqual(chips.map((c) => c.current), [false, false, false, true]);
  assert.deepEqual(stepChips([{ role: "artifact", targets: ["c1"], current: true }], name), [], "one step: no chips");
});

test("autoNote: says what was chosen for you, for the pay bar", () => {
  assert.equal(autoNote([{ role: "artifact", targets: ["c1"], auto: "only" }], name), "Target chosen for you: Bident of Thassa (the only artifact it could target)");
  assert.equal(autoNote([{ role: "creature", targets: ["c2"] }], name), null, "you chose it");
  assert.equal(autoNote([{ role: "creature", targets: ["c2"], auto: "suggested", current: true }], name, true), "Target chosen for you: Grizzly Bears");
});
