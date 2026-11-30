import { test } from "node:test";
import assert from "node:assert/strict";
import { stackText } from "../src/game/stackText.ts";

test("stackText: drops the bracket that only names the item's own card", () => {
  const raw = "When Temple of Enlightenment enters, scry 1. [Zone Changer: Temple of Enlightenment (831)]";
  assert.deepEqual(stackText(raw, "Temple of Enlightenment"), { text: "When Temple of Enlightenment enters, scry 1.", info: [] });
});

test("stackText: keeps other cards, without their ids, and copes with commas in names", () => {
  const raw = "Whenever another creature enters, gain 1 life. [Zone Changer: Kenrith, the Returned King (12), Attacker: Llanowar Elves (40)]";
  assert.deepEqual(stackText(raw, "Soul Warden"), {
    text: "Whenever another creature enters, gain 1 life.",
    info: ["Zone Changer: Kenrith, the Returned King", "Attacker: Llanowar Elves"],
  });
});

test("stackText: text without a bracket is unchanged", () => {
  assert.deepEqual(stackText("Draw a card.", "Opt"), { text: "Draw a card.", info: [] });
});

test("stackText: drops an ability's lead-in naming its own card, and card ids anywhere", () => {
  const raw = "Teferi, Temporal Archmage (402) - Untap up to four target permanents.";
  assert.deepEqual(stackText(raw, "Teferi, Temporal Archmage"), { text: "Untap up to four target permanents.", info: [] });
  assert.deepEqual(stackText("Kenrith, the Returned King (12) - Target player draws a card. Llanowar Elves (40) gets +1/+1.", "Someone Else"), {
    text: "Kenrith, the Returned King - Target player draws a card. Llanowar Elves gets +1/+1.",
    info: [],
  });
});

test("stackText: knows the card by its printing's name too", () => {
  const raw = "Sonya Gomez, Learning Together (402) - Destroy up to one target artifact or enchantment.";
  assert.deepEqual(stackText(raw, ["Loran of the Third Path", "Sonya Gomez, Learning Together"]), {
    text: "Destroy up to one target artifact or enchantment.",
    info: [],
  });
});
