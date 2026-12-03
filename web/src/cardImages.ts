// Saving card pictures to the computer: one card by dragging it out of the deck editor onto the
// desktop or a folder, several at once from the selection's menu (into a folder the player picks
// where the browser allows it, else one zip file). The pictures are Scryfall's PNGs of the
// printings in the deck; cards.scryfall.io allows any site to fetch them.
import type { ScryCard } from "./scryfall";

export interface CardImageFile {
  /** File name with its extension, e.g. "Fire - Ice.png". */
  name: string;
  url: string;
}

/**
 * A card name as a file name every system accepts: "Fire // Ice" becomes "Fire - Ice",
 * "Circle of Protection: Red" becomes "Circle of Protection - Red".
 */
export function fileSafe(name: string): string {
  const safe = name
    .replace(/\s*\/\/\s*/g, " - ")
    .replace(/\s*:\s*/g, " - ")
    // eslint-disable-next-line no-control-regex
    .replace(/[\\/*?"<>|\u0000-\u001f]/g, "")
    .replace(/\s+/g, " ")
    .trim()
    .replace(/[. ]+$/, ""); // Windows drops trailing dots and spaces
  return safe || "Card";
}

/** The best picture of one face: the PNG, or the large JPG for the few printings without one. */
function faceImage(c: ScryCard, face: number): { url: string; ext: string } | undefined {
  const uris = c.card_faces?.[face]?.image_uris ?? (face === 0 ? c.image_uris ?? c.card_faces?.[0]?.image_uris : undefined);
  if (!uris) return undefined;
  return uris.png ? { url: uris.png, ext: "png" } : uris.large ? { url: uris.large, ext: "jpg" } : undefined;
}

/**
 * The name on one face's picture: the face's own name when the faces have separate pictures,
 * both halves of a split card ("Fire // Ice"), the main face of an adventure or flip card.
 */
function faceName(c: ScryCard, face: number): string {
  if (c.card_faces?.[face]?.image_uris) return c.card_faces[face].name;
  return c.layout === "split" ? c.name : c.card_faces?.[0]?.name ?? c.name;
}

/** The picture of the face that's showing, for dragging one card out. */
export function cardImageFile(c: ScryCard, face = 0): CardImageFile | undefined {
  const f = faceImage(c, face) ? face : 0; // one picture for both faces (adventure, flip, split)
  const img = faceImage(c, f);
  return img && { name: `${fileSafe(faceName(c, f))}.${img.ext}`, url: img.url };
}

/**
 * Every picture of these cards, both faces of double-faced ones, each picture once. Two different
 * printings with the same name get "Name (2).png".
 */
export function cardImageFiles(cards: ScryCard[]): CardImageFile[] {
  const files: CardImageFile[] = [];
  const urls = new Set<string>();
  const taken = new Map<string, number>();
  for (const c of cards) {
    const faces = c.card_faces?.[1]?.image_uris ? c.card_faces.map((_, i) => i) : [0];
    for (const face of faces) {
      const img = faceImage(c, face);
      if (!img || urls.has(img.url)) continue;
      urls.add(img.url);
      const base = fileSafe(faceName(c, face));
      const key = `${base}.${img.ext}`.toLowerCase(); // Mac and Windows folders ignore case
      const n = (taken.get(key) ?? 0) + 1;
      taken.set(key, n);
      files.push({ name: n === 1 ? `${base}.${img.ext}` : `${base} (${n}).${img.ext}`, url: img.url });
    }
  }
  return files;
}

/**
 * For a drag's DataTransfer: Chrome and Edge save the file when it's dropped on the desktop or
 * in a folder. Other browsers ignore it.
 */
export function downloadUrlData(f: CardImageFile): string {
  return `${f.name.endsWith(".png") ? "image/png" : "image/jpeg"}:${f.name.replace(/:/g, "")}:${f.url}`;
}

// ---- Zip -------------------------------------------------------------------------------

const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[n] = c >>> 0;
  }
  return t;
})();

export function crc32(data: Uint8Array): number {
  let c = 0xffffffff;
  for (let i = 0; i < data.length; i++) c = CRC_TABLE[(c ^ data[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

/**
 * A zip of these files, stored as they are: PNGs and JPGs are compressed already, so squeezing
 * them again would only take time. Names are UTF-8 (flag bit 11), so "Æther Vial" stays itself.
 */
export function zip(files: { name: string; data: Uint8Array }[], when = new Date()): Uint8Array<ArrayBuffer> {
  const enc = new TextEncoder();
  const time = (when.getHours() << 11) | (when.getMinutes() << 5) | (when.getSeconds() >> 1);
  const date = ((Math.max(when.getFullYear(), 1980) - 1980) << 9) | ((when.getMonth() + 1) << 5) | when.getDate();
  const entries = files.map((f) => ({ name: enc.encode(f.name), data: f.data, crc: crc32(f.data) }));
  const size = entries.reduce((n, e) => n + 30 + e.name.length + e.data.length + 46 + e.name.length, 22);
  const out = new Uint8Array(size);
  const view = new DataView(out.buffer);
  let at = 0;
  const u16 = (v: number) => (view.setUint16(at, v, true), (at += 2));
  const u32 = (v: number) => (view.setUint32(at, v, true), (at += 4));
  const bytes = (b: Uint8Array) => (out.set(b, at), (at += b.length));
  const offsets: number[] = [];
  /** The fields a file's own header and its central directory entry share. */
  const common = (e: (typeof entries)[number]) => {
    u16(20); // version needed: 2.0
    u16(0x0800); // UTF-8 names
    u16(0); // stored
    u16(time);
    u16(date);
    u32(e.crc);
    u32(e.data.length);
    u32(e.data.length);
    u16(e.name.length);
    u16(0); // extra field
  };
  for (const e of entries) {
    offsets.push(at);
    u32(0x04034b50);
    common(e);
    bytes(e.name);
    bytes(e.data);
  }
  const dir = at;
  entries.forEach((e, i) => {
    u32(0x02014b50);
    u16(20); // made by
    common(e);
    u16(0); // comment
    u16(0); // disk
    u16(0); // internal attributes
    u32(0); // external attributes
    u32(offsets[i]);
    bytes(e.name);
  });
  const dirSize = at - dir;
  u32(0x06054b50);
  u16(0);
  u16(0);
  u16(entries.length);
  u16(entries.length);
  u32(dirSize);
  u32(dir);
  u16(0);
  return out;
}

// ---- Saving ----------------------------------------------------------------------------

/** Pictures fetched at once: the image server has no rate limit, but a deck is ~100 files of 1–2 MB. */
const AT_ONCE = 6;

async function fetchAll(files: CardImageFile[], got: (f: CardImageFile, data: Uint8Array) => Promise<void>, progress: (done: number) => void): Promise<CardImageFile[]> {
  const failed: CardImageFile[] = [];
  let next = 0;
  let done = 0;
  const worker = async () => {
    while (next < files.length) {
      const f = files[next++];
      try {
        const res = await fetch(f.url);
        if (!res.ok) throw new Error(`HTTP ${res.status}`);
        await got(f, new Uint8Array(await res.arrayBuffer()));
      } catch {
        failed.push(f);
      }
      progress(++done);
    }
  };
  await Promise.all(Array.from({ length: Math.min(AT_ONCE, files.length) }, worker));
  return failed;
}

function download(blob: Blob, name: string) {
  const url = URL.createObjectURL(blob);
  const a = Object.assign(document.createElement("a"), { href: url, download: name });
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 60_000);
}

type DirectoryPicker = (o?: { id?: string; mode?: "read" | "readwrite"; startIn?: string }) => Promise<FileSystemDirectoryHandle>;
interface WritableDirectory {
  getFileHandle(name: string, o: { create: boolean }): Promise<{ createWritable(): Promise<{ write(d: BufferSource): Promise<void>; close(): Promise<void> }> }>;
}

export type SaveResult = { saved: number; failed: string[]; where: "folder" | "zip" | "file" } | "cancelled";

/**
 * Saves these pictures. One picture downloads as itself; several go into a folder the player
 * picks (Chrome, Edge) or one zip named after `zipName` (Safari, Firefox). Call it straight from
 * the click: the folder picker needs the click to open.
 */
export async function saveCardImages(files: CardImageFile[], zipName: string, progress: (done: number, total: number) => void): Promise<SaveResult> {
  if (files.length === 1) {
    const [f] = files;
    const failed = await fetchAll(files, async (_, data) => download(new Blob([data as BufferSource]), f.name), () => {});
    return { saved: 1 - failed.length, failed: failed.map((x) => x.name), where: "file" };
  }
  const pick = (window as { showDirectoryPicker?: DirectoryPicker }).showDirectoryPicker;
  if (pick) {
    let dir: WritableDirectory;
    try {
      dir = (await pick({ id: "card-images", mode: "readwrite", startIn: "pictures" })) as unknown as WritableDirectory;
    } catch (e) {
      if ((e as Error).name === "AbortError") return "cancelled";
      throw e;
    }
    const failed = await fetchAll(
      files,
      async (f, data) => {
        const w = await (await dir.getFileHandle(f.name, { create: true })).createWritable();
        await w.write(data as BufferSource);
        await w.close();
      },
      (n) => progress(n, files.length),
    );
    return { saved: files.length - failed.length, failed: failed.map((f) => f.name), where: "folder" };
  }
  const got = new Map<string, Uint8Array>();
  const failed = await fetchAll(files, async (f, data) => void got.set(f.name, data), (n) => progress(n, files.length));
  if (got.size) {
    // In the order they were asked for, not the order they arrived.
    download(new Blob([zip(files.filter((f) => got.has(f.name)).map((f) => ({ name: f.name, data: got.get(f.name)! })))], { type: "application/zip" }), `${fileSafe(zipName)}.zip`);
  }
  return { saved: got.size, failed: failed.map((f) => f.name), where: "zip" };
}
