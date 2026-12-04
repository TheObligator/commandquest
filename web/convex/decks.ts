import { getAuthUserId } from "@convex-dev/auth/server";
import { ConvexError, v } from "convex/values";
import { mutation, query, type QueryCtx } from "./_generated/server";
import type { Id } from "./_generated/dataModel";
import { checkBracket, colorCards, DeckError, gameCheckKey, MAX_CHECK_ITEMS, MAX_CHECK_TEXT, MAX_DECKS_PER_USER, summarize, validateDeck, withCardsAdded, type DeckInput } from "./model/deckRules";
import { cleanDescription } from "./model/richText";
import { CARD_LIST } from "../src/deckFormats";
import { DEFAULT_GROUPING, isGroupBy } from "../src/deckGroups";
import { withSaved } from "../src/game/abilities";
import { canSaveLater, withSavedLater, type LaterSpec } from "../src/game/later";
import { deckCard, laterSpec, visibility as visibilityArg } from "./schema";
import { internal } from "./_generated/api";
import { recordChange } from "./changelog";
import { newShareKey, refreshSharing } from "./sharing";
import { cleanColors, NEW_DECK_VISIBILITY, visibilityOf } from "./model/sharing";

// Every function is scoped to the signed-in user: nobody can read or change another user's decks.

async function requireUser(ctx: QueryCtx): Promise<Id<"users">> {
  const userId = await getAuthUserId(ctx);
  if (!userId) throw new ConvexError("Sign in first.");
  return userId;
}

/** Runs a check, passing a DeckError's message on to the player. */
function rules<T>(check: () => T): T {
  try {
    return check();
  } catch (e) {
    if (e instanceof DeckError) throw new ConvexError(e.message);
    throw e;
  }
}

/** A deck checked and tidied, with its description (always present, so an update that empties it clears it). */
const checked = ({ description, ...input }: DeckInput & { description?: string }) =>
  rules(() => ({ ...validateDeck(input), description: cleanDescription(description) }));

const deckArgs = {
  name: v.string(),
  format: v.optional(v.string()),
  cards: v.array(deckCard),
  extraColor: v.optional(v.string()),
  bracket: v.optional(v.number()),
  bracketTags: v.optional(v.array(v.string())),
  /** The owner's description of the deck: Tiptap JSON (model/richText.ts). */
  description: v.optional(v.string()),
  /** The deck's colors as the editor works them out (WUBRG, "" colorless), for the deck search; absent = unknown, keep what's saved. */
  colors: v.optional(v.string()),
};

/** `colors` to store, when the client knows them. */
const colorsPatch = (colors: string | undefined) => {
  const c = cleanColors(colors);
  return c === undefined ? {} : { colors: c };
};

export const list = query({
  args: {},
  handler: async (ctx) => {
    const userId = await getAuthUserId(ctx);
    if (!userId) return [];
    const decks = await ctx.db
      .query("decks")
      .withIndex("by_user_updated", (q) => q.eq("userId", userId))
      .order("desc")
      .take(MAX_DECKS_PER_USER);
    return decks.map((d) => ({
      _id: d._id,
      name: d.name,
      format: d.format,
      bracket: d.bracket,
      folderId: d.folderId,
      updatedAt: d.updatedAt,
      extraColor: d.extraColor,
      colorCards: colorCards(d.cards),
      visibility: visibilityOf(d.visibility),
      shareKey: d.shareKey,
      commentsOff: d.commentsOff,
      likes: d.likes ?? 0,
      views: d.views ?? 0,
      ...summarize(d.cards, d.format === CARD_LIST),
    }));
  },
});

/** How many of your most recent decks the Play page checks and offers. */
const PLAY_DECKS = 100;

/** Your most recent decks with their cards, for the Play page to check which can start a game. */
export const forPlay = query({
  args: {},
  handler: async (ctx) => {
    const userId = await getAuthUserId(ctx);
    if (!userId) return [];
    const decks = await ctx.db
      .query("decks")
      .withIndex("by_user_updated", (q) => q.eq("userId", userId))
      .order("desc")
      .take(PLAY_DECKS);
    return decks.filter((d) => d.format !== CARD_LIST).map((d) => ({ _id: d._id, name: d.name, format: d.format, cards: d.cards, extraColor: d.extraColor, gameCheck: d.gameCheck, commanders: summarize(d.cards).commanders }));
  },
});

/** One of your decks, or null (not found, someone else's, or signed out). */
export const get = query({
  args: { id: v.string() },
  handler: async (ctx, { id }) => {
    const userId = await getAuthUserId(ctx);
    const deckId = ctx.db.normalizeId("decks", id);
    const deck = userId && deckId ? await ctx.db.get(deckId) : null;
    return deck && deck.userId === userId ? deck : null;
  },
});

/** Throws unless `folderId` is one of the user's folders. */
async function checkFolder(ctx: QueryCtx, userId: Id<"users">, folderId: Id<"deckFolders">) {
  const folder = await ctx.db.get(folderId);
  if (!folder || folder.userId !== userId) throw new ConvexError("Folder not found.");
}

/** `visibility` defaults to public; a copied precon starts private (pages/Precons.tsx), so unedited precons stay out of the deck search. */
export const create = mutation({
  args: { ...deckArgs, folderId: v.optional(v.id("deckFolders")), visibility: v.optional(visibilityArg) },
  handler: async (ctx, { folderId, colors, visibility, ...args }) => {
    const userId = await requireUser(ctx);
    const deck = checked(args);
    if (folderId) await checkFolder(ctx, userId, folderId);
    const count = (await ctx.db.query("decks").withIndex("by_user_updated", (q) => q.eq("userId", userId)).take(MAX_DECKS_PER_USER)).length;
    if (count >= MAX_DECKS_PER_USER) throw new ConvexError(`You can save up to ${MAX_DECKS_PER_USER} decks.`);
    const now = Date.now();
    const id = await ctx.db.insert("decks", {
      userId,
      ...deck,
      ...(folderId ? { folderId } : {}),
      ...colorsPatch(colors),
      visibility: visibility ?? NEW_DECK_VISIBILITY,
      shareKey: newShareKey(),
      updatedAt: now,
    });
    await recordChange(ctx, id, null, deck, now);
    await refreshSharing(ctx, id);
    return id;
  },
});

/** Files a deck in one of your folders, or takes it out of its folder (`folderId: null`). */
export const move = mutation({
  args: { id: v.id("decks"), folderId: v.union(v.id("deckFolders"), v.null()) },
  handler: async (ctx, { id, folderId }) => {
    const userId = await requireUser(ctx);
    const deck = await ctx.db.get(id);
    if (!deck || deck.userId !== userId) throw new ConvexError("Deck not found.");
    if (folderId) await checkFolder(ctx, userId, folderId);
    // Not an edit to the deck, so `updatedAt` (the deck list's order) stays put.
    await ctx.db.patch(id, { folderId: folderId ?? undefined });
  },
});

export const update = mutation({
  args: { id: v.id("decks"), ...deckArgs },
  handler: async (ctx, { id, colors, ...args }) => {
    const userId = await requireUser(ctx);
    const existing = await ctx.db.get(id);
    if (!existing || existing.userId !== userId) throw new ConvexError("Deck not found.");
    const deck = checked(args);
    const now = Date.now();
    await ctx.db.patch(id, { ...deck, ...colorsPatch(colors), updatedAt: now });
    await recordChange(ctx, id, existing, deck, now);
    await refreshSharing(ctx, id);
  },
});

/**
 * Saves a deck's game check (src/useGameDecks.ts). Ignored when the deck has changed since the
 * check ran (its key no longer matches). Doesn't count as editing the deck.
 */
export const saveGameCheck = mutation({
  args: { id: v.id("decks"), key: v.string(), support: v.string(), problems: v.array(v.string()), needsFreePlay: v.array(v.string()) },
  handler: async (ctx, { id, key, support, problems, needsFreePlay }) => {
    const userId = await requireUser(ctx);
    const deck = await ctx.db.get(id);
    if (!deck || deck.userId !== userId || gameCheckKey(deck.cards, deck.extraColor) !== key) return;
    const cap = (list: string[]) => list.slice(0, MAX_CHECK_ITEMS).map((s) => s.slice(0, MAX_CHECK_TEXT));
    await ctx.db.patch(id, { gameCheck: { key: key.slice(0, 100), support: support.slice(0, 100), checkedAt: Date.now(), problems: cap(problems), needsFreePlay: cap(needsFreePlay) } });
  },
});

/** Adds cards to one of your decks (from another deck's "Add to another deck…"), merging copies of the same card. */
export const addCards = mutation({
  args: { id: v.id("decks"), cards: v.array(deckCard) },
  handler: async (ctx, { id, cards }) => {
    const userId = await requireUser(ctx);
    const existing = await ctx.db.get(id);
    if (!existing || existing.userId !== userId) throw new ConvexError("Deck not found.");
    const merged = withCardsAdded(existing.cards, cards, existing.format === CARD_LIST);
    const deck = rules(() => validateDeck({ name: existing.name, format: existing.format, cards: merged, extraColor: existing.extraColor, bracket: existing.bracket, bracketTags: existing.bracketTags }));
    const now = Date.now();
    await ctx.db.patch(id, { cards: deck.cards, updatedAt: now });
    await recordChange(ctx, id, existing, { ...existing, cards: deck.cards }, now);
    await refreshSharing(ctx, id);
  },
});

export const remove = mutation({
  args: { id: v.id("decks") },
  handler: async (ctx, { id }) => {
    const userId = await requireUser(ctx);
    const existing = await ctx.db.get(id);
    if (!existing || existing.userId !== userId) throw new ConvexError("Deck not found.");
    await ctx.db.delete(id);
    const combos = await ctx.db.query("deckCombos").withIndex("by_deck", (q) => q.eq("deckId", id)).unique();
    if (combos) await ctx.db.delete(combos._id);
    // Its card index, likes, favorites, views, comments and changelog.
    await ctx.scheduler.runAfter(0, internal.social.purgeDeck, { deckId: id });
  },
});

/** Sets a Commander deck's bracket from the deck list (`null` clears it). */
export const setBracket = mutation({
  args: { id: v.id("decks"), bracket: v.union(v.number(), v.null()) },
  handler: async (ctx, { id, bracket }) => {
    const userId = await requireUser(ctx);
    const deck = await ctx.db.get(id);
    if (!deck || deck.userId !== userId) throw new ConvexError("Deck not found.");
    if (deck.format !== "commander") throw new ConvexError("Only Commander decks have a bracket.");
    // `updatedAt` stays put, so the deck doesn't jump in a list sorted by it.
    await ctx.db.patch(id, { bracket: rules(() => checkBracket(bracket)) });
  },
});

/** Remembers how you group this deck in the editor. */
export const setGroupBy = mutation({
  args: { id: v.id("decks"), groupBy: v.string() },
  handler: async (ctx, { id, groupBy }) => {
    const userId = await requireUser(ctx);
    const deck = await ctx.db.get(id);
    if (!deck || deck.userId !== userId) throw new ConvexError("Deck not found.");
    if (!isGroupBy(groupBy)) throw new ConvexError("Unknown grouping.");
    // Not an edit to the deck, so `updatedAt` (the deck list's order) stays put.
    await ctx.db.patch(id, { groupBy: groupBy === DEFAULT_GROUPING ? undefined : groupBy });
  },
});

const SCRYFALL_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const MAX_TOKEN_PICKS = 200;

/** Token art from an imported deck: these picks replace any for the same kinds of token. */
export const addTokenArt = mutation({
  args: { id: v.id("decks"), picks: v.array(v.object({ identity: v.string(), scryfallId: v.string() })) },
  handler: async (ctx, { id, picks }) => {
    const userId = await requireUser(ctx);
    const deck = await ctx.db.get(id);
    if (!deck || deck.userId !== userId) throw new ConvexError("Deck not found.");
    for (const p of picks) checkPick(p.identity, p.scryfallId);
    const ids = new Set(picks.map((p) => p.identity));
    const next = [...(deck.tokenArt ?? []).filter((t) => !ids.has(t.identity)), ...picks];
    if (next.length > MAX_TOKEN_PICKS) throw new ConvexError("Too many token picks for one deck.");
    await ctx.db.patch(id, { tokenArt: next });
  },
});

function checkPick(identity: string, scryfallId: string | null) {
  if (identity.length > 120 || !identity.includes("|")) throw new ConvexError("Not a token.");
  if (scryfallId !== null && !SCRYFALL_ID.test(scryfallId)) throw new ConvexError("Not a Scryfall card id.");
}

/** Pick the printing for one kind of token in a deck (`scryfallId: null` goes back to the default). */
export const setTokenArt = mutation({
  args: { id: v.id("decks"), identity: v.string(), scryfallId: v.union(v.string(), v.null()) },
  handler: async (ctx, { id, identity, scryfallId }) => {
    const userId = await requireUser(ctx);
    const deck = await ctx.db.get(id);
    if (!deck || deck.userId !== userId) throw new ConvexError("Deck not found.");
    checkPick(identity, scryfallId);
    const picks = (deck.tokenArt ?? []).filter((t) => t.identity !== identity);
    if (scryfallId !== null) picks.push({ identity, scryfallId });
    if (picks.length > MAX_TOKEN_PICKS) throw new ConvexError("Too many token picks for one deck.");
    await ctx.db.patch(id, { tokenArt: picks });
  },
});

const MAX_SAVED_ABILITIES = 200;
const MAX_SAVED_LATER = 50;

/** Save an ability's setting with a deck, for every copy of it (nothing set takes it out). */
export const setAbility = mutation({
  args: {
    id: v.id("decks"),
    card: v.string(),
    text: v.string(),
    autoYield: v.boolean(),
    decision: v.union(v.literal("ASK"), v.literal("ACCEPT"), v.literal("DECLINE")),
  },
  handler: async (ctx, { id, card, text, autoYield, decision }) => {
    const userId = await requireUser(ctx);
    const deck = await ctx.db.get(id);
    if (!deck || deck.userId !== userId) throw new ConvexError("Deck not found.");
    if (!text.trim() || text.length > 1000 || card.length > 200) throw new ConvexError("Not an ability.");
    const next = withSaved(deck.abilities ?? [], card, text, { autoYield, decision });
    if (next.length > MAX_SAVED_ABILITIES) throw new ConvexError(`You can save up to ${MAX_SAVED_ABILITIES} abilities with a deck.`);
    // Not an edit to the deck, so `updatedAt` (the deck list's order) stays put.
    await ctx.db.patch(id, { abilities: next.length ? next : undefined });
  },
});

/** Save an ability to be used later with a deck, for every copy of the card (no spec takes it out). */
export const setLater = mutation({
  args: { id: v.id("decks"), card: v.string(), text: v.string(), spec: v.union(v.null(), v.object(laterSpec)) },
  handler: async (ctx, { id, card, text, spec }) => {
    const userId = await requireUser(ctx);
    const deck = await ctx.db.get(id);
    if (!deck || deck.userId !== userId) throw new ConvexError("Deck not found.");
    if (!text.trim() || text.length > 2000 || !card.trim() || card.length > 200) throw new ConvexError("Not an ability.");
    const full = spec && ({ ...spec, everyCopy: true } as LaterSpec);
    if (full && (!canSaveLater(full) || (full.when === "STEP" && !full.phase) || (full.phase?.length ?? 0) > 40)) throw new ConvexError("That can't be saved with a deck.");
    const next = withSavedLater(deck.later ?? [], card, text, full);
    if (next.length > MAX_SAVED_LATER) throw new ConvexError(`You can save up to ${MAX_SAVED_LATER} abilities to use later with a deck.`);
    await ctx.db.patch(id, { later: next.length ? next : undefined });
  },
});
