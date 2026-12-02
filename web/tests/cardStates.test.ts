import { test } from "node:test";
import assert from "node:assert/strict";
import { boardCards, cardStates, stateLines, type CardView } from "../src/game/view.ts";

const card = (id: number, extra: Partial<CardView> = {}): CardView => ({ id, owner: "1", controller: "1", zone: "battlefield", name: `Card ${id}`, ...extra });
const names: Record<string, string> = { "1": "Alex", "2": "Mira", "3": "Sam" };
const nameOf = (id: string) => names[id] ?? id;

test("cardStates: ribbons in order of importance", () => {
  assert.deepEqual(cardStates({}), []);
  assert.deepEqual(cardStates({ exerted: true, goadedBy: ["2"], phasedOut: true }), ["phased", "goaded", "exerted"]);
  assert.deepEqual(cardStates({ goadedBy: [] }), [], "goaded by nobody isn't goaded");
});

test("stateLines: what each state means, naming players from the viewer's side", () => {
  const goaded = stateLines(card(1, { goadedBy: ["2", "3"] }), nameOf, "2");
  assert.match(goaded[0], /^Goaded by you and Sam: .*other than you and Sam/);
  assert.match(stateLines(card(1, { phasedOut: true }), nameOf, "2")[0], /during Alex's next untap step/);
  assert.match(stateLines(card(1, { exerted: true }), nameOf, "1")[0], /your next untap step/);
  const mutated = stateLines(card(1, { name: "Nethroi", merged: [card(5, { name: "Gemrazer" }), card(6, { name: "Dreamtail Heron" })] }), nameOf, "2");
  assert.match(mutated[0], /^Mutated: Nethroi on top of Gemrazer and Dreamtail Heron\./);
});

test("boardCards: a mutated creature's merged cards tuck right under it, the bottom one furthest back", () => {
  const top = card(1, { name: "Nethroi", merged: [card(5, { name: "Gemrazer", zone: "battlefield" }), card(6, { name: "Dreamtail Heron" })] });
  const aura = card(9, { name: "Rancor", attachedTo: 1 });
  const [shown] = boardCards([top], new Map([[1, [aura]]]));
  assert.deepEqual(shown.tucked!.map((c) => c.name), ["Rancor", "Dreamtail Heron", "Gemrazer"]);
  assert.equal(shown.tucked![2].mergedInto, 1);
  assert.equal(shown.tucked![0].mergedInto, undefined);
});
