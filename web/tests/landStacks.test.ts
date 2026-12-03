import { test } from "node:test";
import assert from "node:assert/strict";
import { arrange, landGroup, moveCards, moveGroup, redact, type CardState, type CardView } from "../src/game/view.ts";

const card = (id: number, name: string, extra: Partial<CardState & CardView> = {}): CardView =>
  redact({ id, name, owner: "me", controller: "me", zone: "battlefield", types: ["Creature"], ...extra } as CardState, "me") as CardView;
const land = (id: number, name: string, mana: string | undefined, extra: Partial<CardView> = {}) => ({ ...card(id, name, { types: ["Land"] }), mana, ...extra });
/** A row as its cells: [col, [the first card of each pile in it]]. */
const cells = (row: { col: number; cards: CardView[] }[]) => {
  const out: [number, string[]][] = [];
  for (const p of row) {
    const last = out[out.length - 1];
    if (last?.[0] === p.col) last[1].push(p.cards[0].name!);
    else out.push([p.col, [p.cards[0].name!]]);
  }
  return out;
};

test("landGroup: one color, then two, then any color, colorless, nothing, and lands that do more last", () => {
  const keys = [
    landGroup(land(1, "Rogue's Passage", "C", { utilityLand: true })),
    landGroup(land(2, "Command Tower", "WUBRG")),
    landGroup(land(3, "Breeding Pool", "UG")),
    landGroup(land(4, "Forest", "G")),
    landGroup(land(5, "Wastes", "C")),
    landGroup(land(6, "Plains", "W")),
    landGroup(land(7, "Yavimaya Coast", "UGC")),
  ];
  assert.deepEqual([...keys].sort(), [keys[5], keys[3], keys[2], keys[6], keys[1], keys[4], keys[0]]);
  assert.equal(keys[2], keys[6], "the colorless mana of a pain land doesn't split it from the duals");
  assert.equal(landGroup(card(8, "Bear")), null);
  assert.equal(landGroup(land(9, "Forest", undefined)), null, "no word from the server: no group");
});

test("lands that make the same mana share a stack, in group order; tapped ones are their own pile in it", () => {
  const cards = [
    land(1, "Rogue's Passage", "C", { utilityLand: true }),
    land(2, "Breeding Pool", "UG"),
    land(3, "Forest", "G"),
    land(4, "Hinterland Harbor", "UG", { tapped: true }),
    land(5, "Forest", "G", { tapped: true }),
    land(6, "Forest", "G"),
    land(7, "Island", "U"),
    land(8, "Command Tower", "WUBRG"),
    land(9, "Reliquary Tower", "C", { utilityLand: true }),
  ];
  const lands = arrange(cards, {})[2];
  assert.deepEqual(cells(lands), [[0, ["Island"]], [1, ["Forest", "Forest"]], [2, ["Breeding Pool", "Hinterland Harbor"]], [3, ["Command Tower"]], [4, ["Rogue's Passage", "Reliquary Tower"]]]);
  assert.deepEqual(lands.find((p) => p.col === 1)!.cards.map((c) => c.id), [3, 6], "untapped Forests are one pile");
  // Lands the server didn't describe each take their own cell, as before.
  assert.deepEqual(cells(arrange([land(1, "Forest", undefined), land(2, "Temple Garden", undefined)], {})[2]), [[0, ["Forest"]], [1, ["Temple Garden"]]]);
});

test("a land moved by hand keeps its cell; new lands still join their group's stack", () => {
  const cards = [land(1, "Forest", "G"), land(2, "Breeding Pool", "UG"), land(3, "Temple Garden", "GW")];
  // G, then the two-color lands in WUBRG order: Temple Garden (GW) before Breeding Pool (UG).
  assert.deepEqual(cells(arrange(cards, {})[2]), [[0, ["Forest"]], [1, ["Temple Garden"]], [2, ["Breeding Pool"]]]);
  // Breeding Pool dragged onto the Forest: it joins that stack.
  let arr = moveGroup(cards, {}, [2], 2, 2, 0);
  assert.deepEqual(cells(arrange(cards, arr)[2]), [[0, ["Forest", "Breeding Pool"]], [1, ["Temple Garden"]]]);
  // Then out to an empty cell: on its own again.
  arr = moveGroup(cards, arr, [2], 2, 2, 4);
  assert.deepEqual(cells(arrange(cards, arr)[2]), [[0, ["Forest"]], [1, ["Temple Garden"]], [4, ["Breeding Pool"]]]);
  // A new dual joins the Breeding Pool where it was put; tapping a land keeps it in its stack.
  const more = [...cards, land(4, "Hinterland Harbor", "UG"), land(5, "Forest", "G", { tapped: true })];
  assert.deepEqual(cells(arrange(more, arr)[2]), [[0, ["Forest", "Forest"]], [1, ["Temple Garden"]], [4, ["Breeding Pool", "Hinterland Harbor"]]]);
});

test("a land played from hand onto lands joins them; other cards from hand push what's there aside", () => {
  const cards = [land(1, "Forest", "G"), card(2, "Bear")];
  const arr = moveCards(cards, {}, [9], 2, 0, 0, true);
  assert.deepEqual(arr[9], { row: 2, col: 0, stacked: true });
  const pushed = moveCards(cards, {}, [9], 0, 0);
  assert.deepEqual([pushed[9], pushed[2]], [{ row: 0, col: 0 }, { row: 0, col: 1 }]);
});

test("other cards only stack when dropped onto each other, and stay stacked when one gets tapped", () => {
  const rock = (id: number, name: string, extra: Partial<CardView> = {}) => card(id, name, { types: ["Artifact"], ...extra });
  const cards = [rock(1, "Sol Ring"), rock(2, "Arcane Signet"), rock(3, "Mind Stone")];
  assert.deepEqual(cells(arrange(cards, {})[1]), [[0, ["Sol Ring"]], [1, ["Arcane Signet"]], [2, ["Mind Stone"]]]);
  const arr = moveGroup(cards, {}, [2, 3], 2, 1, 0);
  assert.deepEqual(cells(arrange(cards, arr)[1]), [[0, ["Sol Ring", "Arcane Signet", "Mind Stone"]]]);
  const tapped = cards.map((c) => (c.id === 1 ? { ...c, tapped: true } : c));
  assert.deepEqual(cells(arrange(tapped, arr)[1]), [[0, ["Sol Ring", "Arcane Signet", "Mind Stone"]]]);
  // A pile of identical creatures someone moved splits into cells when one taps, as before.
  const goblins = [card(4, "Goblin", { token: true }), card(5, "Goblin", { token: true })];
  const g = moveCards(goblins, {}, [4, 5], 0, 2);
  assert.deepEqual(cells(arrange([goblins[0], { ...goblins[1], tapped: true }], g)[0]), [[2, ["Goblin"]], [3, ["Goblin"]]]);
});
