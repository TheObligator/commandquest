// A decklist given in the New deck dialog, handed to the editor of the deck it just made. The editor
// runs it through its usual import (Forge names, your default printings, token art, extra color).
import type { DeckCard } from "../convex/model/deckRules";
import type { ParsedToken } from "./decklist";

interface PendingImport {
  cards: DeckCard[];
  tokens: ParsedToken[];
}

const pending = new Map<string, PendingImport>();

export const setPendingImport = (deckId: string, p: PendingImport) => pending.set(deckId, p);

/** The import waiting for this deck, once: a reload doesn't run it again. */
export function takePendingImport(deckId: string | undefined): PendingImport | undefined {
  if (!deckId) return undefined;
  const p = pending.get(deckId);
  pending.delete(deckId);
  return p;
}
