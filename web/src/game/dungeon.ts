// A dungeon's rooms laid out by depth, for its map (Designations.tsx). Pure, so node --test can run it.
import type { DungeonRoom } from "./view";

/** Each room's depth: the most rooms before it on any path from the entrance (the first room). */
export function dungeonDepth(rooms: DungeonRoom[]): Map<string, number> {
  const depth = new Map<string, number>();
  if (!rooms.length) return depth;
  depth.set(rooms[0].name, 0);
  // Rooms only lead deeper, so repeating a pass per room settles every longest path.
  for (let pass = 0; pass < rooms.length; pass++) {
    for (const r of rooms) {
      const at = depth.get(r.name);
      if (at === undefined) continue;
      for (const n of r.next) if ((depth.get(n) ?? -1) < at + 1) depth.set(n, at + 1);
    }
  }
  return depth;
}
