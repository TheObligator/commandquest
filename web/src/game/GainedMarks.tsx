// What a permanent gained in this game that isn't printed on it (equipment, anthems, "gains flying
// until end of turn"…), from the server's `gained`: keyword icons and a text overlay on the card,
// and a "Gained this game" list for the hover zoom and card details. Also other cards' rules on it
// (Pacifism, Moat), from `affected`: red lines over its text box and an "Affected by" list.
import { useState } from "react";
import { createPortal } from "react-dom";
import { Symbol } from "../components/ManaCost";
import { type Affect, affectText, type Gained, keywordIcon, keywordLabel } from "./gained";
import { topLayerHost } from "./TopLayer";

/** Keyword icons shown on a card before the rest become "+N". */
const MAX_ICONS = 6;

/** Text with {T}, {G} and so on as Scryfall's symbols. */
export function SymText({ text }: { text: string }) {
  return (
    <>
      {text.split(/(\{[^}]+\})/).filter(Boolean).map((part, i) =>
        /^\{[^}]+\}$/.test(part) ? <Symbol key={i} sym={part.slice(1, -1)} /> : part)}
    </>
  );
}

/** A small tooltip over (or under, near the top of the screen) the element at {@code at}. */
export function HoverTip({ at, children, className }: { at: DOMRect; children: React.ReactNode; className?: string }) {
  const below = at.top < 140;
  const left = Math.min(Math.max(at.left + at.width / 2, 140), innerWidth - 140);
  return createPortal(
    <div
      className={`gk-tip${className ? " " + className : ""}`}
      role="tooltip"
      style={{ left, top: below ? at.bottom + 8 : at.top - 8, transform: `translate(-50%, ${below ? "0" : "-100%"})` }}
    >
      {children}
    </div>,
    topLayerHost(),
  );
}

function KeywordTip({ g, own, at }: { g: Gained; own: boolean; at: DOMRect }) {
  const icon = keywordIcon(g.keyword, g.text);
  return (
    <HoverTip at={at} className={own ? "own" : undefined}>
      <strong>{icon && <i className={icon} />}<SymText text={g.text} /></strong>
      {g.reminder && <p><SymText text={g.reminder} /></p>}
      <small>{own ? "Its own ability, printed on the card." : `Gained${g.source ? ` from ${g.source}` : ""}. Not printed on the card.`}</small>
    </HoverTip>
  );
}

interface Mark {
  g: Gained;
  own: boolean;
  icon?: string;
}

interface Label extends Mark {
  name: string;
  detail: string;
}

/** Ward and Protection (see {@link keywordLabel}), written across the top of the card: its own, then gained ones. */
function keywordLabels(gained: Gained[] | undefined, own: Gained[] | undefined): Label[] {
  const out: Label[] = [];
  for (const [list, isOwn] of [[own, true], [gained, false]] as const) {
    for (const g of list ?? []) {
      const l = keywordLabel(g.keyword, g.text);
      if (l) out.push({ g, own: isOwn, icon: keywordIcon(g.keyword, g.text), ...l });
    }
  }
  return out;
}

/** Whether a keyword is written out as a label instead of an icon. */
const labelled = (g: Gained) => keywordLabel(g.keyword, g.text) !== undefined;

/**
 * The keyword marks down a card's right edge: everything it gained, then its own keywords in the
 * room left (all of them fit unless it has more than {@link MAX_ICONS}). On the battlefield its own
 * only show when the font has an icon for them (the rest are on the card); elsewhere they're the
 * ones that work from there (cycling, flashback…), as a word when there's no icon.
 */
function keywordMarks(gained: Gained[] | undefined, own: Gained[] | undefined, battlefield: boolean) {
  const g: Mark[] = (gained ?? []).filter((x) => x.keyword && !labelled(x)).map((x) => ({ g: x, own: false, icon: keywordIcon(x.keyword, x.text) }));
  const o: Mark[] = (own ?? [])
    .filter((x) => !labelled(x))
    .map((x) => ({ g: x, own: true, icon: keywordIcon(x.keyword, x.text) }))
    .filter((m) => !battlefield || m.icon);
  const all = g.length + o.length;
  if (all <= MAX_ICONS) return { shown: [...o, ...g], more: 0 };
  const keepGained = Math.min(g.length, MAX_ICONS - 1);
  const keepOwn = Math.max(0, MAX_ICONS - 1 - keepGained);
  return { shown: [...o.slice(0, keepOwn), ...g.slice(0, keepGained)], more: all - keepOwn - keepGained };
}

/**
 * How many rows the keyword marks take down a card's right edge (the marks and a "+N"), counting
 * each Ward / Protection label above them as two.
 */
export function keywordRows(card: { gained?: Gained[]; keywords?: Gained[]; zone?: string }): number {
  const { shown, more } = keywordMarks(card.gained, card.keywords, card.zone === "battlefield");
  return shown.length + (more ? 1 : 0) + 2 * keywordLabels(card.gained, card.keywords).length;
}

/**
 * On a card: its keywords down its right edge (its own with a white ring, gained ones amber), and
 * a gained ability's text over its text box.
 */
export function GainedMarks({ gained, own, affected, battlefield = true, textCovered }: {
  gained?: Gained[];
  own?: Gained[];
  /** Other cards' rules on it: red lines under the gained abilities. */
  affected?: Affect[];
  battlefield?: boolean;
  textCovered?: boolean;
}) {
  const [tip, setTip] = useState<{ g: Gained; own: boolean; at: DOMRect } | null>(null);
  const { shown, more } = keywordMarks(gained, own, battlefield);
  const labels = keywordLabels(gained, own);
  const abilities = textCovered ? [] : (gained ?? []).filter((g) => !g.keyword);
  const fx = affected ?? [];
  if (!shown.length && !labels.length && !abilities.length && !fx.length) return null;
  const hover = (m: Mark) => ({
    onPointerEnter: (e: React.PointerEvent<HTMLElement>) => setTip({ g: m.g, own: m.own, at: e.currentTarget.getBoundingClientRect() }),
    onPointerLeave: () => setTip(null),
  });
  const icons = shown.length > 0 && (
        <span className="gk-list">
          {shown.map((m) => {
            const label = `${m.g.text} (${m.own ? "printed" : "gained"})`;
            const cls = `gk${m.own ? " own" : ""}`;
            const plus = m.own ? "" : "+";
            return m.icon ? (
              <span key={(m.own ? "o:" : "g:") + m.g.text} className={cls} aria-label={label} {...hover(m)}><i className={m.icon} /></span>
            ) : (
              <span key={(m.own ? "o:" : "g:") + m.g.text} className={`${cls} text`} aria-label={label} {...hover(m)}>
                <span className="gk-full">{plus}{m.own ? m.g.keyword : m.g.text}</span><span className="gk-short">{plus}{m.g.text.slice(0, 2)}</span>
              </span>
            );
          })}
          {more > 0 && <span className="gk-more">+{more}</span>}
          {shown.length + more > 2 && <span className="gk-more gk-cmore">+{shown.length + more - 1}</span>}
        </span>
  );
  return (
    <>
      {labels.length > 0 ? (
        <span className={`kw-top n${Math.min(labels.length, 3)}`}>
          {labels.map((l) => (
            <span
              key={(l.own ? "o:" : "g:") + l.g.text}
              className={`kw-label${l.own ? " own" : ""}`}
              aria-label={`${l.g.text} (${l.own ? "printed" : "gained"})`}
              {...hover(l)}
            >
              {l.icon && <i className={l.icon} />}
              {!l.own && <b className="kw-plus">+</b>}
              <b>{l.name}</b> <SymText text={l.detail} />
            </span>
          ))}
          {icons}
        </span>
      ) : icons}
      {(abilities.length > 0 || fx.length > 0) && (
        <span className="ga-stack">
          {abilities.length > 0 && (
            <span className="ga-text" aria-label={`Gained: ${abilities.map((a) => a.text).join(" ")}`}>
              <span className="ga-line"><b>+</b> <SymText text={abilities[0].text} /></span>
              {abilities.length > 1 && <span className="ga-more">+{abilities.length - 1} more</span>}
              <span className="ga-count">+{abilities.length}</span>
            </span>
          )}
          {fx.length > 0 && <AffectedLines affected={fx} />}
        </span>
      )}
      {tip && <KeywordTip g={tip.g} own={tip.own} at={tip.at} />}
    </>
  );
}

/** Room for the source's name under a single effect's words, on a full-size card. */
const NAMED_MAX = 44;

/**
 * Other cards' rules on a card, over its text box: one line each, and the card it's from when
 * there's only one and it's short (the hover zoom always names them). A small card shows a ⊘ chip.
 */
function AffectedLines({ affected }: { affected: Affect[] }) {
  const lines = affected.map((a) => affectText(a.text));
  const named = affected.length === 1 && affected[0].source && lines[0].length <= NAMED_MAX ? affected[0].source : undefined;
  return (
    <span className="rx-text" aria-label={`Affected: ${affected.map((a, i) => `${lines[i]}${a.source ? ` (${a.source})` : ""}`).join("; ")}`}>
      <span className="rx-lines">
        {lines.map((l, i) => <span key={i} className="rx-line"><b>⊘</b> <SymText text={l} /></span>)}
      </span>
      {named && <small className="rx-src">{named}</small>}
      <span className="rx-count">⊘{affected.length > 1 ? affected.length : ""}</span>
    </span>
  );
}

/** Other cards' rules on it, one per line with the card it's from: under the hover zoom and in card details. */
export function AffectedList({ affected }: { affected?: Affect[] }) {
  if (!affected?.length) return null;
  return (
    <section className="gained-box affected-box" aria-label="Affected by">
      <header><b>Affected by</b><span>other cards' rules</span></header>
      <ul>
        {affected.map((a, i) => (
          <li key={i}>
            <span className="gl-text"><span className="gl-plus">⊘</span><SymText text={affectText(a.text)} />{a.rule && <span className="gl-rem">“<SymText text={a.rule} />”</span>}</span>
            {a.source && <span className="gl-src">from {a.source}</span>}
          </li>
        ))}
      </ul>
    </section>
  );
}

/** Everything gained, one per line with where it came from: under the hover zoom and in card details. */
export function GainedList({ gained, reminders }: { gained?: Gained[]; reminders?: boolean }) {
  if (!gained?.length) return null;
  return (
    <section className="gained-box" aria-label="Gained this game">
      <header><b>Gained this game</b><span>not printed on the card</span></header>
      <ul>
        {gained.map((g) => {
          const icon = keywordIcon(g.keyword, g.text);
          return (
            <li key={g.text}>
              <span className="gl-text">
                {icon ? <i className={icon} /> : <span className="gl-plus">+</span>}
                <SymText text={g.text} />
                {reminders && g.reminder && <span className="gl-rem"><SymText text={g.reminder} /></span>}
              </span>
              {g.source && <span className="gl-src">from {g.source}{g.mutate ? " (under it)" : ""}</span>}
            </li>
          );
        })}
      </ul>
    </section>
  );
}
