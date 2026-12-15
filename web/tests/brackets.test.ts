import { test } from "node:test";
import assert from "node:assert/strict";
import { formatLegality, gameChangerCategory, GLANCE, batchQueries, bracketFloor, glance, glanceHint, total } from "../src/brackets.ts";
import { BANNED as CONQUEST_BANNED } from "../src/formats/conquest.ts";

test("December bracket thresholds and intent", () => {
  const floor = (gameChangers: number, permanentMana = 0, tags: string[] = [], massLandDenial = 0) =>
    bracketFloor({ gameChangers, permanentMana, tags, massLandDenial }).bracket;
  assert.deepEqual([0, 1, 3, 4, 6, 7].map(n => floor(n)), [1, 3, 3, 4, 4, 5]);
  assert.equal(floor(1, 1), 4);
  assert.equal(floor(6, 3), 4);
  assert.equal(floor(4, 4), 5);
  assert.equal(floor(0, 0, [], 1), 5);
  for (const tag of ["Two-card combo", "Multiple extra turns", "Chained extra turns"]) {
    assert.equal(floor(0, 0, [tag]), 4);
  }
});

test("December unbans apply only to Commander and both cards count as Game Changers", () => {
  for (const name of ["Sylvan Primordial", "Griselbrand"]) {
    const card = { name, legalities: { commander: "banned", modern: "banned" } };
    assert.equal(formatLegality(card, "commander"), "legal");
    assert.equal(formatLegality(card, "modern"), "banned");
    assert.equal(gameChangerCategory(name), "Resource Advantage");
  }
  assert.equal(formatLegality({ name: "Mana Crypt", legalities: { commander: "banned" } }, "commander"), "banned");
  assert.equal(gameChangerCategory("Tergrid, God of Fright // Tergrid's Lantern"), "Disruption");
  assert.equal(gameChangerCategory("Panoptic Mirror"), undefined);
  assert.equal(gameChangerCategory("Coalition Victory"), undefined);
  const groups = glance(["Ancient Tomb", "Sol Ring", "Dark Ritual", "Entomb"].map(name => ({ name, quantity: 1 })), new Map());
  assert.equal(total(groups.get("gameChanger")), 2);
  assert.equal(total(groups.get("permanentMana")), 1);
});

test("glance counts Game Changers, fast mana and tagged cards, with interaction counting each card once", () => {
  const cards = [
    { name: "Rhystic Study", quantity: 1 },
    { name: "Sol Ring", quantity: 1 },
    { name: "Swords to Plowshares", quantity: 1 },
    { name: "Fierce Guardianship", quantity: 1 },
    { name: "Forest", quantity: 30 },
  ];
  const tagged = new Map([
    ["removal", new Set(["swords to plowshares"])],
    ["counterspell", new Set(["fierce guardianship"])],
    ["boardWipe", new Set(["swords to plowshares"])], // pretend it's both: still one interaction card
    ["draw", new Set(["rhystic study"])],
  ]);
  const g = glance(cards, tagged);
  assert.deepEqual(g.get("gameChanger")!.map((c) => c.name), ["Rhystic Study", "Fierce Guardianship"]);
  assert.deepEqual(g.get("fastMana")!.map((c) => c.name), ["Sol Ring"]);
  assert.equal(total(g.get("interaction")), 2);
  assert.equal(total(g.get("draw")), 1);
  assert.equal(total(g.get("tutor")), 0, "categories not looked up yet count 0");
});

test("batchQueries splits names into exact-name queries that fit Scryfall's length limit", () => {
  const names = Array.from({ length: 60 }, (_, i) => `Card Number ${i}`);
  const qs = batchQueries("otag:tutor", names, 300);
  assert.ok(qs.length > 1);
  assert.ok(qs.every((q) => q.query.length <= 300));
  assert.deepEqual(qs.flatMap((q) => q.names), names);
  assert.equal(batchQueries("otag:ramp", ['Say "Hi"'])[0].query, 'otag:ramp (!"Say Hi")');
  assert.equal(batchQueries("otag:ramp", ["Sol Ring", "Fire // Ice"])[0].query, 'otag:ramp (!"Sol Ring" or !"Fire // Ice")');
});

test("glanceHint: fast mana examples only name cards legal in the deck's format", () => {
  const fast = GLANCE.find((c) => c.id === "fastMana")!;
  assert.match(glanceHint(fast, "vintage"), /Mana Crypt/);
  for (const f of ["commander", "other", "conquest", "legacy", "modern", "pauper", "standard", "pioneer"]) assert.doesNotMatch(glanceHint(fast, f), /Mana Crypt/, f);
  const conquest = glanceHint(fast, "conquest").toLowerCase();
  for (const name of CONQUEST_BANNED) assert.ok(!conquest.includes(name), name);
  assert.equal(glanceHint(fast, "standard"), fast.hint);
});
