import { test } from "node:test";
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { cardImageFile, cardImageFiles, crc32, downloadUrlData, fileSafe, zip } from "../src/cardImages.ts";
import type { ScryCard } from "../src/scryfall.ts";

const uris = (id: string, png = true) => ({ small: `s/${id}.jpg`, normal: `n/${id}.jpg`, large: `l/${id}.jpg`, art_crop: `a/${id}.jpg`, ...(png ? { png: `p/${id}.png` } : {}) });
const card = (o: Partial<ScryCard>) => ({ name: "X", layout: "normal", ...o }) as ScryCard;

test("card names become file names any system accepts", () => {
  assert.equal(fileSafe("Fire // Ice"), "Fire - Ice");
  assert.equal(fileSafe("Circle of Protection: Red"), "Circle of Protection - Red");
  assert.equal(fileSafe('Who/What/When/Where/Why'), "WhoWhatWhenWhereWhy");
  assert.equal(fileSafe("Æther Vial"), "Æther Vial");
  assert.equal(fileSafe("???"), "Card");
});

test("a dragged card saves the face that's showing", () => {
  const delver = card({ name: "Delver of Secrets // Insectile Aberration", layout: "transform", card_faces: [{ name: "Delver of Secrets", image_uris: uris("d0") }, { name: "Insectile Aberration", image_uris: uris("d1") }] as ScryCard["card_faces"] });
  assert.deepEqual(cardImageFile(delver, 0), { name: "Delver of Secrets.png", url: "p/d0.png" });
  assert.deepEqual(cardImageFile(delver, 1), { name: "Insectile Aberration.png", url: "p/d1.png" });
  // One picture for both halves: the card's main name.
  const giant = card({ name: "Bonecrusher Giant // Stomp", layout: "adventure", image_uris: uris("g"), card_faces: [{ name: "Bonecrusher Giant" }, { name: "Stomp" }] as ScryCard["card_faces"] });
  assert.deepEqual(cardImageFile(giant, 1), { name: "Bonecrusher Giant.png", url: "p/g.png" });
  assert.equal(cardImageFile(card({ name: "Fire // Ice", layout: "split", image_uris: uris("f") }))?.name, "Fire - Ice.png");
  // No PNG for this printing: the large JPG.
  assert.deepEqual(cardImageFile(card({ name: "Old", image_uris: uris("o", false) })), { name: "Old.jpg", url: "l/o.jpg" });
  assert.equal(cardImageFile(card({ name: "Nothing" })), undefined);
});

test("saving several takes both faces, each picture once, and numbers same-named printings", () => {
  const files = cardImageFiles([
    card({ name: "Sol Ring", image_uris: uris("a") }),
    card({ name: "Sol Ring", image_uris: uris("a") }), // the same printing on another board
    card({ name: "Sol Ring", image_uris: uris("b") }),
    card({ name: "Delver", layout: "transform", card_faces: [{ name: "Delver", image_uris: uris("d0") }, { name: "Aberration", image_uris: uris("d1") }] as ScryCard["card_faces"] }),
  ]);
  assert.deepEqual(files.map((f) => f.name), ["Sol Ring.png", "Sol Ring (2).png", "Delver.png", "Aberration.png"]);
});

test("the drag's DownloadURL names the type, file and address", () => {
  assert.equal(downloadUrlData({ name: "Sol Ring.png", url: "https://cards.scryfall.io/png/front/a.png?1" }), "image/png:Sol Ring.png:https://cards.scryfall.io/png/front/a.png?1");
  assert.equal(downloadUrlData({ name: "Old.jpg", url: "https://x/l.jpg" }), "image/jpeg:Old.jpg:https://x/l.jpg");
});

test("crc32 matches the standard check value", () => {
  assert.equal(crc32(new TextEncoder().encode("123456789")), 0xcbf43926);
});

test("the zip opens and holds the files as they were, names in UTF-8", () => {
  const dir = mkdtempSync(join(tmpdir(), "cardzip-"));
  const a = new Uint8Array(5000).map((_, i) => (i * 7) & 0xff);
  const b = new TextEncoder().encode("hello");
  writeFileSync(join(dir, "t.zip"), zip([{ name: "Æther Vial.png", data: a }, { name: "Fire - Ice.png", data: b }]));
  // Python's zipfile checks every CRC and honours the UTF-8 flag, as Finder and Windows do.
  const py = "import sys, zipfile, json; z = zipfile.ZipFile(sys.argv[1]); assert z.testzip() is None; print(json.dumps({i.filename: list(z.read(i)) for i in z.infolist()}))";
  const got = JSON.parse(execFileSync("python3", ["-I", "-c", py, join(dir, "t.zip")], { encoding: "utf8" }));
  assert.deepEqual(Object.keys(got), ["Æther Vial.png", "Fire - Ice.png"]);
  assert.deepEqual(got["Æther Vial.png"], [...a]);
  assert.deepEqual(got["Fire - Ice.png"], [...b]);
});
