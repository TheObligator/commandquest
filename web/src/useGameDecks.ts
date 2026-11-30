// Which of your decks can start a game, and which need free play (src/deckcheck.ts).
//
// Checking a deck needs Scryfall data for all its cards, which can take seconds (cards saved with
// a printing go through Scryfall's rate-limited API). So a check is saved with the deck
// (decks.saveGameCheck) and used as it is while the deck's checked cards, the card support list and
// the week haven't changed. Only decks without a valid saved check load their cards, and whoever
// checks one (the editor after a save, the Play page, the deck list) saves the result.
import { useMutation } from "convex/react";
import { useEffect, useMemo, useRef, useState } from "react";
import { api } from "../convex/_generated/api";
import type { Id } from "../convex/_generated/dataModel";
import { gameCheckKey, validSavedCheck, type DeckCard, type SavedGameCheck } from "../convex/model/deckRules";
import { loadCardSupport, type CardSupport } from "./cardsupport";
import { gameCheck, type DeckToCheck, type GameCheck } from "./deckcheck";
import * as scry from "./scryfall";

/** The card support list, `null` if it couldn't load, undefined while it loads. */
function useSupportSettled(): CardSupport | null | undefined {
  const [support, setSupport] = useState<CardSupport | null>();
  useEffect(() => {
    let live = true;
    loadCardSupport().then(
      (s) => live && setSupport(s),
      () => live && setSupport(null),
    );
    return () => {
      live = false;
    };
  }, []);
  return support;
}

/**
 * For each deck (by id): why it can't start a game, and which cards need free play. Undefined
 * until every deck is known: from its saved check, or once its cards' data is loaded. Decks whose
 * cards Scryfall couldn't be asked about count as unchecked: they get no problems, and the game
 * server has the last word.
 */
export function useGameChecks<D extends DeckToCheck & { _id: string; gameCheck?: SavedGameCheck }>(decks: D[] | undefined): Map<string, GameCheck> | undefined {
  const support = useSupportSettled();
  const save = useMutation(api.decks.saveGameCheck);
  const [loaded, setLoaded] = useState<{ decks: D[]; failed: boolean } | null>(null);
  /** Checks already sent, by deck: key + support version, so each is saved once. */
  const sent = useRef(new Map<string, string>());

  /** The decks whose saved checks can't be used (all of them until card support has loaded). */
  const stale = useMemo(() => {
    if (!decks || support === undefined) return undefined;
    return decks.filter((d) => !validSavedCheck(d, support?.version ?? ""));
  }, [decks, support]);

  useEffect(() => {
    if (!decks || !stale) return;
    if (!stale.length) return;
    let live = true;
    const cards: DeckCard[] = stale.flatMap((d) => d.cards.filter((c) => c.board === "main" || c.board === "commander" || c.board === "side"));
    scry.resolve(cards).then(
      () => live && setLoaded({ decks, failed: false }),
      () => live && setLoaded({ decks, failed: true }),
    );
    return () => {
      live = false;
    };
  }, [decks, stale]);

  // Decks with valid saved checks are known at once; the others once their cards have loaded.
  const result = useMemo(() => {
    if (!decks || !stale || (stale.length && loaded?.decks !== decks)) return undefined;
    const failed = !!stale.length && !!loaded?.failed;
    const fresh = new Set<string>();
    const staleIds = new Set(stale.map((d) => d._id));
    const map = new Map(
      decks.map((d): [string, GameCheck] => {
        if (!staleIds.has(d._id)) return [d._id, validSavedCheck(d, support?.version ?? "")!];
        if (failed) return [d._id, { problems: [], needsFreePlay: [] }];
        fresh.add(d._id);
        return [d._id, gameCheck(d, card, support ?? undefined)];
      }),
    );
    return { map, fresh };
  }, [decks, stale, support, loaded]);

  // Save fresh checks, so next time this deck needs no card data. Only with card support loaded
  // (a check without it doesn't know which cards need free play) and every card's data found.
  useEffect(() => {
    if (!result || !decks || !support) return;
    for (const d of decks) {
      const c = result.map.get(d._id);
      if (!c || !result.fresh.has(d._id)) continue;
      if (d.cards.some((x) => x.board !== "maybe" && !card(x))) continue; // data missing (Scryfall busy, or a misspelling): check again next time
      const key = gameCheckKey(d.cards, d.extraColor);
      const stamp = `${key}|${support.version}`;
      if (sent.current.get(d._id) === stamp) continue;
      sent.current.set(d._id, stamp);
      save({ id: d._id as Id<"decks">, key, support: support.version, problems: c.problems, needsFreePlay: c.needsFreePlay }).catch(() => sent.current.delete(d._id));
    }
  }, [result, decks, support, save]);

  return result?.map;
}

/** A deck entry's Scryfall data: its printing, else the card by name. */
const card = (c: DeckCard) => scry.cachedExact(c) ?? scry.cached(c);
