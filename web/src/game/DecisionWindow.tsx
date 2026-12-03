// Forge's questions, each in a window over the table (docs: every decision but the routine flow —
// priority, play or draw, mulligans, attackers and blockers, yes/no — gets one). They share a frame:
// the question, the card asking it, OK, and "Look at the table", which hides the window until the
// Decision panel's button brings it back. Esc hides too; it never answers.
//
// - ChooseWindow: pick options (modes, "choose an ability") as rows, or short ones (a color, a
//   player, a creature type) as tiles; a filter for long lists (name a card). Also Forge's reveals.
// - ModesWindow: a modal spell's modes all at once (ticked, or counted when a mode may repeat), with
//   spree / tiered / escalate costs and the total; also a spell's optional costs (kicker, buyback…).
// - TextWindow: type a number (with − and +) or some text.
// - NumberWindow: choose X or another number with ▲ ▼; for X in a mana cost, a Max (the most you can pay).
// - OrderWindow: put things in order (triggers, cards on top of your library), dragging or ▲ ▼.
// - ArrangeWindow: each card to the top or the bottom of your library.
// - DistributeWindow: divide an amount (damage, counters) among cards and players.
// - DamageWindow (DamageWindow.tsx): split an attacker's combat damage among its blockers.
// - SplitWindow, PickPileWindow (PilesWindow.tsx): Fact or Fiction's two piles.
//
// Each is a ChoiceWindow: floating over the dimmed table, naming whose card is asking.
import { DUNGEON_VENTURES, DungeonMap, pieceCard } from "./Designations";
import type { Designations } from "./view";
import { createContext, useContext, useMemo, useState } from "react";
import { CardImg } from "../components/CardImg";
import { FontSymbol, ManaCost } from "../components/ManaCost";
import { VoterDot, VoterList } from "./VoteWatch";
import { addMode, countOf, maxMode, picksOk, removeMode, sumMana, totalCost, used, type ModeRules } from "./modes";
import { cardImage, CardFace, previewFor, useCardData, usePreview, useTableCards } from "./cards";
import { ChoiceWindow } from "./ChoiceWindow";
import { DamageWindow } from "./DamageWindow";
import { fromOf, PickPileWindow, SplitWindow } from "./PilesWindow";
import type { AskOption, LiveAsk } from "./useLiveGame";
import type { CardView } from "./view";

export interface WindowProps {
  ask: LiveAsk;
  /** Answer with option indexes (or numbers, for distribute; text for a typed answer). */
  onAnswer: (choice: number[] | null, text?: string) => void;
  onHide: () => void;
  viewer: string;
  nameOf: (id: string) => string;
  colorOf: (id: string) => string;
  /** Dungeons you've completed this game (one entry each time), to mark when you choose another. */
  completed?: string[];
  /** Venturing on: the dungeon the question is about (its rooms, where you are), to ask on its map. */
  dungeon?: Designations["dungeon"];
}

/** The question's window props, for the frame's "whose card" chip. */
const Win = createContext<WindowProps | null>(null);

/** The window for this question, or null when it isn't asked in one. */
export function DecisionWindow(props: WindowProps) {
  return <Win.Provider value={props}><Which {...props} /></Win.Provider>;
}

function Which(props: WindowProps) {
  switch (props.ask.kind) {
    case "split":
      return <SplitWindow {...props} />;
    case "piles":
      return <PickPileWindow {...props} />;
    case "choose":
      if (props.ask.yesNo) return <YesNoWindow {...props} />;
      if (props.ask.dungeon !== undefined && props.dungeon && props.ask.options?.every((o) => o.room)) return <RoomWindow {...props} />;
      return <ChooseWindow {...props} />;
    case "info":
      return <ChooseWindow {...props} />;
    case "text":
      return <TextWindow {...props} />;
    case "number":
      return <NumberWindow {...props} />;
    case "order":
      return <OrderWindow {...props} />;
    case "arrange":
      return <ArrangeWindow {...props} />;
    case "distribute":
      return <DistributeWindow {...props} />;
    case "damage":
      return <DamageWindow {...props} />;
    case "modes":
      return <ModesWindow {...props} />;
    case "vote":
      return <VoteWindow {...props} />;
    default:
      return null;
  }
}

/** Is this question asked in a DecisionWindow? (A yes/no stays in the Decision panel unless it's about a card.) */
export function askInWindow(ask: LiveAsk | null | undefined): boolean {
  if (!ask || ask.mana || ask.abilities) return false;
  if (ask.yesNo) return !!ask.card && (ask.options?.length ?? 0) === 2;   // a yes/no about a card: a window showing it
  return ["choose", "info", "text", "number", "order", "arrange", "distribute", "damage", "split", "piles", "modes", "vote"].includes(ask.kind);
}

function Frame(props: {
  ask: LiveAsk;
  sub?: React.ReactNode;
  children: React.ReactNode;
  ok: { label: React.ReactNode; enabled: boolean; onClick: () => void };
  extra?: React.ReactNode;
  /** Cancel: backs out of casting the spell (modes, optional costs). */
  onCancel?: () => void;
  onHide: () => void;
  wide?: boolean;
  className?: string;
  /** Show the asking card's picture beside the question (for windows whose options aren't cards). */
  showCard?: boolean;
}) {
  const win = useContext(Win);
  const { ask } = props;
  const card = props.showCard && ask.card && !ask.card.hidden && ask.card.name ? ask.card : undefined;
  useCardData(card?.name ? [card.name] : []);
  const art = card ? cardImage(card.name!, "normal", card.art) : undefined;
  const [first, ...more] = (ask.title || ask.message || "Choose").split("\n");
  const body = ask.title ? ask.message : more.join("\n");
  return (
    <ChoiceWindow
      title={first}
      sub={(body.trim() && body.trim() !== first) || props.sub ? (
        <>
          {body.trim() && body.trim() !== first && <p className="dw-sub">{body}</p>}
          {props.sub && <p className="dw-sub">{props.sub}</p>}
        </>
      ) : undefined}
      source={ask.card}
      from={win ? fromOf(win) : undefined}
      onHide={props.onHide}
      wide={props.wide}
      className={`decision-window${props.className ? ` ${props.className}` : ""}`}
      buttons={
        <>
          {props.onCancel && <button className="btn small ghost" onClick={props.onCancel}>Cancel</button>}
          <button className="btn small ghost" onClick={props.onHide}>Look at the table</button>
          {props.extra}
          <button className="btn small" disabled={!props.ok.enabled} onClick={props.ok.onClick}>{props.ok.label}</button>
        </>
      }
    >
      {card ? (
        <div className="dw-with-card">
          {art ? <CardImg className="dw-side-card" name={card.name!} src={art} alt={card.name!} /> : <div className="dw-side-card" aria-hidden />}
          <div className="dw-body">{props.children}</div>
        </div>
      ) : (
        <div className="dw-body">{props.children}</div>
      )}
    </ChoiceWindow>
  );
}

/** An option's picture: its card's art, a player's colored initials, or a mana symbol's color. */
function OptionArt({ o, colorOf }: { o: AskOption; colorOf: (id: string) => string }) {
  useTableCards();
  const img = o.card && !o.card.hidden ? cardImage(o.card.name, "small", o.card.art) : undefined;
  if (img) return <CardImg tiny className="dw-art" name={o.label} src={img} alt="" />;
  if (o.playerId) return <span className="dw-ava" style={{ background: colorOf(o.playerId) }}>{initials(o.label)}</span>;
  if (o.mana) return <span className="dw-mana" aria-hidden><FontSymbol sym={o.mana} /></span>;
  return null;
}

const initials = (name: string) => name.split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w[0]!.toUpperCase()).join("") || "?";
const howMany = (min: number, max: number) => (min === max ? `${min}` : min ? `${min} to ${max}` : `up to ${max}`);

/** Options as tiles when they're all short words, players or colors; rows otherwise (modes, abilities). */
function tiled(options: AskOption[]) {
  if (options.length > 24 || options.some((o) => o.card)) return false;
  return options.every((o) => o.playerId || o.mana || o.label.length <= 18);
}

function ChooseWindow({ ask, onAnswer, onHide, viewer, nameOf, colorOf, completed }: WindowProps) {
  const options = ask.options ?? [];
  const info = ask.kind === "info";
  const [picked, setPicked] = useState<number[]>(() => (info ? [] : (ask.selected ?? []).filter((i) => i >= 0 && i < options.length).slice(0, ask.max)));
  const [query, setQuery] = useState("");
  const setPreview = usePreview();
  const tiles = tiled(options);
  const cardsOnly = info && options.length > 0 && options.every((o) => o.card);
  // Venturing into a dungeon: the dungeon cards themselves, marked when you've completed one.
  const dungeons = !info && options.length > 0 && options.every((o) => DUNGEON_VENTURES[o.label] !== undefined);
  const shown = useMemo(() => {
    const q = query.trim().toLowerCase();
    return options.map((o, i) => ({ o, i })).filter(({ o }) => !q || o.label.toLowerCase().includes(q));
  }, [options, query]);
  const toggle = (i: number) =>
    setPicked((p) => (p.includes(i) ? p.filter((x) => x !== i) : ask.max === 1 ? [i] : p.length < ask.max ? [...p, i] : p));
  // Creature types: the ones your cards have, most first (`count`), above the full list.
  const mine = useMemo(() => options.map((o, i) => ({ o, i })).filter(({ o }) => (o.count ?? 0) > 0).sort((a, b) => (b.o.count ?? 0) - (a.o.count ?? 0)).slice(0, 12), [options]);
  const enabled = info || (picked.length >= ask.min && picked.length <= ask.max);
  const answer = () => onAnswer(info ? [] : picked);
  const okLabel = info ? "OK" : dungeons && picked.length === 1 ? `Venture into ${options[picked[0]].label}` : picked.length === 0 && ask.min === 0 ? "Choose none" : "OK";
  const hover = (o: AskOption) => ({
    onMouseEnter: () => o.card && setPreview(previewFor(o.card, viewer, nameOf)),
    onMouseLeave: () => setPreview(null),
  });
  return (
    <Frame
      ask={ask}
      showCard={!options.some((o) => o.card)}
      wide={cardsOnly || dungeons || options.length > 8}
      sub={[ask.about, info ? undefined : ask.max > 1 ? `Choose ${howMany(ask.min, ask.max)} · ${picked.length} chosen` : ask.min === 0 ? "You may choose none." : undefined].filter(Boolean).join(" · ") || undefined}
      ok={{ label: okLabel, enabled, onClick: answer }}
      onHide={onHide}
    >
      {options.length > 12 && !cardsOnly && (
        <input className="dw-filter" type="search" autoFocus value={query} onChange={(e) => setQuery(e.target.value)} placeholder="Type to find one…" aria-label="Filter the choices" />
      )}
      {dungeons ? (
        <div className="dw-cards dw-dungeons" role="listbox">
          {options.map((o, i) => {
            const card = pieceCard(o.label, viewer);
            const done = (completed ?? []).filter((n) => n === o.label).length;
            const note = `${o.label}: done in ${DUNGEON_VENTURES[o.label]} ventures.${done ? ` You've completed it${done > 1 ? ` ${done} times` : ""} this game; you can venture into it again.` : ""}`;
            return (
              <figure
                key={i}
                role="option"
                aria-selected={picked.includes(i)}
                className={[picked.includes(i) && "on", done && "done"].filter(Boolean).join(" ") || undefined}
                onClick={() => toggle(i)}
                onDoubleClick={() => ask.max === 1 && ask.min <= 1 && onAnswer([i])}
                onMouseEnter={() => setPreview({ card, note })}
                onMouseLeave={() => setPreview(null)}
              >
                <div className="dw-card">
                  <CardFace card={card} />
                  {done > 0 && <span className="dw-done">✓ Completed{done > 1 ? ` ×${done}` : ""}</span>}
                </div>
                <figcaption>{o.label}<small>Done in {DUNGEON_VENTURES[o.label]} ventures</small></figcaption>
              </figure>
            );
          })}
        </div>
      ) : cardsOnly ? (
        <div className="dw-cards">
          {options.map((o, i) => (
            <figure key={i} {...hover(o)}>
              <div className="dw-card"><CardFace card={o.card as CardView} /></div>
              <figcaption>{o.label}</figcaption>
            </figure>
          ))}
        </div>
      ) : (
        <>
        {mine.length > 0 && !query.trim() && (
          <>
            <h4 className="dw-group">In your deck</h4>
            <ul className="dw-tiles" role="listbox" aria-label="In your deck">
              {mine.map(({ o, i }) => (
                <li key={i}>
                  <button type="button" role="option" aria-selected={picked.includes(i)} className={`dw-opt${picked.includes(i) ? " on" : ""}`}
                    onClick={() => toggle(i)} onDoubleClick={() => ask.max === 1 && ask.min <= 1 && onAnswer([i])}>
                    <span>{o.label}</span>
                    <small className="dw-count-n">{o.count} card{o.count === 1 ? "" : "s"}</small>
                  </button>
                </li>
              ))}
            </ul>
            <h4 className="dw-group">All</h4>
          </>
        )}
        <ul className={tiles ? "dw-tiles" : "dw-rows"} role="listbox" aria-multiselectable={ask.max > 1}>
          {shown.map(({ o, i }) => (
            <li key={i}>
              <button
                type="button"
                role="option"
                aria-selected={picked.includes(i)}
                className={`dw-opt${o.mana ? " dw-opt-mana" : ""}${picked.includes(i) ? " on" : ""}`}
                title={o.mana ? o.label : undefined}
                disabled={info}
                onClick={() => toggle(i)}
                // One choice: a double-click answers it.
                onDoubleClick={() => ask.max === 1 && ask.min <= 1 && onAnswer([i])}
                {...hover(o)}
              >
                <OptionArt o={o} colorOf={colorOf} />
                {/* Colors: just the mana symbol, its name on hover. */}
                {o.mana ? <span className="sr-only">{o.label}</span> : <span>{o.label}</span>}
              </button>
            </li>
          ))}
          {!shown.length && <li className="dw-sub">Nothing matches.</li>}
        </ul>
        </>
      )}
    </Frame>
  );
}

/**
 * A modal spell's modes, or a spell's optional costs (`optional`), in one window. Without `repeat` each
 * row is a checkbox; with it, a count with − and + and Max. A click adds one; at the limit, the mode you
 * picked earliest gives one up (modes.ts). Each mode's extra cost and the total are shown when there are any.
 */
/** A yes/no about a card ("Reveal it?"): the card beside the question, and its two answers. */
function YesNoWindow({ ask, onAnswer, onHide }: WindowProps) {
  const [yes, no] = ask.options ?? [];
  return (
    <Frame
      ask={ask}
      showCard
      className="yesno-window"
      ok={{ label: yes?.label ?? "Yes", enabled: true, onClick: () => onAnswer([0]) }}
      extra={<button className="btn small" onClick={() => onAnswer([1])}>{no?.label ?? "No"}</button>}
      onHide={onHide}
    >
      {null}
    </Frame>
  );
}

function ModesWindow({ ask, onAnswer, onHide }: WindowProps) {
  const options = ask.options ?? [];
  const rules: ModeRules = { min: ask.min, max: ask.max, repeat: !!ask.repeat, weighted: !!ask.weighted, weights: options.map((o) => o.weight ?? 1) };
  const [picks, setPicks] = useState<number[]>([]);
  const ok = picksOk(rules, picks);
  const total = totalCost(ask.base, options.map((o) => o.cost), picks, ask.escalate);
  const verb = ask.card?.zone === "battlefield" ? "Activate" : "Cast";
  const label = ask.optional
    ? picks.length === 0 ? `${verb} without ${options.length === 1 ? "it" : "them"}` : total ? <>{verb} for <ManaCost cost={total} font /></> : `${verb} with ${picks.length === 1 ? "it" : "them"}`
    : total && options.some((o) => o.cost) || ask.escalate ? <>{verb} for <ManaCost cost={total ?? ""} font /></> : "OK";
  const limit = rules.weighted ? `${used(rules, picks)} of ${rules.max} {P}` : ask.optional ? `${picks.length} chosen` : `${picks.length} of ${rules.max} chosen`;
  return (
    <Frame
      ask={ask}
      className="modes-window"
      sub={ask.optional ? undefined : limit}
      ok={{ label, enabled: ok, onClick: () => onAnswer(picks) }}
      onCancel={ask.cancel ? () => onAnswer(null) : undefined}
      onHide={onHide}
      showCard
      wide={!!ask.card && !ask.card.hidden}
    >
      <ul className="dw-rows" role="listbox" aria-multiselectable>
        {options.map((o, i) => {
          const n = countOf(picks, i);
          if (o.off) {
            return (
              <li key={i}>
                <div role="option" aria-selected={false} aria-disabled className="dw-opt dw-mode off" title={o.off}>
                  {rules.repeat ? (
                    <span className="dw-ctrl dw-count">
                      <button type="button" disabled>−</button><span className="dw-n">0</span><button type="button" disabled>+</button>
                      <button type="button" className="dw-word" disabled>Max</button>
                    </span>
                  ) : <span className="dw-box" aria-hidden />}
                  <span className="dw-label"><SymLabel text={o.label} /></span>
                  <span className="dw-why">{o.off}</span>
                  {o.cost && <ManaCost cost={o.cost} font />}
                </div>
              </li>
            );
          }
          return (
            <li key={i}>
              <div
                role="option"
                tabIndex={0}
                aria-selected={n > 0}
                className={`dw-opt dw-mode${n > 0 ? " on" : ""}`}
                onClick={() => setPicks((p) => addMode(rules, p, i))}
                onKeyDown={(e) => {
                  if (e.key === " " || e.key === "Enter") {
                    e.preventDefault();
                    setPicks((p) => addMode(rules, p, i));
                  }
                }}
              >
                {rules.repeat ? (
                  <span className="dw-ctrl dw-count" onClick={(e) => e.stopPropagation()}>
                    <button type="button" aria-label="One fewer" disabled={n === 0} onClick={() => setPicks((p) => removeMode(p, i))}>−</button>
                    <span className="dw-n">{n}</span>
                    <button type="button" aria-label="One more" onClick={() => setPicks((p) => addMode(rules, p, i, false))}>+</button>
                    <button type="button" className="dw-word" title="Choose this mode every time" onClick={() => setPicks(maxMode(rules, i))}>Max</button>
                  </span>
                ) : (
                  <span className="dw-box" aria-hidden>{n > 0 ? "✓" : ""}</span>
                )}
                <span className="dw-label">
                  <SymLabel text={o.label} />
                  {o.detail && <small className="dw-detail">{o.detail}</small>}
                </span>
                {rules.weighted && <span className="dw-paws" title={`${o.weight ?? 1} pawprint${(o.weight ?? 1) === 1 ? "" : "s"}`}>{"🐾".repeat(o.weight ?? 1)}</span>}
                {o.cost && <ManaCost cost={o.cost} font />}
              </div>
            </li>
          );
        })}
      </ul>
      {total && (ask.base || picks.length > 0) && (options.some((o) => o.cost) || ask.escalate) && (
        <div className="dw-total">
          {ask.base && <>Spell <ManaCost cost={ask.base} font /></>}
          {picks.some((i) => options[i].cost) && <> + {ask.optional ? "extra" : "modes"} <ManaCost cost={totalCost(undefined, options.map((o) => o.cost), picks) ?? ""} font /></>}
          {ask.escalate && picks.length > 1 && <> + escalate <ManaCost cost={sumMana(picks.slice(1).map(() => ask.escalate))} font /></>}
          <span className="dw-total-sum">= <ManaCost cost={total} font /></span>
        </div>
      )}
    </Frame>
  );
}

/**
 * Your vote: the choices with the votes each has so far (cards with their art), and everyone's votes in
 * turn order. One click picks, a double-click votes.
 */
function VoteWindow({ ask, onAnswer, onHide, viewer, nameOf, colorOf }: WindowProps) {
  const options = ask.options ?? [];
  const [picked, setPicked] = useState<number | null>(null);
  const setPreview = usePreview();
  const cards = options.some((o) => o.card);
  return (
    <Frame
      ask={ask}
      showCard={!cards}
      wide={cards || options.length > 4}
      className="vote-window"
      sub={ask.text}
      ok={{ label: picked === null ? "Vote" : `Vote ${options[picked].label}`, enabled: picked !== null, onClick: () => picked !== null && onAnswer([picked]) }}
      extra={ask.min === 0 ? <button className="btn small ghost" onClick={() => onAnswer([])}>Don't vote</button> : undefined}
      onHide={onHide}
    >
      <div className="vote-body">
        <ul className={cards ? "vote-options cards" : "vote-options"} role="listbox">
          {options.map((o, i) => (
            <li key={i}>
              <button
                type="button"
                role="option"
                aria-selected={picked === i}
                className={`dw-opt vote-opt${picked === i ? " on" : ""}`}
                onClick={() => setPicked(i)}
                onDoubleClick={() => onAnswer([i])}
                onMouseEnter={() => o.card && setPreview(previewFor(o.card, viewer, nameOf))}
                onMouseLeave={() => setPreview(null)}
              >
                {o.card && <div className="dw-card"><CardFace card={o.card} /></div>}
                {!o.card && <OptionArt o={o} colorOf={colorOf} />}
                <span className="vote-label"><SymLabel text={o.label} /></span>
                <span className="vote-dots">
                  {(o.votes ?? []).map((p, k) => <VoterDot key={k} id={p} nameOf={nameOf} colorOf={colorOf} />)}
                  {(o.votes ?? []).length > 0 && <b>{o.votes!.length}</b>}
                </span>
              </button>
            </li>
          ))}
        </ul>
        {ask.voters && (
          <aside className="vote-side">
            <h4 className="dw-group">Votes</h4>
            <VoterList voters={ask.voters} viewer={viewer} nameOf={nameOf} colorOf={colorOf} />
          </aside>
        )}
      </div>
    </Frame>
  );
}

/** Text with mana symbols in it ("{P}", "{W}") drawn as symbols. */
function SymLabel({ text }: { text: string }) {
  const parts = text.split(/(\{[^}]+\})/);
  return <>{parts.map((p, i) => (/^\{[^}]+\}$/.test(p) ? <FontSymbol key={i} sym={p.slice(1, -1)} /> : p))}</>;
}

/** Which room next: the dungeon's map, where you are, the rooms you can go to clickable. */
function RoomWindow({ ask, onAnswer, onHide, viewer, nameOf, colorOf, dungeon }: WindowProps) {
  const options = ask.options ?? [];
  const rooms = options.map((o) => o.room!);
  const [picked, setPicked] = useState<string | undefined>(undefined);
  const go = (room: string) => onAnswer([rooms.indexOf(room)]);
  const owner = ask.dungeonOwner ?? viewer;
  const who = owner === viewer ? "You are" : `${nameOf(owner)} is`;
  return (
    <Frame
      ask={ask}
      wide
      className="room-window"
      sub={`${dungeon!.name} · ${owner === viewer ? "You're" : `${nameOf(owner)} is`} in ${dungeon!.room ?? "the entrance"}. Choose the next room.`}
      ok={{ label: picked ? `Venture into ${picked}` : "Choose a room", enabled: !!picked, onClick: () => picked && go(picked) }}
      onHide={onHide}
    >
      <div className="rw-card"><CardFace card={pieceCard(dungeon!.name, owner)} /></div>
      <div className="rw-map" style={{ "--seat": colorOf(owner) } as React.CSSProperties}>
        <DungeonMap dungeon={dungeon!} who={who} choose={{ rooms, picked, onPick: setPicked, onGo: go }} />
      </div>
    </Frame>
  );
}

function TextWindow({ ask, onAnswer, onHide }: WindowProps) {
  const [text, setText] = useState(ask.initial ?? (ask.numeric ? "0" : ""));
  const n = Number(text);
  const step = (by: number) => setText(String(Math.max(0, (Number.isFinite(n) ? n : 0) + by)));
  const enabled = !ask.numeric || (text.trim() !== "" && Number.isFinite(n));
  return (
    <Frame ask={ask} showCard ok={{ label: "OK", enabled, onClick: () => onAnswer(null, text) }} onHide={onHide}>
      <form
        className="dw-text"
        onSubmit={(e) => {
          e.preventDefault();
          if (enabled) onAnswer(null, text);
        }}
      >
        {ask.numeric && <button type="button" className="dw-step" aria-label="Less" onClick={() => step(-1)}>−</button>}
        <input autoFocus inputMode={ask.numeric ? "numeric" : undefined} className={ask.numeric ? "num" : undefined} value={text} onChange={(e) => setText(e.target.value)} onFocus={(e) => e.currentTarget.select()} />
        {ask.numeric && <button type="button" className="dw-step" aria-label="More" onClick={() => step(1)}>+</button>}
      </form>
    </Frame>
  );
}

/** Biggest number the window offers to step to when Forge sets no real limit. */
const NO_LIMIT = 999_999;

function NumberWindow({ ask, onAnswer, onHide }: WindowProps) {
  const min = ask.min;
  const max = Math.min(ask.max, NO_LIMIT);
  const xs = ask.cost ? ask.xShards ?? 0 : 0;
  const most = xs > 0 && ask.most !== undefined && ask.most >= min ? Math.min(ask.most, max) : undefined;
  const cantPayRest = xs > 0 && ask.most !== undefined && ask.most < min;
  const [text, setText] = useState(String(min));
  const n = /^\d+$/.test(text.trim()) ? Number(text.trim()) : NaN;
  const valid = Number.isInteger(n) && n >= min && n <= max;
  const clamp = (v: number) => Math.max(min, Math.min(max, v));
  const set = (v: number) => setText(String(clamp(v)));
  const step = (by: number) => set((Number.isFinite(n) ? n : min) + by);
  const answer = () => valid && onAnswer([n]);
  const over = valid && most !== undefined && n > most;
  const verb = ask.card?.zone === "battlefield" ? "Activate" : "Cast";
  const label = xs > 0 ? (valid ? `${verb} with X = ${n}` : verb) : "OK";
  return (
    <Frame
      ask={ask}
      showCard
      ok={{ label, enabled: valid, onClick: answer }}
      extra={ask.cancel ? <button className="btn small ghost" onClick={() => onAnswer([])}>Cancel</button> : undefined}
      onHide={onHide}
    >
      <form
        className="dw-number"
        onSubmit={(e) => {
          e.preventDefault();
          answer();
        }}
      >
        <div className="dw-stepper">
          <input
            autoFocus
            inputMode="numeric"
            aria-label="Amount"
            className={over || (!valid && text.trim() !== "") ? "over" : undefined}
            value={text}
            onChange={(e) => setText(e.target.value.replace(/[^\d]/g, ""))}
            onFocus={(e) => e.currentTarget.select()}
            onKeyDown={(e) => {
              const by = e.shiftKey ? 5 : 1;
              if (e.key === "ArrowUp") step(by);
              else if (e.key === "ArrowDown") step(-by);
              else if ((e.key === "m" || e.key === "M") && most !== undefined) set(most);
              else return;
              e.preventDefault();
            }}
            onWheel={(e) => {
              if (e.deltaY) step(e.deltaY < 0 ? 1 : -1);
            }}
          />
          <div className="dw-arrows">
            <button type="button" aria-label="More" disabled={valid && n >= max} onClick={() => step(1)}>▲</button>
            <button type="button" aria-label="Less" disabled={valid && n <= min} onClick={() => step(-1)}>▼</button>
          </div>
        </div>
        <div className="dw-quick">
          <button type="button" onClick={() => set(min)}>{min}</button>
          <button type="button" onClick={() => step(-5)}>−5</button>
          <button type="button" onClick={() => step(5)}>+5</button>
          {most !== undefined && (
            <button type="button" className="max" title="All the mana you can make (M)" onClick={() => set(most)}>Max · {most}</button>
          )}
        </div>
        {xs > 0 && valid && <PaysLine cost={ask.cost!} xs={xs} n={n} spare={most !== undefined && !over ? (most - n) * xs : undefined} />}
        {cantPayRest ? (
          <p className="dw-warn">You can't pay the rest of this cost right now, even with X = {min}.</p>
        ) : over ? (
          <p className="dw-warn">You can make enough for X = {most}; X = {n} needs more. You'd have to find more mana while paying.</p>
        ) : most !== undefined ? (
          <p className="dw-note">
            Max = all the mana you can make: your untapped sources{ask.floating ? <> + <b>{ask.floating}</b> floating</> : null}, after the rest of the cost.
          </p>
        ) : !valid && text.trim() !== "" ? (
          <p className="dw-warn">Choose {max >= NO_LIMIT ? `${min} or more` : `from ${min} to ${max}`}.</p>
        ) : null}
      </form>
    </Frame>
  );
}

/** What X = n makes the mana cost: "Pays {6}{R}", generic and X added up. */
function PaysLine({ cost, xs, n, spare }: { cost: string; xs: number; n: number; spare?: number }) {
  const syms = [...cost.matchAll(/\{([^}]+)\}/g)].map((m) => m[1]);
  const generic = syms.filter((s) => /^\d+$/.test(s)).reduce((a, s) => a + Number(s), 0) + xs * n;
  const rest = syms.filter((s) => s !== "X" && !/^\d+$/.test(s));
  return (
    <div className="dw-pays">
      Pays
      <span className="mana">
        {(generic > 0 || rest.length === 0) && (generic <= 20 ? <FontSymbol sym={String(generic)} /> : <span className="dw-bignum">{generic}</span>)}
        {rest.map((s, i) => <FontSymbol key={i} sym={s} />)}
      </span>
      {spare !== undefined && spare > 0 && <span>· {spare} mana to spare</span>}
    </div>
  );
}

/** A row for an option you move about: its art, its name and (hovered) its card. */
function OptionRow({ o, colorOf, viewer, nameOf, children, ...rest }: { o: AskOption; colorOf: (id: string) => string; viewer: string; nameOf: (id: string) => string; children?: React.ReactNode } & React.LiHTMLAttributes<HTMLLIElement>) {
  const setPreview = usePreview();
  return (
    <li {...rest} onMouseEnter={() => o.card && setPreview(previewFor(o.card, viewer, nameOf))} onMouseLeave={() => setPreview(null)}>
      <OptionArt o={o} colorOf={colorOf} />
      <span className="dw-label">{o.label}</span>
      <span className="dw-ctrl">{children}</span>
    </li>
  );
}

function OrderWindow({ ask, onAnswer, onHide, colorOf, viewer, nameOf }: WindowProps) {
  const all = ask.options ?? [];
  const [order, setOrder] = useState<number[]>(() => all.map((_, i) => i));
  const [out, setOut] = useState<number[]>(() => (ask.max < all.length ? all.map((_, i) => i).slice(ask.max) : []));
  const [dragging, setDragging] = useState<number | null>(null);
  const kept = order.filter((i) => !out.includes(i));
  const enabled = kept.length >= ask.min && kept.length <= ask.max;
  const canLeaveOut = ask.min < all.length;
  const moveTo = (i: number, to: number) =>
    setOrder((o) => {
      const n = o.filter((x) => x !== i);
      n.splice(Math.max(0, Math.min(n.length, to)), 0, i);
      return n;
    });
  return (
    <Frame
      ask={ask}
      sub={`${ask.top ? `First: ${ask.top}. ` : ""}Drag to reorder, or use ▲ ▼${canLeaveOut ? `; keep ${howMany(ask.min, ask.max)}` : ""}.`}
      ok={{ label: "OK", enabled, onClick: () => onAnswer(kept) }}
      onHide={onHide}
    >
      <ol className="dw-list">
        {order.map((i, pos) => (
          <OptionRow
            key={i}
            o={all[i]}
            colorOf={colorOf}
            viewer={viewer}
            nameOf={nameOf}
            className={[out.includes(i) && "out", dragging === i && "dragging"].filter(Boolean).join(" ") || undefined}
            draggable
            onDragStart={(e) => {
              setDragging(i);
              e.dataTransfer.effectAllowed = "move";
              e.dataTransfer.setData("text/plain", String(i));
            }}
            onDragEnd={() => setDragging(null)}
            onDragOver={(e) => {
              if (dragging === null || dragging === i) return;
              e.preventDefault();
              moveTo(dragging, pos);
            }}
          >
            <span className="dw-grip" aria-hidden>⋮⋮</span>
            <button type="button" aria-label="Move up" disabled={pos === 0} onClick={() => moveTo(i, pos - 1)}>▲</button>
            <button type="button" aria-label="Move down" disabled={pos === order.length - 1} onClick={() => moveTo(i, pos + 1)}>▼</button>
            {canLeaveOut && (
              <button type="button" aria-pressed={!out.includes(i)} title={out.includes(i) ? "Keep it" : "Leave it out"} onClick={() => setOut((o) => (o.includes(i) ? o.filter((x) => x !== i) : [...o, i]))}>
                {out.includes(i) ? "+" : "−"}
              </button>
            )}
          </OptionRow>
        ))}
      </ol>
    </Frame>
  );
}

function ArrangeWindow({ ask, onAnswer, onHide, colorOf, viewer, nameOf }: WindowProps) {
  const all = ask.options ?? [];
  const [top, setTop] = useState<number[]>(() => (ask.toTop !== false ? all.map((_, i) => i) : []));
  const [bottom, setBottom] = useState<number[]>(() => (ask.toTop !== false ? [] : all.map((_, i) => i)));
  const move = (list: number[], set: (v: number[]) => void, pos: number, by: number) => {
    const to = pos + by;
    if (to < 0 || to >= list.length) return;
    const n = [...list];
    [n[pos], n[to]] = [n[to], n[pos]];
    set(n);
  };
  const flip = (i: number, toBottom: boolean) => {
    if (toBottom) {
      setTop((t) => t.filter((x) => x !== i));
      setBottom((b) => [...b, i]);
    } else {
      setBottom((b) => b.filter((x) => x !== i));
      setTop((t) => [...t, i]);
    }
  };
  const rows = (list: number[], set: (v: number[]) => void, onBottom: boolean) =>
    list.length ? (
      list.map((i, pos) => (
        <OptionRow key={i} o={all[i]} colorOf={colorOf} viewer={viewer} nameOf={nameOf}>
          {list.length > 1 && (
            <>
              <button type="button" aria-label="Move up" disabled={pos === 0} onClick={() => move(list, set, pos, -1)}>▲</button>
              <button type="button" aria-label="Move down" disabled={pos === list.length - 1} onClick={() => move(list, set, pos, 1)}>▼</button>
            </>
          )}
          {(onBottom ? ask.toTop !== false : ask.toBottom !== false) && (
            <button type="button" className="dw-word" onClick={() => flip(i, !onBottom)}>{onBottom ? "Top" : "Bottom"}</button>
          )}
        </OptionRow>
      ))
    ) : (
      <li className="dw-sub">None</li>
    );
  return (
    <Frame ask={ask} ok={{ label: "OK", enabled: true, onClick: () => onAnswer([...top, -1, ...bottom]) }} onHide={onHide}>
      <p className="dw-sub">Top of your library (first = top)</p>
      <ol className="dw-list">{rows(top, setTop, false)}</ol>
      {(ask.toBottom !== false || bottom.length > 0) && (
        <>
          <p className="dw-sub">Bottom of your library (last = bottom)</p>
          <ol className="dw-list">{rows(bottom, setBottom, true)}</ol>
        </>
      )}
    </Frame>
  );
}

function DistributeWindow({ ask, onAnswer, onHide, colorOf, viewer, nameOf }: WindowProps) {
  const all = ask.options ?? [];
  const total = ask.amount ?? 0;
  const low = ask.atLeastOne ? 1 : 0;
  const [n, setN] = useState<number[]>(() => {
    const start = all.map(() => low);
    if (start.length) start[0] += Math.max(0, total - low * all.length);
    return start;
  });
  const sum = n.reduce((a, b) => a + b, 0);
  const enabled = sum === total && n.every((x) => x >= low);
  const set = (i: number, by: number) =>
    setN((v) => v.map((x, j) => (j === i ? Math.max(low, Math.min(all[i].max ?? total, x + by)) : x)));
  const left = total - sum;
  return (
    <Frame
      ask={ask}
      showCard
      sub={`${left === 0 ? "All assigned" : left > 0 ? `${left} left to assign` : `${-left} too many`}${ask.atLeastOne ? " · at least 1 each" : ""}`}
      ok={{ label: "OK", enabled, onClick: () => onAnswer(n) }}
      onHide={onHide}
    >
      <ul className="dw-list">
        {all.map((o, i) => (
          <OptionRow key={i} o={o} colorOf={colorOf} viewer={viewer} nameOf={nameOf}>
            <button type="button" aria-label="Less" disabled={n[i] <= low} onClick={() => set(i, -1)}>−</button>
            <b className="dw-n">{n[i]}</b>
            <button type="button" aria-label="More" disabled={sum >= total || (o.max !== undefined && n[i] >= o.max)} onClick={() => set(i, 1)}>+</button>
          </OptionRow>
        ))}
      </ul>
    </Frame>
  );
}
