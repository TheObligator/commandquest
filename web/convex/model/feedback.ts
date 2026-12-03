// Rules for player feedback (convex/feedback.ts): bug reports, feature requests and suggestions,
// sent from the Feedback popup (src/feedback/). Pure, so tests/feedback.test.ts can check them.

export const KINDS = ["bug", "feature", "suggestion"] as const;
export type FeedbackKind = (typeof KINDS)[number];

/**
 * Where a report stands. `open`: not looked at or not done. `soon`: fixed on staging, live in the
 * next release (no notice yet). `fixed`, `wontfix`, `duplicate`: done, and the player is told once.
 */
export const STATUSES = ["open", "soon", "fixed", "wontfix", "duplicate"] as const;
export type FeedbackStatus = (typeof STATUSES)[number];
/** Statuses that tell the player on their next visit. */
export const NOTIFYING: readonly FeedbackStatus[] = ["fixed", "wontfix", "duplicate"];

export const MAX_TITLE = 120;
export const MAX_BODY = 4000;
export const MAX_NOTE = 1000;
/** Reports one player may send in a day. */
export const DAILY_LIMIT = 10;
export const DAY_MS = 24 * 60 * 60 * 1000;
/** How much automatic context a report may carry (the game's log, errors…), in characters. */
export const MAX_CONTEXT = 60_000;
/** The attached game snapshot (file storage), in bytes. */
export const MAX_ATTACHMENT = 5 * 1024 * 1024;

export class FeedbackError extends Error {}

export interface FeedbackInput {
  kind: string;
  title: string;
  body: string;
  expected?: string;
}

/** Trims and checks what the player typed. A bug's title can be left out: it's taken from the first line. */
export function cleanFeedback(input: FeedbackInput): { kind: FeedbackKind; title: string; body: string; expected?: string } {
  if (!(KINDS as readonly string[]).includes(input.kind)) throw new FeedbackError("Unknown kind of feedback.");
  const kind = input.kind as FeedbackKind;
  const body = input.body.replace(/\r\n?/g, "\n").trim();
  if (!body) throw new FeedbackError(kind === "bug" ? "Say what went wrong." : "Describe your idea.");
  if (body.length > MAX_BODY) throw new FeedbackError(`Keep it under ${MAX_BODY} characters.`);
  const expected = input.expected?.replace(/\r\n?/g, "\n").trim() || undefined;
  if (expected && expected.length > MAX_BODY) throw new FeedbackError(`Keep it under ${MAX_BODY} characters.`);
  let title = input.title.replace(/\s+/g, " ").trim();
  if (!title) title = titleFrom(body);
  if (title.length > MAX_TITLE) throw new FeedbackError(`Keep the title under ${MAX_TITLE} characters.`);
  return { kind, title, body, ...(expected ? { expected } : {}) };
}

/** A title from the first line of the description, cut at a word near MAX_TITLE. */
export function titleFrom(body: string): string {
  const line = body.split("\n").find((l) => l.trim())?.replace(/\s+/g, " ").trim() ?? "";
  if (line.length <= 80) return line;
  const cut = line.slice(0, 80);
  const space = cut.lastIndexOf(" ");
  return `${space > 40 ? cut.slice(0, space) : cut}…`;
}

export function cleanNote(note: string | undefined): string | undefined {
  const n = note?.replace(/\r\n?/g, "\n").trim();
  if (!n) return undefined;
  if (n.length > MAX_NOTE) throw new FeedbackError(`Keep the note under ${MAX_NOTE} characters.`);
  return n;
}

/** What the player sees for a status, by kind ("Added" for a feature, "Fixed" for a bug). */
export function statusLabel(status: FeedbackStatus, kind: FeedbackKind): string {
  switch (status) {
    case "open": return "Open";
    case "soon": return "In next update";
    case "fixed": return kind === "bug" ? "Fixed" : "Added";
    case "wontfix": return "Won't do";
    case "duplicate": return "Duplicate";
  }
}

/** The notice's headline on the player's next visit. */
export function noticeTitle(status: FeedbackStatus, kind: FeedbackKind): string {
  const what = kind === "bug" ? "bug report" : kind === "feature" ? "feature request" : "suggestion";
  if (status === "fixed") return kind === "bug" ? "Your bug report was fixed" : `Your ${what} was added`;
  if (status === "duplicate") return `Your ${what} was already reported`;
  return `About your ${what}`;
}
