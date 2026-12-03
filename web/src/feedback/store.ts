// The Feedback popup's state, shared across the site (docs/feedback.md): who opened it and for
// what, what the game page can tell a report, and this tab's recent errors.
import { useSyncExternalStore } from "react";
import type { CardView } from "../game/view";
import type { GameMoment, ServerReport } from "./context";

export type FeedbackTab = "bug" | "feature" | "suggestion" | "mine";

/** A card reported from its right-click menu. */
export interface ReportedCard {
  name: string;
  scryfallId?: string;
  /** "On the battlefield · Turn 6", "In the deck editor"… */
  where?: string;
  /** In a game: the card as the reporter sees it. */
  view?: CardView;
}

export interface FeedbackOpen {
  tab: FeedbackTab;
  card?: ReportedCard;
}

let open: FeedbackOpen | null = null;
const listeners = new Set<() => void>();
const emit = () => listeners.forEach((l) => l());
const subscribe = (l: () => void) => {
  listeners.add(l);
  return () => listeners.delete(l);
};

/** Opens the Feedback popup (on the Bug tab unless told otherwise). */
export function openFeedback(opts: Partial<FeedbackOpen> = {}) {
  open = { tab: opts.tab ?? "bug", card: opts.card };
  emit();
}

export function closeFeedback() {
  open = null;
  emit();
}

export function useFeedbackOpen(): FeedbackOpen | null {
  return useSyncExternalStore(subscribe, () => open);
}

// ---- What the game page can tell a report ----

/** What a game knows when a report is sent from it: the moment, and the table as this player sees it. */
export interface GameReporter {
  moment: () => GameMoment;
  /** Asks the game server what it knows (and, with `replay`, to upload the game so far). */
  server?: (replay: boolean) => Promise<ServerReport>;
}

let reporter: GameReporter | null = null;

/** The game page registers itself while it's open (null when it closes). */
export function setGameReporter(r: GameReporter | null) {
  reporter = r;
}

export function gameReporter(): GameReporter | null {
  return reporter;
}

// ---- This tab's recent errors ----

const MAX_ERRORS = 20;
const errors: string[] = [];

/** Remembers an error for the next report. */
export function noteError(message: string) {
  const line = `${new Date().toISOString().slice(11, 19)} ${message}`.slice(0, 600);
  errors.push(line);
  if (errors.length > MAX_ERRORS) errors.shift();
}

export function recentErrors(): string[] {
  return [...errors];
}

let installed = false;

/** Listens for uncaught errors and rejected promises, from page load. */
export function installErrorLog() {
  if (installed || typeof window === "undefined") return;
  installed = true;
  window.addEventListener("error", (e) => noteError(`${e.message}${e.filename ? ` (${e.filename.split("/").pop()}:${e.lineno})` : ""}`));
  window.addEventListener("unhandledrejection", (e) => {
    const r = e.reason;
    noteError(`Unhandled: ${r instanceof Error ? `${r.message}${r.stack ? `\n${r.stack.split("\n").slice(1, 4).join("\n")}` : ""}` : String(r)}`);
  });
}
