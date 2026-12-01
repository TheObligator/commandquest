import { test } from "node:test";
import assert from "node:assert/strict";
import { dungeonDepth } from "../src/game/dungeon.ts";
import { tokenFace } from "../src/tokenFace.ts";

test("dungeonDepth: Undercity's rooms by level, a room reachable two ways at its deepest", () => {
  const r = (name: string, ...next: string[]) => ({ name, next });
  const undercity = [
    r("Secret Entrance", "Forge", "Lost Well"),
    r("Forge", "Trap!", "Arena"),
    r("Lost Well", "Arena", "Stash"),
    r("Trap!", "Archive"),
    r("Arena", "Archive", "Catacombs"),
    r("Stash", "Catacombs"),
    r("Archive", "Throne of the Dead Three"),
    r("Catacombs", "Throne of the Dead Three"),
    r("Throne of the Dead Three"),
  ];
  const d = dungeonDepth(undercity);
  assert.deepEqual([...d.entries()].sort((a, b) => a[1] - b[1]).map(([n, i]) => `${i}:${n}`), [
    "0:Secret Entrance", "1:Forge", "1:Lost Well", "2:Trap!", "2:Arena", "2:Stash", "3:Archive", "3:Catacombs", "4:Throne of the Dead Three",
  ]);
  assert.equal(dungeonDepth([]).size, 0);
});

test("tokenFace: Forge's \"Max Speed!\" is the back of Scryfall's Start Your Engines! // Max Speed", () => {
  const speed = { layout: "double_faced_token", card_faces: [{ name: "Start Your Engines!" }, { name: "Max Speed" }] };
  assert.equal(tokenFace(speed, "Max Speed!").face, 1);
  assert.equal(tokenFace(speed, "Start Your Engines!").face, 0);
  const initiative = { layout: "double_faced_token", card_faces: [{ name: "Undercity" }, { name: "The Initiative" }] };
  assert.equal(tokenFace(initiative, "The Initiative").face, 1);
});
