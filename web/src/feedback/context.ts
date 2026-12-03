// What a report records automatically (docs/feedback.md): the moment in a game, what led up to it,
// and likely causes worth checking first. Pure, so tests/feedback.test.ts can check it.
import type { CardView, GameView } from "../game/view";

/** Log lines a report carries. */
export const LOG_LINES = 100;
/** How far back (log lines) a rewind or a "by hand" action counts as "just before". */
const RECENT = 15;

export interface GameMoment {
  view: GameView;
  /** Forge's prompt on screen, if any. */
  prompt?: { message: string; card?: string };
  /** A question on screen (choose, number, modes…), if any. */
  ask?: { kind: string; message?: string };
  /** The card reported, from its right-click menu. */
  card?: CardView;
  /** Free play, rewind level, table or AI game, and so on. */
  table?: string;
}

/** What the game server adds to a bug report from a game (GameHub.report). */
export interface ServerReport {
  /** The player's last messages to the game server, oldest first ("12:00:01 {...}"). */
  actions: string[];
  /** Actions of theirs that failed, and errors the server sent them. */
  errors: string[];
  /** Forge's crash reports since the game started (server-wide: maybe another game's). */
  engine: string[];
  /** Claims the game so far the server uploaded (feedback.send's replayToken). */
  token?: string;
  /** The server didn't answer in time. */
  noAnswer?: boolean;
}

export interface ContextInput {
  game?: GameMoment;
  server?: ServerReport;
  /** Recent errors in this tab (src/feedback/store.ts), oldest first. */
  errors: string[];
  /** Card support's verdict on the reported card (src/cardsupport.ts), if it's not fully supported. */
  support?: string;
}

const name = (v: GameView, id: string) => v.players.find((p) => p.id === id)?.name ?? id;

/** One line for a card: name, zone, controller, and what's on it. */
export function describeCard(v: GameView, c: CardView): string {
  const bits = [c.hidden ? "face-down card" : (c.name ?? "?"), `#${c.id}`, `in ${c.zone}`, `controller ${name(v, c.controller)}`];
  if (c.owner !== c.controller) bits.push(`owner ${name(v, c.owner)}`);
  if (c.tapped) bits.push("tapped");
  if (c.power !== undefined) bits.push(`${c.power}/${c.toughness ?? "?"}`);
  if (c.damage) bits.push(`${c.damage} damage`);
  if (c.counters && Object.keys(c.counters).length) bits.push(`counters ${Object.entries(c.counters).map(([k, n]) => `${n} ${k}`).join(", ")}`);
  if (c.attachedTo) bits.push(`attached to #${c.attachedTo}`);
  if (c.copyOf) bits.push(`copy of ${c.copyOf}`);
  if (c.token) bits.push("token");
  if (c.faceDown) bits.push("face down");
  if (c.typeLine) bits.push(`type line now ${c.typeLine}`);
  if (c.gained?.length) bits.push(`gained ${c.gained.map((g) => g.text).join(", ")}`);
  return bits.join(" · ");
}

/** Likely causes worth checking first, from what's in the game and the tab. */
export function likelyCauses(input: ContextInput): string[] {
  const out: string[] = [];
  const log = input.game?.view.log ?? [];
  const recent = log.slice(-RECENT);
  if (recent.some((l) => l.startsWith("Rewound to "))) out.push("A rewind happened just before");
  if (recent.some((l) => l.includes("(by hand)"))) out.push("A manual (by hand) action happened just before");
  if (input.support) out.push(`The card isn't fully supported: ${input.support}`);
  if (input.game?.view.freePlay) out.push("Free play is on (manual overrides allowed)");
  if (input.errors.length) out.push(`${input.errors.length} error${input.errors.length === 1 ? "" : "s"} in the browser (below)`);
  const s = input.server;
  if (s?.errors.length) out.push(`${s.errors.length} error${s.errors.length === 1 ? "" : "s"} on the game server for this player (below)`);
  if (s?.engine.length) out.push(`${s.engine.length} Forge crash report${s.engine.length === 1 ? "" : "s"} since the game started (below)`);
  if (s?.noAnswer) out.push("The game server didn't answer the report (disconnected or stuck?)");
  if (input.game && !out.length) out.push("Nothing unusual noticed");
  return out;
}

/** The report's automatic context, as Markdown (copied into the GitHub issue as it is). */
export function buildContext(input: ContextInput): string {
  const parts: string[] = [];
  const g = input.game;
  if (g) {
    const v = g.view;
    const moment = [`Turn ${v.turn}`, `${name(v, v.active)}'s turn`, `step ${v.step}`];
    if (g.table) moment.push(g.table);
    const lines = [moment.join(" · ")];
    if (g.prompt) lines.push(`Prompt: ${g.prompt.message}${g.prompt.card ? ` (about ${g.prompt.card})` : ""}`);
    if (g.ask) lines.push(`Question on screen (${g.ask.kind}): ${g.ask.message ?? ""}`);
    if (v.stack.length) {
      lines.push(`Stack (top first):`);
      for (const s of [...v.stack].reverse()) {
        const targets = s.targets?.length ? ` → ${s.targets.map((t) => t.label).join(", ")}` : "";
        lines.push(`  - ${s.name} (${s.kind}, ${name(v, s.controller)})${targets}`);
      }
    } else lines.push("Stack: empty");
    parts.push(`### The moment\n${lines.join("\n")}`);
    parts.push(
      `### Players\n${v.players
        .map((p) => `- ${p.name}${p.id === v.viewer ? " (reporter)" : ""}: ${p.life} life, ${p.handCount} in hand, ${p.libraryCount} in library, ${p.battlefield.length} permanents${p.lost ? ", out of the game" : ""}`)
        .join("\n")}`,
    );
    if (g.card) parts.push(`### The card\n${describeCard(v, g.card)}`);
  }
  const causes = likelyCauses(input);
  if (causes.length) parts.push(`### Likely causes\n${causes.map((c) => `- ${c}`).join("\n")}`);
  if (g) parts.push(`### Last log lines\n\`\`\`\n${g.view.log.slice(-LOG_LINES).join("\n")}\n\`\`\``);
  const s = input.server;
  if (s?.actions.length) parts.push(`### Their last actions (game server)\n${fence(s.actions)}`);
  if (s?.errors.length) parts.push(`### Errors on the game server\n${fence(s.errors)}`);
  if (s?.engine.length) parts.push(`### Forge crash reports since the game started (any game on the server)\n${fence(s.engine)}`);
  if (input.errors.length) parts.push(`### Browser errors\n${fence(input.errors)}`);
  return parts.join("\n\n");
}

const FENCE = "`".repeat(3);

/** Lines in a code block (a fence inside one can't end it early). */
function fence(lines: string[]): string {
  return `${FENCE}\n${lines.join("\n").replaceAll(FENCE, "'".repeat(3))}\n${FENCE}`;
}
