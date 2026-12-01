// A spell's targeting steps as the table shows them: the chips under the target bar, the role tags
// on chosen cards ("artifact", "enchantment" — one card can be both of Decimate's), and the "chosen
// for you" note while you pay.
import type { TargetStep } from "./view";

/** Card ids → what each is targeted as. Only worth showing when there are several steps or some were chosen for you. */
export function targetRoles(steps: TargetStep[] | undefined): Map<number, string[]> {
  const out = new Map<number, string[]>();
  if (!steps?.length) return out;
  for (const s of steps) {
    if (!s.role) continue;
    for (const t of s.targets) {
      if (t[0] !== "c") continue;
      const id = Number(t.slice(1));
      const roles = out.get(id) ?? [];
      if (!roles.includes(s.role)) roles.push(s.role);
      out.set(id, roles);
    }
  }
  return out;
}

export interface StepChip {
  key: string;
  /** "Artifact: Bident of Thassa", or "Land: click one". */
  label: string;
  done: boolean;
  current: boolean;
  /** "only choice" / "suggested" when the targets were chosen for you. */
  auto?: string;
}

const cap = (s: string) => s.charAt(0).toUpperCase() + s.slice(1);

/** The chips for the target bar: each step, what it chose, and which one you're on. */
export function stepChips(steps: TargetStep[] | undefined, name: (key: string) => string): StepChip[] {
  if (!steps || steps.length < 2) return [];
  return steps.map((s, i) => {
    const what = cap(s.role ?? "target");
    const picked = s.targets.map(name).join(", ");
    return {
      key: `${i}`,
      label: s.current ? `${what}: click ${s.targets.length ? "to change" : "one"}` : picked ? `${what}: ${picked}` : `${what}: none`,
      done: !s.current && (s.targets.length > 0 || i < steps.findIndex((x) => x.current)),
      current: !!s.current,
      auto: s.current ? undefined : s.auto === "only" ? "only choice" : s.auto === "suggested" ? "suggested" : undefined,
    };
  });
}

/**
 * What was chosen for you, for the bar while you choose the rest or pay: "Target chosen for you:
 * Bident of Thassa (the only artifact)". Null when you chose everything.
 */
export function autoNote(steps: TargetStep[] | undefined, name: (key: string) => string, current = false): string | null {
  const auto = (steps ?? []).filter((s) => s.auto && s.targets.length && (current || !s.current));
  if (!auto.length) return null;
  const parts = auto.map((s) => {
    const names = s.targets.map(name).join(" and ");
    if (s.auto === "suggested" || !s.role) return names;
    return `${names} (the only ${s.targets.length > 1 ? "ones" : s.role} it could target)`;
  });
  const n = auto.reduce((k, s) => k + s.targets.length, 0);
  return `${n === 1 ? "Target" : "Targets"} chosen for you: ${parts.join("; ")}`;
}
