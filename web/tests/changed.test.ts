import { test } from "node:test";
import assert from "node:assert/strict";
import { abilityShort, typeShort } from "../src/game/changed.ts";

test("a small card's type pill shows only what's new", () => {
  assert.equal(typeShort({ typeLine: "Creature — Elk", typeNew: ["Elk"] }), "Elk");
  assert.equal(typeShort({ typeLine: "Land — Mountain", typeNew: ["Mountain"] }), "Mountain");
  assert.equal(typeShort({ typeLine: "Creature — Elf Druid", typeNew: ["All creature types"] }), "All types");
  // Only lost a type: the whole line.
  assert.equal(typeShort({ typeLine: "Enchantment", typeNew: [] }), "Enchantment");
});

test("a small card's covered text box", () => {
  assert.equal(abilityShort(""), "—");
  assert.equal(abilityShort("{T}: Add {R}."), "{R}");
  assert.equal(abilityShort("{T}: Add {G} or {W}."), "{G}{W}");
  assert.equal(abilityShort("Flying"), "Flying");
  assert.equal(abilityShort("Whenever a creature dies, draw a card."), "Changed");
});
