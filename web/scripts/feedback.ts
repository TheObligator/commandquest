// Reads and closes players' feedback (docs/feedback.md) on both sites, through `convex run`
// (needs `npx convex login` on this machine).
//
//   npm run feedback                       open reports (and ones fixed for the next update), both sites
//   npm run feedback -- all                every report, whatever its status
//   npm run feedback -- show <id>          one report in full; saves its game snapshot to a file
//   npm run feedback -- fix <id> [--note "what changed"]
//       A staging report is fixed now (staging already runs the fix once CI deploys it). A
//       production report becomes "in next update" until `npm run release` ships it.
//   npm run feedback -- wontfix|duplicate|reopen <id> [--note "why"]
//   npm run feedback -- release            production: everything "in next update" is fixed now
//       (npm run release does this itself after pushing production).
//   npm run feedback -- delete <id>        deletes a report and its files (spam, tests); no notice
import { execFileSync } from "node:child_process";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { gunzipSync } from "node:zlib";
import { parseArgs } from "node:util";

const WEB = fileURLToPath(new URL("..", import.meta.url));
export const SITES = { production: "impressive-manatee-540", staging: "robust-barracuda-45" } as const;
type Site = keyof typeof SITES;

interface Report {
  _id: string;
  author: string;
  kind: string;
  title: string;
  body: string;
  expected?: string;
  card?: { name: string; scryfallId?: string; where?: string };
  source: string;
  page: string;
  client: string;
  context?: string;
  attachment?: string;
  attachmentUrl?: string | null;
  replay?: string;
  replayUrl?: string | null;
  status: string;
  note?: string;
  issue?: number;
  createdAt: number;
  statusAt?: number;
}

function convex(site: Site, fn: string, args: object = {}): unknown {
  const out = execFileSync("npx", ["convex", "run", "--deployment", SITES[site], fn, JSON.stringify(args)], {
    cwd: WEB,
    encoding: "utf8",
    stdio: ["ignore", "pipe", "pipe"],
  }).trim();
  return out ? JSON.parse(out) : null;
}

const date = (ms: number) => new Date(ms).toISOString().slice(0, 10);

function list(statuses: string[]) {
  for (const site of Object.keys(SITES) as Site[]) {
    let rows: Report[];
    try {
      rows = convex(site, "feedback:list", { status: statuses }) as Report[];
    } catch (e) {
      console.log(`${site}: couldn't read (${(e as Error).message.split("\n")[0]})`);
      continue;
    }
    console.log(`\n${site} · ${rows.length} ${statuses.length === 1 ? statuses[0] : "reports"}`);
    for (const r of rows) {
      const extra = [r.card ? `card: ${r.card.name}` : "", r.replay ? "replay" : r.attachment ? "game attached" : r.source === "game" ? "from a game" : "", r.issue ? `#${r.issue}` : ""]
        .filter(Boolean)
        .join(" · ");
      console.log(`  ${r._id}  ${r.kind.toUpperCase().padEnd(10)} ${r.status.padEnd(9)} ${date(r.createdAt)}  ${r.title}${extra ? `  [${extra}]` : ""}`);
    }
  }
}

/** Finds a report on whichever site has it. */
function find(id: string): { site: Site; report: Report } {
  for (const site of Object.keys(SITES) as Site[]) {
    try {
      const report = convex(site, "feedback:get", { id }) as Report | null;
      if (report) return { site, report };
    } catch {
      // An id from the other deployment fails validation here: try the next one.
    }
  }
  throw new Error(`No report ${id} on either site.`);
}

async function show(id: string) {
  const { site, report: r } = find(id);
  console.log(`# ${r.title}\n`);
  console.log(`${r.kind} · ${r.status}${r.note ? ` (${r.note})` : ""} · ${site} · from ${r.author} · ${new Date(r.createdAt).toISOString()}`);
  console.log(`Page: ${r.page} · source: ${r.source}${r.issue ? ` · GitHub #${r.issue}` : ""}`);
  console.log(`Client: ${r.client}`);
  if (r.card) console.log(`Card: ${r.card.name}${r.card.where ? ` (${r.card.where})` : ""}${r.card.scryfallId ? ` · scryfall ${r.card.scryfallId}` : ""}`);
  console.log(`\n## What they said\n${r.body}`);
  if (r.expected) console.log(`\n## What they expected\n${r.expected}`);
  if (r.context) console.log(`\n${r.context}`);
  if (r.attachmentUrl) console.log(`\nGame snapshot (the table as they saw it): ${await save(r.attachmentUrl, `${r._id}.json`)}`);
  if (r.replayUrl) {
    const file = await save(r.replayUrl, `${r._id}.replay.json`);
    console.log(`Game so far (a replay file, every hand face up; docs/replays.md): ${file}`);
    const end = replayEnd(JSON.parse(readFileSync(file, "utf8")) as ReplayFile);
    const endFile = join(dirname(file), `${r._id}.replay-end.json`);
    writeFileSync(endFile, JSON.stringify(end, null, 1));
    console.log(`  Its last frame, every hand face up, with the whole log (${end.frames} frames): ${endFile}`);
  }
}

interface ReplayFile {
  meta: object;
  frames: Record<string, unknown>[];
}

/** JSON merge patch (RFC 7386), as the replay viewer applies frames. */
function merge(target: unknown, patch: unknown): unknown {
  if (!patch || typeof patch !== "object" || Array.isArray(patch)) return patch;
  const out: Record<string, unknown> = target && typeof target === "object" && !Array.isArray(target) ? { ...(target as Record<string, unknown>) } : {};
  for (const [k, v] of Object.entries(patch)) {
    if (v === null) delete out[k];
    else out[k] = merge(out[k], v);
  }
  return out;
}

/** A replay's last frame, with the whole log, for reading a game so far. */
export function replayEnd(file: ReplayFile): { meta: object; frames: number; view: unknown; log: string[] } {
  let view: unknown = undefined;
  const log: string[] = [];
  for (const f of file.frames) {
    const { logCut, logAdd, ...patch } = f as { logCut?: number; logAdd?: string[] };
    if (typeof logCut === "number") log.splice(logCut);
    if (logAdd) log.push(...logAdd);
    view = merge(view, patch);
  }
  return { meta: file.meta, frames: file.frames.length, view, log };
}

/** Downloads a gzipped JSON file to the temp folder, unzipped and indented. Returns its path. */
async function save(url: string, name: string): Promise<string> {
  const res = await fetch(url);
  const json = gunzipSync(Buffer.from(await res.arrayBuffer())).toString("utf8");
  const dir = join(tmpdir(), "commandquest-feedback");
  mkdirSync(dir, { recursive: true });
  const file = join(dir, name);
  writeFileSync(file, JSON.stringify(JSON.parse(json), null, 1));
  return file;
}

function remove(id: string) {
  const { site, report } = find(id);
  convex(site, "feedback:remove", { id: report._id });
  console.log(`${site}: deleted “${report.title}”.`);
}

function setStatus(id: string, status: string, note: string | undefined) {
  const { site, report } = find(id);
  const next = status === "fix" ? (site === "production" ? "soon" : "fixed") : status === "reopen" ? "open" : status;
  convex(site, "feedback:setStatus", { id: report._id, status: next, ...(note ? { note } : {}) });
  console.log(`${site}: “${report.title}” is ${next}${next === "soon" ? " (fixed when npm run release ships it)" : ""}.`);
}

/** Production: reports fixed for the next update are fixed now. Called by `npm run release`. */
export function releaseFixed() {
  const done = convex("production", "feedback:release") as { title: string }[];
  console.log(done.length ? `Told players about ${done.length} fixed report${done.length === 1 ? "" : "s"}:` : "No reports were waiting on this release.");
  for (const r of done) console.log(`  ${r.title}`);
}

async function main() {
  const { positionals, values } = parseArgs({ args: process.argv.slice(2), allowPositionals: true, options: { note: { type: "string" } } });
  const [cmd = "open", id] = positionals;
  const needId = () => {
    if (!id) throw new Error(`Usage: npm run feedback -- ${cmd} <id>`);
    return id;
  };
  switch (cmd) {
    case "open": return list(["open", "soon"]);
    case "all": return list(["open", "soon", "fixed", "wontfix", "duplicate"]);
    case "show": return show(needId());
    case "fix":
    case "wontfix":
    case "duplicate":
    case "reopen":
      return setStatus(needId(), cmd, values.note);
    case "release": return releaseFixed();
    case "delete": return remove(needId());
    default: throw new Error(`Unknown command ${cmd}. See the top of scripts/feedback.ts.`);
  }
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  main().catch((e) => {
    console.error((e as Error).message);
    process.exit(1);
  });
}
