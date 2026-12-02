// Which game server to connect to (docs/game-host.md). A deploy hands over between two servers,
// slots "a" and "b", reached through the tunnel at /a/ws and /b/ws: new games go to the newer
// server, and a game in progress stays on the server it started on until it's over (its slot is
// remembered here). Without slots (local dev, or before the tunnel has the /a and /b routes) it's /ws.

export type Slot = "a" | "b";

export interface SlotHealth {
  slot: Slot;
  /** It answered under its own path, as that slot. */
  ok: boolean;
  draining?: boolean;
  startedAt?: number;
}

/**
 * The slots to try, best first: ones that answered as themselves, not draining before draining,
 * newest first. Empty when the tunnel doesn't route the slots (then /ws).
 */
export function rankSlots(health: readonly SlotHealth[]): Slot[] {
  return health
    .filter((h) => h.ok)
    .sort((x, y) => Number(!!x.draining) - Number(!!y.draining) || (y.startedAt ?? 0) - (x.startedAt ?? 0))
    .map((h) => h.slot);
}

function base(): URL {
  return new URL(import.meta.env.VITE_GAME_SERVER || location.origin);
}

/** The socket URL for a slot, or the plain /ws. */
export function socketUrl(slot: Slot | null): string {
  const b = base();
  return `${b.protocol === "https:" ? "wss" : "ws"}://${b.host}${slot ? `/${slot}` : ""}/ws`;
}

async function healthOf(slot: Slot): Promise<SlotHealth> {
  try {
    const ctl = new AbortController();
    const t = setTimeout(() => ctl.abort(), 3000);
    const res = await fetch(`${base().origin}/${slot}/health`, { signal: ctl.signal, cache: "no-store" });
    clearTimeout(t);
    if (!res.ok) return { slot, ok: false };
    const h = await res.json();
    // Without the tunnel's slot routes every path reaches the one server, which names its own slot.
    return { slot, ok: h.slot === slot, draining: !!h.draining, startedAt: Number(h.startedAt) || 0 };
  } catch {
    return { slot, ok: false };
  }
}

/** The slots to try for a new game, best first (empty: there are no slots, use /ws). */
export async function currentSlots(): Promise<Slot[]> {
  return rankSlots(await Promise.all((["a", "b"] as const).map(healthOf)));
}

const GAME_SLOT_KEY = "cq.game.slot";
/** A remembered slot older than this is stale (no game lasts that long). */
const GAME_SLOT_MS = 12 * 60 * 60 * 1000;

/** The slot your game in progress is on, if any. */
export function gameSlot(): Slot | null {
  try {
    const raw = JSON.parse(localStorage.getItem(GAME_SLOT_KEY) ?? "null");
    return raw && (raw.slot === "a" || raw.slot === "b") && Date.now() - raw.at < GAME_SLOT_MS ? raw.slot : null;
  } catch {
    return null;
  }
}

export function setGameSlot(slot: Slot | null) {
  try {
    if (slot) localStorage.setItem(GAME_SLOT_KEY, JSON.stringify({ slot, at: Date.now() }));
    else localStorage.removeItem(GAME_SLOT_KEY);
  } catch {
    // private window: a reload finds the game by asking the newer server first
  }
}

/** Where to connect: the slot your game is on, else the newest server's, else /ws. */
export async function pickServer(avoid?: Slot | null): Promise<{ url: string; slot: Slot | null }> {
  const mine = gameSlot();
  const live = await currentSlots();
  if (mine && mine !== avoid && live.includes(mine)) return { url: socketUrl(mine), slot: mine };
  const slot = live.find((s) => s !== avoid) ?? live[0] ?? null;
  return { url: socketUrl(slot), slot };
}
