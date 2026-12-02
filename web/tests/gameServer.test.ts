import { test } from "node:test";
import assert from "node:assert/strict";
import { rankSlots } from "../src/game/gameServer.ts";

test("rankSlots: servers that answered as their slot, not draining first, then newest", () => {
  assert.deepEqual(rankSlots([{ slot: "a", ok: false }, { slot: "b", ok: false }]), [], "no slots: plain /ws");
  assert.deepEqual(rankSlots([{ slot: "a", ok: true, startedAt: 1 }, { slot: "b", ok: false }]), ["a"]);
  // A handover: b is new, a drains.
  assert.deepEqual(rankSlots([{ slot: "a", ok: true, draining: true, startedAt: 1 }, { slot: "b", ok: true, startedAt: 2 }]), ["b", "a"]);
  // b just started and a hasn't been told to drain yet: the newer one first.
  assert.deepEqual(rankSlots([{ slot: "a", ok: true, startedAt: 1 }, { slot: "b", ok: true, startedAt: 2 }]), ["b", "a"]);
});
