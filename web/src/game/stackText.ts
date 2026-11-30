// A stack item's text from Forge, made readable. Forge ends a trigger's text with its "important
// objects" in brackets, e.g. "When X enters, scry 1. [Zone Changer: Temple of Enlightenment (831)]"
// (WrappedAbility.getStackDescription). That's debugging detail: the card ids mean nothing to a
// player, and naming the item's own card says nothing. What's left is shown on its own line.

export interface StackText {
  /** The rules text without the bracketed part. */
  text: string;
  /** The bracketed entries worth showing, ids removed ("Zone Changer: Llanowar Elves"). */
  info: string[];
}

// Forge also names cards with their game id ("Teferi, Temporal Archmage (402)"), and starts an
// ability's text with its source: "Teferi, Temporal Archmage (402) - Untap up to four target permanents."
// The ids go, and so does that lead-in when it's the item's own card (the tile already says it).
const ids = (s: string) => s.replace(/(?<=\S)\s*\(\d+\)/g, "");

export function stackText(raw: string, source?: string | string[]): StackText {
  const own = source === undefined ? undefined : Array.isArray(source) ? source : [source];
  const m = /\s*\[([^\[\]]*)\]\s*$/.exec(raw);
  let text = m ? raw.slice(0, m.index) : raw;
  const lead = /^(.+?) \(\d+\) - /.exec(text);
  if (lead && (!own || own.includes(lead[1]))) text = text.slice(lead[0].length);
  text = ids(text);
  if (!m) return { text, info: [] };
  const entries = m[1]
    // Entries are "Label: value", joined with ", "; card names can have commas, so split only before a label.
    .split(/,\s+(?=[A-Z][A-Za-z ]*:\s)/)
    .map((e) => e.replace(/\s*\(\d+\)/g, "").trim())
    .filter(Boolean);
  const info = entries.filter((e) => {
    const value = e.slice(e.indexOf(":") + 1).trim();
    return !own || !own.includes(value);
  });
  return { text, info };
}
