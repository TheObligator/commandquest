// What a player is or has besides their cards, in their board's header: the initiative, the monarch,
// the city's blessing, speed, the Ring (and their Ring-bearer), the dungeon they're in, dungeons
// they've completed and their emblems. Each chip shows the real game piece's art (Scryfall prints
// them as tokens or extras) and previews it on hover. The dungeon and the Ring open a floating
// window: the dungeon's map with the room the player is in, or the Ring's abilities they've unlocked.
import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { cachedTokenArt, tokenArt, type TokenSpec } from "../scryfall";
import { usePreview } from "./cards";
import { type Area, useFloatingBox } from "./floatingBox";
import { dungeonDepth } from "./dungeon";
import { pilesOf } from "./piles";
import type { CardView, Designations, DungeonRoom, PlayerView } from "./view";

/** Scryfall printings of the game pieces (set, collector number); the face is found by name. */
const PRINTS: Record<string, [string, string]> = {
  "The Initiative": ["tclb", "20"],
  Undercity: ["tclb", "20"],
  "The Monarch": ["tfrc", "17"],
  "The Ring": ["tltr", "H13"],
  "City's Blessing": ["tcmm", "49"],
  "Start Your Engines!": ["tdft", "14"],
  "Max Speed!": ["tdft", "14"],
  Day: ["tmid", "19"],
  Night: ["tmid", "19"],
  "Tomb of Annihilation": ["tafr", "22"],
  "Lost Mine of Phandelver": ["tafr", "21"],
  "Dungeon of the Mad Mage": ["tafr", "20"],
};

/** The dungeons you can venture into, and the fewest ventures that finish each. */
export const DUNGEON_VENTURES: Record<string, number> = {
  "Tomb of Annihilation": 3,
  "Lost Mine of Phandelver": 4,
  Undercity: 5,
  "Dungeon of the Mad Mage": 7,
};

const spec = (name: string): TokenSpec => {
  const p = PRINTS[name];
  return { name, set: p?.[0], number: p?.[1] };
};

/** A card to preview a game piece with (its Scryfall art, found like a token's). */
export function pieceCard(name: string, owner: string): CardView {
  const p = PRINTS[name];
  let id = 0;
  for (const ch of name) id = (id * 31 + ch.charCodeAt(0)) | 0;
  return { id: -Math.abs(id) - 1, owner, controller: owner, zone: "command", name, token: true, tokenSet: p?.[0], tokenNumber: p?.[1] };
}

function usePieceArt(name: string): string | undefined {
  const [url, setUrl] = useState<string | null | undefined>(() => cachedTokenArt(spec(name)));
  useEffect(() => {
    let live = true;
    const known = cachedTokenArt(spec(name));
    setUrl(known);
    if (known === undefined) void tokenArt(spec(name)).then((u) => live && setUrl(u ?? null));
    return () => {
      live = false;
    };
  }, [name]);
  return url ?? undefined;
}

/** The piece's art in a small circle (its name's first letter until it loads). */
function PieceIcon({ name, glyph }: { name: string; glyph?: string }) {
  const url = usePieceArt(name);
  return url ? <img className="dz-icon" src={url} alt="" draggable={false} /> : <i className="dz-icon dz-glyph" aria-hidden>{glyph ?? name.replace(/^The /, "")[0]}</i>;
}

const RING_TEXT = [
  "Your Ring-bearer is legendary and can't be blocked by creatures with greater power.",
  "Whenever your Ring-bearer attacks, draw a card, then discard a card.",
  "Whenever your Ring-bearer becomes blocked by a creature, that creature's controller sacrifices it at end of combat.",
  "Whenever your Ring-bearer deals combat damage to a player, each opponent loses 3 life.",
];

export type PieceWindowKind = "dungeon" | "ring";

/** The chips in a player's header. */
export function DesignationChips({ p, viewer, onOpen, onEmblems }: {
  p: PlayerView;
  viewer: string;
  onOpen: (owner: string, kind: PieceWindowKind) => void;
  onEmblems: (owner: string) => void;
}) {
  const setPreview = usePreview();
  const d = p.designations;
  if (!d) return null;
  const you = p.id === viewer;
  const who = you ? "You" : p.name;
  const has = you ? "have" : "has";
  const hover = (name: string, note: string, card?: CardView) => ({
    onMouseEnter: () => setPreview({ card: card ?? pieceCard(name, p.id), note }),
    onMouseLeave: () => setPreview(null),
  });
  const dungeon = d.dungeon;
  const dungeonCard = dungeon && p.command.find((c) => c.id === dungeon.id);
  const speedName = d.speed === 4 ? "Max Speed!" : "Start Your Engines!";
  const depth = dungeon ? dungeonDepth(dungeon.rooms) : undefined;
  const emblems = p.command.filter((c) => d.emblems?.includes(c.id));
  const emblemKinds = pilesOf(emblems, () => true);
  return (
    <>
      {d.initiative && (
        <span className="dz-chip dz-gold" {...hover("The Initiative", `${who} ${has} the initiative: venture into Undercity at the start of ${you ? "your" : "their"} upkeep. Deal combat damage to ${you ? "you" : "them"} to take it.`)}>
          <PieceIcon name="The Initiative" />Initiative
        </span>
      )}
      {d.monarch && (
        <span className="dz-chip dz-gold" {...hover("The Monarch", `${who} ${you ? "are" : "is"} the monarch: draw a card at the start of ${you ? "your" : "their"} end step. Deal combat damage to ${you ? "you" : "them"} to become the monarch.`)}>
          <PieceIcon name="The Monarch" glyph="👑" />Monarch
        </span>
      )}
      {dungeon && (
        <button className="dz-chip dz-stone" onClick={() => onOpen(p.id, "dungeon")} {...hover(dungeon.name, `${who}: ${dungeon.room ? `in ${dungeon.room}` : "entering"}. Click for the map.`, dungeonCard && { ...dungeonCard, ...pieceCard(dungeon.name, p.id), id: dungeonCard.id })}>
          <PieceIcon name={dungeon.name} glyph="⛫" />
          {dungeon.name}{dungeon.room && <> · <b>{dungeon.room}</b></>}
          {depth && dungeon.room && <small>{(depth.get(dungeon.room) ?? 0) + 1}/{Math.max(...depth.values()) + 1}</small>}
        </button>
      )}
      {!!d.completed?.length && (
        <span className="dz-chip dz-stone" title={`Dungeons ${you ? "you've" : `${p.name} has`} completed: ${d.completed.join(", ")}`}>
          ⛫ {d.completed.length} done
        </span>
      )}
      {d.ring && (
        <button
          className="dz-chip dz-ring"
          onClick={() => onOpen(p.id, "ring")}
          {...hover("The Ring", `The Ring has tempted ${you ? "you" : p.name} ${d.ring.level} time${d.ring.level === 1 ? "" : "s"}. Ring-bearer: ${d.ring.bearerName ?? "none"}. Click for its abilities.`)}
        >
          <PieceIcon name="The Ring" glyph="◯" />Ring <b>{Math.min(4, d.ring.level)}/4</b>
          {d.ring.bearerName && <small>· {shortName(d.ring.bearerName)}</small>}
        </button>
      )}
      {d.blessing && (
        <span className="dz-chip dz-blue" {...hover("City's Blessing", `${who} ${has} the city's blessing (ascend), for the rest of the game.`)}>
          <PieceIcon name="City's Blessing" />Blessing
        </span>
      )}
      {d.speed !== undefined && (
        <span className="dz-chip dz-red" {...hover(speedName, d.speed >= 4 ? `${who} ${has} max speed.` : `Speed ${d.speed}. Goes up by 1 (once a turn, up to 4) when an opponent loses life during ${you ? "your" : "their"} turn.`)}>
          <PieceIcon name={speedName} glyph="»" />{d.speed >= 4 ? "Max speed" : <>Speed <b>{d.speed}</b></>}
        </span>
      )}
      {emblemKinds.length > 0 && emblemKinds.length <= 3
        ? emblemKinds.map((pile) => (
            <button key={pile[0].id} className="dz-chip dz-stone" onClick={() => onEmblems(p.id)}
              {...hover(emblemName(pile[0].name), `${you ? "Your" : `${p.name}'s`} emblem${pile.length > 1 ? `, ×${pile.length}` : ""}. Click to see the command zone.`, pile[0])}>
              <EmblemIcon card={pile[0]} />{shortName(emblemTitle(pile[0].name))}{pile.length > 1 && <b>×{pile.length}</b>}
            </button>
          ))
        : emblemKinds.length > 0 && (
            <button className="dz-chip dz-stone" onClick={() => onEmblems(p.id)} title={`${you ? "Your" : `${p.name}'s`} emblems: ${emblemKinds.map((x) => emblemTitle(x[0].name) + (x.length > 1 ? ` ×${x.length}` : "")).join(", ")}. Click to see the command zone.`}>
              ✦ {emblems.length} emblems
            </button>
          )}
    </>
  );
}

const shortName = (n: string) => n.split(",")[0];

/** Forge names an emblem "Emblem — Elspeth, Sun's Champion": the planeswalker's name. */
export const emblemTitle = (name?: string) => (name ?? "Emblem").replace(/^Emblem\s*[—-]\s*/, "");
/** Scryfall's name for it: "Elspeth, Sun's Champion Emblem". */
export const emblemName = (name?: string) => (/^Emblem\s*[—-]/.test(name ?? "") ? `${emblemTitle(name)} Emblem` : name ?? "Emblem");

/** An emblem's art in a small circle, from its own printing when Forge knows it. */
function EmblemIcon({ card }: { card: CardView }) {
  const [url, setUrl] = useState<string | null | undefined>(undefined);
  useEffect(() => {
    let live = true;
    const s: TokenSpec = { name: emblemName(card.name), key: card.tokenKey, set: card.tokenSet, number: card.tokenNumber, art: card.tokenArt };
    const known = cachedTokenArt(s);
    setUrl(known);
    if (known === undefined) void tokenArt(s).then((u) => live && setUrl(u ?? null));
    return () => {
      live = false;
    };
  }, [card.name, card.tokenKey, card.tokenSet, card.tokenNumber, card.tokenArt]);
  return url ? <img className="dz-icon" src={url.replace("/normal/", "/art_crop/")} alt="" draggable={false} /> : <i className="dz-icon dz-glyph" aria-hidden>✦</i>;
}

const KEY = "cq.piece.box";
const place = (area: Area) => {
  const w = Math.min(640, area.w - 32);
  const h = Math.min(560, area.h - 80);
  return { x: Math.max(0, (area.w - w) / 2), y: Math.max(0, (area.h - h) / 3), w, h };
};

/** A player's dungeon map, or their Ring, in a floating window. */
export function PieceWindow({ player, kind, viewer, onClose }: { player: PlayerView; kind: PieceWindowKind; viewer: string; onClose: () => void }) {
  const { box, ref, startDrag, onResizeEnd } = useFloatingBox(KEY, place);
  const d: Designations = player.designations ?? {};
  const whose = player.id === viewer ? "Your" : `${player.name}'s`;
  const dungeon = d.dungeon;
  const title = kind === "dungeon" ? `${whose} dungeon${dungeon ? ` · ${dungeon.name}` : ""}` : `${whose} Ring`;
  const art = kind === "dungeon" ? dungeon?.name : "The Ring";
  return (
    <div ref={ref} className="reveal-window piece-window" style={{ left: box.x, top: box.y, width: box.w, height: box.h, "--seat": player.color } as React.CSSProperties} onPointerUp={onResizeEnd} role="dialog" aria-label={title}>
      <header className="stk-head" onPointerDown={startDrag} title="Drag to move. Resize from the bottom-right corner.">
        <i className="pw-dot" aria-hidden />
        <h3>{title}</h3>
        <button className="rw-close" onClick={onClose} title="Close" aria-label="Close">×</button>
      </header>
      <div className="rw-body pw-body">
        {art && <PieceImage name={art} />}
        {kind === "dungeon" ? (
          dungeon ? <DungeonMap dungeon={dungeon} who={player.id === viewer ? "You are" : `${player.name} is`} /> : <p className="pw-none">Not in a dungeon now.{d.completed?.length ? ` Completed: ${d.completed.join(", ")}.` : ""}</p>
        ) : (
          <RingPanel ring={d.ring} player={player} />
        )}
      </div>
    </div>
  );
}

function PieceImage({ name }: { name: string }) {
  const url = usePieceArt(name);
  return <div className="pw-card">{url ? <img src={url} alt={name} draggable={false} /> : <div className="pw-card-none">{name}</div>}</div>;
}

/** Choosing the next room on the map: the rooms you can go to, the one picked. */
export interface RoomPick {
  rooms: string[];
  picked?: string;
  onPick: (room: string) => void;
  /** A double-click picks it and answers. */
  onGo: (room: string) => void;
}

export function DungeonMap({ dungeon, who, choose }: { dungeon: NonNullable<Designations["dungeon"]>; who: string; choose?: RoomPick }) {
  const depth = dungeonDepth(dungeon.rooms);
  const levels: DungeonRoom[][] = [];
  for (const r of dungeon.rooms) (levels[depth.get(r.name) ?? 0] ??= []).push(r);
  const current = dungeon.rooms.find((r) => r.name === dungeon.room);
  const next = new Set(choose ? choose.rooms : current ? current.next : dungeon.room ? [] : [dungeon.rooms[0]?.name]);
  const visited = new Set(dungeon.visited);
  const mapRef = useRef<HTMLDivElement>(null);
  const [lines, setLines] = useState<{ x1: number; y1: number; x2: number; y2: number; on: boolean }[]>([]);
  useLayoutEffect(() => {
    const map = mapRef.current;
    if (!map) return;
    const measure = () => {
      const base = map.getBoundingClientRect();
      const at = (name: string) => map.querySelector<HTMLElement>(`[data-room="${CSS.escape(name)}"]`)?.getBoundingClientRect();
      const out: typeof lines = [];
      for (const r of dungeon.rooms) {
        const a = at(r.name);
        if (!a) continue;
        for (const n of r.next) {
          const b = at(n);
          if (!b) continue;
          out.push({
            x1: a.left + a.width / 2 - base.left, y1: a.bottom - base.top,
            x2: b.left + b.width / 2 - base.left, y2: b.top - base.top,
            on: r.name === dungeon.room || (visited.has(r.name) && visited.has(n)),
          });
        }
      }
      setLines(out);
    };
    measure();
    const ro = new ResizeObserver(measure);
    ro.observe(map);
    return () => ro.disconnect();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [dungeon.rooms, dungeon.room, dungeon.visited.join("|")]);
  return (
    <div className="dg-map" ref={mapRef}>
      <svg className="dg-lines" aria-hidden>
        {lines.map((l, i) => <line key={i} x1={l.x1} y1={l.y1} x2={l.x2} y2={l.y2} className={l.on ? "on" : undefined} />)}
      </svg>
      {levels.map((rooms, i) => (
        <div className="dg-level" key={i}>
          {rooms.map((r) => {
            const here = r.name === dungeon.room;
            const cls = here ? "here" : next.has(r.name) ? "next" : visited.has(r.name) ? "done" : "";
            const pickable = !!choose && choose.rooms.includes(r.name);
            const picked = pickable && choose!.picked === r.name;
            return (
              <div
                key={r.name}
                className={`dg-room ${cls}${pickable ? " pick" : ""}${picked ? " on" : ""}`}
                data-room={r.name}
                title={here ? `${who} here` : pickable ? `Venture into ${r.name} (double-click to go)` : next.has(r.name) ? "The next venture can go here" : undefined}
                role={pickable ? "option" : undefined}
                aria-selected={pickable ? picked : undefined}
                tabIndex={pickable ? 0 : undefined}
                onClick={pickable ? () => choose!.onPick(r.name) : undefined}
                onDoubleClick={pickable ? () => choose!.onGo(r.name) : undefined}
                onKeyDown={pickable ? (e) => e.key === "Enter" && choose!.onGo(r.name) : undefined}
              >
                {here && <span className="dg-tag">● {who} here</span>}
                {!here && next.has(r.name) && <span className="dg-tag dg-next">{picked ? "✓ going here" : choose ? "choose" : "next"}</span>}
                <b>{r.name}{visited.has(r.name) && !here && " ✓"}</b>
                {r.text && <span>{r.text}</span>}
              </div>
            );
          })}
        </div>
      ))}
      <p className="dg-legend">{choose ? "Click the room to venture into next. " : ""}Highlighted: the room {who.toLowerCase().startsWith("you") ? "you're" : "they're"} in. Dashed: where the next venture can go. ✓: rooms already visited.</p>
    </div>
  );
}

function RingPanel({ ring, player }: { ring: Designations["ring"]; player: PlayerView }) {
  const setPreview = usePreview();
  const level = ring?.level ?? 0;
  const bearer = ring?.bearer !== undefined ? player.battlefield.find((c) => c.id === ring.bearer) : undefined;
  return (
    <div className="rg-panel">
      <p className="rg-head">
        Tempted {level} time{level === 1 ? "" : "s"} · Ring-bearer:{" "}
        {ring?.bearerName ? (
          <b className="rg-bearer" onMouseEnter={() => bearer && setPreview({ card: bearer })} onMouseLeave={() => setPreview(null)}>{ring.bearerName}</b>
        ) : (
          <span className="pw-none">none</span>
        )}
      </p>
      {RING_TEXT.map((t, i) => (
        <div key={i} className={`rg-level${i < level ? " lit" : ""}`}>
          <i>{i + 1}</i>
          {t}
        </div>
      ))}
      <p className="dg-legend">Lit: what the Ring does for {player.name} now. Each time the Ring tempts them it gains the next one.</p>
    </div>
  );
}

/** Game pieces Forge keeps in the command zone besides dungeons and emblems. */
const PIECE_NAMES = new Set(["The Initiative", "The Monarch", "The Ring", "City's Blessing", "Start Your Engines!", "Max Speed!", "Day", "Night"]);

/**
 * The command zone viewer's sections (commander, dungeon and designations, emblems, then anything
 * else), emblems stacked like tokens, and the dungeon and the Ring opening their windows on click.
 */
export function commandZoneProps(p: PlayerView, openPiece: (kind: PieceWindowKind) => void) {
  const d = p.designations ?? {};
  const isEmblem = (c: CardView) => !!d.emblems?.includes(c.id) || /^Emblem\s*[—-]/.test(c.name ?? "");
  const isDungeon = (c: CardView) => c.id === d.dungeon?.id || !!c.types?.includes("Dungeon");
  const depth = d.dungeon ? dungeonDepth(d.dungeon.rooms) : undefined;
  return {
    sections: [
      { title: "Commander", has: (c: CardView) => !!c.commander },
      { title: "Dungeon & designations", has: (c: CardView) => isDungeon(c) || PIECE_NAMES.has(c.name ?? "") },
      { title: "Emblems", has: isEmblem },
    ],
    stacks: isEmblem,
    opens: (c: CardView) => {
      if (isDungeon(c) && c.id === d.dungeon?.id) {
        const room = d.dungeon.room;
        const at = room && depth ? ` ${(depth.get(room) ?? 0) + 1}/${Math.max(...depth.values()) + 1}` : "";
        return { label: "🗺 Open map", badge: room ? `● ${room}${at}` : undefined, open: () => openPiece("dungeon") };
      }
      if (c.name === "The Ring" && d.ring) return { label: "💍 Open", badge: `${Math.min(4, d.ring.level)}/4`, open: () => openPiece("ring") };
      return undefined;
    },
  };
}
