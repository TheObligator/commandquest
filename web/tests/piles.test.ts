import { test } from "node:test";
import assert from "node:assert/strict";
import { pilesOf, sectioned } from "../src/game/piles.ts";
import type { CardView } from "../src/game/view.ts";

const card = (id: number, name: string, extra: Partial<CardView> = {}): CardView => ({ id, name, owner: "me", controller: "me", zone: "command", ...extra });

test("identical emblems stack; other cards stay on their own", () => {
  const cards = [card(1, "Emblem — Elspeth, Sun's Champion"), card(2, "Atraxa", { commander: true }), card(3, "Emblem — Elspeth, Sun's Champion"), card(4, "Emblem — Chandra, Torch of Defiance")];
  const piles = pilesOf(cards, (c) => !!c.name?.startsWith("Emblem"));
  assert.deepEqual(piles.map((p) => p.map((c) => c.id)), [[1, 3], [2], [4]]);
  assert.deepEqual(pilesOf(cards).map((p) => p.length), [1, 1, 1, 1]);
});

test("sections keep their order, drop empty ones, and put the rest in Other", () => {
  const cards = [card(1, "Emblem — Elspeth"), card(2, "The Monarch"), card(3, "Atraxa", { commander: true })];
  const out = sectioned(cards, [
    { title: "Commander", has: (c) => !!c.commander },
    { title: "Dungeon", has: (c) => c.name === "Undercity" },
    { title: "Emblems", has: (c) => !!c.name?.startsWith("Emblem") },
  ]);
  assert.deepEqual(out.map((s) => [s.title, s.cards.map((c) => c.id)]), [["Commander", [3]], ["Emblems", [1]], ["Other", [2]]]);
  assert.deepEqual(sectioned(cards).map((s) => s.title), [""]);
});
