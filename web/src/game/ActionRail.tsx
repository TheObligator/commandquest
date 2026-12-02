// Left side of the table: the decision the game wants from you and
// quick auto-pass skips. (The log is under the phase strip, on the right.)
import { useEffect, useRef, useState, type ReactNode } from "react";
import type { HotkeyAction } from "./hotkeys";
import { Kbd, useHotkeys } from "./useHotkeys";
import { previewFor, usePreview, type Preview } from "./cards";
import { logParts } from "./logText";
import type { AutoPassMode } from "./phases";
import { stepLabel } from "./sim";
import type { SimGame } from "./useSimGame";
import { commanderTax, type CardView } from "./view";

export const AUTO_PASS: { mode: AutoPassMode; label: string; key: HotkeyAction; title: string }[] = [
  { mode: "END_OF_TURN", label: "End of turn", key: "autoEndOfTurn", title: "Skip the rest of this turn. Your stops apply again next turn." },
  { mode: "BEFORE_MY_TURN", label: "Before my turn", key: "autoBeforeMyTurn", title: "Skip until the end step of the player right before you." },
  { mode: "UNTIL_MY_TURN", label: "Until my turn", key: "autoUntilMyTurn", title: "Skip everything until your next turn starts, including the end step before it. Your stops apply again on your turn." },
  { mode: "UNTIL_MY_TURN_ALL", label: "My turn, ignore stack", key: "autoUntilMyTurnAll", title: "Like Until my turn, but keeps passing when opponents cast spells or use abilities (MTGO's F6). Blockers and choices only you can make still ask you." },
  { mode: "ACTION_OR_END_STEP", label: "Action / end step", key: "autoActionOrEnd", title: "Skip until someone casts something, or this turn's end step." },
];

export function ActionRail(props: {
  sim: SimGame;
  nameOf: (id: string) => string;
  colorOf: (id: string) => string;
  bottomIds: number[];
  preview: Preview | null;
  onError: (msg: string) => void;
}) {
  const { sim } = props;
  return (
    <aside className="action-rail">

      {/* At the bottom, by your hand: the decision, then the skips. */}
      <Decision {...props} />
      {sim.phase === "playing" && (
        <section className="ar-autopass">
          <header>
            <h3>Auto-pass</h3>
            <span className="ar-sub">skip ahead</span>
          </header>
          {AUTO_PASS.map((a) => (
            <button
              key={a.mode}
              className={`ar-skip${sim.autoPass?.mode === a.mode ? " on" : ""}`}
              aria-pressed={sim.autoPass?.mode === a.mode}
              title={a.title + (sim.autoPass?.mode === a.mode ? " Click again to cancel." : "")}
              onClick={() => sim.setAutoPass(a.mode)}
            >
              {a.label}
              <Kbd action={a.key} />
            </button>
          ))}
        </section>
      )}
    </aside>
  );
}

function Decision({ sim, nameOf, bottomIds, onError }: Parameters<typeof ActionRail>[0]) {
  const v = sim.view;
  const me = v.players[0];
  let title: string;
  let text: React.ReactNode;
  let actions: { label: string; key: HotkeyAction; primary?: boolean; disabled?: boolean; run: () => void }[] = [];

  if (sim.phase === "mulligan") {
    const keep = 7 - sim.mulligans;
    title = "Opening hand";
    text = sim.mulligans ? `Keep and put ${sim.mulligans} card${sim.mulligans > 1 ? "s" : ""} on the bottom, or mulligan again?` : "Keep this 7-card hand, or mulligan?";
    actions = [
      { label: `Keep ${keep}`, key: "ok", primary: true, run: sim.keep },
      { label: "Mulligan", key: "cancel", disabled: keep <= 1, run: sim.mulligan },
    ];
  } else if (sim.phase === "bottom") {
    title = "Bottom of library";
    text = `Choose ${sim.mulligans} card${sim.mulligans > 1 ? "s" : ""} in your hand to put on the bottom (${bottomIds.length}/${sim.mulligans}).`;
    actions = [{ label: "Confirm", key: "ok", primary: true, disabled: bottomIds.length !== sim.mulligans, run: () => sim.confirmBottom(bottomIds) }];
  } else if (!sim.priority) {
    title = "Waiting";
    text = "Other players are deciding…";
  } else if (v.stack.length) {
    const top = v.stack[v.stack.length - 1];
    title = "Respond?";
    text = (
      <>
        <strong>{top.name}</strong> ({top.controller === v.viewer ? "yours" : nameOf(top.controller)}) is on top of the stack. Cast an instant to respond, or let it resolve.
      </>
    );
    actions = [{ label: "Let it resolve", key: "ok", primary: true, run: sim.pass }];
  } else {
    const mine = v.active === v.viewer;
    title = `${mine ? "Your" : nameOf(v.active) + "'s"} turn · ${stepLabel(v.step)}`;
    const attackers = v.players.flatMap((p) => p.battlefield).filter((c) => c.attacking === v.viewer);
    text = attackers.length ? (
      <>
        <strong>{nameOf(v.active)}</strong> is attacking you with {attackers.length} creature{attackers.length > 1 ? "s" : ""}.
      </>
    ) : mine && (v.step === "MAIN1" || v.step === "MAIN2") ? (
      sim.canPlayLand ? "Drag a card from your hand onto your board (or double-click it) to play it." : "Cast spells from your hand, or move on."
    ) : (
      "You have priority."
    );
    actions = [{ label: "Pass priority", key: "ok", primary: true, run: sim.pass }];
    const commander = me.command[0];
    if (commander && mine && (v.step === "MAIN1" || v.step === "MAIN2")) {
      actions.push({
        label: `Cast ${commander.name?.split(",")[0]} (+${commanderTax(me)})`,
        key: "castCommander",
        run: () => {
          const err = sim.castCommander();
          if (err) onError(err);
        },
      });
    }
  }

  // Your hotkeys for the buttons shown.
  const byKey = (k: HotkeyAction) => () => {
    const a = actions.find((x) => x.key === k);
    if (!a || a.disabled) return false;
    a.run();
  };
  useHotkeys({ ok: byKey("ok"), cancel: byKey("cancel"), castCommander: byKey("castCommander") });

  return (
    <section className={`ar-decision${sim.priority || sim.phase !== "playing" ? " live" : ""}`}>
      <div className="ar-ribbon">Decision</div>
      <h3>{title}</h3>
      <p>{text}</p>
      <div className="ar-actions">
        {actions.map((a) => (
          <button key={a.label} className={`ar-btn${a.primary ? " primary" : ""}`} disabled={a.disabled} onClick={a.run}>
            {a.label}
            <Kbd action={a.key} />
          </button>
        ))}
      </div>
    </section>
  );
}

/**
 * The game log, newest at the bottom. Cards it names ("Forgotten Cave (1138)") show as their name,
 * and hovering one shows the card, for spells, lands and the sources of triggered abilities alike.
 */
export function Log({ lines, cardOf, viewer = "", nameOf = (id) => id, chat }: {
  lines: string[];
  /** The card with this id, if you can see it (or have seen it). */
  cardOf?: (id: number) => CardView | undefined;
  viewer?: string;
  nameOf?: (id: string) => string;
  /** A table's game: the table's chat, as a tab beside the log (`unread`: its badge while the log shows). */
  chat?: { panel: ReactNode; unread: number };
}) {
  const ref = useRef<HTMLOListElement>(null);
  const setPreview = usePreview();
  const [tab, setTab] = useState<"log" | "chat">(() => {
    try {
      return localStorage.getItem(LOG_TAB_KEY) === "chat" ? "chat" : "log";
    } catch {
      return "log";
    }
  });
  const pick = (t: "log" | "chat") => {
    setTab(t);
    try {
      localStorage.setItem(LOG_TAB_KEY, t);
    } catch {
      // private window: the log shows next time
    }
  };
  const showChat = !!chat && tab === "chat";
  useEffect(() => {
    if (!showChat) ref.current?.scrollTo({ top: ref.current.scrollHeight });
  }, [lines.length, showChat]);
  return (
    <section className={`ar-log${showChat ? " chat-open" : ""}`}>
      <header>
        {chat ? (
          <div className="log-tabs" role="tablist">
            <button type="button" role="tab" aria-selected={!showChat} className={showChat ? undefined : "on"} onClick={() => pick("log")}>Log</button>
            <button type="button" role="tab" aria-selected={showChat} className={showChat ? "on" : undefined} onClick={() => pick("chat")}>
              Chat{!showChat && chat.unread > 0 && <span className="log-badge">{chat.unread > 9 ? "9+" : chat.unread}</span>}
            </button>
          </div>
        ) : (
          <h3>Log</h3>
        )}
      </header>
      {showChat ? chat!.panel : (
      <ol ref={ref}>
        {lines.slice(-60).map((l, i) => (
          <li key={i}>
            {cardOf
              ? logParts(l, (id) => cardOf(id)?.name).map((part, k) => typeof part === "string" ? part : (
                <span
                  key={k}
                  className="log-card"
                  onMouseEnter={() => {
                    const c = cardOf(part.id);
                    if (c) setPreview(previewFor(c, viewer, nameOf));
                  }}
                  onMouseLeave={() => setPreview(null)}
                >
                  {part.name}
                </span>
              ))
              : l}
          </li>
        ))}
      </ol>
      )}
    </section>
  );
}

const LOG_TAB_KEY = "cq.log.tab";
