// Bug reports, feature requests and suggestions (docs/feedback.md). Players send them from the
// Feedback popup (src/feedback/); `npm run feedback` in web/ reads them and sets their status
// through the internal functions below. A status that's done (fixed, won't do, duplicate) shows the
// player a notice once, on their next visit.
import { getAuthUserId } from "@convex-dev/auth/server";
import { ConvexError, v } from "convex/values";
import { internalMutation, internalQuery, mutation, query, type MutationCtx } from "./_generated/server";
import type { Doc, Id } from "./_generated/dataModel";
import { displayName } from "../src/username";
import {
  cleanFeedback, cleanNote, DAILY_LIMIT, DAY_MS, FeedbackError, MAX_ATTACHMENT, MAX_CONTEXT, NOTIFYING, STATUSES, type FeedbackStatus,
} from "./model/feedback";

const status = v.union(...STATUSES.map((s) => v.literal(s)));

function userError(e: unknown): never {
  if (e instanceof FeedbackError) throw new ConvexError(e.message);
  throw e;
}

/** Where to upload a game snapshot before sending a report with it. */
export const uploadUrl = mutation({
  args: {},
  handler: async (ctx) => {
    if (!(await getAuthUserId(ctx))) throw new ConvexError("Sign in to send feedback.");
    return await ctx.storage.generateUploadUrl();
  },
});

/** Sends a report. Returns its id. */
export const send = mutation({
  args: {
    kind: v.string(),
    title: v.string(),
    body: v.string(),
    expected: v.optional(v.string()),
    card: v.optional(v.object({ name: v.string(), scryfallId: v.optional(v.string()), where: v.optional(v.string()) })),
    source: v.string(),
    page: v.string(),
    client: v.string(),
    context: v.optional(v.string()),
    attachment: v.optional(v.id("_storage")),
  },
  handler: async (ctx, args) => {
    const userId = await getAuthUserId(ctx);
    if (!userId) throw new ConvexError("Sign in to send feedback.");
    const user = await ctx.db.get(userId);
    if (!user) throw new ConvexError("Sign in to send feedback.");
    let clean;
    try {
      clean = cleanFeedback(args);
    } catch (e) {
      userError(e);
    }
    const now = Date.now();
    const today = await ctx.db
      .query("feedback")
      .withIndex("by_user_created", (q) => q.eq("userId", userId).gt("createdAt", now - DAY_MS))
      .take(DAILY_LIMIT);
    if (today.length >= DAILY_LIMIT) {
      if (args.attachment) await ctx.storage.delete(args.attachment);
      throw new ConvexError(`That's ${DAILY_LIMIT} reports today. Thanks! Please send more tomorrow.`);
    }
    if (args.attachment) {
      const file = await ctx.db.system.get(args.attachment);
      if (!file || file.size > MAX_ATTACHMENT) {
        if (file) await ctx.storage.delete(args.attachment);
        throw new ConvexError("The game snapshot was too big to attach. Send the report without it.");
      }
    }
    const card = args.card && { ...args.card, name: args.card.name.slice(0, 200) };
    return await ctx.db.insert("feedback", {
      userId,
      author: displayName(user),
      ...clean,
      ...(card ? { card } : {}),
      source: args.source.slice(0, 20),
      page: args.page.slice(0, 300),
      client: args.client.slice(0, 500),
      ...(args.context ? { context: args.context.slice(0, MAX_CONTEXT) } : {}),
      ...(args.attachment ? { attachment: args.attachment } : {}),
      status: "open",
      createdAt: now,
    });
  },
});

/** The signed-in player's reports, newest first, for the My reports tab. */
export const mine = query({
  args: {},
  handler: async (ctx) => {
    const userId = await getAuthUserId(ctx);
    if (!userId) return null;
    const rows = await ctx.db.query("feedback").withIndex("by_user_created", (q) => q.eq("userId", userId)).order("desc").take(100);
    return rows.map((r) => ({
      _id: r._id,
      kind: r.kind,
      title: r.title,
      card: r.card?.name,
      source: r.source,
      status: r.status,
      note: r.note,
      unseen: !!r.unseen,
      createdAt: r.createdAt,
      statusAt: r.statusAt,
    }));
  },
});

/** Reports with news the player hasn't seen: the notice on their next visit. */
export const notices = query({
  args: {},
  handler: async (ctx) => {
    const userId = await getAuthUserId(ctx);
    if (!userId) return [];
    const rows = await ctx.db.query("feedback").withIndex("by_user_unseen", (q) => q.eq("userId", userId).eq("unseen", true)).take(20);
    return rows.map((r) => ({ _id: r._id, kind: r.kind, title: r.title, status: r.status, note: r.note }));
  },
});

/** The player saw these notices (or all of them, without `ids`). */
export const markSeen = mutation({
  args: { ids: v.optional(v.array(v.id("feedback"))) },
  handler: async (ctx, { ids }) => {
    const userId = await getAuthUserId(ctx);
    if (!userId) return;
    const rows = ids
      ? (await Promise.all(ids.map((id) => ctx.db.get(id)))).filter((r): r is Doc<"feedback"> => !!r && r.userId === userId)
      : await ctx.db.query("feedback").withIndex("by_user_unseen", (q) => q.eq("userId", userId).eq("unseen", true)).collect();
    for (const r of rows) if (r.unseen) await ctx.db.patch(r._id, { unseen: undefined });
  },
});

/** Deletes a player's reports and their snapshots (account.ts). */
export async function purgeUserFeedback(ctx: MutationCtx, userId: Id<"users">) {
  for (const r of await ctx.db.query("feedback").withIndex("by_user_created", (q) => q.eq("userId", userId)).collect()) {
    if (r.attachment) await ctx.storage.delete(r.attachment);
    await ctx.db.delete(r._id);
  }
}

// ---- For `npm run feedback` (scripts/feedback.ts), through `convex run` ----

function forScript(r: Doc<"feedback">) {
  const { userId: _u, ...rest } = r;
  return rest;
}

/** Reports by status (open by default), oldest first. */
export const list = internalQuery({
  args: { status: v.optional(v.array(status)), limit: v.optional(v.number()) },
  handler: async (ctx, args) => {
    const out: ReturnType<typeof forScript>[] = [];
    for (const s of args.status ?? ["open"]) {
      const rows = await ctx.db.query("feedback").withIndex("by_status_created", (q) => q.eq("status", s)).take(args.limit ?? 200);
      out.push(...rows.map(forScript));
    }
    return out.sort((a, b) => a.createdAt - b.createdAt);
  },
});

/** One report in full, with a link to its game snapshot. Null if it isn't on this deployment. */
export const get = internalQuery({
  args: { id: v.string() },
  handler: async (ctx, { id }) => {
    const fid = ctx.db.normalizeId("feedback", id);
    const r = fid && (await ctx.db.get(fid));
    if (!r) return null;
    return { ...forScript(r), attachmentUrl: r.attachment ? await ctx.storage.getUrl(r.attachment) : null };
  },
});

async function setStatusOf(ctx: MutationCtx, r: Doc<"feedback">, next: FeedbackStatus, note: string | undefined) {
  const patch: Partial<Doc<"feedback">> = { status: next, statusAt: Date.now() };
  if (note !== undefined) patch.note = note;
  // Done: tell the player once. Back to open or soon: nothing to tell (yet).
  patch.unseen = NOTIFYING.includes(next) && next !== r.status ? true : NOTIFYING.includes(next) ? r.unseen : undefined;
  await ctx.db.patch(r._id, patch);
}

/** Sets a report's status, with a note for the player. */
export const setStatus = internalMutation({
  args: { id: v.string(), status, note: v.optional(v.string()) },
  handler: async (ctx, args) => {
    const fid = ctx.db.normalizeId("feedback", args.id);
    const r = fid && (await ctx.db.get(fid));
    if (!r) return null;
    let note;
    try {
      note = cleanNote(args.note);
    } catch (e) {
      userError(e);
    }
    await setStatusOf(ctx, r, args.status, note);
    return { id: r._id, title: r.title, status: args.status };
  },
});

/** A release went out: every report fixed in it ("soon") is fixed now, and its player is told. */
export const release = internalMutation({
  args: {},
  handler: async (ctx) => {
    const soon = await ctx.db.query("feedback").withIndex("by_status_created", (q) => q.eq("status", "soon")).collect();
    for (const r of soon) await setStatusOf(ctx, r, "fixed", undefined);
    return soon.map((r) => ({ id: r._id, title: r.title }));
  },
});
