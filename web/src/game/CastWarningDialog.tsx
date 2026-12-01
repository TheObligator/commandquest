// Asks before you cast a spell a permanent will counter the moment it's cast (Chalice of the Void
// on its mana value, Lunar Force…). The server only warns when nothing gets around it and the spell
// can be countered. "Don't cast it" (also Esc) goes back to the game.
import { useEffect, useRef } from "react";
import { SymText } from "./GainedMarks";
import { useDialogDrag } from "./useDialogDrag";

export function CastWarningDialog({ message, onCast, onCancel }: { message: string; onCast: () => void; onCancel: () => void }) {
  const ref = useRef<HTMLDialogElement>(null);
  const cancel = useRef<HTMLButtonElement>(null);
  useDialogDrag(ref);
  useEffect(() => {
    if (!ref.current?.open) ref.current?.showModal();
    cancel.current?.focus();
  }, []);
  // "Chalice of the Void will counter Lightning Bolt as soon as you cast it. Chalice of the Void: Whenever…"
  const cut = message.indexOf(" as soon as you cast it.");
  const head = cut > 0 ? message.slice(0, cut) : message;
  const rule = cut > 0 ? message.slice(cut + " as soon as you cast it.".length).trim() : "";
  const colon = rule.indexOf(": ");
  return (
    <dialog ref={ref} className="counter-dialog cast-warning" aria-label="This spell will be countered" onCancel={(e) => (e.preventDefault(), onCancel())}>
      <h3>This spell will be countered</h3>
      <p className="cw-head">{head} as soon as you cast it.</p>
      {rule && (
        <blockquote className="cw-rule">
          {colon > 0 ? <><b>{rule.slice(0, colon)}</b><SymText text={rule.slice(colon + 1)} /></> : <SymText text={rule} />}
        </blockquote>
      )}
      <div className="cd-btns">
        <button className="btn small" ref={cancel} onClick={onCancel}>Don't cast it</button>
        <button className="btn small ghost danger" onClick={onCast}>Cast anyway</button>
      </div>
    </dialog>
  );
}
