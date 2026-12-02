// Splitting an attacker's combat damage among its blockers (ask kind "damage"). Pure, for `node --test`.
//
// The rules the server also checks: any split among the blockers; with trample, damage reaches the
// player only once every blocker has lethal damage; "as though it weren't blocked" (free) allows
// anything; Forge's old ordered rule (ordered) needs lethal on each blocker before the next gets any.

export interface DamageSpec {
  /** How much is lethal for each option (blockers, then the defender if it can take damage). */
  lethal: number[];
  /** Which option is the defender (the player or permanent being attacked), or -1. */
  defender: number;
  amount: number;
  trample: boolean;
  free: boolean;
  ordered: boolean;
}

/** Lethal to each blocker in `order` (the next one in line gets what's left when it runs short); the rest to the defender, else the last blocker. */
export function fill(spec: DamageSpec, order: number[]): number[] {
  const n = spec.lethal.map(() => 0);
  let left = spec.amount;
  for (const i of order) {
    const give = Math.min(spec.lethal[i], left);
    n[i] = give;
    left -= give;
  }
  if (left > 0) {
    const to = spec.defender >= 0 ? spec.defender : order[order.length - 1];
    if (to !== undefined) n[to] += left;
  }
  return n;
}

/** Can the damage kill every blocker? Then the order doesn't change who dies. */
export function killsAll(spec: DamageSpec, order: number[]): boolean {
  return order.reduce((s, i) => s + spec.lethal[i], 0) <= spec.amount;
}

/** After the blockers are put in a new order: refill in that order, unless the damage kills them all anyway (keep the numbers). */
export function reordered(spec: DamageSpec, order: number[], n: number[]): number[] {
  return killsAll(spec, order) ? n : fill(spec, order);
}

/** Why this split can't be used yet, or null when it's fine. */
export function problem(spec: DamageSpec, n: number[], order: number[], defenderName = "the player"): string | null {
  const sum = n.reduce((a, b) => a + b, 0);
  if (sum < spec.amount) return `${spec.amount - sum} left to assign`;
  if (sum > spec.amount) return `${sum - spec.amount} too many`;
  if (spec.free) return null;
  const short = order.filter((i) => n[i] < spec.lethal[i]);
  if (spec.defender >= 0 && n[spec.defender] > 0 && short.length) {
    return `Every blocker needs lethal damage before ${defenderName} gets any`;
  }
  if (spec.ordered) {
    let seenShort = false;
    for (const i of order) {
      if (seenShort && n[i] > 0) return "Each blocker needs lethal damage before the next one gets any";
      if (n[i] < spec.lethal[i]) seenShort = true;
    }
  }
  return null;
}

/** May the defender take damage right now (every blocker has lethal, or anything goes)? */
export function defenderOpen(spec: DamageSpec, n: number[], order: number[]): boolean {
  return spec.defender >= 0 && (spec.free || order.every((i) => n[i] >= spec.lethal[i]));
}
