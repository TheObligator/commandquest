import { test } from "node:test";
import assert from "node:assert/strict";
import { exileLines } from "../src/game/exileStatus.ts";

const names: Record<string, string> = { "0": "Alex", "1": "Sam" };
const nameOf = (id: string) => names[id] ?? id;

test("suspended: ribbon with its time counters; the owner reads 'you'", () => {
  const card = { owner: "0", exileStatus: [{ kind: "suspended" as const, time: 3 }] };
  const [mine] = exileLines(card, "0", nameOf);
  assert.equal(mine.ribbon, "Suspended · 3");
  assert.match(mine.long, /^Suspended with 3 time counters\. At the start of your upkeep, one comes off\. When the last is removed, you cast it/);
  const [theirs] = exileLines(card, "1", nameOf);
  assert.match(theirs.long, /Alex's upkeep.*Alex casts it/);
  assert.equal(exileLines({ owner: "0", exileStatus: [{ kind: "suspended", time: 1 }] }, "1", nameOf)[0].short, "Cast free at the next upkeep");
});

test("can play: who, whether free, and the card that allows it", () => {
  const card = { owner: "1", exileStatus: [{ kind: "play" as const, players: ["0"], source: "Light Up the Stage", text: "Until the end of your next turn, you may play that card." }] };
  const [line] = exileLines(card, "1", nameOf);
  assert.equal(line.ribbon, "Can play");
  assert.equal(line.short, "Alex can play it (Light Up the Stage)");
  assert.match(line.long, /“Until the end of your next turn/);
  const [free] = exileLines({ owner: "0", exileStatus: [{ kind: "play", players: ["0"], free: true }] }, "0", nameOf);
  assert.equal(free.ribbon, "Can play free");
  assert.equal(free.short, "You can play it free");
});

test("exiled with another card, then the rest in order", () => {
  const card = { owner: "1", exileStatus: [{ kind: "foretold" as const }, { kind: "with" as const, source: "Oblivion Ring", sourceController: "0" }] };
  const lines = exileLines(card, "0", nameOf);
  assert.deepEqual(lines.map((l) => l.ribbon), ["Foretold", "Oblivion Ring"]);
  assert.equal(lines[1].short, "Exiled with Oblivion Ring (you)");
  assert.deepEqual(exileLines({ owner: "0" }, "0", nameOf), []);
});
