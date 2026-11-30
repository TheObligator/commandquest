import { test } from "node:test";
import assert from "node:assert/strict";
import { GAME_CHECK_MAX_AGE_MS, gameCheckKey, validSavedCheck, type DeckCard } from "../convex/model/deckRules.ts";

const cards: DeckCard[] = [
  { name: "Atraxa, Praetors' Voice", quantity: 1, board: "commander", scryfallId: "a" },
  { name: "Sol Ring", quantity: 1, board: "main", set: "cmr" },
  { name: "Forest", quantity: 20, board: "main" },
  { name: "Duress", quantity: 1, board: "side" },
  { name: "Maybe Card", quantity: 1, board: "maybe" },
];

test("game check key: same cards in any order, printing or tags give the same key", () => {
  const shuffled = [...cards].reverse().map((c) => ({ ...c, scryfallId: undefined, set: "xyz", tags: ["Ramp"] }));
  assert.equal(gameCheckKey(shuffled), gameCheckKey(cards));
});

test("game check key: the maybeboard doesn't count", () => {
  const more = [...cards, { name: "Another Maybe", quantity: 1, board: "maybe" as const }];
  assert.equal(gameCheckKey(more), gameCheckKey(cards));
});

test("game check key: main, commander and side changes, counts and the extra color all count", () => {
  const key = gameCheckKey(cards);
  assert.notEqual(gameCheckKey(cards.map((c) => (c.name === "Forest" ? { ...c, quantity: 21 } : c))), key);
  assert.notEqual(gameCheckKey(cards.filter((c) => c.board !== "side")), key);
  assert.notEqual(gameCheckKey(cards.map((c) => (c.name === "Sol Ring" ? { ...c, board: "side" as const } : c))), key);
  assert.notEqual(gameCheckKey([...cards, { name: "Island", quantity: 1, board: "main" }]), key);
  assert.notEqual(gameCheckKey(cards, "U"), key);
});

test("saved check: used only while the deck, the support list and the week are the same", () => {
  const now = 1_000_000_000_000;
  const saved = { key: gameCheckKey(cards), support: "s1", checkedAt: now - 1000, problems: ["Too few cards"], needsFreePlay: ["Maybe Card"] };
  const deck = { format: "commander", cards, gameCheck: saved };
  assert.deepEqual(validSavedCheck(deck, "s1", now), { problems: ["Too few cards"], needsFreePlay: ["Maybe Card"] });
  assert.equal(validSavedCheck(deck, "s2", now), undefined, "card support changed");
  assert.equal(validSavedCheck(deck, "", now), undefined, "card support didn't load");
  assert.equal(validSavedCheck(deck, "s1", now + GAME_CHECK_MAX_AGE_MS), undefined, "too old");
  assert.equal(validSavedCheck({ ...deck, cards: cards.slice(1) }, "s1", now), undefined, "deck changed");
  assert.equal(validSavedCheck({ ...deck, extraColor: "R" }, "s1", now), undefined, "extra color changed");
  assert.deepEqual(validSavedCheck({ ...deck, cards: [...cards, { name: "X", quantity: 1, board: "maybe" }] }, "s1", now)?.problems, ["Too few cards"], "maybeboard change keeps it");
  assert.equal(validSavedCheck({ format: "commander", cards }, "s1", now), undefined, "never checked");
});
