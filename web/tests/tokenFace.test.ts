import { test } from "node:test";
import assert from "node:assert/strict";
import { tokenFace } from "../src/tokenFace.ts";

test("tokenFace: a role token is its side of a two-role printing; the second side shows upside down", () => {
  const roles = { layout: "flip", card_faces: [{ name: "Royal" }, { name: "Virtuous" }] };
  assert.deepEqual(tokenFace(roles, "Royal Role"), { face: 0, upsideDown: false });
  assert.deepEqual(tokenFace(roles, "Virtuous Role"), { face: 1, upsideDown: true });
  // A double-faced token has an image per face: the back, the right way up.
  const dfc = { layout: "double_faced_token", card_faces: [{ name: "Treasure" }, { name: "Clue" }] };
  assert.deepEqual(tokenFace(dfc, "Clue"), { face: 1, upsideDown: false });
  assert.deepEqual(tokenFace({ layout: "token" }, "Goblin"), { face: 0, upsideDown: false });
});
