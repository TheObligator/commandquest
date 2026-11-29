// What a permanent gained in this game that isn't printed on it (equipment, anthems, "gains flying
// until end of turn"…), from the server's `gained`: keyword icons and a text overlay on the card,
// and a "Gained this game" list for the hover zoom and card details.
import { useState } from "react";
import { createPortal } from "react-dom";
import { Symbol } from "../components/ManaCost";
import { type Gained, keywordIcon } from "./gained";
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

/**
 * The keyword marks down a card's right edge: everything it gained, then its own keywords in the
 * room left (all of them fit unless it has more than {@link MAX_ICONS}). On the battlefield its own
 * only show when the font has an icon for them (the rest are on the card); elsewhere they're the
 * ones that work from there (cycling, flashback…), as a word when there's no icon.
 */
function keywordMarks(gained: Gained[] | undefined, own: Gained[] | undefined, battlefield: boolean) {
  const g: Mark[] = (gained ?? []).filter((x) => x.keyword).map((x) => ({ g: x, own: false, icon: keywordIcon(x.keyword, x.text) }));
  const o: Mark[] = (own ?? [])
    .map((x) => ({ g: x, own: true, icon: keywordIcon(x.keyword, x.text) }))
    .filter((m) => !battlefield || m.icon);
  const all = g.length + o.length;
  if (all <= MAX_ICONS) return { shown: [...o, ...g], more: 0 };
  const keepGained = Math.min(g.length, MAX_ICONS - 1);
  const keepOwn = Math.max(0, MAX_ICONS - 1 - keepGained);
  return { shown: [...o.slice(0, keepOwn), ...g.slice(0, keepGained)], more: all - keepOwn - keepGained };
}

/** How many rows the keyword marks take down a card's right edge (the marks and a "+N"). */
export function keywordRows(card: { gained?: Gained[]; keywords?: Gained[]; zone?: string }): number {
  const { shown, more } = keywordMarks(card.gained, card.keywords, card.zone === "battlefield");
  return shown.length + (more ? 1 : 0);
}

/**
 * On a card: its keywords down its right edge (its own with a white ring, gained ones amber), and
 * a gained ability's text over its text box.
 */
export function GainedMarks({ gained, own, battlefield = true, textCovered }: {
  gained?: Gained[];
  own?: Gained[];
  battlefield?: boolean;
  textCovered?: boolean;
}) {
  const [tip, setTip] = useState<{ g: Gained; own: boolean; at: DOMRect } | null>(null);
  const { shown, more } = keywordMarks(gained, own, battlefield);
  const abilities = (gained ?? []).filter((g) => !g.keyword);
  if (!shown.length && !abilities.length) return null;
  const hover = (m: Mark) => ({
    onPointerEnter: (e: React.PointerEvent<HTMLElement>) => setTip({ g: m.g, own: m.own, at: e.currentTarget.getBoundingClientRect() }),
    onPointerLeave: () => setTip(null),
  });
  return (
    <>
      {shown.length > 0 && (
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
      )}
      {abilities.length > 0 && !textCovered && (
        <span className="ga-text" aria-label={`Gained: ${abilities.map((a) => a.text).join(" ")}`}>
          <span className="ga-line"><b>+</b> <SymText text={abilities[0].text} /></span>
          {abilities.length > 1 && <span className="ga-more">+{abilities.length - 1} more</span>}
          <span className="ga-count">+{abilities.length}</span>
        </span>
      )}
      {tip && <KeywordTip g={tip.g} own={tip.own} at={tip.at} />}
    </>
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
              {g.source && <span className="gl-src">from {g.source}</span>}
            </li>
          );
        })}
      </ul>
    </section>
  );
}
