import { test } from "node:test";
import assert from "node:assert/strict";
import { arrange, artOf, boardCards, moveCards, prune, redact, tuckedUnder, viewFor, type CardState, type CardView, type GameState } from "../src/game/view.ts";

const card = (id: number, name: string, extra: Partial<CardState> = {}): CardState => ({
  id, name, owner: "me", controller: "me", zone: "battlefield", types: ["Creature"], ...extra,
});

function game(cards: CardState[]): GameState {
  const player = (id: string) => ({ id, name: id, color: "#fff", life: 40, poison: 0, commanderDamage: {}, commanderCasts: 0 });
  return { players: [player("me"), player("o1"), player("o2")], cards, stack: [], turn: 1, active: "me", step: "MAIN1", log: [] };
}

test("hands and libraries: only counts for other players, your own hand in full", () => {
  const g = game([
    card(1, "Sol Ring", { zone: "hand", types: ["Artifact"] }),
    card(2, "Counterspell", { zone: "hand", owner: "o1", controller: "o1", types: ["Instant"] }),
    card(3, "Island", { zone: "library", owner: "o1", controller: "o1", types: ["Land"] }),
  ]);
  const mine = viewFor(g, "me");
  assert.deepEqual(mine.players.map((p) => p.id), ["me", "o1", "o2"]);
  assert.equal(mine.players[0].hand[0].name, "Sol Ring");
  assert.equal(mine.players[1].handCount, 1);
  assert.equal(mine.players[1].hand.length, 0);
  assert.equal(mine.players[1].libraryCount, 1);
  assert.ok(!JSON.stringify(mine).includes("Counterspell"));
  assert.ok(!JSON.stringify(mine).includes("Island"));
  // Seen from o1, players start with o1 and keep turn order.
  assert.deepEqual(viewFor(g, "o1").players.map((p) => p.id), ["o1", "o2", "me"]);
});

test("face-down exile: everyone sees it's there and who may look, only they see the face", () => {
  // Gonti (o1) exiled the top of my library face down: only o1 may look at it.
  const g = game([card(1, "Rhystic Study", { zone: "exile", types: ["Enchantment"], faceDown: true, visibleTo: ["o1"] })]);
  const mine = viewFor(g, "me").players[0].exile[0];
  assert.equal(mine.hidden, true);
  assert.equal(mine.faceDown, true);
  assert.equal(mine.name, undefined);
  assert.deepEqual(mine.visibleTo, ["o1"]);
  assert.ok(!JSON.stringify(viewFor(g, "o2")).includes("Rhystic"));
  const theirs = viewFor(g, "o1").players.find((p) => p.id === "me")!.exile[0];
  assert.equal(theirs.name, "Rhystic Study");
  assert.equal(theirs.hidden, undefined);
});

test("face-down permanents show as 2/2 creatures with their public state only", () => {
  const v = redact(card(1, "Den Protector", { faceDown: true, tapped: true, counters: { "+1/+1": 1 } }), "o1");
  assert.deepEqual(v, { id: 1, owner: "me", controller: "me", zone: "battlefield", hidden: true, faceDown: true, types: ["Creature"], power: 3, toughness: 3, tapped: true, counters: { "+1/+1": 1 } });
});

test("battlefield rows: creatures, other permanents, lands; identical cards pile up", () => {
  const cards = [
    card(1, "Forest", { types: ["Land"] }),
    card(2, "Goblin", { token: true }),
    card(3, "Sol Ring", { types: ["Artifact"] }),
    card(4, "Goblin", { token: true }),
    card(5, "Forest", { types: ["Land"], tapped: true }),
    card(6, "Forest", { types: ["Land"] }),
  ].map((c) => redact(c, "me"));
  const [creatures, others, lands] = arrange(cards, {});
  assert.deepEqual(creatures.map((p) => p.cards.map((c) => c.id)), [[2, 4]]);
  assert.deepEqual(others.map((p) => p.cards.map((c) => c.id)), [[3]]);
  // A tapped Forest isn't piled with untapped ones.
  assert.deepEqual(lands.map((p) => p.cards.map((c) => c.id)), [[1, 6], [5]]);
});

test("moving cards to any cell; a taken cell swaps; new cards fill the first free cell", () => {
  const cards = [card(1, "A"), card(2, "B"), card(3, "Sol Ring", { types: ["Artifact"] })].map((c) => redact(c, "me"));
  const ids = (r: ReturnType<typeof arrange>[number]) => r.map((p) => [p.cards[0].id, p.col]);
  assert.deepEqual(ids(arrange(cards, {})[0]), [[1, 0], [2, 1]]);
  let arr = moveCards(cards, {}, [3], 0, 4); // the artifact into the creature row, with a gap
  assert.deepEqual(ids(arrange(cards, arr)[0]), [[1, 0], [2, 1], [3, 4]]);
  assert.equal(arrange(cards, arr)[1].length, 0);
  arr = moveCards(cards, arr, [3], 0, 0); // onto A: they swap
  assert.deepEqual(ids(arrange(cards, arr)[0]), [[3, 0], [2, 1], [1, 4]]);
  // A new creature takes the first free cell, without moving anything.
  const more = [...cards, redact(card(4, "C"), "me")];
  assert.deepEqual(ids(arrange(more, arr)[0]), [[3, 0], [2, 1], [4, 2], [1, 4]]);
  // Played from hand onto a taken cell: the card there moves right to the next free cell.
  arr = moveCards(more, arr, [9], 0, 1);
  assert.deepEqual(arr[9], { row: 0, col: 1 });
  assert.deepEqual(arr[2], { row: 0, col: 3 });
  assert.deepEqual(Object.keys(prune(arr, cards.slice(1), [9])).map(Number).sort(), [2, 3, 9]);
});

test("a new copy of a card joins its pile wherever that pile was moved", () => {
  const goblin = (id: number) => redact(card(id, "Goblin", { token: true }), "me");
  const arr = moveCards([goblin(1)], {}, [1], 0, 3);
  const [row] = arrange([goblin(1), goblin(2)], arr);
  assert.deepEqual(row.map((p) => [p.col, p.cards.map((c) => c.id)]), [[3, [1, 2]]]);
});

test("with a width, cards are centered; new cards join an arranged row near the middle", () => {
  const cards = [card(1, "A"), card(2, "B"), card(3, "Forest", { types: ["Land"] })].map((c) => redact(c, "me"));
  const ids = (r: ReturnType<typeof arrange>[number]) => r.map((p) => [p.cards[0].id, p.col]);
  // 9 columns: two creatures in the middle, the land under them.
  const [creatures, , lands] = arrange(cards, {}, 9);
  assert.deepEqual(ids(creatures), [[1, 3], [2, 4]]);
  assert.deepEqual(ids(lands), [[3, 4]]);
  // Dragging pins the cards where they show; new creatures go beside them, one each side.
  const arr = moveCards(cards, {}, [3], 2, 4, 9);
  assert.deepEqual(arr[1], { row: 0, col: 3 });
  const more = [...cards, redact(card(4, "C"), "me"), redact(card(5, "D"), "me")];
  assert.deepEqual(ids(arrange(more, arr, 9)[0]), [[5, 2], [1, 3], [2, 4], [4, 5]]);
});

test("a board shows its rows with cards plus one empty row to play into", async () => {
  const { shownRows, dropRow } = await import("../src/game/view.ts");
  const pile = { key: "x", col: 0, cards: [] };
  assert.deepEqual(shownRows([[], [], []]), [0]);
  assert.deepEqual(shownRows([[], [], [pile]]), [0, 2]);
  assert.deepEqual(shownRows([[pile], [], [pile]]), [0, 1, 2]);
  assert.deepEqual(shownRows([[pile], [pile], [pile]]), [0, 1, 2]);
  assert.deepEqual(shownRows([[pile], [pile], []]), [0, 1, 2]);
  // On the empty row: a land goes to the lands row if that's empty too; otherwise where it's dropped.
  assert.equal(dropRow(0, [[], [], []], { types: ["Land"] }), 2);
  assert.equal(dropRow(0, [[], [], [pile]], { types: ["Land"] }), 0);
  assert.equal(dropRow(0, [[], [], [pile]], { types: ["Artifact"] }), 1);
  assert.equal(dropRow(2, [[], [], [pile]], { types: ["Creature"] }), 2);
});

test("a copy shows the card it copies, and a nontoken copy of a token shows the token", () => {
  const base = { id: 1, owner: "a", controller: "a", zone: "battlefield" as const, types: ["Creature"] };
  // Mishra's Warform: a 4/4 token copy of an artifact, under another name.
  const warform = artOf({ ...base, name: "Mishra's Warform", token: true, copyOf: "Sol Ring", power: 4, toughness: 4 });
  assert.equal(warform.name, "Sol Ring");
  assert.equal(warform.token, false, "the card's art, not a token printing");
  assert.equal(warform.power, 4, "its own P/T");
  // A Clone copying a Goblin token.
  assert.equal(artOf({ ...base, name: "Goblin", tokenKey: "t:r_1_1_goblin|10E|4" }).token, true);
  const plain = { ...base, name: "Grizzly Bears" };
  assert.equal(artOf(plain), plain);
  // A Clone of a precon card: the copied card by its name, not the Clone's own printing.
  assert.equal(artOf({ ...base, name: "Sol Ring", copyOf: "Sol Ring", art: "abe6d2a2-3bc7-4998-bd46-50af74344b5d" }).art, undefined);
});

test("tuckedUnder: auras and equipment go under their permanent, whoever controls them; held exiles under their holder", () => {
  const v = (id: number, extra: Partial<CardView> = {}): CardView => ({ id, owner: "me", controller: "me", zone: "battlefield", name: `c${id}`, ...extra });
  const me = {
    battlefield: [v(1), v(2, { attachedTo: 1 }), v(3, { attachedTo: 2 }), v(4), v(9, { attachedTo: 99 })],
    exile: [] as CardView[],
  };
  const opp = {
    battlefield: [v(5, { owner: "o1", controller: "o1", attachedTo: 4 }), v(6, { owner: "o1", controller: "o1" })],
    exile: [v(7, { owner: "o1", controller: "o1", zone: "exile", exileStatus: [{ kind: "with", source: "Oblivion Ring", sourceId: 6 }] }),
      v(8, { owner: "o1", controller: "o1", zone: "exile", exileStatus: [{ kind: "with", source: "Gone", sourceId: 42 }] })],
  };
  const t = tuckedUnder([me, opp]);
  // The aura on the equipment goes under the creature the equipment is on, right behind the
  // equipment (the list runs back to front).
  assert.deepEqual(t.get(1)?.map((c) => c.id), [3, 2]);
  // The opponent's Pacifism sits under my creature; their Oblivion Ring holds its card.
  assert.deepEqual(t.get(4)?.map((c) => c.id), [5]);
  assert.deepEqual(t.get(6)?.map((c) => c.id), [7]);
  // A holder or host that's gone: nothing tucked.
  assert.equal([...t.values()].flat().some((c) => c.id === 8 || c.id === 9), false);

  const mine = boardCards(me.battlefield, t);
  assert.deepEqual(mine.map((c) => c.id), [1, 4, 9]);
  assert.deepEqual(mine[0].tucked?.map((c) => c.id), [3, 2]);
  assert.deepEqual(boardCards(opp.battlefield, t).map((c) => c.id), [6]);

  // Strata Scythe on a creature, holding a land it exiled, plus an aura: the land sits behind the
  // Scythe, not in front of it.
  const scythe = tuckedUnder([{
    battlefield: [v(10), v(11, { attachedTo: 10 }), v(12, { attachedTo: 10 })],
    exile: [v(13, { zone: "exile", exileStatus: [{ kind: "with", source: "Strata Scythe", sourceId: 11 }] })],
  }]);
  assert.deepEqual(scythe.get(10)?.map((c) => c.id), [13, 11, 12]);
  // A permanent with cards under it never joins a pile of identical cards.
  const piles = arrange([...boardCards([v(10, { name: "Bear" }), v(11, { name: "Bear" }), v(12, { name: "Rancor", attachedTo: 10 })], tuckedUnder([{ battlefield: [v(10, { name: "Bear" }), v(11, { name: "Bear" }), v(12, { name: "Rancor", attachedTo: 10 })], exile: [] }]))], {});
  assert.equal(piles.flat().length, 2);
});

test("a face-down permanent you can see has its hidden face tucked right under its token", () => {
  const v = (id: number, extra: Partial<CardView> = {}): CardView => ({ id, owner: "me", controller: "me", zone: "battlefield", ...extra });
  const bf = [v(1, { name: "Exalted Angel", faceDown: true, types: ["Creature"] }), v(2, { name: "Rancor", attachedTo: 1 }), v(3, { hidden: true, faceDown: true })];
  const [angel, theirs] = boardCards(bf, tuckedUnder([{ battlefield: bf, exile: [] }]));
  // The aura first, the hidden face last: nearest the token.
  assert.deepEqual(angel.tucked?.map((c) => [c.id, !!c.faceShown]), [[2, false], [1, true]]);
  assert.equal(angel.faceShown, undefined, "the permanent itself shows its token");
  // One nobody here can see: nothing tucked under it.
  assert.equal(theirs.tucked, undefined);
});

test("dragging selected cards together keeps their shape; cards in the way move aside", async () => {
  const { moveGroup } = await import("../src/game/view.ts");
  const at = (arr: Record<number, { row: number; col: number }>, id: number) => [arr[id].row, arr[id].col];
  // Creatures A B C at 0,1,2; Sol Ring under A; a land under B.
  const cards = [card(1, "A"), card(2, "B"), card(3, "C"), card(4, "Sol Ring", { types: ["Artifact"] }), card(5, "Forest", { types: ["Land"] })].map((c) => redact(c, "me"));
  let arr = moveCards(cards, {}, [4], 1, 0);
  arr = moveCards(cards, arr, [5], 2, 1);
  assert.deepEqual([at(arr, 1), at(arr, 2), at(arr, 3), at(arr, 4), at(arr, 5)], [[0, 0], [0, 1], [0, 2], [1, 0], [2, 1]]);
  // Grab B (with A and Sol Ring selected too) and drop it on the empty cell right of C: A lands on 2,
  // B on 3, Sol Ring on 1,2. C was in A's way, so it takes the cell A left.
  const moved = moveGroup(cards, arr, [1, 2, 4], 2, 0, 3);
  assert.deepEqual([at(moved, 1), at(moved, 2), at(moved, 3), at(moved, 4), at(moved, 5)], [[0, 2], [0, 3], [0, 0], [1, 2], [2, 1]]);
  // Dropped where it would hang off the board (left of the edge, below the last row), the group shifts back on.
  const edge = moveGroup(cards, arr, [1, 2, 4], 1, 2, -3, 0, [0, 1, 2]);
  assert.deepEqual([at(edge, 1), at(edge, 2), at(edge, 4)], [[1, 0], [1, 1], [2, 0]]);
  // The land was in Sol Ring's way and Sol Ring's old cell is free: it swaps there.
  assert.deepEqual(at(edge, 5), [2, 1]);
  // Dropped onto another card, the cards stack on it, all in its cell, whatever the group's shape.
  const onC = moveGroup(cards, arr, [1, 2, 4], 2, 0, 2);
  assert.deepEqual([onC[1], onC[2], onC[4]], [0, 0, 0].map(() => ({ row: 0, col: 2, stacked: true })));
  assert.deepEqual(arrange(cards, onC)[0].map((p) => [p.col, p.cards[0].id]), [[2, 3], [2, 1], [2, 2], [2, 4]]);
  // One pile on its own too: C onto A.
  assert.deepEqual(arrange(cards, moveGroup(cards, arr, [3], 3, 0, 0))[0].map((p) => [p.col, p.cards[0].id]), [[0, 1], [0, 3], [1, 2]]);
});

test("a card in the group's way fills a cell the group left", async () => {
  const { moveGroup } = await import("../src/game/view.ts");
  const cards = [card(1, "A"), card(2, "B"), card(3, "C"), card(4, "D")].map((c) => redact(c, "me"));
  // A B C D in a row; drag A and B one cell right: C, in B's way, slides into the cell A left.
  let arr = moveGroup(cards, {}, [1, 2], 1, 0, 1);
  assert.deepEqual([arr[1], arr[2], arr[3], arr[4]].map((p) => p.col), [1, 2, 0, 3]);
  // Now C A B D: drag A (with C) to the empty cell past D. A lands on 4, C on 3, and D takes C's old cell.
  arr = moveGroup(cards, arr, [3, 1], 1, 0, 4);
  assert.deepEqual([arr[3], arr[1], arr[2], arr[4]].map((p) => p.col), [3, 4, 2, 0]);
});
