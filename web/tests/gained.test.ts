import { test } from "node:test";
import assert from "node:assert/strict";
import { affectText, keywordIcon, keywordLabel, withoutGained } from "../src/game/gained.ts";
import { manaSymbolClass } from "../src/manaSymbols.ts";

test("keyword icons: plain, colored protection and landwalk; none for keywords the font lacks", () => {
  assert.equal(keywordIcon("Flying", "Flying"), "ms ms-ability-flying");
  assert.equal(keywordIcon("First Strike", "First Strike"), "ms ms-ability-first-strike");
  assert.equal(keywordIcon("Protection", "Protection from red"), "ms ms-ability-protection-red");
  assert.equal(keywordIcon("Protection", "Protection from creatures"), "ms ms-ability-protection");
  assert.equal(keywordIcon("Hexproof", "Hexproof from black"), "ms ms-ability-hexproof-black");
  assert.equal(keywordIcon("Landwalk", "Islandwalk"), "ms ms-ability-islandwalk");
  assert.equal(keywordIcon("Landwalk", "Legendary landwalk"), undefined);
  assert.equal(keywordIcon("Myriad", "Myriad"), undefined);
  assert.equal(keywordIcon(undefined, "{T}: Add {G}."), undefined);
});

test("Forge's text without what was gained", () => {
  const text = "Flying, Haste\r\nVigilance\r\n\r\nWhen this enters, draw a card.\r\n{T}: Add one mana of any color.";
  const gained = [
    { text: "Haste", keyword: "Haste" },
    { text: "Vigilance", keyword: "Vigilance" },
    { text: "{T}: Add one mana of any color." },
  ];
  assert.equal(withoutGained(text, gained), "Flying\n\nWhen this enters, draw a card.");
  assert.equal(withoutGained(text, undefined), text);
});

test("mana symbols in the Mana font", () => {
  assert.equal(manaSymbolClass("G"), "ms ms-g ms-cost");
  assert.equal(manaSymbolClass("W/U"), "ms ms-wu ms-cost");
  assert.equal(manaSymbolClass("2/W"), "ms ms-2w ms-cost");
  assert.equal(manaSymbolClass("G/P"), "ms ms-gp ms-cost");
  assert.equal(manaSymbolClass("12"), "ms ms-12 ms-cost");
  assert.equal(manaSymbolClass("T"), "ms ms-tap ms-cost");
  assert.equal(manaSymbolClass("H"), undefined);
});

test("affectText: an aura's rule as said of the permanent; rules about many cards stay whole", () => {
  assert.equal(affectText("Enchanted creature can't attack or block."), "Can't attack or block");
  assert.equal(affectText("Enchanted creature doesn't untap during its controller's untap step."), "Doesn't untap during its controller's untap step");
  assert.equal(affectText("This creature can't block."), "Can't block");
  assert.equal(affectText("All creatures able to block it do so."), "All creatures able to block it do so");
  assert.equal(affectText("Creatures without flying can't attack."), "Creatures without flying can't attack");
  assert.equal(affectText("Enchanted creature's activated abilities can't be activated."), "Its activated abilities can't be activated");
});

test("Ward and Protection are written out with their details", () => {
  assert.deepEqual(keywordLabel("Ward", "Ward {2}"), { name: "Ward", detail: "{2}" });
  assert.deepEqual(keywordLabel("Ward", "Ward—Sacrifice a creature."), { name: "Ward", detail: "Sacrifice a creature" });
  assert.deepEqual(keywordLabel("Ward", "Ward—Pay 2 life."), { name: "Ward", detail: "Pay 2 life" });
  assert.deepEqual(keywordLabel("Protection", "Protection from red"), { name: "Protection", detail: "from red" });
  assert.deepEqual(keywordLabel("Protection", "Protection from everything"), { name: "Protection", detail: "from everything" });
  assert.deepEqual(keywordLabel("Hexproof", "Hexproof from black"), { name: "Hexproof", detail: "from black" });
  assert.equal(keywordLabel("Hexproof", "Hexproof"), undefined);
  assert.equal(keywordLabel("Flying", "Flying"), undefined);
  assert.equal(keywordLabel(undefined, "Ward {2}"), undefined);
});
