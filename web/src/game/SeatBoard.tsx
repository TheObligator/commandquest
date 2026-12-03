// One player's area: header (life, poison, commander damage), the battlefield in up to three rows, and
// along the bottom-left their zones as card tiles: library (a card back), top of graveyard, top of
// exile and the commander, each labelled with its count, plus how many cards they hold.
//
// The battlefield rows (creatures, other permanents, lands) share the board's height, and each is a
// grid of cells (one card or pile per cell, so nothing overlaps). Only rows with cards show, plus one
// empty row to play into, so a new board is one row and a board of lands two. Cards shrink to fit
// so a board never scrolls until they'd get unreadably small. You can drag your own cards to any cell
// of your board (only your view changes); other players' boards are laid out as they come.
import { useLayoutEffect, useRef, useState } from "react";
import { ManaCost } from "../components/ManaCost";
import { CardBack, CardBadges, CardFace, CostOverlay, ghostHint, previewFor, usePreview } from "./cards";
import type { AttackHover, CombatDragMode } from "./AttackArrows";
import { DesignationChips, type PieceWindowKind } from "./Designations";
import { idsOf, isMarkClick, useMarks, useMarquee } from "./marks";
import type { OpenMenu } from "./TableBoard";
import { arrange, boardCards, dropRow, isPermanentCard, moveCards, moveGroup, shownRows, usedCols, type Arrangement, type CardView, type Pile, type PlayerView, type Row } from "./view";

export type ZoneName = "graveyard" | "exile" | "command" | "library";
/** Zones that open in a window of their own. */
export type PopZone = "graveyard" | "exile" | "library";

export { DRAG_TYPE, getDrag, setDrag, type DragData } from "./drag";
import { DRAG_TYPE, getDrag, setDrag, stackDragImage, type DragData } from "./drag";
import { type MoveCards, type MoveTo, useZoneDrop } from "./zoneDrop";

const MIN_CW = 24;
const ROW_GAP = 6;
const CARD_GAP = 5;
/** Free cells kept at the end of each row, to drop cards into. */
const SPARE = 1;
/** A tapped card lies sideways at full size, so its cell is a card height (1.4 widths) wide. */
const TAP_EXTRA = 0.4;
const tappedCount = (row: Pile[]) => row.filter((p) => p.cards[0].tapped).length;
/**
 * How much of a tucked card (an aura, equipment, a card exiled with it) shows above the one on top
 * of it, in card heights: its name bar, like the deck builder's stacked view (15% of the width).
 */
const PEEK = 0.15 * (488 / 680);
/** The most cards tucked under any one permanent in a row: the row grows that many peeks taller. */
const tuckDepth = (row: Pile[]) => Math.max(0, ...row.map((p) => p.cards[0].tucked?.length ?? 0));
/** A row's height in card heights. */
const rowHeight = (row: Pile[]) => 1 + PEEK * tuckDepth(row);

/**
 * Picks the card width that fits every shown row in the box: each row gets an equal share of the
 * height and room for its rightmost card plus a spare cell. In `line` mode (short seats) the rows
 * sit side by side, one line each.
 */
function fitWidth(rows: Pile[][], w: number, h: number, max: number, line = false): number {
  const cols = rows.map((r) => usedCols(r) + SPARE);
  // Row widths in card widths: tapped cards take a wider cell.
  const units = rows.map((r, i) => cols[i] + TAP_EXTRA * tappedCount(r));
  let cw: number;
  if (line) {
    const total = cols.reduce((a, b) => a + b, 0);
    const totalUnits = units.reduce((a, b) => a + b, 0);
    cw = Math.min(h / 1.4 / Math.max(...rows.map(rowHeight)), (w - CARD_GAP * total - 16 * 2) / totalUnits);
  } else {
    // Rows share the height by how tall they are: a row with cards tucked under others is taller.
    cw = (h - ROW_GAP * (rows.length - 1)) / rows.reduce((a, r) => a + rowHeight(r), 0) / 1.4;
    cols.forEach((n, i) => (cw = Math.min(cw, (w - CARD_GAP * (n - 1)) / units[i])));
  }
  return Math.max(MIN_CW, Math.min(max, Math.floor(cw)));
}

/** Things on a board that take their own clicks: cards and controls. */
const BOARD_CONTROLS = "[data-card-ids], button, a, input, select, textarea";

export function SeatBoard(props: {
  player: PlayerView;
  viewer: string;
  active: boolean;
  /** Biggest card width on this board, in px. */
  maxCard: number;
  arrangement: Arrangement;
  onArrange: (a: Arrangement) => void;
  nameOf: (id: string) => string;
  colorOf: (id: string) => string;
  /** Watching, not playing: the bottom board isn't "you". */
  spectating?: boolean;
  onOpenZone: (owner: string, zone: ZoneName) => void;
  /** Open a zone in its own window over the table (graveyard, exile, the top of the library when you can see it). */
  onPopOut?: (owner: string, zone: PopZone) => void;
  /** Free play: move your cards to one of your zones (dragging them between zones). */
  onMoveCards?: MoveCards;
  onPlayFromHand?: (cardId: number) => void;
  /** Shift+drag from hand: put it onto the battlefield without casting it. */
  onPutFromHand?: (cardId: number) => void;
  onTap?: (cardId: number) => void;
  /** While you pay a cost: use one mana of this color from your pool. */
  onPayPool?: (color: string) => void;
  /** Which colors in the pool can pay it; all of them when missing. */
  payPool?: string[];
  /** Open a player's dungeon map or Ring window (from their header chips). */
  onOpenPiece?: (owner: string, kind: PieceWindowKind) => void;
  /** Show a player's emblems. */
  onEmblems?: (owner: string) => void;
  /** Cast one of your commanders (partners are two cards). */
  onCastCommander?: (id: number) => void;
  onFocus?: () => void;
  focused?: boolean;
  /** The cards tucked under each permanent on the table (`tuckedUnder`), by the permanent's id. */
  tucked: Map<number, CardView[]>;
  /** Short seat: battlefield groups side by side instead of three rows. */
  line?: boolean;
  /** Live games: a click on any card goes to the game (Forge decides what it does). */
  onCardClick?: (cardId: number) => void;
  /** Live games: click a player's name to pick them (targets). */
  onPlayerClick?: (playerId: string) => void;
  /** Forge's prompt lets you choose this player (a target). */
  targetable?: boolean;
  /** Choosing players on the table: a click anywhere on the board that isn't a card or a control picks this player. */
  pickable?: boolean;
  /** Picked, waiting for you to confirm. */
  picked?: boolean;
  /** Cards chosen so far for the current prompt. */
  chosen?: Set<number>;
  /** What each chosen card is targeted as ("artifact", "enchantment"), by card id. */
  targetRoles?: Map<number, string[]>;
  /** Cards that can be picked right now. */
  selectable?: Set<number>;
  /** Your cards you can use right now. */
  playable?: Set<number>;
  onMenu?: OpenMenu;
  /** While you declare attackers (or blockers): your creatures that can attack (block), and pressing
   *  one starts dragging an arrow. Blocking: `targets` are the attackers you can block. */
  attack?: { mode: CombatDragMode; candidates: Set<number>; targets?: Set<number>; begin: (e: React.PointerEvent, ids: number[]) => void; dragging: boolean; hover: AttackHover | null };
}) {
  const { player: p, viewer, nameOf, colorOf } = props;
  const isMe = p.id === viewer;
  const setPreview = usePreview();
  const hover = (c: CardView) => ({
    onMouseEnter: () => setPreview(previewFor(c, viewer, nameOf)),
    onMouseLeave: () => setPreview(null),
  });

  const cmdDmg = Object.entries(p.commanderDamage).filter(([, n]) => n > 0);
  const top = (cards: CardView[]) => cards[cards.length - 1];

  return (
    <section
      className={`seat-board${props.active ? " active" : ""}${isMe ? " mine" : ""}${props.focused ? " focused" : ""}${p.lost ? " out" : ""}${props.pickable ? " sb-pickable" : ""}${props.picked ? " sb-picked" : ""}${attackClass(props.attack, p.id, isMe, p.lost)}`}
      data-pick-hint={props.pickable ? (props.picked ? "✓ Target" : `Click to target ${isMe ? "yourself" : p.name}`) : undefined}
      onClick={props.pickable ? (e) => {
        if ((e.target as Element).closest(BOARD_CONTROLS)) return; // a card or a button does its own thing
        props.onPlayerClick?.(p.id);
      } : undefined}
      style={{ "--seat": p.color } as React.CSSProperties}
      data-seat={p.id}
      aria-label={isMe && !props.spectating ? "Your board" : `${p.name}'s board`}
      onDoubleClick={(e) => {
        // Double-click empty board space to enlarge it (or go back); cards and controls keep their own clicks.
        if (!props.onFocus || (e.target as Element).closest(BOARD_CONTROLS)) return;
        window.getSelection()?.removeAllRanges();
        props.onFocus();
      }}
    >
      <header className="sb-head">
        {props.onPlayerClick ? (
          <button className={`sb-name sb-pick${props.targetable ? " sb-target" : ""}`} data-player-id={p.id} onClick={() => props.onPlayerClick?.(p.id)} title={`Choose ${isMe ? "yourself" : p.name}`}>
            {isMe && !props.spectating ? `${p.name} (you)` : p.name}
          </button>
        ) : (
          <span className="sb-name" data-player-id={p.id}>{isMe && !props.spectating ? `${p.name} (you)` : p.name}</span>
        )}
        {p.lost && (
          <span className="sb-out" title="Out of the game: lost or conceded">Out</span>
        )}
        <span className="sb-life" title="Life">{p.life}</span>
        {p.poison > 0 && <span className="sb-poison" title="Poison counters">☠ {p.poison}</span>}
        {Object.entries(p.counters ?? {}).map(([kind, n]) => (
          <span key={kind} className={`sb-pcounter pc-${kind.toLowerCase()}`} title={counterHint(kind, n, isMe ? "your" : "their")}>
            {PLAYER_COUNTER_ICON[kind.toLowerCase()] ?? "●"} {n} <small>{kind.toLowerCase()}</small>
          </span>
        ))}
        {props.onOpenPiece && props.onEmblems && <DesignationChips p={p} viewer={viewer} onOpen={props.onOpenPiece} onEmblems={props.onEmblems} />}
        {Object.entries(p.mana ?? {}).filter(([, n]) => n > 0).length > 0 && (
          <span className="sb-pool" title="Mana pool: floating mana, gone at the end of the step">
            {Object.entries(p.mana ?? {}).filter(([, n]) => n > 0).map(([x, n]) => (
              props.onPayPool && (!props.payPool || props.payPool.includes(x)) ? (
                <button key={x} className="sb-mana" onClick={() => props.onPayPool!(x)} title={`Pay with one {${x}} from your pool`}>
                  <ManaCost cost={`{${x}}`} font />{n}
                </button>
              ) : (
                <span key={x} className="sb-mana"><ManaCost cost={`{${x}}`} font />{n}</span>
              )
            ))}
          </span>
        )}
        {p.commanderDamageFrom
          ? p.commanderDamageFrom.map((c) => {
              const lethal = !!c.hit && c.damage < 21 && c.damage + c.hit >= 21;
              const whose = c.owner === p.id ? (isMe ? "your own" : "their own") : `${nameOf(c.owner)}'s`;
              const hitNote = c.hit
                ? ` Its next attack: ${c.hit}${c.double ? " (double strike)" : ""}${c.onField ? "" : ", from its own power: anthems, counters and equipment count once it's on the battlefield"}.${lethal ? " That's lethal." : ""}`
                : "";
              return (
                <span
                  key={c.card}
                  className={`sb-cmd${lethal ? " danger lethal" : cmdLevel(c.damage)}`}
                  style={{ "--from": colorOf(c.owner) } as React.CSSProperties}
                  title={`${isMe ? "You've" : `${p.name} has`} taken ${c.damage} combat damage from ${c.name} (${whose} commander). 21 from one commander loses the game: ${Math.max(0, 21 - c.damage)} more.${hitNote}`}
                >
                  ♛ <small>{shortName(c.name)}</small> {c.damage}<small>/21</small>
                  {lethal && <small className="sb-hit">+{c.hit}</small>}
                </span>
              );
            })
          : cmdDmg.map(([from, n]) => (
              <span key={from} className={`sb-cmd${cmdLevel(n)}`} style={{ "--from": colorOf(from) } as React.CSSProperties} title={`${n} commander damage from ${nameOf(from)}'s commander (21 loses)`}>
                ♛ {n}<small>/21</small>
              </span>
            ))}
        <span className="sb-spacer" />
        {props.onFocus && (
          <button className="sb-focus" onClick={props.onFocus} title={props.focused ? "Back to the table (Esc, or double-click the board)" : "Enlarge this board (or double-click it)"} aria-pressed={props.focused}>
            {props.focused ? "✕" : "⤢"}
          </button>
        )}
      </header>

      <div className="sb-body">
        <Battlefield {...props} hover={hover} isMe={isMe} />
        <div className="sb-zones">
          <span className="sb-hand" title={`${p.handCount} card${p.handCount === 1 ? "" : "s"} in hand`}>
            <i className="mini-card" aria-hidden />
            {p.handCount}
          </span>
          <ZoneTile tileKey={`${p.id}:library`} label="Lib" count={p.libraryCount} back={p.libraryCount > 0} card={p.libraryTop} hover={hover}
            hint={p.libraryTop ? `Library: ${p.libraryCount} cards. You can see the top one.` : `Library: ${p.libraryCount} cards`}
            onPopOut={p.libraryTop && props.onPopOut ? () => props.onPopOut!(p.id, "library") : undefined}
            drop={isMe ? { to: "library", seat: p.id, onMove: props.onMoveCards } : undefined}
            onMenu={props.onMenu && ((e) => props.onMenu!(e, { kind: "zone", owner: p.id, zone: "library" }))} />
          <ZoneTile tileKey={`${p.id}:graveyard`} label="GY" count={p.graveyard.length} card={top(p.graveyard)} hover={hover}
            onClick={() => props.onOpenZone(p.id, "graveyard")} title="See the graveyard" glow={p.graveyard.some((c) => props.selectable?.has(c.id))}
            onPopOut={props.onPopOut && p.graveyard.length ? () => props.onPopOut!(p.id, "graveyard") : undefined}
            drop={isMe ? { to: "graveyard", seat: p.id, onMove: props.onMoveCards } : undefined}
            onMenu={props.onMenu && ((e) => props.onMenu!(e, { kind: "zone", owner: p.id, zone: "graveyard" }))} />
          <ZoneTile tileKey={`${p.id}:exile`} label="Exile" count={p.exile.length} card={top(p.exile)} hover={hover}
            onClick={() => props.onOpenZone(p.id, "exile")} title="See exiled cards" glow={p.exile.some((c) => props.selectable?.has(c.id))}
            onPopOut={props.onPopOut && p.exile.length ? () => props.onPopOut!(p.id, "exile") : undefined}
            drop={isMe ? { to: "exile", seat: p.id, onMove: props.onMoveCards } : undefined}
            onMenu={props.onMenu && ((e) => props.onMenu!(e, { kind: "zone", owner: p.id, zone: "exile" }))} />
          <CommandTile
            count={p.command.length}
            onOpen={() => props.onOpenZone(p.id, "command")}
            onMenu={props.onMenu}
            playable={props.playable}
            cards={p.command.some((c) => c.commander) ? p.command.filter((c) => c.commander) : p.command.slice(-1)}
            tax={p.commanderCasts ? 2 * p.commanderCasts : 0}
            hover={hover}
            onCast={isMe ? props.onCastCommander : undefined}
          />
        </div>
      </div>
    </section>
  );
}

/** The command zone: your commander, or both partners side by side, with their mana cost. */
function CommandTile(props: {
  cards: CardView[];
  /** Everything in the command zone (commanders, emblems, dungeon, the Monarch…). */
  count: number;
  /** See the whole command zone. */
  onOpen: () => void;
  tax: number;
  hover: (c: CardView) => { onMouseEnter: () => void; onMouseLeave: () => void };
  onCast?: (id: number) => void;
  onMenu?: OpenMenu;
  playable?: Set<number>;
}) {
  const { cards, tax, hover } = props;
  // Your commander is cast from the tile; the label opens the zone. Others' tiles open it anywhere.
  const onCast = props.onCast;
  return (
    <div className="zone-tile" title={`Command zone${tax ? ` · commander tax +${tax}` : ""}`} onClick={onCast ? undefined : props.onOpen} style={onCast ? undefined : { cursor: "pointer" }}>
      <button type="button" className="zt-label zt-open" onClick={(e) => (e.stopPropagation(), props.onOpen())} title="See everything in the command zone">
        Cmd
        <b>{props.count}</b>
        {tax > 0 && <b className="zt-extra">+{tax}</b>}
        <i aria-hidden>⌄</i>
      </button>
      <div className="zt-cards">
        {cards.length ? (
          cards.map((card) => {
            const Tag = onCast ? "button" : "div";
            return (
              <Tag
                key={card.id}
                className={`zt-card${props.playable?.has(card.id) ? " playable" : ""}`}
                data-card-ids={card.id}
                onClick={onCast ? () => onCast(card.id) : undefined}
                onContextMenu={props.onMenu && ((e: React.MouseEvent) => props.onMenu!(e, { kind: "card", card, where: "command" }))}
                aria-label={onCast ? `Cast ${card.name ?? "your commander"}` : card.name}
                {...hover(card)}
              >
                <CardFace card={card} knownFaceDown={card.faceDown && !card.hidden} />
                <CardBadges card={card} />
                {card.commander && <CostOverlay card={card} />}
              </Tag>
            );
          })
        ) : (
          <div className="zt-card"><div className="zt-empty">In play</div></div>
        )}
      </div>
    </div>
  );
}

function ZoneTile(props: {
  label: string;
  count?: number;
  /** Shown after the label, e.g. commander tax. */
  extra?: string;
  card?: CardView;
  back?: boolean;
  empty?: string;
  hover?: (c: CardView) => { onMouseEnter: () => void; onMouseLeave: () => void };
  onClick?: () => void;
  title?: string;
  hint?: string;
  onMenu?: (e: React.MouseEvent) => void;
  /** Forge's prompt can choose cards in this pile. */
  glow?: boolean;
  /** Open this zone in a window of its own (⧉). */
  onPopOut?: () => void;
  /** Your zone: cards dragged here move into it. */
  drop?: { to: MoveTo; seat: string; onMove?: MoveCards };
  /** "owner:zone", for a popped-out window to open next to it. */
  tileKey?: string;
}) {
  const { card } = props;
  const Tag = props.onClick ? "button" : "div";
  const { over, dropProps } = useZoneDrop(props.drop?.to ?? "graveyard", props.drop?.seat ?? "", props.drop?.onMove);
  return (
    <div className={`zt-wrap${over ? " drop" : ""}`} data-zone-tile={props.tileKey} {...dropProps}>
      <Tag className="zone-tile" onClick={props.onClick} onContextMenu={props.onMenu} {...(card && props.hover ? { "aria-label": props.title ?? props.hint } : { title: props.title ?? props.hint })} {...(card && props.hover ? props.hover(card) : {})}>
        <span className="zt-label">
          {props.label}
          {props.count !== undefined && <b>{props.count}</b>}
          {props.extra && <b className="zt-extra">{props.extra}</b>}
          {props.onClick && props.label !== "Cmd" && <i aria-hidden>⌄</i>}
        </span>
        <div className={`zt-card${props.glow ? " selectable" : ""}`} data-card-ids={card?.id}>
          {card ? (
            <>
              <CardFace card={card} knownFaceDown={card.faceDown && !card.hidden} />
              <CardBadges card={card} />
            </>
          ) : props.back ? (
            <CardBack label="Library" />
          ) : (
            <div className="zt-empty">{props.empty ?? ""}</div>
          )}
        </div>
      </Tag>
      {props.onPopOut && (
        <button className="zt-pop" onClick={props.onPopOut} title={`Pop out: keep ${props.label === "Lib" ? "the top of this library" : "it"} open in a window over the table`} aria-label={`Pop out ${props.label}`}>⧉</button>
      )}
    </div>
  );
}

function Battlefield(props: Parameters<typeof SeatBoard>[0] & { isMe: boolean; hover: (c: CardView) => object }) {
  const { player: p, arrangement, isMe, nameOf } = props;
  const ref = useRef<HTMLDivElement>(null);
  const [box, setBox] = useState({ w: 600, h: 300 });
  const [dropAt, setDropAt] = useState<{ row: Row; col: number } | null>(null);
  const marks = useMarks();
  const { onMouseDown, marquee } = useMarquee();

  useLayoutEffect(() => {
    const el = ref.current;
    if (!el) return;
    const ro = new ResizeObserver(([e]) => setBox({ w: e.contentRect.width, h: e.contentRect.height }));
    ro.observe(el);
    return () => ro.disconnect();
  }, []);

  // Size the cards for what's on the board, then center it in the columns that fit across: every
  // row has the same columns, so lands line up under creatures. (Side-by-side rows aren't centered.)
  // Auras, equipment and cards exiled with a permanent sit tucked under it, not in cells of their own.
  const board = boardCards(p.battlefield, props.tucked);
  const packed = arrange(board, arrangement);
  const shown = shownRows(packed);
  const cw = fitWidth(shown.map((r) => packed[r]), box.w, box.h, props.maxCard, props.line);
  // Leave room for the widest tapped cells so the row holding them still fits across.
  const tapRoom = Math.max(0, ...shown.map((r) => tappedCount(packed[r]))) * TAP_EXTRA * cw;
  const width = props.line ? 0 : Math.max(1, Math.floor((box.w - 8 + CARD_GAP - tapRoom) / (cw + CARD_GAP)));
  const rows = props.line ? packed : arrange(board, arrangement, width);
  /** Each column's width in a row: a card width, or a card height under a tapped card. */
  const colWidths = (piles: Pile[], cols: number) => {
    const tapped = new Set(piles.filter((x) => x.cards[0].tapped).map((x) => x.col));
    return Array.from({ length: cols }, (_, i) => (tapped.has(i) ? cw * (1 + TAP_EXTRA) : cw));
  };
  // Only your own board takes drops: you can't rearrange other players' cards.
  const fromZone = (d: DragData) => d.from !== "hand" && d.from !== "battlefield";
  const accepts = (d: DragData | null) =>
    // Cards from your hand are played one at a time, so a group from the hand isn't taken.
    !!d && isMe && (d.from === "hand" ? d.ids.length === 1 : d.seat === p.id && (!fromZone(d) || (!!props.onMoveCards && isPermanentCard(d))));
  /** The cell under the pointer in a row's grid. */
  const cellAt = (e: React.DragEvent, el: HTMLElement, r: Row) => {
    let x = e.clientX - el.getBoundingClientRect().left - 4 + CARD_GAP / 2;
    const piles = rows[r];
    const widths = colWidths(piles, usedCols(piles));
    for (let i = 0; i < widths.length; i++) {
      if (x < widths[i] + CARD_GAP) return i;
      x -= widths[i] + CARD_GAP;
    }
    return widths.length + Math.max(0, Math.floor(x / (cw + CARD_GAP)));
  };

  /** Where a drag off this battlefield (one pile, or the selected cards together) puts everything. */
  const groupMove = (d: DragData, row: Row, col: number) => {
    const grab = d.grab ?? d.ids[0];
    const fromRows = new Set(rows.flatMap((piles, r) => (piles.some((x) => x.cards.some((c) => d.ids.includes(c.id))) ? [r] : [])));
    // All in one row, dropped on the empty row: they go to their own row if that's empty too.
    if (fromRows.size === 1) row = dropRow(row, rows, board.find((c) => c.id === grab));
    return moveGroup(board, arrangement, d.ids, grab, row, col, width, shown);
  };

  // While dragging your cards around your board: where each would end up (the cards moved, and any
  // card in their way), shown as see-through copies, with the cards faded where they are now.
  const drag = dropAt ? getDrag() : null;
  const previewing = !!drag && drag.from === "battlefield" && drag.seat === p.id && accepts(drag);
  const ghosts: { pile: Pile; bumped: boolean }[][] = [[], [], []];
  const leaving = new Set<number>();
  if (previewing && dropAt) {
    const before = new Map<number, string>();
    rows.forEach((piles, r) => piles.forEach((x) => x.cards.forEach((c) => before.set(c.id, `${r}:${x.col}`))));
    arrange(board, groupMove(drag, dropAt.row, dropAt.col), width).forEach((piles, r) => {
      for (const x of piles) {
        if (before.get(x.cards[0].id) === `${r}:${x.col}`) continue;
        ghosts[r].push({ pile: x, bumped: !x.cards.some((c) => drag.ids.includes(c.id)) });
        x.cards.forEach((c) => leaving.add(c.id));
      }
    });
  }

  const onDrop = (e: React.DragEvent, row: Row) => {
    const d = getDrag();
    const col = cellAt(e, e.currentTarget as HTMLElement, row);
    setDropAt(null);
    if (!accepts(d) || !d) return;
    e.preventDefault();
    if (d.from === "battlefield") return props.onArrange(groupMove(d, row, col));
    // Dropped on the empty row: a card whose own row is empty too goes there (a land to the lands row).
    const card = d.from === "hand" || fromZone(d) ? { types: d.types } : board.find((c) => c.id === d.ids[0]);
    row = dropRow(row, rows, card);
    // A card from hand lands in the cell you dropped it on once it's in play.
    props.onArrange(moveCards(board, arrangement, d.ids, row, col, width));
    // From a zone window (graveyard, exile, library): put it onto the battlefield by hand.
    if (fromZone(d)) return props.onMoveCards?.(d.ids, "battlefield");
    if (d.from !== "hand") return;
    // Shift held when you drop: put a permanent card in without casting it.
    if (e.shiftKey && props.onPutFromHand && isPermanentCard(d)) props.onPutFromHand(d.ids[0]);
    else props.onPlayFromHand?.(d.ids[0]);
  };

  return (
    <div
      ref={ref}
      className={`battlefield${props.line ? " line" : ""}${cw <= MIN_CW ? " cramped" : ""}`}
      style={{ "--cw": `${cw}px`, "--peek": PEEK } as React.CSSProperties}
      onContextMenu={props.onMenu && ((e) => props.onMenu!(e, { kind: "board", owner: p.id }))}
      onMouseDown={onMouseDown}
    >
      {marquee}
      {shown.map((r) => {
        const piles = rows[r];
        const cols = Math.max(width, usedCols(piles) + SPARE);
        const widths = colWidths(piles, cols);
        return (
          <div
            key={r}
            className={`bf-row${piles.length ? "" : " empty"}${(previewing ? ghosts[r].some((g) => !g.bumped) : dropAt?.row === r) ? " drop" : ""}`}
            style={{ gridTemplateColumns: widths.map((w) => `${w}px`).join(" "), flexGrow: props.line ? cols + TAP_EXTRA * tappedCount(piles) : rowHeight(piles), "--depth": tuckDepth(piles) } as React.CSSProperties}
            onDragOver={(e) => {
              if (!accepts(getDrag())) return;
              e.preventDefault();
              const col = cellAt(e, e.currentTarget, r as Row);
              if (dropAt?.row !== r || dropAt.col !== col) setDropAt({ row: r as Row, col });
            }}
            onDragLeave={(e) => {
              if (!e.currentTarget.contains(e.relatedTarget as Node)) setDropAt(null);
            }}
            onDrop={(e) => onDrop(e, r as Row)}
          >
            {previewing
              ? ghosts[r].map(({ pile: g, bumped }) => (
                  <div key={`ghost-${g.key}`} className={["slot", "bf-preview", g.cards[0].tapped && "tapped", bumped && "bumped"].filter(Boolean).join(" ")} style={{ gridColumn: g.col + 1 }} aria-hidden>
                    <div className="bf-card"><CardFace card={g.cards[0]} asToken /></div>
                  </div>
                ))
              : dropAt?.row === r && <div className="bf-ghost" style={{ gridColumn: dropAt.col + 1 }} aria-hidden />}
            {piles.map((pile) => {
              const c = pile.cards[0];
              const n = pile.cards.length;
              // A pile is several copies: while choosing, a click takes the next copy that can be
              // chosen and isn't yet (all chosen: it un-chooses the last), so two clicks pick two.
              const anySelectable = pile.cards.some((x) => props.selectable?.has(x.id));
              const anyChosen = pile.cards.some((x) => props.chosen?.has(x.id));
              const clickId = (() => {
                if (!anySelectable && !anyChosen) return c.id;
                const next = pile.cards.find((x) => props.selectable?.has(x.id) && !props.chosen?.has(x.id));
                return next?.id ?? [...pile.cards].reverse().find((x) => props.chosen?.has(x.id))?.id ?? c.id;
              })();
              const ids = pile.cards.map((x) => x.id);
              const marked = ids.some((id) => marks.marked.has(id));
              const atk = props.attack;
              const canAttack = !!atk && ids.some((id) => atk.candidates.has(id));
              const blockMode = atk?.mode === "block";
              const blockable = blockMode && atk!.dragging && ids.some((id) => atk!.targets?.has(id));
              const over = !!atk?.hover?.card && ids.includes(atk.hover.card);
              return (
                <div
                  key={pile.key}
                  className={["slot", c.tucked?.length && "stacked", c.tapped && "tapped", c.phasedOut && "phased", c.goadedBy?.length && "goaded", anySelectable && "selectable", anyChosen && "chosen", c.ghost && "ghost", leaving.has(c.id) && "leaving", props.playable?.has(c.id) && "playable", marked && "marked", canAttack && (blockMode ? "can-block" : "can-attack"), blockable && "block-target", over && (blockMode ? "block-over" : "attack-over")].filter(Boolean).join(" ")}
                  style={{ gridColumn: pile.col + 1, "--k": c.tucked?.length ?? 0, "--goad": c.goadedBy?.length ? props.colorOf(c.goadedBy[0]) : undefined } as React.CSSProperties}
                  data-card-ids={pile.cards.map((x) => x.id).join(" ")}
                  draggable={isMe && !canAttack && !c.ghost}
                  onPointerDown={canAttack ? (e) => !isMarkClick(e) && atk!.begin(e, ids) : undefined}
                  onDragStart={(e) => {
                    // A selected card takes the rest of the selection on this board along with it.
                    const group = marked ? rows.flat().filter((x) => x.cards.some((y) => marks.marked.has(y.id))) : [];
                    const d: DragData = group.length > 1
                      ? { from: "battlefield", seat: p.id, ids: group.flatMap((x) => x.cards.map((y) => y.id)), grab: c.id }
                      : { from: "battlefield", seat: p.id, ids };
                    setDrag(d);
                    if (group.length > 1) groupDragImage(e, ref.current!, d.ids);
                    e.dataTransfer.setData(DRAG_TYPE, JSON.stringify(d));
                    e.dataTransfer.effectAllowed = "move";
                  }}
                  onDragEnd={() => (setDrag(null), setDropAt(null))}
                  aria-label={c.ghost ? `${c.name}: ${ghostHint(c)}` : c.undoMana ? `${c.name}: click to untap it and take back its unspent mana` : canAttack ? (blockMode ? `${c.name ?? "Face-down card"}: drag onto an attacker to block it` : `${c.name ?? "Face-down card"}: drag to an opponent to attack them, click to attack the chosen one`) : props.onCardClick ? `${c.name ?? "Face-down card"}: click to use or choose it, right-click for more, drag to move` : isMe && props.onTap ? `${c.name ?? "Face-down card"}: click to ${c.tapped ? "untap" : "tap"}, drag to move` : undefined}
                  onClick={(e) => {
                    // Shift/Ctrl/⌘-click selects it (with others) for one right-click menu.
                    if (isMarkClick(e)) return marks.toggle(ids);
                    if (props.onCardClick) props.onCardClick(clickId);
                    else if (isMe) props.onTap?.(c.id);
                  }}
                  onContextMenu={props.onMenu && ((e) => props.onMenu!(e, { kind: "card", card: c, where: "battlefield" }))}
                  {...props.hover(c)}
                >
                  {c.tucked?.map((t, i) => <Tucked key={t.mergedInto !== undefined ? `m${t.id}` : t.faceShown ? `f${t.id}` : t.id} card={t} host={c} i={i} {...props} isMe={isMe} />)}
                  <div
                    className={["bf-card", n > 1 && "pile", c.sick && "sick", c.attacking && "attacking", c.blocking && "blocking"].filter(Boolean).join(" ")}
                    style={{ "--n": Math.min(n, 4) } as React.CSSProperties}
                  >
                    <CardFace card={c} asToken />
                    <CardBadges card={c} />
                    {n > 1 && <span className="pile-count" title={`${n} cards in this pile`}><small>×</small>{n}</span>}
                  </div>
                  {(() => {
                    const roles = [...new Set(ids.flatMap((x) => props.targetRoles?.get(x) ?? []))];
                    return roles.length ? <span className="target-roles" title={`Targeted as ${roles.join(" and ")}`}>{roles.map((r) => <span key={r}>{r}</span>)}</span> : null;
                  })()}
                  {c.blocking && <span className="blk-badge" title={`Blocking ${c.blocking}`}>🛡 {c.blocking}</span>}
                  {c.attacking && <span className="atk-badge" title={`Attacking ${nameOf(c.attacking)}`}>⚔ {c.attacking === props.viewer ? "you" : nameOf(c.attacking)}</span>}
                </div>
              );
            })}
          </div>
        );
      })}
    </div>
  );
}

/**
 * A card tucked under a permanent: its aura or equipment (whoever controls it), or a card exiled with
 * it (Oblivion Ring). Only its top edge shows, above the permanent; it hovers, clicks and right-clicks
 * as itself.
 */
function Tucked(props: Parameters<typeof SeatBoard>[0] & { card: CardView; host: CardView; i: number; isMe: boolean }) {
  const { card: t, host, viewer, nameOf } = props;
  const setPreview = usePreview();
  const marks = useMarks();
  const exiled = t.zone === "exile";
  // A card merged under a mutated creature is part of it: clicks and menus act on the creature.
  const merged = t.mergedInto !== undefined;
  // Someone else's aura on this permanent (Pacifism on your creature): whose it is, in their colour.
  const other = !exiled && !t.faceShown && !merged && t.controller !== host.controller;
  const tag = merged ? "Mutate" : exiled ? "Exiled" : other ? (t.controller === viewer ? "You" : nameOf(t.controller)) : null;
  // What it's actually under: the pile is keyed by the bottom permanent, but a card can be held by
  // (or attached to) another card in the pile (the land under Strata Scythe, on a creature).
  const w = t.exileStatus?.find((s) => s.kind === "with");
  const heldBy = w?.kind === "with" ? w.source : undefined;
  const attachedTo = t.attachedTo === host.id ? host.name : host.tucked?.find((c) => c.id === t.attachedTo)?.name;
  const id = merged ? host.id : t.id;
  return (
    <div
      className={["tucked-card", exiled && "exiled", other && "foreign", merged && "merged", t.phasedOut && "phased", props.selectable?.has(id) && "selectable", props.chosen?.has(id) && "chosen", props.playable?.has(id) && "playable", marks.marked.has(id) && "marked"].filter(Boolean).join(" ")}
      style={{ "--i": props.i, "--from": other ? props.colorOf(t.controller) : undefined } as React.CSSProperties}
      data-card-ids={id}
      onMouseEnter={() => setPreview(previewFor(t, viewer, nameOf))}
      // Back onto the permanent it's tucked under: show that one again.
      onMouseLeave={() => setPreview(previewFor(host, viewer, nameOf))}
      onClick={(e) => {
        e.stopPropagation();
        if (isMarkClick(e)) return marks.toggle([id]);
        if (props.onCardClick) props.onCardClick(id);
        else if (!exiled && (merged ? host : t).controller === viewer) props.onTap?.(id);
      }}
      onContextMenu={props.onMenu && ((e) => props.onMenu!(e, { kind: "card", card: merged ? host : t, where: exiled ? "zone" : "battlefield" }))}
      aria-label={merged ? `${t.name ?? "Face-down card"}, mutated under ${host.name ?? "a face-down card"}` : t.faceShown ? `${t.name}, face down under its token` : `${t.name ?? "Face-down card"}, ${exiled ? `exiled with ${heldBy ?? host.name ?? "a face-down card"}` : `attached to ${attachedTo ?? host.name ?? "a face-down card"}`}`}
    >
      <CardFace card={t} knownFaceDown={t.faceDown && !t.hidden && !t.faceShown} />
      {tag && <span className="tucked-tag">{tag}</span>}
    </div>
  );
}

/** A board's look while you drag an attack: where it can go, and where it would go now. */
function attackClass(atk: Parameters<typeof SeatBoard>[0]["attack"], seat: string, isMe: boolean, lost?: boolean): string {
  if (!atk?.dragging) return "";
  if (atk.mode === "block") return isMe && atk.hover?.back ? " attack-back" : "";
  const over = isMe ? !!atk.hover?.back : atk.hover?.seat === seat && atk.hover.card === undefined;
  return `${isMe || lost ? "" : " attack-target"}${over ? (isMe ? " attack-back" : " attack-over") : ""}`;
}

/** Icons for common player counters (anything else gets a dot and its name). */
const PLAYER_COUNTER_ICON: Record<string, string> = { energy: "⚡", experience: "★", rad: "☢", ticket: "🎟" };

/** What a player counter does, for its tooltip. */
function counterHint(kind: string, n: number, whose: string): string {
  const s = n === 1 ? "" : "s";
  switch (kind.toLowerCase()) {
    case "rad":
      return `${n} rad counter${s}. At the beginning of ${whose} precombat main phase: mill ${n} card${s}, then for each nonland card milled lose 1 life and remove a rad counter.`;
    case "energy":
      return `${n} energy (${whose} to pay {E} costs with).`;
    case "experience":
      return `${n} experience counter${s}.`;
    case "ticket":
      return `${n} ticket counter${s}.`;
    default:
      return `${n} ${kind.toLowerCase()} counter${s}.`;
  }
}

/** Commander damage close to 21: a warning (15+), then danger (18+). */
const cmdLevel = (n: number) => (n >= 18 ? " danger" : n >= 15 ? " warn" : "");
const shortName = (n: string) => n.split(",")[0];

/** The drag picture for several cards off a board: the grabbed card on a stack of the others. */
function groupDragImage(e: React.DragEvent<HTMLElement>, board: HTMLElement, ids: number[]) {
  const grabbed = e.currentTarget.querySelector<HTMLElement>(".bf-card");
  if (!grabbed) return;
  const others = [...board.querySelectorAll<HTMLElement>("[data-card-ids]")]
    .filter((el) => el !== e.currentTarget && idsOf(el).some((id) => ids.includes(id)))
    .map((el) => el.querySelector<HTMLElement>(".bf-card"))
    .filter((el): el is HTMLElement => !!el);
  stackDragImage(e, grabbed, others, ids.length);
}
