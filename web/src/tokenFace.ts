// Which side of a two-sided token printing a token is. Scryfall prints some tokens two to a card:
// role tokens ("Royal // Virtuous") are a "flip" layout, one image with the second role upside down
// at the bottom; other double-faced tokens have an image per face. Pure, so node --test can run it.

interface Faced {
  layout?: string;
  card_faces?: { name: string; image_uris?: unknown }[];
}

/** Suffix on a token image URL to show it turned 180° (the second role of a flip token): CSS keys on it. */
export const UPSIDE_DOWN = "#upside-down";

// "Max Speed!" is Forge's name for Scryfall's "Max Speed".
const norm = (s: string) => s.toLowerCase().replace(/!$/, "").replace(/ (role|token)$/, "").trim();

/**
 * The face of this printing the token is ("Virtuous Role" is face 1 of "Royal // Virtuous"), and
 * whether that means turning the image upside down (a flip layout has one image for both).
 */
export function tokenFace(c: Faced, tokenName: string): { face: number; upsideDown: boolean } {
  const want = norm(tokenName);
  const face = Math.max(0, c.card_faces?.findIndex((f) => norm(f.name) === want) ?? 0);
  return { face, upsideDown: face === 1 && c.layout === "flip" };
}
