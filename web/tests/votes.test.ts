import { test } from "node:test";
import assert from "node:assert/strict";
import { voteLine } from "../src/game/votes.ts";
import type { VoteState } from "../src/game/view.ts";

const names: Record<string, string> = { a: "Alex", k: "Kim", me: "Me" };
const nameOf = (id: string) => names[id] ?? id;

test("the bar's vote line: the count so far, who voted, who's voting and who's next", () => {
  const v: VoteState = {
    question: "Your vote.",
    voter: "me",
    options: [{ label: "Sol Ring", cardId: 1, votes: ["a"] }, { label: "Rhystic Study", cardId: 2, votes: [] }],
    voters: [{ player: "a", votes: ["Sol Ring"] }, { player: "me", votes: [], now: true }, { player: "k", votes: [] }],
  };
  assert.equal(voteLine(v, "me", nameOf), "Votes: Sol Ring 1 · Alex voted, you're voting, then Kim");
});

test("before anyone votes", () => {
  const v: VoteState = { question: "", voter: "me", options: [{ label: "Sol Ring", votes: [] }], voters: [{ player: "me", votes: [], now: true }, { player: "k", votes: [] }] };
  assert.equal(voteLine(v, "me", nameOf), "No votes yet · you're voting, then Kim");
});
