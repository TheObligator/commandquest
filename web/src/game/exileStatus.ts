// Why a card is in exile and what can be done with it, from the game server's `exileStatus`:
// a ribbon on the card, a short line under its name and the full explanation on hover.
// Pure (no DOM), so `node --test` can run it.

export type ExileStatus =
  | { kind: "suspended"; time: number }
  | { kind: "foretold" | "plotted" | "warped" | "adventure" }
  /** Someone may play it from exile (impulse draw, Hostage Taker, a cast given by hand). */
  | { kind: "play"; players: string[]; source?: string; text?: string; free?: boolean }
  /** Exiled with another card (Oblivion Ring, Hideaway, Imprint…). */
  | { kind: "with"; source: string; sourceController?: string; sourceId?: number };

export interface ExileLine {
  kind: ExileStatus["kind"];
  /** On the card itself: a word or two. */
  ribbon: string;
  /** Under the card's name. */
  short: string;
  /** On hover. */
  long: string;
}

/** A player's name as the viewer reads it: "you" for themselves. */
function who(id: string | undefined, viewer: string, nameOf: (id: string) => string, capital = false): string {
  if (!id) return capital ? "Its owner" : "its owner";
  if (id === viewer) return capital ? "You" : "you";
  return nameOf(id);
}

const plural = (n: number, word: string) => `${n} ${word}${n === 1 ? "" : "s"}`;

/** Every status of the card, most important first (the first one is its ribbon). */
export function exileLines(
  card: { owner: string; exileStatus?: ExileStatus[] },
  viewer: string,
  nameOf: (id: string) => string,
): ExileLine[] {
  const owner = (capital = false) => who(card.owner, viewer, nameOf, capital);
  const ownerIsYou = card.owner === viewer;
  const s3 = ownerIsYou ? "" : "s"; // "you cast" / "Alex casts"
  return (card.exileStatus ?? []).map((st): ExileLine => {
    switch (st.kind) {
      case "suspended":
        return {
          kind: st.kind,
          ribbon: `Suspended · ${st.time}`,
          short: st.time === 1 ? "Cast free at the next upkeep" : "Cast free when the last time counter comes off",
          long: `Suspended with ${plural(st.time, "time counter")}. At the start of ${ownerIsYou ? "your" : nameOf(card.owner) + "'s"} upkeep, one comes off. When the last is removed, ${owner()} cast${s3} it without paying its mana cost.`,
        };
      case "foretold":
        return {
          kind: st.kind,
          ribbon: "Foretold",
          short: "Cast for its foretell cost on a later turn",
          long: `Foretold. ${owner(true)} may cast it for its foretell cost on a later turn.`,
        };
      case "plotted":
        return {
          kind: st.kind,
          ribbon: "Plotted",
          short: "Cast free on a later turn, as a sorcery",
          long: `Plotted. ${owner(true)} may cast it without paying its mana cost on a later turn, any time ${ownerIsYou ? "you" : "they"} could cast a sorcery.`,
        };
      case "warped":
        return {
          kind: st.kind,
          ribbon: "Warped",
          short: "Cast from exile on a later turn",
          long: `Warped. ${owner(true)} may cast it from exile on a later turn.`,
        };
      case "adventure":
        return {
          kind: st.kind,
          ribbon: "On an adventure",
          short: `${owner(true)} can cast the creature from exile`,
          long: `On an adventure. ${owner(true)} may cast the creature half from exile.`,
        };
      case "play": {
        const players = st.players.length ? st.players : [card.owner];
        const names = players.map((p, i) => who(p, viewer, nameOf, i === 0));
        const them = names.length > 1 ? `${names.slice(0, -1).join(", ")} and ${names[names.length - 1]}` : names[0];
        const from = st.source ? ` (${st.source})` : "";
        const free = st.free ? " free" : "";
        return {
          kind: st.kind,
          ribbon: st.free ? "Can play free" : "Can play",
          short: `${them} can play it${free}${from}`,
          long: `${them} can play it from exile${st.free ? " without paying its mana cost" : ""}${from}.${st.text ? ` “${st.text}”` : ""}`,
        };
      }
      case "with": {
        const by = st.sourceController ? ` (${who(st.sourceController, viewer, nameOf)})` : "";
        return {
          kind: st.kind,
          ribbon: st.source,
          short: `Exiled with ${st.source}${by}`,
          long: `Exiled with ${st.source}${by}.`,
        };
      }
    }
  });
}
