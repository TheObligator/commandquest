// https://magic.wizards.com/en/news/announcements/commander-brackets-beta-update-december-14-2026
// Use the published categories even when cached Scryfall flags predate the update.
const categories = {
  "Disruption": [
    "Aura Shards",
    "Braids, Cabal Minion",
    "Cyclonic Rift",
    "Drannith Magistrate",
    "Farewell",
    "Fierce Guardianship",
    "Force of Will",
    "Glacial Chasm",
    "Grand Arbiter Augustin IV",
    "Humility",
    "Narset, Parter of Veils",
    "Notion Thief",
    "Opposition Agent",
    "Orcish Bowmasters",
    "Teferi's Protection",
    "Tergrid, God of Fright",
    "The Tabernacle at Pendrell Vale"
  ],
  "Tutors": [
    "Crop Rotation",
    "Demonic Consultation",
    "Demonic Tutor",
    "Enlightened Tutor",
    "Entomb",
    "Gamble",
    "Gifts Ungiven",
    "Imperial Seal",
    "Intuition",
    "Mystical Tutor",
    "Natural Order",
    "Survival of the Fittest",
    "Tainted Pact",
    "Vampiric Tutor",
    "Worldly Tutor"
  ],
  "Resource Advantage": [
    "Bolas's Citadel",
    "Field of the Dead",
    "Griselbrand",
    "Jeska's Will",
    "Mana Drain",
    "Necropotence",
    "Rhystic Study",
    "Seedborn Muse",
    "Smothering Tithe",
    "Sylvan Primordial",
    "The One Ring"
  ],
  "Permanent Fast Mana": [
    "Ancient Tomb",
    "Chrome Mox",
    "Gaea's Cradle",
    "Gemstone Caverns",
    "Grim Monolith",
    "Lion's Eye Diamond",
    "Mana Vault",
    "Mishra's Workshop",
    "Mox Amber",
    "Mox Diamond",
    "Mox Opal",
    "Serra's Sanctum"
  ],
  "Combo Pieces": [
    "Ad Nauseam",
    "Displacer Kitten",
    "Thassa's Oracle",
    "Underworld Breach"
  ]
} as const;
const changers = new Map<string, string>();
for (const [category, names] of Object.entries(categories)) {
  for (const name of names) changers.set(name.toLowerCase(), category);
}

export function gameChangerCategory(name: string) {
  return changers.get(name.split(" // ")[0].trim().replaceAll("’", "'").toLowerCase());
}

// https://magic.wizards.com/en/news/announcements/commander-banned-and-restricted-december-14-2026
export function formatLegality(card: { name: string; legalities: Record<string, string> } | undefined, format: string) {
  const status = card?.legalities?.[format];
  if (format === "commander" && status === "banned" && /^(Griselbrand|Sylvan Primordial)$/i.test(card!.name)) return "legal";
  return status;
}

export const BRACKETS = [
  { n: 1, name: "Exhibition", short: "theme first · no Game Changers", blurb: "Theme first. About 9 setup turns. No Game Changers." },
  { n: 2, name: "Battlecruiser", short: "gradual wins · no Game Changers", blurb: "Build toward a gradual win over about 8 turns. No Game Changers." },
  { n: 3, name: "Clash", short: "up to 3 GC · no permanent fast mana GC", blurb: "About 7 setup turns. Up to 3 Game Changers, excluding permanent fast mana." },
  { n: 4, name: "High-Power", short: "up to 6 GC · 3 fast mana within 6", blurb: "About 5 setup turns. Up to 6 Game Changers including up to 3 permanent fast mana. No mass land denial." },
  { n: 5, name: "Unlimited", short: "anything legal · includes cEDH", blurb: "All legal strategies, including cEDH." },
] as const;

export const bracketName = (n: number) => BRACKETS.find((b) => b.n === n)?.name ?? "";

/** Reasons a player can pick for why the deck sits where it does. */
export const REASON_TAGS = [
  "Game Changers",
  "Two-card combo",
  "Early win",
  "Mass land denial",
  "Multiple extra turns",
  "Many tutors",
  "Fast mana",
  "Stax",
  "Heavy interaction",
  "Tuned mana base",
  "Strong commander",
  "Casual theme",
  "Budget",
] as const;

/** Cards that make more mana than they cost, early: Tagger has no tag for these. */
export const FAST_MANA = new Set(
  [
    "Sol Ring", "Mana Crypt", "Mana Vault", "Grim Monolith", "Basalt Monolith", "Chrome Mox", "Mox Diamond", "Mox Opal",
    "Mox Amber", "Mox Tantalite", "Jeweled Lotus", "Lotus Petal", "Lion's Eye Diamond", "Lotus Bloom", "Ancient Tomb",
    "City of Traitors", "Gemstone Caverns", "Mishra's Workshop", "Gaea's Cradle", "Serra's Sanctum", "Tolarian Academy",
    "Dark Ritual", "Cabal Ritual", "Culling the Weak", "Rite of Flame", "Desperate Ritual", "Pyretic Ritual",
    "Seething Song", "Simian Spirit Guide", "Elvish Spirit Guide", "Carpet of Flowers", "Springleaf Drum",
    "Black Lotus", "Mox Pearl", "Mox Sapphire", "Mox Jet", "Mox Ruby", "Mox Emerald", "Sol Talisman",
  ].map((n) => n.toLowerCase()),
);

export interface GlanceCategory {
  id: string;
  label: string;
  /** Scryfall query for the tag; absent for categories worked out here. */
  query?: string;
  hint: string;
}

/** The counts shown at a glance, in display order. */
export const GLANCE: GlanceCategory[] = [
  { id: "gameChanger", label: "Game Changers", hint: "On the official Game Changers list. Brackets 1–2 allow none, Clash up to 3 and High-Power up to 6." },
  { id: "permanentMana", label: "Fast mana GC", hint: "Permanent Fast Mana Game Changers. Only High-Power (up to 3) and Unlimited allow these." },
  { id: "tutor", label: "Tutors", query: "otag:tutor -otag:ramp -t:land", hint: "Search your library for a card (land searches don't count)." },
  { id: "fastMana", label: "Fast mana", hint: "Cards that make more mana than they cost, early (a fixed list)." },
  { id: "massLandDenial", label: "Mass land denial", query: "otag:mass-land-denial", hint: "Destroys or locks down many lands. Only Unlimited allows it." },
  { id: "extraTurn", label: "Extra turns", query: "otag:extra-turn", hint: "In Brackets 1–3, plan to take at most one extra turn per game." },
  { id: "interaction", label: "Interaction", hint: "Removal, board wipes and counterspells together (each card once)." },
  { id: "removal", label: "Removal", query: "otag:spot-removal", hint: "Removes a single permanent." },
  { id: "boardWipe", label: "Board wipes", query: "otag:board-wipe -otag:mass-land-denial", hint: "Removes many permanents at once." },
  { id: "counterspell", label: "Counterspells", query: "otag:counterspell", hint: "Counters a spell or ability." },
  { id: "ramp", label: "Ramp", query: "otag:ramp", hint: "Puts more mana or lands into play." },
  { id: "draw", label: "Card draw", query: "otag:draw", hint: "Draws cards." },
];

/**
 * Example fast mana for the hint, legal in each format, so the hint never names a banned card
 * (Mana Crypt is only legal in Vintage; Conquest also bans Sol Ring). Formats not listed get none.
 */
const FAST_MANA_EXAMPLES: Record<string, string> = {
  vintage: "Sol Ring, Mana Crypt, rituals, Moxen",
  commander: "Sol Ring, Ancient Tomb, rituals, Mox Diamond",
  other: "Sol Ring, Ancient Tomb, rituals, Mox Diamond",
  conquest: "Lotus Petal, rituals, Mox Diamond",
  legacy: "Lotus Petal, Ancient Tomb, rituals, Chrome Mox",
  modern: "rituals, Chrome Mox, Simian Spirit Guide",
  pauper: "Dark Ritual, Lotus Petal",
};

/** A category's hint for a deck in `format`. */
export function glanceHint(cat: GlanceCategory, format: string): string {
  if (cat.id !== "fastMana") return cat.hint;
  const examples = FAST_MANA_EXAMPLES[format];
  return examples ? cat.hint.replace("a fixed list", `a fixed list: ${examples}…`) : cat.hint;
}

/** Scryfall-tag categories that make up Interaction. */
const INTERACTION = ["removal", "boardWipe", "counterspell"];

export interface GlanceCard {
  name: string;
  quantity: number;
}

/**
 * The cards in each category. `tagged` holds, per tag category, the lower-cased names Tagger
 * puts in it (categories not looked up yet are simply missing).
 */
export function glance(cards: GlanceCard[], tagged: Map<string, Set<string>>): Map<string, GlanceCard[]> {
  const out = new Map<string, GlanceCard[]>();
  const has = (id: string, c: GlanceCard) => tagged.get(id)?.has(c.name.toLowerCase()) ?? false;
  for (const cat of GLANCE) {
    let match: (c: GlanceCard) => boolean;
    if (cat.id === "gameChanger") match = (c) => !!gameChangerCategory(c.name);
    else if (cat.id === "permanentMana") match = (c) => gameChangerCategory(c.name) === "Permanent Fast Mana";
    else if (cat.id === "fastMana") match = (c) => FAST_MANA.has(c.name.toLowerCase());
    else if (cat.id === "interaction") match = (c) => INTERACTION.some((id) => has(id, c));
    else match = (c) => has(cat.id, c);
    out.set(cat.id, cards.filter(match));
  }
  return out;
}

export const total = (cards: GlanceCard[] | undefined) => (cards ?? []).reduce((n, c) => n + c.quantity, 0);

export interface BracketReason {
  /** The lowest bracket this allows. */
  bracket: number;
  text: string;
}

/** Intent comes from player tags. Extra-turn effects alone cannot establish intent. */
export function bracketFloor(counts: {
  gameChangers: number;
  permanentMana: number;
  massLandDenial: number;
  tags?: string[];
}): { bracket: number; reasons: BracketReason[] } {
  const reasons: BracketReason[] = [];
  const { gameChangers: gc, permanentMana: mana, massLandDenial, tags = [] } = counts;
  if (gc > 6) reasons.push({ bracket: 5, text: `${gc} Game Changers exceed the High-Power limit of 6.` });
  else if (gc > 3) reasons.push({ bracket: 4, text: `${gc} Game Changers exceed the Clash limit of 3.` });
  else if (gc) reasons.push({ bracket: 3, text: "Game Changers start at Clash." });
  if (mana > 3) reasons.push({ bracket: 5, text: "High-Power allows at most 3 permanent fast mana Game Changers." });
  else if (mana) reasons.push({ bracket: 4, text: "Permanent fast mana Game Changers start at High-Power." });
  if (massLandDenial || tags.includes("Mass land denial")) reasons.push({ bracket: 5, text: "Mass land denial belongs in Unlimited." });
  if (tags.includes("Two-card combo")) reasons.push({ bracket: 4, text: "Planned two-card combos start at High-Power." });
  if (tags.includes("Multiple extra turns") || tags.includes("Chained extra turns")) {
    reasons.push({ bracket: 4, text: "Planning multiple extra turns calls for High-Power or higher." });
  }
  reasons.sort((a, z) => z.bracket - a.bracket);
  return { bracket: Math.max(1, ...reasons.map((r) => r.bracket)), reasons };
}

/** Scryfall rejects longer queries ("unclosed parentheses", because it cut them off). */
export const MAX_QUERY = 900;

/** Quoted for an exact-name search. Scryfall has no escape for `"`, and no card name contains one. */
const exact = (name: string) => `!"${name.replace(/"/g, "")}"`;

/** Splits the names into queries `<prefix> (!"a" or !"b" …)` that each fit in `max` characters. */
export function batchQueries(prefix: string, names: string[], max = MAX_QUERY): { query: string; names: string[] }[] {
  const out: { query: string; names: string[] }[] = [];
  let batch: string[] = [];
  const build = (b: string[]) => `${prefix} (${b.map(exact).join(" or ")})`;
  for (const n of names) {
    if (batch.length && build([...batch, n]).length > max) {
      out.push({ query: build(batch), names: batch });
      batch = [];
    }
    batch.push(n);
  }
  if (batch.length) out.push({ query: build(batch), names: batch });
  return out;
}
