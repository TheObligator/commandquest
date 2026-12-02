// Table chat helpers with no React or Convex (TableChat.tsx), for `node --test`.

/** One-tap messages under the chat box. */
export const QUICK_PHRASES = ["gg", "thinking…", "one sec", "nice", "ok, go"];

const MUTED_KEY = "cq.chat.muted";

/** How many messages arrived after `readAt` from someone else (notes from the table count too). */
export function chatUnread(messages: readonly { at: number; userId: string | null }[], readAt: number, me: string | null): number {
  let n = 0;
  for (const m of messages) if (m.at > readAt && m.userId !== me) n++;
  return n;
}

/** People you've muted, by user id (this browser only). */
export function loadMuted(): Set<string> {
  try {
    const raw = JSON.parse(localStorage.getItem(MUTED_KEY) ?? "[]");
    return new Set(Array.isArray(raw) ? raw.filter((x): x is string => typeof x === "string") : []);
  } catch {
    return new Set();
  }
}

export function saveMuted(muted: Set<string>) {
  try {
    localStorage.setItem(MUTED_KEY, JSON.stringify([...muted]));
  } catch {
    // private window: muting lasts until the page closes
  }
}
