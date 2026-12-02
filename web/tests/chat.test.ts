import { test } from "node:test";
import assert from "node:assert/strict";
import { chatUnread } from "../src/game/chat.ts";

test("chatUnread: messages after you last looked, not your own; table notes count", () => {
  const msgs = [
    { at: 10, userId: "a" },
    { at: 20, userId: "me" },
    { at: 30, userId: null },
    { at: 40, userId: "b" },
  ];
  assert.equal(chatUnread(msgs, 0, "me"), 3);
  assert.equal(chatUnread(msgs, 25, "me"), 2);
  assert.equal(chatUnread(msgs, 40, "me"), 0);
});
