// Asks before you give up priority while mana is floating in your pool: when the step ends, the
// unspent mana is gone. "Keep my mana" (also Esc) goes back to the game with priority.
import { useEffect, useRef } from "react";
import { FontSymbol } from "../components/ManaCost";
import type { PassKind } from "./phases";
import { useDialogDrag } from "./useDialogDrag";

const ORDER = ["W", "U", "B", "R", "G", "C"];

export function ManaLossDialog({ pool, kind, onPass, onKeep }: {
  pool: Record<string, number>;
  /** "pass": OK with an empty stack; "skip": End Turn or an auto-pass. */
  kind: PassKind;
  onPass: () => void;
  onKeep: () => void;
}) {
  const ref = useRef<HTMLDialogElement>(null);
  const keep = useRef<HTMLButtonElement>(null);
  useDialogDrag(ref);
  useEffect(() => {
    if (!ref.current?.open) ref.current?.showModal();
    keep.current?.focus();
  }, []);
  const floating = Object.entries(pool)
    .filter(([, n]) => n > 0)
    .sort(([a], [b]) => ORDER.indexOf(a) - ORDER.indexOf(b));
  const total = floating.reduce((s, [, n]) => s + n, 0);
  return (
    <dialog ref={ref} className="counter-dialog mana-loss" aria-label="You have mana floating" onCancel={(e) => (e.preventDefault(), onKeep())}>
      <h3>You have mana floating</h3>
      <p className="ml-pool" aria-label={`${total} unspent mana`}>
        {floating.map(([sym, n]) => (
          <span key={sym}>
            <FontSymbol sym={sym} />
            {n > 1 && <b>×{n}</b>}
          </span>
        ))}
      </p>
      <p className="ml-text">
        {kind === "skip"
          ? `Skipping ahead ends this step, and the ${total === 1 ? "mana" : `${total} mana`} left in your pool is lost.`
          : `If everyone passes, the game moves on to the next step and the ${total === 1 ? "mana" : `${total} mana`} left in your pool is lost.`}
      </p>
      <div className="cd-btns">
        <button className="btn small" ref={keep} onClick={onKeep}>Keep my mana</button>
        <button className="btn small ghost danger" onClick={onPass}>{kind === "skip" ? "Skip and lose it" : "Pass and lose it"}</button>
      </div>
    </dialog>
  );
}
