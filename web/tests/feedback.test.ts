import { test } from "node:test";
import assert from "node:assert/strict";
import { cleanFeedback, cleanNote, FeedbackError, MAX_BODY, noticeTitle, statusLabel, titleFrom } from "../convex/model/feedback.ts";
import { buildContext, describeCard, likelyCauses } from "../src/feedback/context.ts";
import { replayEnd } from "../scripts/feedback.ts";
import type { CardView, GameView } from "../src/game/view.ts";

test("cleanFeedback trims, and takes a bug's title from its first line", () => {
  assert.deepEqual(cleanFeedback({ kind: "bug", title: "  ", body: "\n  Bolt hit me\r\nnot the bear  " }), { kind: "bug", title: "Bolt hit me", body: "Bolt hit me\nnot the bear" });
  assert.deepEqual(cleanFeedback({ kind: "feature", title: " Pin  cards ", body: "x", expected: "  " }), { kind: "feature", title: "Pin cards", body: "x" });
});

test("cleanFeedback rejects bad input with player-facing messages", () => {
  const bad = (input: Parameters<typeof cleanFeedback>[0], msg: RegExp) => assert.throws(() => cleanFeedback(input), (e) => e instanceof FeedbackError && msg.test(e.message));
  bad({ kind: "rant", title: "", body: "x" }, /Unknown kind/);
  bad({ kind: "bug", title: "", body: "  " }, /went wrong/);
  bad({ kind: "suggestion", title: "", body: "" }, /Describe/);
  bad({ kind: "bug", title: "", body: "x".repeat(MAX_BODY + 1) }, /under/);
  bad({ kind: "bug", title: "t".repeat(121), body: "x" }, /title/);
});

test("titleFrom cuts a long first line at a word", () => {
  const t = titleFrom(`${"word ".repeat(30)}\nsecond`);
  assert.ok(t.endsWith("…") && t.length <= 81, t);
  assert.ok(!t.includes("second"));
});

test("cleanNote and the player's words for statuses", () => {
  assert.equal(cleanNote("  "), undefined);
  assert.throws(() => cleanNote("x".repeat(1001)), FeedbackError);
  assert.equal(statusLabel("fixed", "bug"), "Fixed");
  assert.equal(statusLabel("fixed", "feature"), "Added");
  assert.equal(statusLabel("soon", "bug"), "In next update");
  assert.equal(noticeTitle("fixed", "bug"), "Your bug report was fixed");
  assert.equal(noticeTitle("fixed", "suggestion"), "Your suggestion was added");
  assert.equal(noticeTitle("wontfix", "feature"), "About your feature request");
});

const bolt: CardView = { id: 7, owner: "p1", controller: "p1", zone: "battlefield", name: "Grizzly Bears", power: 2, toughness: 2, tapped: true, counters: { "+1/+1": 1 } };
const view = (log: string[], extra: Partial<GameView> = {}): GameView =>
  ({
    viewer: "p1",
    players: [
      { id: "p1", name: "Sam", life: 17, handCount: 3, libraryCount: 80, battlefield: [bolt] },
      { id: "p2", name: "AI 1", life: 40, handCount: 7, libraryCount: 90, battlefield: [] },
    ],
    stack: [{ id: 1, controller: "p2", name: "Lightning Bolt", kind: "Spell", targets: [{ label: "Grizzly Bears", cardId: 7 }] }],
    turn: 6,
    active: "p2",
    step: "MAIN1",
    log,
    ...extra,
  }) as unknown as GameView;

test("describeCard says where it is and what's on it", () => {
  assert.equal(describeCard(view([]), bolt), "Grizzly Bears · #7 · in battlefield · controller Sam · tapped · 2/2 · counters 1 +1/+1");
});

test("likelyCauses flags a recent rewind, a by-hand action, card support, free play and errors", () => {
  const causes = likelyCauses({ game: { view: view(["Rewound to turn 6", "Sam tapped Forest (by hand)"], { freePlay: true }) }, errors: ["boom"], support: "Doesn't copy" });
  assert.deepEqual(causes, [
    "A rewind happened just before",
    "A manual (by hand) action happened just before",
    "The card isn't fully supported: Doesn't copy",
    "Free play is on (manual overrides allowed)",
    "1 error in the browser (below)",
  ]);
  assert.deepEqual(likelyCauses({ game: { view: view(["Sam draws a card"]) }, errors: [] }), ["Nothing unusual noticed"]);
  assert.deepEqual(likelyCauses({ errors: [] }), []);
});

test("buildContext writes the moment, players, card, causes and the last log lines", () => {
  const log = Array.from({ length: 150 }, (_, i) => `line ${i}`);
  const text = buildContext({ game: { view: view(log), prompt: { message: "Choose targets", card: "Lightning Bolt" }, card: bolt, table: "2 players" }, errors: [] });
  assert.match(text, /Turn 6 · AI 1's turn · step MAIN1 · 2 players/);
  assert.match(text, /Prompt: Choose targets \(about Lightning Bolt\)/);
  assert.match(text, /- Lightning Bolt \(Spell, AI 1\) → Grizzly Bears/);
  assert.match(text, /- Sam \(reporter\): 17 life/);
  assert.match(text, /### The card\nGrizzly Bears/);
  assert.ok(text.includes("line 149") && text.includes("line 50") && !text.includes("line 49\n"));
  assert.equal(buildContext({ errors: [] }), "");
  assert.match(buildContext({ errors: ["12:00:00 boom"] }), /### Browser errors\n```\n12:00:00 boom/);
});

test("the game server's side: last actions, its errors and Forge's crash reports, as causes and sections", () => {
  const server = { actions: ["12:00:01 {\"t\":\"ok\"}"], errors: ["12:00:02 java.lang.NullPointerException\n    at x"], engine: ["12:00:03 Crash\n```boom```"], token: "t" };
  const input = { game: { view: view(["Sam draws a card"]) }, server, errors: [] };
  assert.deepEqual(likelyCauses(input), ["1 error on the game server for this player (below)", "1 Forge crash report since the game started (below)"]);
  const text = buildContext(input);
  assert.match(text, /### Their last actions \(game server\)\n```\n12:00:01 \{"t":"ok"\}\n```/);
  assert.match(text, /### Errors on the game server\n```\n12:00:02 java.lang.NullPointerException/);
  assert.ok(text.includes("Crash\n'''boom'''"), "a fence inside can't end the block");
  assert.deepEqual(likelyCauses({ game: { view: view([]) }, server: { actions: [], errors: [], engine: [], noAnswer: true }, errors: [] }), [
    "The game server didn't answer the report (disconnected or stuck?)",
  ]);
});

test("replayEnd applies a replay's frames and its log", () => {
  const end = replayEnd({
    meta: { turns: 2 },
    frames: [
      { turn: 1, players: [{ id: "1" }], cards: { "5": { name: "Plains" } }, logAdd: ["a", "b"] },
      { turn: 2, cards: { "5": { tapped: true }, "6": { name: "Island" } }, logCut: 1, logAdd: ["c"] },
    ],
  });
  assert.deepEqual(end.view, { turn: 2, players: [{ id: "1" }], cards: { "5": { name: "Plains", tapped: true }, "6": { name: "Island" } } });
  assert.deepEqual(end.log, ["a", "c"]);
  assert.equal(end.frames, 2);
});
