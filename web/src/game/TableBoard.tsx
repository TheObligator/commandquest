// The table itself, shared by the simulated preview (#/table) and live games (#/game): seats in
// turn order in the chosen layout, your hand, the phase strip with your stops, and the zone viewer.
// The left rail differs (simulated decisions vs. Forge's prompts), so the caller passes it in.
import { useConvexAuth, useMutation, useQuery } from "convex/react";
import { useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { TopLayer } from "./TopLayer";
import { api } from "../../convex/_generated/api";
import { errorMessage } from "../app/errors";
import { toast } from "../dom";
import { Log } from "./ActionRail";
import { CombatArrows, useAttackDrag, type AttackTarget, type CombatDragMode } from "./AttackArrows";
import { ContextMenu, type ContextMenuState } from "../components/ContextMenu";
import type { MenuSection } from "../components/CardMenu";
import { PreviewContext, SeatColorContext, type Preview } from "./cards";
import { HandBar } from "./HandBar";
import { MarkContext, type BoxPick, type Marks } from "./marks";
import { StackArrows, StackWindow } from "./StackWindow";
import type { CardDetails } from "./useLiveGame";
import { CardInspect, HoverZoom } from "./CardZoom";
import { PhaseStrip, type Seat, type StepPick } from "./PhaseStrip";
import { getDrag } from "./drag";
import { DEFAULT_PRESET, presetFromStops, stopsFromPreset, type StopPreset, type TableStops } from "./phases";
import { SeatBoard, type PopZone, type ZoneName } from "./SeatBoard";
import { prune, tuckedUnder, type Arrangement, type CardView, type GameView, type StackItemView } from "./view";
import { useKeyHint, Kbd } from "./useHotkeys";
import { PieceWindow, type PieceWindowKind } from "./Designations";
import { ZoneViewer } from "./ZoneViewer";
import { commandZoneProps } from "./Designations";
import { ZoneWindow } from "./ZoneWindow";
import type { MoveCards } from "./zoneDrop";
import "./table.css";

export type LayoutId = "pod" | "focus" | "stacked" | "equal";
export const LAYOUTS: { id: LayoutId; label: string; title: string }[] = [
  { id: "pod", label: "Pod", title: "Opponents in a row across the top, you below" },
  { id: "focus", label: "Focus", title: "Like pod, with your board much larger" },
  { id: "stacked", label: "Stacked", title: "One row per player: you, then each opponent in turn order" },
  { id: "equal", label: "Equal", title: "Everyone gets a quarter of the table, clockwise in turn order" },
];

export function useStored<T extends string | boolean>(key: string, fallback: T): [T, (v: T) => void] {
  const [v, setV] = useState<T>(() => {
    try {
      const raw = localStorage.getItem(key);
      return raw === null ? fallback : (JSON.parse(raw) as T);
    } catch {
      return fallback;
    }
  });
  return [
    v,
    (next: T) => {
      setV(next);
      try {
        localStorage.setItem(key, JSON.stringify(next));
      } catch {
        // private mode: the choice just isn't remembered
      }
    },
  ];
}

export function LayoutPicker({ layout, onChange }: { layout: LayoutId; onChange: (l: LayoutId) => void }) {
  return (
    <div className="seg" role="group" aria-label="Layout">
      {LAYOUTS.map((l) => (
        <button key={l.id} className={l.id === layout ? "on" : undefined} aria-pressed={l.id === layout} title={l.title} onClick={() => onChange(l.id)}>
          {l.label}
        </button>
      ))}
    </div>
  );
}

/** Your stops for this table: from your saved preset (per seat in turn order), changed locally, saved on request. */
export function useTableStops(me: string, oppIds: string[]) {
  const { isAuthenticated } = useConvexAuth();
  const savedPreset = useQuery(api.stops.get) as StopPreset | undefined;
  const savePreset = useMutation(api.stops.save);
  const resetPreset = useMutation(api.stops.reset);
  const [perOpponent, setPerOpponent] = useStored<boolean>("cq.table.perOpponent", false);
  const [holdPriority, setHoldPriority] = useStored<boolean>("cq.table.holdPriority", false);
  const oppKey = oppIds.join(",");
  const [stops, setStops] = useState<TableStops>(() => stopsFromPreset(DEFAULT_PRESET, me, oppIds));
  const loadedFor = useRef("");
  useEffect(() => {
    // Start from the saved preset once it loads, and again if the seats change (a new game).
    const key = `${me}|${oppKey}`;
    if (savedPreset !== undefined && loadedFor.current !== key) {
      loadedFor.current = key;
      setStops(stopsFromPreset(savedPreset ?? DEFAULT_PRESET, me, oppIds));
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [savedPreset, me, oppKey]);

  async function save() {
    if (!isAuthenticated) return toast("Sign in to save your stops.", "error");
    try {
      const p = presetFromStops(stops, me, oppIds);
      // Keep saved seats this smaller game doesn't have.
      const seats = [...(p.seats ?? []), ...(savedPreset?.seats?.slice(oppIds.length) ?? [])];
      await savePreset({ ...p, seats });
      toast("Saved as your default stops for every game");
    } catch (e) {
      toast(errorMessage(e), "error");
    }
  }

  async function reset() {
    const preset = isAuthenticated ? ((await resetPreset()) as StopPreset) : DEFAULT_PRESET;
    setStops(stopsFromPreset(preset, me, oppIds));
    toast("Stops reset to the defaults");
  }

  return { stops, setStops, perOpponent, setPerOpponent, holdPriority, setHoldPriority, save, reset };
}

export type TableStopsState = ReturnType<typeof useTableStops>;

/** What was right-clicked. */
export type MenuTarget =
  | { kind: "card"; card: CardView; where: "hand" | "battlefield" | "command" | "zone" }
  | { kind: "zone"; owner: string; zone: ZoneName | "hand" }
  | { kind: "board"; owner: string }
  /** Several selected cards (drag a box, or Shift/Ctrl/⌘-click), right-clicked together. */
  | { kind: "cards"; cards: CardView[] };

/** The page's part of a right-click menu (the board adds its own items, like viewing a zone). */
export interface MenuPart {
  sections: MenuSection[];
  note?: string;
}

export type OpenMenu = (e: React.MouseEvent, target: MenuTarget) => void;

/**
 * What a window over the table (revealed cards) needs to treat a card like the table does: the card
 * as it is now and where (null when it isn't on the table or the stack), its right-click menu, and
 * the table's click, playable, selectable and chosen.
 */
export interface TableCards {
  now: (id: number) => { card: CardView; where: Extract<MenuTarget, { kind: "card" }>["where"] } | null;
  onMenu: OpenMenu;
  onCardClick?: (id: number) => void;
  playable?: Set<number>;
  selectable?: Set<number>;
  chosen?: Set<number>;
}

export function TableBoard(props: {
  view: GameView;
  layout: LayoutId;
  /** Windows over the table (revealed cards), inside its hover preview and selection. */
  windows?: (table: TableCards) => ReactNode;
  /** Picking a step on the phase strip (Use later). */
  pickStep?: StepPick;
  /** The left rail; it shows the hovered card. */
  rail: (preview: Preview | null) => ReactNode;
  stops: TableStopsState;
  /** You have priority right now (lights up the strip). */
  priority: boolean;
  hand: {
    selecting?: boolean;
    selected?: number[];
    onToggleSelect?: (id: number) => void;
    onPlay: (id: number) => void;
    /** Put a card from hand onto the battlefield without casting it (Shift+drag; free play). */
    onPut?: (id: number) => void;
    /** Single click on a hand card (live games: Forge decides what that does). */
    onClick?: (id: number) => void;
  };
  /** Click on any card on any board (live games). Without it, clicking your own permanent taps it. */
  onCardClick?: (id: number) => void;
  onPlayerClick?: (id: string) => void;
  /** While you pay a cost: use one mana of this color from your pool (click it by your name). */
  onPayPool?: (color: string) => void;
  /** Which floating mana can pay it (the rest isn't offered); all of it when missing. */
  payPool?: string[];
  onTap?: (id: number) => void;
  /** Cast a commander from your command zone (by card id: partners are two). */
  onCastCommander?: (id: number) => void;
  /** Cards Forge lets you pick right now. */
  selectable?: Set<number>;
  /** Cards chosen so far for the current prompt. */
  chosen?: Set<number>;
  /** What each chosen card is targeted as ("artifact", "enchantment"), by card id. */
  targetRoles?: Map<number, string[]>;
  /** A prompt that takes several cards: a box dragged over the table picks the ones it touches. */
  boxPick?: BoxPick;
  /** Stack items (stack ids) the current prompt lets you target, those chosen, and the click on one. */
  stackTargets?: { selectable: Set<number>; chosen: Set<number>; onPick: (stackId: number) => void };
  /** Over the top of the table: what you're choosing on it (TargetBar). */
  banner?: React.ReactNode;
  /** Players the current prompt lets you choose. */
  targetPlayers?: Set<string>;
  /** Choosing players on the table: these boards pick their player when clicked anywhere, and these are picked. */
  pickPlayers?: { pickable: Set<string>; picked: Set<string> };
  /** Your cards you can use right now (a green glow). */
  playable?: Set<number>;
  /** The page's items for a right-click menu: right away, or once the game server answers. */
  menuFor?: (target: MenuTarget) => MenuPart | Promise<MenuPart>;
  /** Live games: Forge's text for a card (with what's changed in this game), for Card details. */
  detailsFor?: (id: number) => Promise<CardDetails>;
  /** Live games: a stack item's auto-yield settings (its "⋯" and right-click). */
  stackItemMenu?: (s: StackItemView) => MenuSection[];
  /** Live games: cards the page shows you in a viewer (your library while you search it). */
  peek?: { title: string; cards: CardView[]; loading?: boolean; expect?: number; onClose: () => void } | null;
  /** The game's own menu (layout, full screen, concede…): on the board's and the background's
   *  right-click menus, and the ☰ button. Live games, where the page has no toolbar. */
  gameMenu?: MenuSection[];
  /** Live games: "Report a problem with this card…" at the end of a card's right-click menu (src/feedback/). */
  onReportCard?: (card: CardView) => void;
  /** Live games, while you declare attackers: your creatures that can attack, and what to do when
   *  you drag them to a player or planeswalker (or back to your board: null). Declaring blockers
   *  (mode "block"): your creatures that can block, the attackers they can block (`targets`), and
   *  what to do when you drag them onto one (or back: null). */
  attack?: {
    mode?: CombatDragMode;
    candidates: Set<number>;
    targets?: Set<number>;
    declare: (ids: number[], to: AttackTarget) => void;
    /** Blocking: whether these creatures of yours may block that attacker. */
    canBlock?: (ids: number[], attacker: number) => boolean;
  };
  /** Free play: move your cards between your zones by dragging them (zone windows, tiles, hand, board). */
  onMoveCards?: MoveCards;
  /** A table's game: its chat, as a tab beside the log. */
  chat?: { panel: ReactNode; unread: number };
  /** Watching, not playing: nobody's "(you)". */
  spectating?: boolean;
}) {
  const { view: v, layout, stops: st } = props;
  const me = v.viewer;
  const [preview, setPreview] = useState<Preview | null>(null);
  // While a card is being dragged, its hover popup stays hidden so it doesn't cover where it's going.
  const [dragging, setDragging] = useState(false);
  useEffect(() => {
    const start = () => {
      if (!getDrag()) return; // not a card (an attack arrow, a window, text)
      setDragging(true);
      setPreview(null);
    };
    const end = () => setDragging(false);
    // Capture: a drop target may stop the drop, and a card that moved away never sends its dragend.
    // Mouse events don't fire during a drag, so a mousemove means it's over.
    const opts = { capture: true };
    window.addEventListener("dragstart", start);
    for (const ev of ["dragend", "drop", "mousemove"]) window.addEventListener(ev, end, opts);
    return () => {
      window.removeEventListener("dragstart", start);
      for (const ev of ["dragend", "drop", "mousemove"]) window.removeEventListener(ev, end, opts);
    };
  }, []);
  const [arrangements, setArrangements] = useState<Record<string, Arrangement>>({});
  /** Your order for your hand, on your screen only (handOrder.ts). */
  const [handOrder, setHandOrder] = useState<number[]>([]);
  const [zone, setZone] = useState<{ owner: string; zone: ZoneName } | null>(null);
  /** A player's dungeon map or Ring window, opened from their header. */
  const [piece, setPiece] = useState<{ owner: string; kind: PieceWindowKind } | null>(null);
  /** Zones popped out into windows of their own, oldest first; the last one focused is in front. */
  const [pops, setPops] = useState<{ owner: string; zone: PopZone }[]>([]);
  const [frontPop, setFrontPop] = useState("");
  const popKey = (p: { owner: string; zone: PopZone }) => `${p.owner}:${p.zone}`;
  const popOut = (owner: string, z: PopZone) => {
    setPops((all) => (all.some((p) => p.owner === owner && p.zone === z) ? all : [...all, { owner, zone: z }]));
    setFrontPop(`${owner}:${z}`);
  };
  const [focused, setFocused] = useState<string | null>(null);
  // The target bar sits on the line between your board and the others' (the middle of the table),
  // not over the board at the top. Measured, since the rows' sizes depend on the layout and window.
  const centerRef = useRef<HTMLDivElement>(null);
  const [seam, setSeam] = useState<number | null>(null);
  const hasBanner = !!props.banner;
  useLayoutEffect(() => {
    const center = centerRef.current;
    if (!center || !hasBanner || focused) return setSeam(null);
    const measure = () => {
      const mine = center.querySelector<HTMLElement>(".game-table > * > .seat-board.mine");
      if (!mine) return setSeam(null);
      const c = center.getBoundingClientRect();
      const m = mine.getBoundingClientRect();
      // Stacked has you on top, so the line is under your board; elsewhere it's above it.
      const y = layout === "stacked" ? m.bottom + 3 : m.top - 3;
      setSeam(Math.round(y - c.top));
    };
    measure();
    const ro = new ResizeObserver(measure);
    ro.observe(center);
    const table = center.querySelector(".game-table");
    if (table) ro.observe(table);
    return () => ro.disconnect();
  }, [hasBanner, focused, layout]);
  const [menu, setMenu] = useState<ContextMenuState | null>(null);
  const [inspect, setInspect] = useState<CardView | null>(null);
  const menuSeq = useRef(0);
  // Cards selected together (marks.tsx). Ids of cards that left the table drop out on their own.
  const [markedRaw, setMarked] = useState<ReadonlySet<number>>(new Set());
  const peekCards = props.peek?.cards;
  const cardOf = (id: number) => findCard(v, id) ?? peekCards?.find((c) => c.id === id);
  const marked = useMemo(() => new Set([...markedRaw].filter((id) => cardOf(id))), [markedRaw, v, peekCards]); // eslint-disable-line react-hooks/exhaustive-deps
  const marks = useMemo<Marks>(() => ({
    marked,
    boxPick: props.boxPick,
    set: (ids) => setMarked(new Set(ids)),
    toggle: (ids) => setMarked((cur) => {
      const next = new Set(cur);
      const all = ids.every((id) => next.has(id));
      for (const id of ids) all ? next.delete(id) : next.add(id);
      return next;
    }),
  }), [marked, props.boxPick]);
  useEffect(() => {
    if (!marked.size) return;
    const on = (e: KeyboardEvent) => {
      if (e.key === "Escape" && !document.querySelector("dialog[open]")) setMarked(new Set());
    };
    window.addEventListener("keydown", on);
    return () => window.removeEventListener("keydown", on);
  }, [marked.size]);

  const attackDrag = useAttackDrag({ view: v, mode: props.attack?.mode, candidates: props.attack?.candidates, marked, onDeclare: (ids, to) => props.attack?.declare(ids, to), canBlock: props.attack?.canBlock });
  // While dragging blockers, only the attackers those creatures may block light up.
  const canBlock = props.attack?.canBlock, dragIds = attackDrag.dragIds;
  const targets = props.attack?.targets && canBlock && dragIds ? new Set([...props.attack.targets].filter((a) => canBlock(dragIds, a))) : props.attack?.targets;
  const attack = props.attack && { mode: props.attack.mode ?? "attack", candidates: props.attack.candidates, targets, begin: attackDrag.begin, dragging: attackDrag.dragging, hover: attackDrag.hover };

  const seatOf = (id: string) => v.players.find((p) => p.id === id);
  const nameOf = (id: string) => (id === me ? "you" : seatOf(id)?.name ?? id);
  // Every card you've seen this game, so the log can still show one that has since gone somewhere
  // hidden (a library, a hand) or turned face down.
  const seenCards = useRef(new Map<number, CardView>());
  const visible = (c?: CardView) => (c && !c.hidden && c.name ? c : undefined);
  for (const p of v.players) for (const z of [p.hand, p.battlefield, p.graveyard, p.exile, p.command]) for (const c of z) if (visible(c)) seenCards.current.set(c.id, c);
  for (const s of v.stack) if (visible(s.card)) seenCards.current.set(s.card!.id, s.card!);
  const logCard = (id: number) => visible(findCard(v, id)) ?? seenCards.current.get(id);
  const colorOf = (id: string) => seatOf(id)?.color ?? "#888";
  const meSeat: Seat = { id: me, name: v.players[0].name, color: v.players[0].color };
  const oppSeats: Seat[] = useMemo(() => v.players.slice(1).map((p) => ({ id: p.id, name: p.name, color: p.color })), [v.players]);

  useEffect(() => {
    if (!focused) return;
    const on = (e: KeyboardEvent) => {
      if (e.key === "Escape") setFocused(null);
    };
    window.addEventListener("keydown", on);
    return () => window.removeEventListener("keydown", on);
  }, [focused]);

  const ZONE_LABEL: Record<ZoneName | "hand", string> = { graveyard: "graveyard", exile: "exile", command: "command zone", library: "library", hand: "hand" };

  /** The board's own items for a target: look at a zone, enlarge a board, reset its layout. */
  const boardItems = (t: MenuTarget): MenuSection[] => {
    if (t.kind === "cards") return [{ items: [{ label: "Clear the selection (Esc)", onSelect: () => setMarked(new Set()) }] }];
    const owner = t.kind === "card" ? t.card.controller : t.owner;
    const who = owner === me ? "your" : `${seatOf(owner)?.name ?? "their"}'s`;
    const items: MenuSection["items"] = [];
    if (t.kind === "zone" && (t.zone === "graveyard" || t.zone === "exile" || t.zone === "command")) {
      const zone = t.zone;
      items.push({ label: `View ${who} ${ZONE_LABEL[zone]}`, onSelect: () => setZone({ owner, zone }) });
    }
    if (t.kind === "zone" && (t.zone === "graveyard" || t.zone === "exile" || (t.zone === "library" && seatOf(owner)?.libraryTop))) {
      const zone = t.zone;
      items.push({ label: zone === "library" ? `Pop out the top of ${who} library` : `Pop out ${who} ${ZONE_LABEL[zone]}`, onSelect: () => popOut(owner, zone) });
    }
    if (t.kind === "board" && owner === me && arrangements[owner] && Object.keys(arrangements[owner]).length) {
      items.push({ label: "Put cards back in their default places", onSelect: () => setArrangements((all) => ({ ...all, [owner]: {} })) });
    }
    if (t.kind !== "card" || t.where === "battlefield") {
      items.push(focused === owner
        ? { label: "Back to the table", onSelect: () => setFocused(null) }
        : { label: `Enlarge ${who} board`, onSelect: () => setFocused(owner) });
    }
    return [{ items }];
  };

  const openMenu: OpenMenu = (e, target) => {
    e.preventDefault();
    e.stopPropagation();
    setPreview(null);
    // Right-click one of several selected cards: the menu is for all of them.
    const t: MenuTarget = target.kind === "card" && marked.has(target.card.id) && marked.size > 1
      ? { kind: "cards", cards: [...marked].map(cardOf).filter((c): c is CardView => !!c) }
      : target;
    const seq = ++menuSeq.current;
    const title =
      t.kind === "cards"
        ? `${t.cards.length} selected cards`
        : t.kind === "card"
        ? t.card.hidden ? "Face-down card" : t.card.name
        : t.kind === "zone"
          ? `${t.owner === me ? "Your" : (seatOf(t.owner)?.name ?? "") + "'s"} ${ZONE_LABEL[t.zone]}`
          : t.owner === me ? "Your board" : `${seatOf(t.owner)?.name}'s board`;
    const base = { x: e.clientX, y: e.clientY, title };
    const own = boardItems(t);
    const game = t.kind === "board" ? (props.gameMenu ?? []) : [];
    // Card details first, like a card's own menu at a paper table: what it says and what's on it.
    const first: MenuSection[] =
      t.kind === "card" && !t.card.hidden ? [{ items: [{ label: "📖 Card details", onSelect: () => setInspect((t as { card: CardView }).card) }] }] : [];
    const onReport = props.onReportCard;
    const report: MenuSection[] =
      t.kind === "card" && !t.card.hidden && onReport ? [{ items: [{ label: "🐞 Report a problem with this card…", onSelect: () => onReport((t as { card: CardView }).card) }] }] : [];
    const part = props.menuFor?.(t);
    if (part instanceof Promise) {
      setMenu({ ...base, sections: [...first, ...own], loading: true });
      void part.then((p) => {
        if (menuSeq.current === seq) setMenu({ ...base, sections: [...first, ...p.sections, ...own, ...game, ...report], note: p.note });
      });
    } else {
      setMenu({ ...base, sections: [...first, ...(part?.sections ?? []), ...own, ...game, ...report], note: part?.note });
    }
  };

  /** Just the game's menu: right-click anywhere else on the table, or the ☰ button. */
  const openGameMenu = (x: number, y: number) => {
    if (!props.gameMenu) return;
    setPreview(null);
    ++menuSeq.current;
    setMenu({ x, y, title: "Game", sections: props.gameMenu });
  };

  // Auras, equipment and cards exiled with a permanent, tucked under it on whichever board it's on.
  const tucked = useMemo(() => tuckedUnder(v.players), [v.players]);
  const seat = (id: string, opts: { area?: string; focusedView?: boolean } = {}) => {
    const p = seatOf(id)!;
    const isMe = id === me;
    const big = opts.focusedView || (isMe && layout === "focus");
    return (
      <div key={id + (opts.focusedView ? "-focus" : "")} className="seat-cell" style={{ gridArea: opts.area }}>
        <SeatBoard
          player={p}
          viewer={me}
          spectating={props.spectating}
          active={v.active === id}
          maxCard={big ? 150 : isMe ? 130 : layout === "stacked" ? 110 : 100}
          tucked={tucked}
          arrangement={arrangements[id] ?? {}}
          onArrange={(a) => setArrangements((all) => ({ ...all, [id]: prune(a, p.battlefield, v.players[0].hand.map((c) => c.id)) }))}
          nameOf={nameOf}
          colorOf={colorOf}
          onOpenZone={(owner, z) => setZone({ owner, zone: z })}
          onPopOut={popOut}
          onMoveCards={isMe ? props.onMoveCards : undefined}
          onPlayFromHand={isMe ? props.hand.onPlay : undefined}
          onPutFromHand={isMe ? props.hand.onPut : undefined}
          onTap={isMe ? props.onTap : undefined}
          onCardClick={props.onCardClick}
          onPlayerClick={props.onPlayerClick}
          onPayPool={isMe ? props.onPayPool : undefined}
          payPool={isMe ? props.payPool : undefined}
          onCastCommander={isMe ? props.onCastCommander : undefined}
          onOpenPiece={(owner, kind) => setPiece((was) => (was?.owner === owner && was.kind === kind ? null : { owner, kind }))}
          onEmblems={(owner) => setZone({ owner, zone: "command" })}
          onFocus={() => setFocused(opts.focusedView ? null : id)}
          focused={opts.focusedView}
          line={layout === "stacked" && !opts.focusedView}
          selectable={props.selectable}
          chosen={props.chosen}
          targetRoles={props.targetRoles}
          targetable={props.targetPlayers?.has(id)}
          pickable={props.pickPlayers?.pickable.has(id)}
          picked={props.pickPlayers?.picked.has(id)}
          playable={props.playable}
          onMenu={openMenu}
          attack={isMe ? attack : attack && { ...attack, candidates: NONE }}
        />
      </div>
    );
  };

  // Seats in turn order: o1 is the player after you. "equal" goes clockwise from bottom-left.
  const opps = v.players.slice(1).map((p) => p.id);
  const area = (id: string) => (id === me ? "me" : `o${opps.indexOf(id) + 1}`);
  const k = opps.length;
  const oAreas = opps.map(area);
  const grid: Record<LayoutId, { areas: string[]; rows: string }> = {
    pod: { areas: [oAreas.join(" "), Array(k).fill("me").join(" ")], rows: "1fr 1.3fr" },
    focus: { areas: [oAreas.join(" "), Array(k).fill("me").join(" ")], rows: "1fr 2.2fr" },
    stacked: { areas: ["me", ...oAreas], rows: `1.3fr ${Array(k).fill("1fr").join(" ")}` },
    equal: {
      areas: k === 1 ? ["o1", "me"] : k === 2 ? ["o1 o2", "me me"] : ["o1 o2", "me o3"],
      rows: "1fr 1fr",
    },
  };
  const g = grid[layout];

  /** A card as it is now and where it is, if it's on the table or the stack. */
  const cardNow: TableCards["now"] = (id) => {
    for (const p of v.players) {
      for (const [where, z] of [["hand", p.hand], ["battlefield", p.battlefield], ["command", p.command], ["zone", p.graveyard], ["zone", p.exile], ["zone", p.libraryTop ? [p.libraryTop] : []]] as const) {
        const c = z.find((x) => x.id === id);
        if (c) return { card: c, where };
      }
    }
    const s = v.stack.find((x) => x.card?.id === id)?.card;
    return s ? { card: s, where: "zone" } : null;
  };
  const zonePlayer = zone && seatOf(zone.owner);
  const ZONE_TITLES: Record<ZoneName, string> = { graveyard: "graveyard", exile: "exile", command: "command zone", library: "library" };

  return (
    <MarkContext.Provider value={marks}>
    <PreviewContext.Provider value={setPreview}>
    <SeatColorContext.Provider value={colorOf}>
      {/* The table has its own right-click menus, so the browser's is off here. */}
      <div
        className="game-main"
        onContextMenu={(e) => {
          e.preventDefault();
          openGameMenu(e.clientX, e.clientY); // a card, zone or board opens its own menu and stops this
        }}
      >
        {/* Left: the log, then (by your hand) the decision and the auto-pass skips. */}
        <div className="rail-col">
          <Log lines={v.log} cardOf={logCard} viewer={me} nameOf={nameOf} chat={props.chat} />
          {props.rail(preview)}
        </div>

        <div className="game-center" ref={centerRef} style={seam !== null ? ({ "--seam": `${seam}px` } as React.CSSProperties) : undefined}>
          {props.banner}
          <StackWindow
            view={v}
            nameOf={nameOf}
            colorOf={colorOf}
            itemMenu={props.stackItemMenu}
            selectable={props.selectable}
            chosen={props.chosen}
            onPick={props.onCardClick}
            stackSelectable={props.stackTargets?.selectable}
            stackChosen={props.stackTargets?.chosen}
            onPickStack={props.stackTargets?.onPick}
          />
          <div
            className={`game-table layout-${layout}`}
            style={{ gridTemplateAreas: g.areas.map((a) => `"${a}"`).join(" "), gridTemplateRows: g.rows }}
          >
            {v.players.map((p) => seat(p.id, { area: area(p.id) }))}
            {focused && seatOf(focused) && <div className="focus-overlay">{seat(focused, { focusedView: true })}</div>}
          </div>
          {!props.spectating && <HandBar
            cards={v.players[0].hand}
            viewer={me}
            nameOf={nameOf}
            selecting={!!props.hand.selecting}
            selected={props.hand.selected ?? []}
            onToggleSelect={props.hand.onToggleSelect ?? (() => {})}
            onPlay={props.hand.onPlay}
            onClick={props.hand.onClick}
            selectable={props.selectable}
            chosen={props.chosen}
            playable={props.playable}
            onMenu={openMenu}
            onMoveCards={props.onMoveCards}
            order={handOrder}
            onReorder={setHandOrder}
          />}
        </div>

        <div className="strip-col">
          {props.gameMenu && (
            <button
              className="game-menu-btn"
              aria-haspopup="menu"
              onClick={(e) => {
                const r = e.currentTarget.getBoundingClientRect();
                openGameMenu(r.left, r.bottom + 4);
              }}
            >
              ☰ Menu
            </button>
          )}
          <PhaseStrip
            me={meSeat}
            opponents={oppSeats}
            stops={st.stops}
            onChange={(s) => st.setStops(new Map(s))}
            activePlayer={v.active}
            step={v.step}
            turn={v.turn}
            priority={props.priority}
            perOpponent={st.perOpponent}
            onPerOpponent={st.setPerOpponent}
            pick={props.pickStep}
            dayNight={v.dayNight}
            spectating={props.spectating}
          />
          {!props.spectating && (
            <>
              <div className="strip-actions">
                <button className="btn small" onClick={() => void st.save()} title="Use these stops in every new game (per seat, in turn order after you)">Save stops</button>
                <button className="btn small ghost" onClick={() => void st.reset()}>Reset</button>
              </div>
              <HoldPriority on={st.holdPriority} onChange={st.setHoldPriority} />
            </>
          )}
        </div>
      </div>

      {props.windows?.({
        now: cardNow,
        onMenu: openMenu,
        onCardClick: props.onCardClick,
        playable: props.playable,
        selectable: props.selectable,
        chosen: props.chosen,
      })}
      {pops.map((pop, i) => {
        const owner = seatOf(pop.owner);
        if (!owner) return null;
        const table: TableCards = { now: cardNow, onMenu: openMenu, onCardClick: props.onCardClick, playable: props.playable, selectable: props.selectable, chosen: props.chosen };
        const close = () => setPops((all) => all.filter((p) => popKey(p) !== popKey(pop)));
        return (
          <ZoneWindow
            key={popKey(pop)}
            owner={pop.owner}
            zone={pop.zone}
            whose={pop.owner === me ? "Your" : `${owner.name}'s`}
            cards={pop.zone === "graveyard" ? owner.graveyard : pop.zone === "exile" ? owner.exile : owner.libraryTop ? [owner.libraryTop] : []}
            viewer={me}
            nameOf={nameOf}
            table={table}
            index={i}
            front={frontPop === popKey(pop)}
            onFocus={() => setFrontPop(popKey(pop))}
            onClose={close}
            onExpand={pop.zone === "library" ? undefined : () => (close(), setZone({ owner: pop.owner, zone: pop.zone as ZoneName }))}
            onMoveCards={props.onMoveCards}
          />
        );
      })}
      {zone && zonePlayer && (
        <ZoneViewer
          title={`${zone.owner === me ? "Your" : zonePlayer.name + "'s"} ${ZONE_TITLES[zone.zone]}`}
          cards={zone.zone === "graveyard" ? zonePlayer.graveyard : zone.zone === "exile" ? zonePlayer.exile : zonePlayer.command}
          viewer={me}
          nameOf={nameOf}
          onClose={() => setZone(null)}
          onPopOut={zone.zone === "graveyard" || zone.zone === "exile" ? () => popOut(zone.owner, zone.zone as PopZone) : undefined}
          {...(zone.zone === "command" ? commandZoneProps(zonePlayer, (kind) => setPiece({ owner: zonePlayer.id, kind })) : {})}
          onCardClick={props.onCardClick}
          playable={props.playable}
          selectable={props.selectable}
          chosen={props.chosen}
          onMenu={openMenu}
        />
      )}
      {piece && seatOf(piece.owner) && (
        <PieceWindow key={`${piece.owner}:${piece.kind}`} player={seatOf(piece.owner)!} kind={piece.kind} viewer={me} onClose={() => setPiece(null)} />
      )}
      {props.peek && (
        <ZoneViewer
          title={props.peek.title}
          cards={props.peek.cards}
          loading={props.peek.loading}
          expect={props.peek.expect}
          topFirst
          viewer={me}
          nameOf={nameOf}
          onClose={props.peek.onClose}
          onMenu={openMenu}
        />
      )}
      <StackArrows view={v} colorOf={colorOf} />
      <CombatArrows view={v} colorOf={colorOf} />
      {attackDrag.overlay}
      <TopLayer><HoverZoom preview={menu || inspect || dragging ? null : preview} /></TopLayer>
      {inspect && (
        <CardInspect
          card={findCard(v, inspect.id) ?? inspect}
          loadDetails={props.detailsFor}
          ownerName={seatOf(inspect.owner)?.name ?? inspect.owner}
          onClose={() => setInspect(null)}
        />
      )}
      {/* Inside an open dialog (the zone viewer) so it shows above it: dialogs sit on the top layer. */}
      {menu && <TopLayer><ContextMenu menu={menu} onClose={() => setMenu(null)} /></TopLayer>}
    </SeatColorContext.Provider>
    </PreviewContext.Provider>
    </MarkContext.Provider>
  );
}

/** Hold priority: after you cast a spell or activate an ability, keep priority instead of passing. */
function HoldPriority({ on, onChange }: { on: boolean; onChange: (on: boolean) => void }) {
  const hint = useKeyHint("holdPriority");
  return (
    <button
      className={`ps-hold${on ? " on" : ""}`}
      aria-pressed={on}
      title={`${on ? "On: you keep priority after you cast or activate something, so you can do more before passing." : "Off: casting or activating something passes priority."}${hint}`}
      onClick={() => onChange(!on)}
    >
      Hold priority
      <span className="ps-toggle"><i /></span>
      <Kbd action="holdPriority" />
    </button>
  );
}

const NONE: Set<number> = new Set();

/** A card's current view anywhere on the table (it may have changed since a menu opened). */
export function findCard(v: GameView, id: number): CardView | undefined {
  for (const p of v.players) for (const z of [p.hand, p.battlefield, p.graveyard, p.exile, p.command]) {
    const c = z.find((x) => x.id === id);
    if (c) return c;
  }
  return v.stack.find((s) => s.card?.id === id)?.card;
}
