// Card tiles for the game table: Scryfall images, card backs for hidden cards, styled tiles for
// tokens, and the hover preview shared across the table.
import { createContext, useContext, useEffect, useState, useSyncExternalStore, type ReactNode } from "react";
import { exileLines } from "./exileStatus";
import { CardImg, CardNone, CardWait } from "../components/CardImg";
import { ManaCost } from "../components/ManaCost";
import { cached, cachedPrintingOf, cachedTokenArt, cardLookup, imageUrl, lookupVersion, onLookup, printingPending, resolve, tokenArt, wantCard, wantPrinting, type CardLookup, type ScryCard } from "../scryfall";
import { CounterBadges } from "./Counters";
import { CopyMark } from "./CopyMark";
import { ChangedMarks } from "./ChangedMarks";
import { GainedMarks, keywordRows } from "./GainedMarks";
import { artOf, cardStates, isFaceDownPermanent, stateLines, type CardView, type StateKind } from "./view";

/** Loads Scryfall data for these card names once; re-renders when it arrives. */
export function useCardData(names: string[]) {
  const [, setVersion] = useState(0);
  const key = names.join("|");
  useEffect(() => {
    let live = true;
    resolve(names.map((name) => ({ name, quantity: 1, board: "main" as const })))
      .catch(() => [])
      .finally(() => live && setVersion((v) => v + 1));
    return () => {
      live = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key]);
}

/**
 * How looking up this card on Scryfall is going; starts it if nobody has. With `art` (the owner's
 * printing), also fetches that printing, and it's "loading" until that's in.
 */
export function useCardLookup(name: string | undefined, art?: string): CardLookup {
  useSyncExternalStore(onLookup, lookupVersion);
  const state = name ? cardLookup(name) : "missing";
  useEffect(() => {
    if (name && state === "loading") wantCard(name);
  }, [name, state]);
  useEffect(() => {
    if (name && art) wantPrinting(name, art);
  }, [name, art]);
  return name && art && printingPending(name, art) ? "loading" : state;
}

/**
 * Scryfall's card for a table card: its owner's printing (`art`) once that's in, else by its name.
 * While that printing is on its way, nothing: not another printing first, swapped for the right
 * one a moment later. It's asked for here; `useTableCards` re-renders when it comes in.
 */
export function tableCard(name: string, art?: string): ScryCard | undefined {
  if (art) {
    const hit = cachedPrintingOf(name, art);
    if (hit) return hit;
    if (printingPending(name, art)) {
      wantPrinting(name, art);
      return undefined;
    }
  }
  return cached({ name, quantity: 1, board: "main" });
}

/** A table card's printing is still on its way (see `tableCard`). */
export const printingOnItsWay = (card: { name?: string; art?: string; hidden?: boolean; token?: boolean }) =>
  !!card.name && !!card.art && !card.hidden && !card.token && printingPending(card.name, card.art);

/** Re-renders when a card's Scryfall data, or its owner's printing, comes in. */
export function useTableCards() {
  useSyncExternalStore(onLookup, lookupVersion);
}

/** The card's image: in `art`, its owner's printing, when that's in; else by its name. */
export function cardImage(name: string | undefined, size: "small" | "normal" | "large" = "normal", art?: string) {
  if (!name) return undefined;
  const sc = tableCard(name, art);
  return sc && imageUrl(sc, size);
}

// ---- Hover preview -----------------------------------------------------------------------------

export interface Preview {
  card: CardView;
  /** Shown under the image, e.g. who can see a face-down card. */
  note?: string;
  /** Why it's in exile and what can be done with it, explained in full. */
  status?: string[];
}
export const PreviewContext = createContext<(p: Preview | null) => void>(() => {});
/** A player's seat color, for marks that name players (who goaded a creature). */
export const SeatColorContext = createContext<(id: string) => string>(() => "#888");
export const usePreview = () => useContext(PreviewContext);

// ---- Tiles -------------------------------------------------------------------------------------

/** Magic's card back, from Scryfall (shown under Wizards' Fan Content Policy, like the card images). */
export const CARD_BACK_URL = "https://backs.scryfall.io/normal/0/a/0aeebaf5-8c7d-4636-9e82-8c27447861f7.jpg";

export function CardBack({ label }: { label?: string }) {
  return (
    <div className="card-back" role="img" aria-label={label ?? "Face-down card"}>
      <img src={CARD_BACK_URL} alt="" draggable={false} loading="lazy" />
    </div>
  );
}

/** The face of a card at any size. Width comes from the parent (`--cw`). */
export function CardFace({ card, size = "normal", knownFaceDown, asToken }: { card: CardView; size?: "small" | "normal"; knownFaceDown?: boolean; asToken?: boolean }) {
  // On the table a face-down permanent shows its token even to those who can see it (its face is tucked under it).
  if (card.hidden || (asToken && isFaceDownPermanent(card))) {
    const spec = faceDownSpec(card);
    return spec ? <FaceDownFace spec={spec} /> : <CardBack />;
  }
  const shown = artOf(card);
  if (shown.token) return <TokenFace card={shown} />;
  return <NamedFace card={shown} size={size} knownFaceDown={knownFaceDown} />;
}


function NamedFace({ card, size, knownFaceDown }: { card: CardView; size: "small" | "normal"; knownFaceDown?: boolean }) {
  const name = card.name ?? "";
  const lookup = useCardLookup(card.name, card.art);
  // Not another printing's art while the owner's is on its way.
  const src = lookup === "loading" ? undefined : cardImage(card.name, size, card.art);
  return (
    <div className={`card-face${knownFaceDown ? " known-facedown" : ""}`}>
      {src ? (
        <CardImg src={src} name={name} alt={name} draggable={false} loading="lazy" />
      ) : lookup === "loading" ? (
        <CardWait name={name} />
      ) : (
        <CardNone name={name} onRetry={lookup === "failed" ? () => wantCard(name, true) : undefined} />
      )}
    </div>
  );
}

/** A token's Scryfall art if it's been found (see `tokenArt`), for previews and the stack. */
export function tokenImage(card: CardView): string | undefined {
  const fd = faceDownSpec(card);
  if (fd) return cachedTokenArt(fd) ?? undefined;
  card = artOf(card);
  return card.token && card.name ? cachedTokenArt(tokenSpec(card)) ?? undefined : undefined;
}

const tokenSpec = (card: CardView) => ({ name: card.name ?? "Token", key: card.tokenKey, set: card.tokenSet, number: card.tokenNumber, art: card.tokenArt });

/** A token's Scryfall art: a URL, null (none found) or undefined (still looking). */
function useTokenArt(spec: ReturnType<typeof tokenSpec>) {
  const [url, setUrl] = useState(() => cachedTokenArt(spec));
  useEffect(() => {
    let live = true;
    const known = cachedTokenArt(spec);
    setUrl(known);
    if (known === undefined) void tokenArt(spec).then((u) => live && setUrl(u ?? null));
    return () => {
      live = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [spec.name, spec.key, spec.set, spec.number, spec.art]);
  return url;
}

/** Scryfall's names for the tokens Forge pictures face-down permanents as (`faceDownKey` "t:morph|KTK|11"). */
const FACE_DOWN_TOKENS: Record<string, string> = { morph: "Morph", manifest: "Manifest", cloaked: "A Mysterious Creature" };

/**
 * A face-down permanent: the Morph, Manifest or disguise/cloak token it's pictured
 * as, from the set that turned it face down.
 */
export function faceDownSpec(card: CardView) {
  if (!isFaceDownPermanent(card) || !card.faceDownKey) return undefined;
  const kind = /^t:([a-z]+)\|/.exec(card.faceDownKey)?.[1];
  const name = kind && FACE_DOWN_TOKENS[kind];
  return name ? { name, key: card.faceDownKey, set: card.faceDownSet, number: card.faceDownNumber, art: undefined } : undefined;
}

/** A face-down permanent's token art, the card back until it's found (or if there's none). */
function FaceDownFace({ spec }: { spec: ReturnType<typeof tokenSpec> }) {
  const url = useTokenArt(spec);
  if (!url) return <CardBack />;
  return (
    <div className="card-face">
      <CardImg src={url} name={spec.name} alt={`Face-down card (${spec.name})`} draggable={false} loading="lazy" />
    </div>
  );
}

/** A token: its Scryfall art once found, a styled tile until then (or if Scryfall has none). */
function TokenFace({ card }: { card: CardView }) {
  const spec = tokenSpec(card);
  const url = useTokenArt(spec);
  if (url) {
    return (
      <div className="card-face">
        <CardImg src={url} name={card.name ?? "Token"} alt={`${card.name} token`} draggable={false} loading="lazy" />
      </div>
    );
  }
  return (
    <div className={`token-tile${url === undefined ? " shimmer" : ""}`}>
      <span className="token-name">{card.name}</span>
      <span className="token-type">Token {card.typeLine ?? card.types?.join(" ")}</span>
    </div>
  );
}

/** What's printed on the card (front face), from Scryfall: mana cost and P/T. */
function printed(name: string | undefined) {
  const sc = name ? cached({ name, quantity: 1, board: "main" }) : undefined;
  if (!sc) return undefined;
  const face = sc.card_faces?.[0];
  return { cost: sc.mana_cost || face?.mana_cost, power: sc.power ?? face?.power, toughness: sc.toughness ?? face?.toughness };
}

/** The mana cost, large, over the printed one (cards in hand), so it reads at a glance. */
export function CostOverlay({ card }: { card: CardView }) {
  if (card.hidden || card.token) return null;
  const cost = printed(card.name)?.cost;
  if (!cost) return null;
  return (
    <span className="cost-ov" aria-label={`Mana cost ${cost}`}>
      <ManaCost cost={cost} />
    </span>
  );
}

/**
 * Power / toughness, large, over the printed P/T box. On the battlefield it's the current value
 * (counters and effects included), green when above what's printed and red when below.
 */
export function PTOverlay({ card }: { card: CardView }) {
  // A token's base P/T is in Forge's token key ("t:r_1_1_goblin|…"); a name lookup could find another token's.
  const tokenBase = /^t:[a-z]+_(\d+)_(\d+)_/.exec(card.tokenKey ?? "");
  const shown = artOf(card);
  const inPlay = card.zone === "battlefield";
  // Face down on the battlefield it's a plain 2/2: what's printed on its hidden face doesn't count.
  const p = card.hidden || (inPlay && card.faceDown) ? undefined : shown.token ? (tokenBase ? { power: tokenBase[1], toughness: tokenBase[2] } : undefined) : printed(shown.name);
  const power = inPlay ? card.power : p?.power;
  const toughness = inPlay ? card.toughness : p?.toughness;
  if (power === undefined || toughness === undefined) return null;
  if (inPlay && !card.types?.includes("Creature")) return null; // an uncrewed vehicle's P/T isn't in play
  const base = (v: string | undefined) => (v !== undefined && /^\d+$/.test(v) ? Number(v) : undefined);
  const cmp = (now: number | string, was: number | undefined) =>
    typeof now !== "number" || was === undefined || card.hidden ? "" : now > was ? " up" : now < was ? " down" : "";
  const flag = inPlay ? cmp(power, base(p?.power)) || cmp(toughness, base(p?.toughness)) : "";
  // Damaged: the toughness it has left, in red (a 3/3 with 2 damage shows 3/1).
  const damage = inPlay && typeof toughness === "number" ? card.damage ?? 0 : 0;
  const title = [
    damage > 0 && `${toughness} toughness, ${damage} damage marked: ${toughness as number - damage} left this turn`,
    inPlay && p?.power !== undefined && `Printed ${p.power}/${p.toughness}`,
  ].filter(Boolean).join(". ");
  return (
    <span className={`pt-ov${flag}${shown.token || card.hidden ? " tile" : ""}`} title={title || undefined}>
      {power}/{damage > 0 ? <span className="pt-hurt">{(toughness as number) - damage}</span> : toughness}
    </span>
  );
}

/** Whether PTOverlay shows a P/T box at the card's bottom right on the battlefield. */
function ptShown(card: CardView): boolean {
  return card.zone === "battlefield" && !!card.types?.includes("Creature") && card.power !== undefined && card.toughness !== undefined;
}

/** What clicking a faded, sacrificed Treasure does. */
export function ghostHint(card: CardView): string {
  return card.ghost === "rewind"
    ? `Click to rewind to before you sacrificed ${card.name ?? "it"} (it set something off, so this is a rewind)`
    : `Click to bring ${card.name ?? "it"} back and take back its unspent mana`;
}

/** The votes this permanent has so far: a dot in each voter's color, and the count. */
function VoteMarks({ votes }: { votes: string[] }) {
  const colorOf = useContext(SeatColorContext);
  return (
    <span className="vote-marks" title={`${votes.length} vote${votes.length === 1 ? "" : "s"}`}>
      {votes.map((id, i) => <i key={i} style={{ background: colorOf(id) }} />)}
      <b>{votes.length}</b>
    </span>
  );
}

export function CardBadges({ card }: { card: CardView }) {
  return (
    <>
      <PTOverlay card={card} />
      <CounterBadges counters={card.counters} rightRows={keywordRows(card)} ptShown={ptShown(card)} />
      <GainedMarks gained={card.gained?.filter((g) => !g.mutateTrigger)} own={card.keywords} affected={card.affected} battlefield={card.zone === "battlefield"} textCovered={card.abilityText !== undefined} />
      <ChangedMarks card={card} />
      {card.undoMana && <span className="undo-mana" title="Click to untap it: its mana hasn't been spent">↺</span>}
      {card.convoked && (
        <span className="convoked" title={`Tapped to pay {${card.convoked}}. Click it to take it back.`}>
          <ManaCost cost={`{${card.convoked}}`} font />
        </span>
      )}
      {card.votes && card.votes.length > 0 && <VoteMarks votes={card.votes} />}
      {card.ghost && <span className="undo-mana" title={ghostHint(card)}>↺</span>}
      {card.commander && <span className="crown" title="Commander">♛</span>}
      {card.ringBearer && <span className="ring-bearer" title="Ring-bearer: the Ring tempted its controller and they chose it">💍</span>}
      {card.faceDown && !card.hidden && <span className="fd-eye" title="Face down. You can see it.">👁</span>}
      <ExileRibbon card={card} />
      <StateRibbons card={card} />
      <CopyMark card={card} />
    </>
  );
}

/** Who can see a face-down card, phrased for the viewer. */
export function faceDownNote(card: CardView, viewer: string, nameOf: (id: string) => string): string | undefined {
  if (!card.faceDown) return undefined;
  if (!card.hidden) {
    const others = (card.visibleTo ?? []).filter((id) => id !== viewer).map(nameOf);
    return `Face down. Only you${others.length ? " and " + others.join(", ") : ""} can see it.`;
  }
  const who = (card.visibleTo ?? []).map(nameOf);
  return who.length ? `Face down. Only ${who.join(" and ")} can see it.` : "Face down. Nobody can see it.";
}

export function previewFor(card: CardView, viewer: string, nameOf: (id: string) => string): Preview {
  const status = card.zone === "exile" ? exileLines(card, viewer, nameOf).map((l) => l.long) : card.zone === "battlefield" && !card.mergedInto ? stateLines(card, nameOf, viewer) : [];
  return { card, note: faceDownNote(card, viewer, nameOf), status: status.length ? status : undefined };
}

const STATE_WORD: Record<StateKind, string> = { phased: "Phased out", goaded: "Goaded", suspected: "Suspected", saddled: "Saddled", exerted: "Exerted" };

/**
 * On a permanent: ribbons for its states (phased out, goaded with a dot per goader in their seat
 * color, suspected, saddled, exerted), and for a mutated creature how many cards it is. Two at
 * most; the second says how many more there are. The hover says what each means.
 */
function StateRibbons({ card }: { card: CardView }) {
  const colorOf = useContext(SeatColorContext);
  if (card.zone !== "battlefield" || card.mergedInto) return null;
  const kinds = cardStates(card);
  const items: ReactNode[] = kinds.map((k) => (
    <span key={k} className={`state-ribbon sr-${k}`}>
      {k === "goaded" && card.goadedBy?.map((id) => <i key={id} style={{ background: colorOf(id) }} />)}
      {STATE_WORD[k]}
    </span>
  ));
  if (card.merged?.length) items.push(<span key="mutated" className="state-ribbon sr-mutated">Mutated · {card.merged.length + 1} cards</span>);
  if (!items.length) return null;
  const shown = items.length > 2 ? [items[0], <span key="more" className="state-ribbon sr-more">{STATE_WORD[kinds[1]] ?? "Mutated"} +{items.length - 2}</span>] : items;
  return <span className="state-ribbons">{shown}</span>;
}

/** On an exiled card: its most important status (suspended, foretold, can play…), the rest on hover. */
function ExileRibbon({ card }: { card: CardView }) {
  const first = card.zone === "exile" ? card.exileStatus?.[0] : undefined;
  if (!first) return null;
  // Names aren't needed for the ribbon's words, only for the longer lines.
  const line = exileLines({ owner: card.owner, exileStatus: [first] }, "", (id) => id)[0];
  return <span className={`exile-ribbon er-${line.kind}`}>{line.ribbon}</span>;
}

/** Under an exiled card's name: a short line for each of its statuses. */
export function ExileCaption({ card, viewer, nameOf }: { card: CardView; viewer: string; nameOf: (id: string) => string }) {
  if (card.zone !== "exile" || !card.exileStatus?.length) return null;
  return <>{exileLines(card, viewer, nameOf).map((l, i) => <small key={i} className="exile-line">{l.short}</small>)}</>;
}
