// What other cards changed about a card's type line and abilities (see ChangedMarks). Pure logic
// (no DOM), so node --test can run it.

/** The short form for a small card: just what's new ("Elk", "Mountain"), or the whole line if nothing is. */
export function typeShort(card: { typeLine?: string; typeNew?: string[] }): string {
  const added = (card.typeNew ?? []).map((t) => (t === "All creature types" ? "All types" : t));
  return added.length ? added.join(" ") : card.typeLine ?? "";
}

/** The covered text box on a small card: a dash for no abilities, the text when it's short, else "Changed". */
export function abilityShort(text: string): string {
  const t = text.trim();
  if (!t) return "—";
  const oneLine = !t.includes("\n");
  // A mana ability is said by its mana: "{T}: Add {R}." → "{R}".
  const mana = /^\{T\}: Add (\{[^}]+\}(?: or \{[^}]+\})*)\.$/.exec(t);
  if (mana) return mana[1].replace(/ or /g, "");
  return oneLine && t.length <= 12 ? t : "Changed";
}
