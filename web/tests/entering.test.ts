import { test } from "node:test";
import assert from "node:assert/strict";
import { enterLabels, enterQuestion, enterTitle, isEnterQuestion } from "../src/game/entering.ts";
import type { LivePrompt } from "../src/game/useLiveGame.ts";

const yesNo = { ok: { label: "Yes", enabled: true }, cancel: { label: "No", enabled: true } };

test("Unleash: the server's words and buttons", () => {
  const p: LivePrompt = {
    ...yesNo,
    message: "Apply replacement effect of Rakdos Cackler?\r\nUnleash (You may have this creature enter with a +1/+1 counter on it.)",
    entering: { card: 1, name: "Rakdos Cackler", title: "Unleash", reminder: "…", question: "Enter with a +1/+1 counter?", ok: "With counter", cancel: "No counter" },
  };
  assert.ok(isEnterQuestion(p));
  assert.equal(enterQuestion(p as Parameters<typeof enterQuestion>[0]), "Enter with a +1/+1 counter?");
  assert.deepEqual(enterLabels(p as Parameters<typeof enterLabels>[0]), { ok: "With counter", cancel: "No counter" });
});

test("another card: Forge's question without its 'Apply replacement effect' line, Forge's buttons", () => {
  const p = {
    ...yesNo,
    message: "Apply replacement effect of Clone?\nYou may have Clone enter as a copy of a creature on the battlefield.",
    entering: { card: 2, name: "Clone", title: "Clone", reminder: "" },
  };
  assert.ok(isEnterQuestion(p));
  assert.equal(enterQuestion(p), "You may have Clone enter as a copy of a creature on the battlefield.");
  assert.deepEqual(enterLabels(p), { ok: "Yes", cancel: "No" });
});

test("a pick on the table (Devour's sacrifices), paying, or no prompt: not a window", () => {
  const entering = { card: 3, name: "Skullmulcher", title: "Devour 1", reminder: "" };
  assert.equal(isEnterQuestion({ ...yesNo, message: "", entering: { ...entering, pick: "Choose the creatures to sacrifice" } }), false);
  assert.equal(isEnterQuestion({ ...yesNo, message: "", entering, pay: { cost: "{1}", card: "x" } as LivePrompt["pay"] }), false);
  assert.equal(isEnterQuestion({ ...yesNo, message: "Priority" }), false);
  assert.equal(isEnterQuestion(null), false);
});

test("a question that isn't about entering is titled with the card's name", () => {
  assert.equal(enterTitle({ card: 1, name: "Rakdos Cackler", title: "Unleash", reminder: "" }), "Rakdos Cackler is entering");
  assert.equal(enterTitle({ card: 2, name: "Angel of Invention", title: "Fabricate 2", reminder: "", heading: "Angel of Invention" }), "Angel of Invention");
});
