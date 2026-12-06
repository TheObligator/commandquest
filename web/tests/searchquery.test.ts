// Deck search helpers: saved search additions (src/searchquery.ts) and EDHREC commander pages (src/edhrec.ts).
import { test } from "node:test";
import assert from "node:assert/strict";
import { commanderSlug, parsePage } from "../src/edhrec.ts";
import { displayTerms, edhrecTop, forEdhrecCards, hasOrder, joinQuery, locallyReadable, nameTerms, restrictToNames, stripDisplay } from "../src/searchquery.ts";

test("display keywords split from the filters", () => {
  assert.equal(stripDisplay("game:paper order:cmc dir:desc"), "game:paper");
  assert.equal(displayTerms("game:paper order:cmc dir:desc"), "order:cmc dir:desc");
  assert.equal(stripDisplay('o:"draw a card" unique:prints'), 'o:"draw a card"');
  assert.equal(hasOrder("t:elf order:name"), true);
  assert.equal(hasOrder("t:elf prefer:newest"), false);
});

test("joinQuery wraps each multi-term part and drops empty ones", () => {
  assert.equal(joinQuery("t:dragon or t:angel", "", "game:paper"), "(t:dragon or t:angel) game:paper");
  assert.equal(joinQuery("sol ring"), "sol ring");
  assert.equal(joinQuery("bolt", "id<=r"), "bolt id<=r");
});

test("EDHREC's cards all pass paper/Commander pool filters, so those are skipped locally", () => {
  assert.equal(forEdhrecCards("game:paper -is:digital f:commander order:cmc"), "");
  assert.equal(forEdhrecCards("t:elf game:paper"), "t:elf");
});

test("only queries the local matcher reads exactly are run locally", () => {
  assert.equal(locallyReadable("t:creature pow>=4 o:draw"), true);
  assert.equal(locallyReadable('!"Sol Ring"'), true);
  assert.equal(locallyReadable("lightning bolt"), true);
  assert.equal(locallyReadable("is:legendary -is:creature id<=wu"), true);
  assert.equal(locallyReadable("t:elf order:name"), true);
  assert.equal(locallyReadable("set:dmu"), false);
  assert.equal(locallyReadable("is:fetchland"), false);
  assert.equal(locallyReadable("(t:land or f:modern)"), false);
});

test("EDHREC page names", () => {
  assert.equal(commanderSlug(["Whtz, the Bibliophile"]), "whtz-the-bibliophile");
  assert.equal(commanderSlug(["Atraxa, Praetors' Voice"]), "atraxa-praetors-voice");
  assert.equal(commanderSlug(["Tymna the Weaver", "Kraum, Ludevic's Opus"]), "kraum-ludevics-opus-tymna-the-weaver");
  assert.equal(commanderSlug(["Ratadrabik of Urborg"]), "ratadrabik-of-urborg");
  assert.equal(commanderSlug(["Lim-Dûl the Necromancer"]), "lim-dul-the-necromancer");
});

test("an EDHREC page becomes cards by share of decks, each once", () => {
  const view = (name: string, num_decks: number, potential_decks: number) => ({ name, id: `${name}-id`, num_decks, potential_decks });
  const page = {
    container: {
      json_dict: {
        cardlists: [
          { cardviews: [view("Sol Ring", 900, 1000), view("Rhystic Study", 400, 1000)] },
          { cardviews: [view("Counterspell", 600, 1000), view("Sol Ring", 900, 1000), { name: "No data", id: "x" }] },
        ],
      },
    },
  };
  assert.deepEqual(parsePage(page).map((c) => [c.name, c.inclusion]), [["Sol Ring", 0.9], ["Counterspell", 0.6], ["Rhystic Study", 0.4]]);
  assert.deepEqual(parsePage({}), []);
});

test("restrictToNames packs names into queries Scryfall reads whole", () => {
  assert.deepEqual(restrictToNames("set:dmu", ['Sol Ring', 'Delver of Secrets // Insectile Aberration']), ['(set:dmu) (!"Sol Ring" or !"Delver of Secrets")']);
  const names = Array.from({ length: 100 }, (_, i) => `Some Long Card Name Number ${i}`);
  const qs = restrictToNames("t:creature game:paper", names, 300);
  assert.ok(qs.length > 1);
  assert.ok(qs.every((q) => q.length <= 300 && q.startsWith("(t:creature game:paper) (")));
  assert.equal(qs.join(" ").match(/!"/g)!.length, 100);
  assert.deepEqual(restrictToNames("", ['Say "Hi"']), ['(!"Say Hi")']);
});

test("nameTerms quotes each typed word so names aren't read as search syntax", () => {
  assert.equal(nameTerms("  talisman "), '"talisman"');
  assert.equal(nameTerms("urza's  saga"), `"urza's" "saga"`);
  assert.equal(nameTerms('-x "y" (z)'), '"-x" "y" "(z)"');
  assert.equal(nameTerms("   "), "");
});

test("deck searches leave out tokens always, digital-only, Un-cards, planes and the like unless asked", async () => {
  const { poolClause, NOT_CARDS, ODD_CARDS } = await import("../src/searchquery.ts");
  assert.equal(poolClause("t:dragon", false), `${NOT_CARDS} ${ODD_CARDS}`);
  assert.equal(poolClause("t:dragon", true), NOT_CARDS);
  assert.equal(poolClause("t:dragon is:funny", false), NOT_CARDS);
  assert.equal(poolClause("(is:alchemy or t:elf)", false), NOT_CARDS);
  assert.equal(poolClause("set:unf", false), NOT_CARDS);
  assert.equal(poolClause("border:silver", false), NOT_CARDS);
  assert.equal(poolClause("game:arena", false), NOT_CARDS);
  assert.equal(poolClause("t:scheme", false), NOT_CARDS);
  assert.equal(poolClause("t:plane", false), NOT_CARDS);
  assert.equal(poolClause("t:planeswalker", false), `${NOT_CARDS} ${ODD_CARDS}`);
  assert.match(ODD_CARDS, /-layout:planar .*-t:dungeon/);
  assert.match(ODD_CARDS, /-is:digital/);
  assert.equal(poolClause("o:sets", false), `${NOT_CARDS} ${ODD_CARDS}`);
  assert.match(NOT_CARDS, /-is:token/);
});

test("edhrec:top asks for the EDHREC list only, narrowed by the rest of the query", () => {
  assert.deepEqual(edhrecTop("edhrec:top"), { only: true, rest: "" });
  assert.deepEqual(edhrecTop("t:creature EDHREC:top c:g"), { only: true, rest: "t:creature c:g" });
  assert.deepEqual(edhrecTop("t:creature"), { only: false, rest: "t:creature" });
});
