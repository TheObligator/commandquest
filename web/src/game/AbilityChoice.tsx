// Which of a card's abilities to use (cast it or cycle it, an adventure, a land's other ability):
// a small popup by the card, like ManaChoice, instead of a window over the table. Clicking
// anywhere off it, or Esc, answers "none": nothing is used, and the click carries on as usual.
import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { SymText } from "./GainedMarks";
import { splitReminder } from "./abilityText";

const GAP = 10;

export function AbilityChoice({ title, options, anchorId, onPick, onCancel }: {
  title: string;
  options: string[];
  /** The card to show it by; in the middle of the table when it isn't there. */
  anchorId?: number;
  onPick: (index: number) => void;
  onCancel: () => void;
}) {
  const ref = useRef<HTMLDivElement>(null);
  const [pos, setPos] = useState<{ left: number; top: number; below: boolean } | null>(null);
  useLayoutEffect(() => {
    const place = () => {
      const box = ref.current?.getBoundingClientRect();
      const card = anchorId == null ? null : document.querySelector<HTMLElement>(`[data-card-ids~="${anchorId}"]`)?.getBoundingClientRect();
      if (!box) return;
      const vw = window.innerWidth;
      const vh = window.innerHeight;
      if (!card || card.width === 0) {
        setPos({ left: (vw - box.width) / 2, top: vh * 0.3, below: false });
        return;
      }
      // above the card, centred on it; below when there's no room
      const left = Math.max(GAP, Math.min(card.left + card.width / 2 - box.width / 2, vw - box.width - GAP));
      const below = card.top - GAP - box.height < GAP;
      const top = below ? Math.min(card.bottom + GAP, vh - box.height - GAP) : card.top - GAP - box.height;
      setPos({ left, top, below });
    };
    place();
    window.addEventListener("resize", place);
    return () => window.removeEventListener("resize", place);
  }, [anchorId, options]);
  // Off it: close (answer none). Capture, so it goes out before whatever the click does next.
  const cancel = useRef(onCancel);
  cancel.current = onCancel;
  useEffect(() => {
    const down = (e: PointerEvent) => {
      if (!ref.current?.contains(e.target as Node)) cancel.current();
    };
    const key = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.stopPropagation();
        cancel.current();
      }
    };
    document.addEventListener("pointerdown", down, true);
    document.addEventListener("keydown", key, true);
    return () => {
      document.removeEventListener("pointerdown", down, true);
      document.removeEventListener("keydown", key, true);
    };
  }, []);
  return (
    <div
      ref={ref}
      className={`mana-choice ability-choice${pos?.below ? " below" : ""}`}
      role="dialog"
      aria-label={title}
      style={pos ? { left: pos.left, top: pos.top } : { visibility: "hidden" }}
    >
      <p className="mana-choice-title">{title}</p>
      <div className="ability-choice-btns">
        {options.map((label, i) => {
          const { name, reminder } = splitReminder(label);
          return (
            <button key={i} className="ability-choice-btn" autoFocus={i === 0} title={label} onClick={() => onPick(i)}>
              <span><SymText text={name} /></span>
              {reminder && <small><SymText text={reminder} /></small>}
            </button>
          );
        })}
      </div>
    </div>
  );
}
