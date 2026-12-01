// Shows every card in a public zone (graveyard, exile, command zone). Anyone can look at these.
// Face-down cards still appear, so everyone knows they're there, but only players allowed to
// look at one see its face.
import { useEffect, useMemo, useRef, useState } from "react";
import { useDialogDrag } from "./useDialogDrag";
import { closeOnBackdrop } from "../carddetails";
import { CardSkeletons, Waiting } from "../components/Spinner";
import { cached } from "../scryfall";
import { CardBadges, CardFace, faceDownNote, useCardData, usePreview, ExileCaption, previewFor } from "./cards";
import { isMarkClick, useMarks, useMarquee } from "./marks";
import { compileQuery } from "./scryquery";
import type { OpenMenu } from "./TableBoard";
import { DRAG_TYPE, setDrag, type DragData } from "./drag";
import type { CardView } from "./view";
import { pilesOf, sectioned } from "./piles";

export function ZoneViewer(props: {
  title: string;
  cards: CardView[];
  viewer: string;
  nameOf: (id: string) => string;
  onClose: () => void;
  /** Live games: click a card to use it (flashback, escape, commander…). */
  onCardClick?: (id: number) => void;
  playable?: Set<number>;
  /** Cards Forge's prompt lets you choose (click to choose), and the ones chosen so far. */
  selectable?: Set<number>;
  chosen?: Set<number>;
  onMenu?: OpenMenu;
  /** `cards` are already top first (a library listing); otherwise the last card is the top. */
  topFirst?: boolean;
  /** The cards are still on their way from the game server. */
  loading?: boolean;
  /** How many cards are coming, while they load. */
  expect?: number;
  /** Open it in a window over the table instead (closes this). */
  onPopOut?: () => void;
  /** Splits the cards into titled sections, in this order (the command zone: commander, emblems…). */
  sections?: { title: string; has: (c: CardView) => boolean }[];
  /** Identical cards that can stack into one pile with a ×N count, like tokens (emblems). */
  stacks?: (c: CardView) => boolean;
  /** A card that opens something of its own (a dungeon's map): its note on the card, and what a click does. */
  opens?: (c: CardView) => { label: string; badge?: string; open: () => void } | undefined;
}) {
  const ref = useRef<HTMLDialogElement>(null);
  useDialogDrag(ref);
  useEffect(() => {
    ref.current?.showModal();
  }, []);
  const all = props.topFirst ? props.cards : [...props.cards].reverse(); // top first
  const { onMouseDown, marquee } = useMarquee();
  const { query, setQuery, filter, cards } = useCardFilter(all);
  return (
    <dialog
      ref={ref}
      className="zone-viewer"
      onClose={props.onClose}
      onClick={(e) => closeOnBackdrop(e.nativeEvent, ref.current)}
    >
      <button className="dialog-close" aria-label="Close" onClick={() => ref.current?.close()}>×</button>
      {props.onPopOut && (
        <button className="btn small ghost zv-pop" onClick={() => { ref.current?.close(); props.onPopOut!(); }} title="Keep it open in a window over the table while you play">⧉ Pop out</button>
      )}
      <div className="dialog-head">
        <h3>{props.title} <span className="muted small">{props.loading ? <Waiting text="Getting the cards…" slow="Still getting the cards… the game server is slow right now." /> : <>{props.cards.length} card{props.cards.length === 1 ? "" : "s"}{props.sections ? "" : " · top first"}</>}</span></h3>
      </div>
      {props.cards.length > 1 && (
        <div className="zv-filter">
          <input
            type="search"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder='Find a card: a name, or Scryfall search like t:creature mv<=3 o:"draw a card"'
            aria-label="Filter these cards by name or Scryfall search"
            autoFocus={props.cards.length > 12}
          />
          <span className={`muted small${typeof filter === "function" ? "" : " zv-error"}`}>
            {typeof filter !== "function" ? filter.error : query.trim() ? `${cards.length} match${cards.length === 1 ? "" : "es"}` : "Shift-click or drag a box to select several"}
          </span>
        </div>
      )}
      {props.loading && !props.cards.length ? (
        <div className="zv-grid"><CardSkeletons n={Math.min(12, props.expect ?? 0)} /></div>
      ) : cards.length ? (
        <div onMouseDown={onMouseDown}>
          {marquee}
          {sectioned(cards, props.sections).map((sec) => (
            <section key={sec.title} className="zv-section">
              {sec.title && <h4 className="zv-sec-title">{sec.title}</h4>}
              <div className="zv-grid">
                {pilesOf(sec.cards, props.stacks).map((pile) => {
                  const c = pile[0];
                  const o = props.opens?.(c);
                  return (
                    <ZoneCard key={c.id} card={c} count={pile.length} viewer={props.viewer} nameOf={props.nameOf} onCardClick={props.onCardClick}
                      playable={props.playable} selectable={props.selectable} chosen={props.chosen} onMenu={props.onMenu}
                      opens={o && { ...o, open: () => (ref.current?.close(), o.open()) }} />
                  );
                })}
              </div>
            </section>
          ))}
        </div>
      ) : (
        <p className="muted">{query.trim() && props.cards.length ? "No cards match." : "Empty."}</p>
      )}
    </dialog>
  );
}

/** Filter cards by name, or with Scryfall's syntax (t:creature o:"draw a card" mv<=3), on their Scryfall data. */
export function useCardFilter(all: CardView[]) {
  const [query, setQuery] = useState("");
  const names = useMemo(() => [...new Set(all.flatMap((c) => (c.name ? [c.name] : [])))].sort(), [all]);
  useCardData(names);
  const filter = useMemo(() => compileQuery(query.trim()), [query]);
  const cards = typeof filter !== "function" || !query.trim()
    ? all
    : all.filter((c) => {
        if (!c.name) return false;
        try {
          return filter(cached({ name: c.name, quantity: 1, board: "main" }) ?? { name: c.name });
        } catch {
          return false;
        }
      });
  return { query, setQuery, filter, cards };
}

/**
 * One card in a zone list (the full-screen viewer, a zone window): click to use it, right-click for
 * its menu, Shift-click to select, hover to zoom. `drag`: your card, which can be dragged to another zone.
 */
export function ZoneCard(props: {
  card: CardView;
  viewer: string;
  nameOf: (id: string) => string;
  onCardClick?: (id: number) => void;
  playable?: Set<number>;
  selectable?: Set<number>;
  chosen?: Set<number>;
  onMenu?: OpenMenu;
  /** Your card, which can be dragged to another zone; with the other selected cards of `group` (this list). */
  drag?: { from: DragData["from"]; seat: string; group: number[] };
  /** Identical copies stacked under it (shown as a pile, ×N). */
  count?: number;
  /** It opens a window of its own on click (a dungeon's map, the Ring). */
  opens?: { label: string; badge?: string; open: () => void };
}) {
  const { card: c } = props;
  const setPreview = usePreview();
  const marks = useMarks();
  const note = faceDownNote(c, props.viewer, props.nameOf);
  return (
    <figure
      data-card-ids={c.id}
      className={[(props.count ?? 1) > 1 && "pile", props.opens && "opens", props.playable?.has(c.id) && "playable", props.selectable?.has(c.id) && "selectable", props.chosen?.has(c.id) && "chosen", marks.marked.has(c.id) && "marked"].filter(Boolean).join(" ") || undefined}
      draggable={!!props.drag}
      onDragStart={props.drag && ((e) => {
        // Several selected (Shift-click) and this one among them: drag them all.
        const ids = marks.marked.has(c.id) ? props.drag!.group.filter((id) => marks.marked.has(id)) : [c.id];
        const d: DragData = { from: props.drag!.from, seat: props.drag!.seat, ids, types: c.types };
        setDrag(d);
        e.dataTransfer.setData(DRAG_TYPE, JSON.stringify(d));
        e.dataTransfer.effectAllowed = "move";
        setPreview(null);
      })}
      onDragEnd={props.drag && (() => setDrag(null))}
      onMouseEnter={() => setPreview(previewFor(c, props.viewer, props.nameOf))}
      onMouseLeave={() => setPreview(null)}
      onContextMenu={props.onMenu ? (e) => props.onMenu!(e, { kind: "card", card: c, where: "zone" }) : undefined}
      onClick={(e) => {
        if (isMarkClick(e)) return marks.toggle([c.id]);
        if (props.opens && !props.playable?.has(c.id) && !props.selectable?.has(c.id) && !props.chosen?.has(c.id)) return props.opens.open();
        if (props.onCardClick && (props.playable?.has(c.id) || props.selectable?.has(c.id) || props.chosen?.has(c.id))) props.onCardClick(c.id);
      }}
    >
      <div className="zv-card">
        <CardFace card={c} knownFaceDown={c.faceDown && !c.hidden} />
        <CardBadges card={c} />
        {(props.count ?? 1) > 1 && <span className="pile-count" title={`${props.count} of these`}><small>×</small>{props.count}</span>}
        {props.opens?.badge && <span className="zv-here">{props.opens.badge}</span>}
        {props.opens && <span className="zv-open">{props.opens.label}</span>}
      </div>
      <figcaption>{c.hidden ? <em>Face-down card</em> : c.name}{note && <small>{note}</small>}<ExileCaption card={c} viewer={props.viewer} nameOf={props.nameOf} /></figcaption>
    </figure>
  );
}
