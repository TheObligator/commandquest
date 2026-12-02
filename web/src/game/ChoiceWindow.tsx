// The window every choice opens in (Fact or Fiction's piles, scry, picking cards, Forge's other
// questions): a floating window in the stack window's style that you drag by its title bar and
// resize from its corner, over a dimmed table so it's clear the game is waiting on you. It isn't a
// modal dialog, so reveal windows and the hover zoom still open above it, as their own windows.
// Esc or × hides it ("Look at the table"); the Decision panel brings it back.
//
// Cards in it can be moved between zones (piles, top and bottom of the library…) with
// `useCardMoves`: click one to move it, drag it, or drag a box around several (or Shift/⌘-click
// them) and drag them together.
import { useEffect, useRef, useState, type ReactNode } from "react";
import { createPortal } from "react-dom";
import { CardImg } from "../components/CardImg";
import { cardImage, useCardData, usePreview } from "./cards";
import { type Area, useFloatingBox } from "./floatingBox";
import type { CardView } from "./view";

export { placeIn } from "./cardMoves";

const BOX_KEY = "cq.choice.box";
/** First time: centered near the top of the screen. */
const firstBox = (wide: boolean, compact: boolean) => (area: Area) => {
  const w = Math.min(compact ? 460 : wide ? 860 : 600, area.w - 32);
  return { x: Math.max(8, (area.w - w) / 2), y: Math.max(8, Math.round(area.h * 0.08)), w, h: Math.min(compact ? 300 : 560, area.h - 40) };
};

/** Who the choice comes from, as the title bar's chip: "Your spell", "Alex's spell". */
export interface ChoiceFrom {
  player: string;
  viewer: string;
  nameOf: (id: string) => string;
  colorOf: (id: string) => string;
}

export function ChoiceWindow(props: {
  title: string;
  /** Under the title: what to do. */
  sub?: ReactNode;
  /** The card asking (its art in the title bar; hover it to see it). */
  source?: CardView;
  from?: ChoiceFrom;
  children: ReactNode;
  /** The buttons along the bottom. */
  buttons: ReactNode;
  onHide: () => void;
  wide?: boolean;
  /** A short question (yes / no): a smaller window, remembered on its own. */
  compact?: boolean;
  className?: string;
}) {
  const { box, ref, startDrag, onResizeEnd } = useFloatingBox(`${BOX_KEY}${props.wide ? ".wide" : props.compact ? ".compact" : ""}`, firstBox(!!props.wide, !!props.compact));
  const setPreview = usePreview();
  const hide = useRef(props.onHide);
  hide.current = props.onHide;
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape" && !document.querySelector("dialog[open]")) {
        e.preventDefault();
        hide.current();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);
  const src = props.source && !props.source.hidden && props.source.name ? props.source : undefined;
  useCardData(src?.name ? [src.name] : []);
  const art = src ? cardImage(src.name, "small", src.art) : undefined;
  const from = props.from;
  const spell = src?.types?.some((t) => t === "Instant" || t === "Sorcery");
  const chip = from && `${from.player === from.viewer ? "Your" : `${from.nameOf(from.player)}'s`} ${spell ? "spell" : src ? "card" : "choice"}`;
  return createPortal(
    <>
      <div className="choice-dim" aria-hidden />
      <div
        ref={ref}
        className={`choice-window${props.className ? ` ${props.className}` : ""}`}
        style={{ left: box.x, top: box.y, width: box.w, height: box.h }}
        onPointerUp={onResizeEnd}
        role="dialog"
        aria-label={props.title}
      >
        <header className="stk-head" onPointerDown={startDrag} title="Drag to move. Resize from the bottom-right corner.">
          <span className="stk-grip" aria-hidden>⠿</span>
          {src && art && (
            <CardImg tiny className="cw-src" name={src.name ?? ""} src={art} alt="" onMouseEnter={() => setPreview({ card: src })} onMouseLeave={() => setPreview(null)} />
          )}
          <h3 title={props.title}>{props.title}</h3>
          {from && chip && (
            <span className="cw-from" style={{ "--seat": from.colorOf(from.player) } as React.CSSProperties}>
              <b aria-hidden />
              {chip}
            </span>
          )}
          <button className="rw-close" aria-label="Hide (look at the table)" title="Hide: look at the table (Esc)" onClick={props.onHide}>×</button>
        </header>
        {props.sub && <div className="cw-sub">{props.sub}</div>}
        <div className="cw-body">{props.children}</div>
        <div className="cw-btns">{props.buttons}</div>
      </div>
    </>,
    document.body,
  );
}

// ---- Moving cards between zones ---------------------------------------------------------------

const DRAG = "text/x-choice-cards";

/**
 * Cards in zones you can move them between. `move(ids, zone, index)` puts them in `zone` before the
 * card now at `index` (the end when undefined). Returns props for each zone's element and each
 * card's element, the selection, and the box being dragged (render `marquee` in the window body).
 */
export function useCardMoves<Z extends string>(opts: {
  move: (ids: number[], zone: Z, index?: number) => void;
  /** A plain click: where the card goes (another pile), or nothing. */
  clickTo?: (id: number) => Z | null;
  /** Ordered zones get an insertion point where you drop; unordered ones just take the cards. */
  ordered?: (zone: Z) => boolean;
  /** Only these can be moved (others show, but stay put). */
  movable?: (id: number) => boolean;
}) {
  const [selected, setSelected] = useState<Set<number>>(new Set());
  const [over, setOver] = useState<{ zone: Z; index?: number } | null>(null);
  const [box, setBox] = useState<{ x: number; y: number; w: number; h: number } | null>(null);
  const can = (id: number) => opts.movable?.(id) ?? true;

  /** Where a drop at (x, y) lands in this zone: before the first card it's left of / above. */
  const indexAt = (el: HTMLElement, x: number, y: number) => {
    const cards = [...el.querySelectorAll<HTMLElement>("[data-move-id]")];
    for (let i = 0; i < cards.length; i++) {
      const r = cards[i].getBoundingClientRect();
      if (y < r.top || (y <= r.bottom && x < r.left + r.width / 2)) return i;
    }
    return cards.length;
  };

  const zone = (z: Z) => ({
    "data-move-zone": z,
    onDragOver: (e: React.DragEvent<HTMLElement>) => {
      if (!e.dataTransfer.types.includes(DRAG)) return;
      e.preventDefault();
      e.dataTransfer.dropEffect = "move";
      const index = opts.ordered?.(z) ? indexAt(e.currentTarget, e.clientX, e.clientY) : undefined;
      if (over?.zone !== z || over.index !== index) setOver({ zone: z, index });
    },
    onDragLeave: (e: React.DragEvent<HTMLElement>) => {
      if (!e.currentTarget.contains(e.relatedTarget as Node | null)) setOver(null);
    },
    onDrop: (e: React.DragEvent<HTMLElement>) => {
      e.preventDefault();
      setOver(null);
      let ids: number[] = [];
      try {
        ids = JSON.parse(e.dataTransfer.getData(DRAG));
      } catch {
        return;
      }
      if (!ids.length) return;
      const index = opts.ordered?.(z) ? indexAt(e.currentTarget, e.clientX, e.clientY) : undefined;
      opts.move(ids, z, index);
      setSelected(new Set());
    },
  });

  const card = (id: number) => ({
    "data-move-id": id,
    draggable: can(id),
    onDragStart: (e: React.DragEvent) => {
      // A selected card takes the whole selection with it.
      const ids = selected.has(id) ? [...selected].filter(can) : [id];
      e.dataTransfer.setData(DRAG, JSON.stringify(ids));
      e.dataTransfer.effectAllowed = "move";
      if (ids.length > 1) {
        // Show how many are coming along.
        const ghost = document.createElement("div");
        ghost.className = "cw-drag-count";
        ghost.textContent = `${ids.length} cards`;
        document.body.appendChild(ghost);
        e.dataTransfer.setDragImage(ghost, 30, 14);
        setTimeout(() => ghost.remove());
      }
    },
    onDragEnd: () => setOver(null),
    onClick: (e: React.MouseEvent) => {
      if (!can(id)) return;
      if (e.shiftKey || e.metaKey || e.ctrlKey) {
        setSelected((s) => {
          const n = new Set(s);
          if (n.has(id)) n.delete(id);
          else n.add(id);
          return n;
        });
        return;
      }
      const to = opts.clickTo?.(id);
      if (to == null) return;
      // Clicking one of several selected cards moves them all.
      opts.move(selected.has(id) ? [...selected].filter(can) : [id], to);
      setSelected(new Set());
    },
  });

  /** On the window body: press on empty space and drag to box-select cards. */
  const onPointerDown = (e: React.PointerEvent<HTMLElement>) => {
    if (e.button !== 0 || (e.target as HTMLElement).closest("[data-move-id], button, input, a")) return;
    const root = e.currentTarget;
    const sx = e.clientX;
    const sy = e.clientY;
    const add = e.shiftKey || e.metaKey || e.ctrlKey ? new Set(selected) : new Set<number>();
    let moved = false;
    const pick = (x: number, y: number) => {
      const l = Math.min(sx, x), t = Math.min(sy, y), r = Math.max(sx, x), b = Math.max(sy, y);
      const next = new Set(add);
      for (const el of root.querySelectorAll<HTMLElement>("[data-move-id]")) {
        const c = el.getBoundingClientRect();
        const id = Number(el.dataset.moveId);
        if (c.right > l && c.left < r && c.bottom > t && c.top < b && can(id)) next.add(id);
      }
      setSelected(next);
      setBox({ x: l, y: t, w: r - l, h: b - t });
    };
    const onMove = (ev: PointerEvent) => {
      if (!moved && Math.hypot(ev.clientX - sx, ev.clientY - sy) < 4) return;
      moved = true;
      pick(ev.clientX, ev.clientY);
    };
    const onUp = () => {
      window.removeEventListener("pointermove", onMove);
      window.removeEventListener("pointerup", onUp);
      setBox(null);
      if (!moved) setSelected(add); // a click on empty space clears the selection
    };
    window.addEventListener("pointermove", onMove);
    window.addEventListener("pointerup", onUp);
  };

  const marquee = box && createPortal(<div className="marquee" style={{ left: box.x, top: box.y, width: box.w, height: box.h }} />, document.body);
  return { zone, card, selected, over, onPointerDown, marquee, clear: () => setSelected(new Set()) };
}
