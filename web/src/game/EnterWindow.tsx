// A yes/no question asked as a permanent enters the battlefield (Unleash, Riot, Devour, Clone's
// "enter as a copy"…), in a window that says which card is entering and what each answer does. Also
// other two-answer questions about a card (Fabricate, "pay to stop it", tap or untap, odds or evens),
// titled with the card's name, so the Decision panel is left for passing priority.
// Without it the question sat in the Decision panel, where you pass priority, and read like Forge's
// "Apply replacement effect of Rakdos Cackler?". No hotkey answers it: it often appears right after
// you pass, so a second press of the pass key mustn't pick for you.
// "You may" questions (optional triggers, effects asking) use it too: the card asking, what set it off,
// Yes / No, and "Always / never…" for the ability's always yes / always no setting.
import { useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { CardImg } from "../components/CardImg";
import { AbilityMark, AbilityPanel } from "./AbilityMenu";
import { cardImage, useCardData } from "./cards";
import { ChoiceWindow, type ChoiceFrom } from "./ChoiceWindow";
import { PressButton } from "./PressButton";
import type { Sent } from "./sending";
import { enterLabels, enterQuestion, enterTitle } from "./entering";
import type { LiveEntering, LivePrompt } from "./useLiveGame";
import type { CardView } from "./view";

export function EnterWindow(props: {
  prompt: LivePrompt & { entering: LiveEntering };
  card?: CardView;
  from?: ChoiceFrom;
  sent: Sent | null;
  onOk: () => void;
  onCancel: () => void;
  onHide: () => void;
}) {
  const e = props.prompt.entering;
  const card = props.card ?? props.prompt.card;
  useCardData([e.name]);
  const art = card && !card.hidden ? cardImage(card.name ?? e.name, "normal", card.art) : cardImage(e.name, "normal");
  const labels = enterLabels(props.prompt);
  const question = enterQuestion(props.prompt);
  const reminder = e.reminder && e.reminder !== question ? e.reminder : "";
  const [presets, setPresets] = useState<DOMRect | null>(null);
  const presetBtn = useRef<HTMLButtonElement>(null);
  const pop = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!presets) return;
    const close = (ev: Event) => {
      if (ev instanceof KeyboardEvent ? ev.key === "Escape" : !pop.current?.contains(ev.target as Node) && !presetBtn.current?.contains(ev.target as Node)) setPresets(null);
    };
    document.addEventListener("pointerdown", close, true);
    document.addEventListener("keydown", close, true);
    return () => {
      document.removeEventListener("pointerdown", close, true);
      document.removeEventListener("keydown", close, true);
    };
  }, [presets]);
  return (
    <ChoiceWindow
      compact
      className="enter-window"
      title={enterTitle(e)}
      source={card}
      from={props.from}
      onHide={props.onHide}
      buttons={
        <>
          {e.preset && (
            <button ref={presetBtn} className={`btn small ghost${presets ? " on" : ""}`} aria-expanded={!!presets} aria-haspopup="menu"
              onClick={() => setPresets((v) => (v ? null : presetBtn.current?.getBoundingClientRect() ?? null))}>
              Always / never… <AbilityMark abilityKey={e.preset.key} />
            </button>
          )}
          <button className="btn small ghost" onClick={props.onHide}>Look at the table</button>
          <PressButton what="cancel" sent={props.sent} className="btn small" disabled={!props.prompt.cancel.enabled} onClick={props.onCancel}>
            {labels.cancel}
          </PressButton>
          <PressButton what="ok" sent={props.sent} className="btn small" disabled={!props.prompt.ok.enabled} onClick={props.onOk}>
            {labels.ok}
          </PressButton>
        </>
      }
    >
      <div className="ew-row">
        {art && <CardImg className="ew-card" name={e.name} src={art} alt={e.name} />}
        <div className="ew-text">
          <h4>{e.title}</h4>
          <p className="ew-q">{question}</p>
          {reminder && <p className="ew-reminder">{reminder}</p>}
          {e.cause && <p className="ew-cause">Set off by <b>{e.cause.name}</b>.</p>}
        </div>
      </div>
      {e.preset && presets && createPortal(
        <div ref={pop} className="card-menu ew-preset-pop" role="menu" aria-label="Always / never"
          style={{ left: Math.max(8, Math.min(presets.left, window.innerWidth - 290)), bottom: window.innerHeight - presets.top + 6 }}>
          <div className="card-menu-title">{e.name}: this ability</div>
          <AbilityPanel ability={e.preset} card={e.name} />
        </div>,
        document.body,
      )}
    </ChoiceWindow>
  );
}
