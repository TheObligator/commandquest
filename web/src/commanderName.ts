/**
 * A deck named after its commander(s) follows them: when the commanders change, a name that was
 * just the old commander's name (or both partners', in any order, joined by "and", "&", "+" or "/")
 * becomes the new commander's name. Any other name is left alone.
 */
const SEPARATORS = /\s+(?:and|&|\+|\/)\s+/i;

const key = (names: string[]) => names.map((n) => n.split(" // ")[0].trim().toLowerCase()).sort().join("\n");

/** Whether `name` is just the name(s) of `commanders`. */
export function namedAfter(name: string, commanders: string[]): boolean {
  if (!commanders.length) return false;
  const n = name.trim();
  if (!n) return false;
  if (commanders.length === 1) return key([n]) === key(commanders);
  // Split on the separators, but a commander's own name may hold one ("Sisay & ..."), so also try the joined forms.
  const target = key(commanders);
  if (key(n.split(SEPARATORS)) === target) return true;
  return [" and ", " & ", " + ", " / "].some((sep) => [commanders.join(sep), [...commanders].reverse().join(sep)].some((j) => j.toLowerCase() === n.toLowerCase()));
}

/** The deck's new name after its commanders went from `before` to `after`, or `name` unchanged. */
export function followCommanders(name: string, before: string[], after: string[]): string {
  if (!after.length || key(before) === key(after) || !namedAfter(name, before)) return name;
  return after.map((n) => n.split(" // ")[0].trim()).join(" and ").slice(0, 100);
}
