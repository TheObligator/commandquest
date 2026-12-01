import { test } from "node:test";
import assert from "node:assert/strict";
import { splitReminder } from "../src/game/abilityText.ts";

test("splits the reminder text in brackets off the end", () => {
  assert.deepEqual(splitReminder("Cycling {2} ({2}, Discard this card: Draw a card.)"), { name: "Cycling {2}", reminder: "{2}, Discard this card: Draw a card." });
});

test("leaves a label with no brackets alone", () => {
  assert.deepEqual(splitReminder("Cragback Sentinel - Creature 3/3"), { name: "Cragback Sentinel - Creature 3/3" });
});
