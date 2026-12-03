// Questions asked as a permanent enters (EnterWindow): which prompts, and their words.
import type { LiveEntering, LivePrompt } from "./useLiveGame";

/** Is this prompt a yes/no about a card entering (asked in an EnterWindow)? */
export function isEnterQuestion(p: LivePrompt | null | undefined): p is LivePrompt & { entering: LiveEntering } {
  return !!p?.entering && !p.pay && !p.entering.pick && !!p.ok.label && !!p.cancel.label;
}

/** The question in words: the server's, or Forge's message without its "Apply replacement effect" line. */
export function enterQuestion(p: LivePrompt & { entering: LiveEntering }): string {
  if (p.entering.question) return p.entering.question;
  const lines = p.message.split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
  const rest = lines.filter((l) => !/^Apply replacement effect/i.test(l));
  return (rest.length ? rest : lines).join("\n");
}

/** The buttons' labels: what each does, when the server knows. */
export function enterLabels(p: LivePrompt & { entering: LiveEntering }): { ok: string; cancel: string } {
  return { ok: p.entering.ok ?? p.ok.label, cancel: p.entering.cancel ?? p.cancel.label };
}

/** The window's title: "Rakdos Cackler is entering", or the card's name for a question that isn't about entering. */
export function enterTitle(e: LiveEntering): string {
  return e.heading ?? `${e.name} is entering`;
}
