// Text helpers for AbilityChoice.tsx (the popup by a card). No React here, so `npm test` covers it.

/** "Cycling {2} ({2}, Discard this card: Draw a card.)" → the name, and the reminder text in brackets at the end. */
export function splitReminder(label: string): { name: string; reminder?: string } {
  const m = /^(.+?)\s*\(([^()]+)\)\s*$/s.exec(label.trim());
  return m ? { name: m[1], reminder: m[2] } : { name: label.trim() };
}
