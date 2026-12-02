// Reading cards on the table:
// - HoverZoom: rest the pointer on a card and, after a moment, a large image of it pops up beside
//   the pointer (so the left rail doesn't need a permanent preview).
// - CardInspect: "View oracle text" from a card's right-click menu: the card image with its
//   Scryfall oracle text next to it (every face), plus what's on it in this game.
import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { manaCost, rulesText } from "../dom";
import { retryDelay, retryUrl } from "../retry";
import { cached, imageUrl, isSideways, rulings, type CardFace, type Ruling } from "../scryfall";
import { NoPicture } from "../components/CardImg";
import { Spinner, Waiting } from "../components/Spinner";
import { CardBack, cardImage, tableCard, tokenImage, useCardLookup, useTableCards, type Preview } from "./cards";
import type { CardAbility } from "./abilities";
import { AbilityMark } from "./AbilityMenu";
import { withoutGained } from "./gained";
import { AffectedList, GainedList } from "./GainedMarks";
import { ChangedBy, ChangedMarks } from "./ChangedMarks";
import { OriginalCard, copyTitle } from "./CopyMark";
import type { CardDetails } from "./useLiveGame";
import { artOf, isFaceDownPermanent, type CardView } from "./view";

/** How long the pointer rests on a card before it's shown large. */
export const HOVER_ZOOM_MS = 350;

function bigImage(card: CardView): string | undefined {
  if (card.hidden || isFaceDownPermanent(card)) return tokenImage(card); // a face-down permanent's Morph or Manifest token
  card = artOf(card);
  if (card.token) return tokenImage(card);
  const sc = card.name ? tableCard(card.name, card.art) : undefined;
  return sc && imageUrl(sc, "large");
}

/** Printed sideways (a battle, a split card): shown turned so it reads like a normal card. */
function sideways(card: CardView): boolean {
  card = artOf(card);
  if (card.hidden || isFaceDownPermanent(card) || card.token || !card.name) return false;
  const sc = cached({ name: card.name, quantity: 1, board: "main" });
  return !!sc && isSideways(sc);
}
/** The image, turned a quarter clockwise in a landscape box when the card is printed sideways. */
function Turned({ on, children }: { on: boolean; children: React.ReactNode }) {
  return on ? <span className="sideways"><span className="sideways-turn">{children}</span></span> : <>{children}</>;
}

/** Large images already asked for in this tab, so each is fetched once. */
const preloaded = new Set<string>();

/**
 * Fetches the large image of every card you can see, so hovering one shows it at once. Runs again
 * when the cards change or their Scryfall data arrives (the caller re-renders then).
 */
export function usePreloadZoom(cards: CardView[]) {
  const urls = new Set<string>();
  for (const c of cards) {
    const src = bigImage(c);
    if (src && !preloaded.has(src)) urls.add(src);
  }
  const key = [...urls].sort().join("\n");
  useEffect(() => {
    if (!key) return;
    for (const src of key.split("\n")) {
      if (preloaded.has(src)) continue;
      preloaded.add(src);
      new Image().src = src;
    }
  }, [key]);
}

/** The small image the table already has, shown enlarged until the large one is here. */
function smallImage(card: CardView): string | undefined {
  card = artOf(card);
  return card.hidden || isFaceDownPermanent(card) ? tokenImage(card) : card.token ? tokenImage(card) : cardImage(card.name, "normal", card.art);
}

/** The large image, over the small one (enlarged, with a spinner) until it arrives. */
function BigImage({ src, small, alt }: { src: string; small?: string; alt: string }) {
  const [state, setState] = useState<"loading" | "here" | "failed">("loading");
  const [attempt, setAttempt] = useState(0);
  const ref = useRef<HTMLImageElement>(null);
  useLayoutEffect(() => {
    setAttempt(0);
    setState(ref.current?.complete && ref.current.naturalWidth > 0 ? "here" : "loading");
  }, [src]);
  // Didn't load: keep trying by itself while it's open (the small image stands in meanwhile).
  useEffect(() => {
    if (state !== "failed") return;
    const t = window.setTimeout(() => (setState("loading"), setAttempt((n) => n + 1)), retryDelay(attempt));
    return () => clearTimeout(t);
  }, [state, attempt]);
  return (
    <span className={`big-img ${state}${small ? "" : " shimmer"}`}>
      {state !== "here" && small && <img className="big-img-small" src={small} alt="" />}
      <img key={attempt} ref={ref} className="big-img-full" src={retryUrl(src, attempt)} alt={alt} onLoad={() => setState("here")} onError={() => setState("failed")} />
      {state === "loading" && <span className="big-img-spin"><Spinner /></span>}
      {state === "failed" && !small && <NoPicture name={alt} />}
    </span>
  );
}

export function HoverZoom({ preview }: { preview: Preview | null }) {
  const [shown, setShown] = useState<Preview | null>(null);
  const pointer = useRef({ x: 0, y: 0 });
  const ref = useRef<HTMLDivElement>(null);
  const [pos, setPos] = useState<{ left: number; top: number } | null>(null);

  useEffect(() => {
    const move = (e: PointerEvent) => (pointer.current = { x: e.clientX, y: e.clientY });
    window.addEventListener("pointermove", move, { passive: true });
    return () => window.removeEventListener("pointermove", move);
  }, []);

  // A new card restarts the wait; leaving the card hides it. Same card id: keep showing it.
  const id = preview?.card.id;
  useEffect(() => {
    setShown(null);
    setPos(null);
    if (!preview) return;
    // Fetch the large image while waiting, so it's there when the zoom opens.
    const src = bigImage(preview.card);
    if (src) new Image().src = src;
    const t = window.setTimeout(() => setShown(preview), HOVER_ZOOM_MS);
    const hide = () => setShown(null);
    window.addEventListener("pointerdown", hide, true);
    window.addEventListener("dragstart", hide, true);
    return () => {
      clearTimeout(t);
      window.removeEventListener("pointerdown", hide, true);
      window.removeEventListener("dragstart", hide, true);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [id]);

  useLayoutEffect(() => {
    const el = ref.current;
    if (!shown || !el) return;
    // Beside the pointer, inside the window; again whenever its size changes (a note, a late image).
    const place = () => {
      const r = el.getBoundingClientRect();
      const { x, y } = pointer.current;
      const left = x + 24 + r.width < innerWidth - 8 ? x + 24 : Math.max(8, x - 24 - r.width);
      const top = Math.max(8, Math.min(y - r.height / 2, innerHeight - r.height - 8));
      setPos((p) => (p && p.left === left && p.top === top ? p : { left, top }));
    };
    place();
    const ro = new ResizeObserver(place);
    ro.observe(el);
    return () => ro.disconnect();
  }, [shown]);

  if (!shown) return null;
  const card = shown.card;
  const src = bigImage(card);
  return (
    <div ref={ref} className={`hover-zoom${src && sideways(card) ? " is-sideways" : ""}`} style={pos ?? { left: -9999, top: 0 }} aria-hidden>
      {(card.hidden || isFaceDownPermanent(card)) && !src ? (
        <CardBack />
      ) : src ? (
        <Turned on={sideways(card)}>
          <span className="hz-card">
            <BigImage src={src} small={smallImage(card)} alt="" />
            {!sideways(card) && <ChangedMarks card={card} source />}
          </span>
        </Turned>
      ) : (
        <div className="hz-tile">
          <strong>{card.name}</strong>
          <ImageWait card={card} />
          <span>{card.token ? "Token " : ""}{card.typeLine ?? card.types?.join(" ")}</span>
          {card.power !== undefined && <b>{card.power}/{card.toughness}</b>}
        </div>
      )}
      <OriginalCard card={card} />
      <HiddenFace card={card} />
      {shown.note && <p className="hz-note">{shown.note}</p>}
      {shown.status?.map((t, i) => <p key={i} className="hz-note hz-status">{t}</p>)}
      <ChangedBy card={card} className="hz-note ct-by" />
      <AffectedList affected={card.affected} />
      <GainedList gained={card.gained} />
    </div>
  );
}

/** Under a face-down permanent's token, for those who may look at it: the card it really is. */
function HiddenFace({ card, large }: { card: CardView; large?: boolean }) {
  useTableCards();
  const mine = !card.hidden && isFaceDownPermanent(card) && !!card.name;
  useCardLookup(mine ? card.name : undefined, mine ? card.art : undefined);
  if (!mine) return null;
  const src = cardImage(card.name, "normal", card.art);
  return (
    <div className={`copy-original face-down-face${large ? " large" : ""}`}>
      {src ? <img src={src} alt={card.name} /> : <span className="co-blank">{card.name}</span>}
      <span>
        <small>Face down</small>
        <b>{card.name}</b>
      </span>
    </div>
  );
}

/** On the tile that stands in for a card's image: whether the image is on its way. */
function ImageWait({ card }: { card: CardView }) {
  const shown = artOf(card);
  const lookup = useCardLookup(shown.token || card.hidden ? undefined : shown.name, shown.token || card.hidden ? undefined : shown.art);
  return lookup === "loading" ? <Waiting text="Looking it up…" className="muted small" /> : null;
}

/** Rules text with mana symbols, from the DOM helpers the deck editor uses. */
function Rules({ text }: { text?: string }) {
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    ref.current?.replaceChildren(rulesText(text));
  }, [text]);
  return <div ref={ref} />;
}
/** Forge's text, with a marker after each ability you have a setting for. */
function ForgeText({ text, abilities }: { text: string; abilities: CardAbility[] }) {
  if (!abilities.length) return <Rules text={text} />;
  const lines = text.split("\n");
  const lineOf = (a: CardAbility) => lines.findIndex((l) => l.includes(a.text.split("\n")[0].trim()));
  return (
    <>
      {lines.map((l, i) => (
        <div key={i} className="ab-line">
          <Rules text={l} />
          {abilities.filter((a) => lineOf(a) === i).map((a) => <AbilityMark key={a.key} abilityKey={a.key} />)}
        </div>
      ))}
    </>
  );
}
function Cost({ cost }: { cost?: string }) {
  const ref = useRef<HTMLSpanElement>(null);
  useEffect(() => {
    ref.current?.replaceChildren(manaCost(cost));
  }, [cost]);
  return <span ref={ref} />;
}

/**
 * Card details: the card beside its text and everything that's different about it in this game
 * (power/toughness now, counters, summoning sickness, tapped, kept from untapping). In live games
 * the text is Forge's (`loadDetails`): the rules text plus what's been added, like granted
 * abilities or "cast from the command zone N times". Otherwise Scryfall's oracle text.
 */
export function CardInspect({ card, loadDetails, ownerName, onClose }: {
  card: CardView;
  loadDetails?: (id: number) => Promise<CardDetails>;
  ownerName: string;
  onClose: () => void;
}) {
  const ref = useRef<HTMLDialogElement>(null);
  const [details, setDetails] = useState<CardDetails | null>(null);
  useEffect(() => {
    ref.current?.showModal();
  }, []);
  // Ask again when what's on the card changes (counters, tapped, zone…).
  const stateKey = JSON.stringify([card.zone, card.counters, card.tapped, card.power, card.toughness, card.damage, card.untapLock]);
  useEffect(() => {
    let live = true;
    void loadDetails?.(card.id).then((d) => live && setDetails(d));
    return () => {
      live = false;
    };
    // `loadDetails` is a new function on every game update; the card and its state decide when to ask.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [card.id, stateKey]);

  // Official rulings, for real cards whose name we know (not tokens or hidden cards). A copy has the
  // rulings and printed text of the card it copies.
  const shown = artOf(card);
  const [rules, setRules] = useState<Ruling[] | "error" | null>(null);
  useEffect(() => {
    if (!shown.name || shown.token || card.hidden) return;
    let live = true;
    rulings(shown.name).then(
      (r) => live && setRules(r),
      () => live && setRules("error"),
    );
    return () => {
      live = false;
    };
  }, [shown.name, shown.token, card.hidden]);

  const lookup = useCardLookup(shown.token || card.hidden ? undefined : shown.name, shown.token || card.hidden ? undefined : shown.art);
  const sc = shown.name && !shown.token ? cached({ name: shown.name, quantity: 1, board: "main" }) : undefined;
  // A copy under another name (Mishra's Warform) isn't what's printed on the card it copies.
  const renamed = !!card.copyOf && card.copyOf !== card.name;
  const faces: CardFace[] = sc ? (sc.card_faces?.length ? sc.card_faces : [sc as CardFace]) : [];
  const src = bigImage(card);
  const counters = Object.entries(card.counters ?? {});
  const inPlay = card.zone === "battlefield";
  const isCreature = card.types?.includes("Creature");
  const printed = faces[0];
  const pt = inPlay && isCreature && card.power !== undefined ? `${card.power}/${card.toughness}` : undefined;
  const ptDiff = pt && !card.faceDown && printed?.power !== undefined && pt !== `${printed.power}/${printed.toughness}`;
  const facts: string[] = [];
  if (details?.sick ?? card.sick) facts.push("Summoning sick");
  if (card.tapped) facts.push("Tapped");
  if (inPlay && card.damage) facts.push(`${card.damage} damage marked this turn`);
  if (card.untapLock === "never") facts.push("Never untaps by itself");
  else if (card.untapLock === "next") facts.push("Doesn't untap during its next untap step");
  if (card.faceDown) facts.push("Face down");
  if (inPlay && card.phasedOut) facts.push("Phased out");
  if (inPlay && card.goadedBy?.length) facts.push("Goaded");
  if (inPlay && card.suspected) facts.push("Suspected");
  if (inPlay && card.saddled) facts.push("Saddled");
  if (inPlay && card.exerted) facts.push("Exerted");
  if (inPlay && card.merged?.length) facts.push(`Mutated over ${card.merged.map((m) => m.name ?? "a face-down card").join(", ")}`);
  // Forge's text has what was gained mixed in; that's listed on its own below it.
  const forgeText = details?.text ? withoutGained(details.text, card.gained).trim() : undefined;
  return (
    <dialog
      ref={ref}
      className="card-inspect"
      onClose={onClose}
      onClick={(e) => e.target === ref.current && ref.current?.close()}
      aria-label={card.name ?? "Card"}
    >
      <button className="dialog-close" aria-label="Close" onClick={() => ref.current?.close()}>×</button>
      <div className="ci-grid">
        <div className="ci-image">
          {src ? <Turned on={sideways(card)}><BigImage src={src} small={smallImage(card)} alt={card.name ?? ""} /></Turned> : card.hidden || isFaceDownPermanent(card) ? <CardBack /> : <div className="hz-tile"><strong>{card.name}</strong><ImageWait card={card} /></div>}
          {card.original && <OriginalCard card={card} large />}
          <HiddenFace card={card} large />
        </div>
        <div className="ci-text">
          <div className="ci-head">
            <h2>{card.hidden ? "Face-down card" : card.name}</h2>
            <Cost cost={printed?.mana_cost} />
          </div>
          {!card.hidden && (card.original || (card.token && card.copyOf)) ? <p className="ci-copy"><i className={`ms ${card.token ? "ms-token" : "ms-ability-copy"}`} /> {copyTitle(card)}</p> : null}
          {card.typeLine !== undefined && !card.hidden ? (
            <p className="ci-type changed">{card.token ? "Token " : ""}{card.typeLine}</p>
          ) : (
            <p className="ci-type">{(renamed ? undefined : printed?.type_line ?? sc?.type_line) ?? `${card.token ? "Token " : ""}${card.types?.join(" ") ?? ""}`}</p>
          )}
          {forgeText ? (
            <div className="ci-forge"><ForgeText text={forgeText} abilities={details?.triggers ?? []} /></div>
          ) : card.abilityText !== undefined && !card.hidden ? (
            card.abilityText ? <Rules text={card.abilityText} /> : <p className="ci-none">No abilities</p>
          ) : faces.length ? (
            faces.map((f, i) => (
              <section key={i} className="ci-face">
                {faces.length > 1 && <h3 className="ci-facename">{f.name} <Cost cost={f.mana_cost} /></h3>}
                {faces.length > 1 && <p className="ci-type">{f.type_line}</p>}
                <Rules text={f.oracle_text} />
              </section>
            ))
          ) : (loadDetails && !details) || (!shown.token && !card.hidden && lookup === "loading") ? (
            <p><Waiting text="Looking up its text…" /></p>
          ) : (
            <p className="muted">{shown.token ? "A token: it has what the card that made it gave it." : "No rules text found."}</p>
          )}
          <ChangedBy card={card} />
          <AffectedList affected={card.affected} />
          <GainedList gained={card.gained} reminders />
          {(pt || (printed?.power !== undefined && !inPlay)) && (
            <div className="ci-pt-row">
              <span className={`ci-pt${ptDiff ? " changed" : ""}`} title={printed?.power !== undefined ? `Printed ${printed.power}/${printed.toughness}` : undefined}>
                {pt ?? `${printed!.power}/${printed!.toughness}`}
              </span>
            </div>
          )}
          {counters.length > 0 && (
            <section className="ci-sec">
              <h3>Counters</h3>
              {counters.map(([k, n]) => (
                <div key={k} className="ci-kv"><span>{k}</span><b>{n}</b></div>
              ))}
            </section>
          )}
          {facts.length > 0 && (
            <section className="ci-sec">
              {facts.map((f) => <h3 key={f}>{f}</h3>)}
            </section>
          )}
          {shown.name && !shown.token && !card.hidden && (
            <details className="ci-sec ci-rulings" open={Array.isArray(rules) && rules.length <= 4}>
              <summary>
                <h3>Rulings{Array.isArray(rules) && ` (${rules.length})`}</h3>
              </summary>
              {rules === null ? (
                <p><Waiting text="Looking up rulings…" slow="Still looking up rulings… Scryfall is slow right now." /></p>
              ) : rules === "error" ? (
                <p className="muted">Couldn't load rulings from Scryfall.</p>
              ) : rules.length === 0 ? (
                <p className="muted">No rulings for this card.</p>
              ) : (
                <ul>
                  {rules.map((r, i) => (
                    <li key={i}>
                      <time dateTime={r.published_at}>{r.published_at}</time>
                      <Rules text={r.comment} />
                    </li>
                  ))}
                </ul>
              )}
            </details>
          )}
          <p className="ci-owner">
            Owner: {ownerName}
            {details?.commanderCasts !== undefined && ` · Commander, cast from the command zone ${details.commanderCasts} time${details.commanderCasts === 1 ? "" : "s"}`}
          </p>
        </div>
      </div>
    </dialog>
  );
}
