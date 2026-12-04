// A live game on the game server (docs/game-protocol.md): connect, sign in with the Convex token,
// start a game, then mirror the server's view and send this player's actions. The game outlives
// the socket for a few minutes: after a reload or a dropped connection, signing in again resumes it.
import type { CardAbility, Decision } from "./abilities";
import { useAuthToken } from "@convex-dev/auth/react";
import { useCallback, useEffect, useRef, useState } from "react";
import { setGameInProgress } from "../app/busy";
import { pickServer, setGameSlot, socketUrl, type Slot } from "./gameServer";
import { Sending, type Sent } from "./sending";
import { addShown, type LiveShown } from "./shownQueue";
import type { LaterSpec, SavedLater } from "./later";
import type { AutoPassMode, StepId } from "./phases";
import type { CardView, GameView, RewindLevel, VoteState } from "./view";
import type { ServerReport } from "../feedback/context";

/** Socket URL of the game server: VITE_GAME_SERVER in builds, this origin (Vite's proxy) in dev. */
/** The game server's plain socket (no deploy slot): see gameServer.ts for picking a slot. */
export function gameSocketUrl(): string {
  return socketUrl(null);
}

export interface LiveButton {
  label: string;
  enabled: boolean;
}

/** What Forge is waiting for: a prompt answered with OK / Cancel, or by clicking cards or players. */
export interface LivePrompt {
  message: string;
  ok: LiveButton;
  cancel: LiveButton;
  /** Set while you pay mana for a spell or ability: OK is Forge's Auto-pay, Cancel stops the cast. */
  pay?: LivePay;
  /** The card the prompt is about: the spell choosing targets, the card making you discard. */
  card?: CardView;
  /** While you declare blockers: who may block each creature attacking you, and how many it takes. */
  blocks?: LiveBlock[];
  /** Asked as a permanent enters (Unleash, Riot, Devour…): which one, and the question in plain words. */
  entering?: LiveEntering;
  /** You're voting by clicking a permanent or player on the table (Council's Judgment): the count so far. */
  vote?: VoteState;
}

/**
 * A question Forge asks as a permanent enters, from its "as this enters" ability. `question`, `ok`
 * and `cancel` are plain words for the ones the server knows (Unleash: "With counter" / "No counter");
 * otherwise Forge's message and buttons. `pick`: what a pick on the table is for (Devour's sacrifices).
 */
export interface LiveEntering {
  card: number;
  player?: string;
  name: string;
  /** The keyword, "Devour 1", or the card's name. */
  title: string;
  reminder: string;
  question?: string;
  ok?: string;
  cancel?: string;
  pick?: string;
  /**
   * A question about a card that isn't entering (Fabricate, "pay to stop it", tap or untap…), asked in the same
   * window: its title (the card's name) instead of "… is entering".
   */
  heading?: string;
  /** A "you may" question (an optional trigger, or an effect asking): asked in the window with Yes / No. */
  youMay?: boolean;
  /** The ability's always yes / always no setting, for the window's "Always / never…" (absent: it can't be set). */
  preset?: CardAbility;
  /** The card that set it off (the creature that entered, the attacker). */
  cause?: { card: number; name: string };
}

/**
 * A creature attacking you, while you declare blockers: `blockers` are your creatures that may block
 * it (none: it can't be blocked, e.g. menace and only one of yours able), `min`/`max` how many it
 * takes (menace: min 2; max 0: no limit).
 */
export interface LiveBlock {
  attacker: number;
  blockers: number[];
  min: number;
  max: number;
}

/** One pick sent with the others when you confirm (`picks`): a card, a player or a stack item, by id. */
export type Pick = { card: number } | { player: number } | { stack: number };

/** What you're paying mana for. `free`: this game allows paying it with nothing (free play). */
export interface LivePay {
  cost: string;
  card: string;
  cardId: number;
  kind: "spell" | "ability" | "effect";
  free: boolean;
  /** Your untapped permanents that can pay, for the table's highlight. */
  sources?: number[];
  /** The kinds of floating mana in your pool that can pay some of it ("W", "C"…). */
  pool?: string[];
  /**
   * Auto-pay tapped these (names, comma-separated) and their mana floats: OK confirms the payment,
   * Cancel undoes the taps.
   */
  autoPaid?: string;
  /** Convoke, improvise or waterbend: your creatures or artifacts can help pay ("Convoke"…); they're in `sources`. */
  helpers?: string;
  /** The ones tapped to help so far: card id → the symbol it paid. */
  helped?: Record<string, string>;
}

export interface AskOption {
  label: string;
  /** Which room next, when venturing on: this option's room (the question has `dungeon`). */
  room?: string;
  /** A color of mana to make ("W", "C"): the question is what mana an ability makes. */
  mana?: string;
  /** distribute: the most this option may get. */
  max?: number;
  /** A mana option made another way than the card's own ability ("Convoke", "Improvise"). */
  tag?: string;
  /** vote: who has voted for it. */
  votes?: string[];
  /** choose, a creature type: how many of your cards have it. */
  count?: number;
  /** modes: the mode's extra cost ("{1}"), what it does (optional costs), its pawprints. */
  cost?: string;
  detail?: string;
  weight?: number;
  /** modes: why this mode can't be chosen ("No legal target"); shown greyed. */
  off?: string;
  /** damage: how much damage destroys it (the defender: life, poison left, loyalty or defense; only shown). */
  lethal?: number;
  /** damage: the player or permanent being attacked, which trample damage goes to. */
  defender?: boolean;
  cardId?: number;
  playerId?: string;
  card?: CardView;
}

export type { LiveShown, ShownSection } from "./shownQueue";

/** A question that blocks the game until answered. */
export interface LiveAsk {
  id: number;
  /**
   * choose: pick min..max options; text: type an answer; number: a number from min to max; info: a list to look at, then OK;
   * order: put options in order (answer: their indexes in order, min..max of them);
   * distribute: divide `amount` among the options (answer: one number per option);
   * damage: split an attacker's `amount` combat damage among its blockers and the defender (answer: one number per option).
   */
  kind: "choose" | "text" | "number" | "info" | "order" | "distribute" | "damage" | "arrange" | "scry" | "split" | "piles" | "modes" | "vote";
  /** vote (answer: [index], or [] when the vote may be skipped): everyone's votes so far, in turn order; the ability's text. */
  voters?: { player: string; votes: string[]; now?: boolean }[];
  text?: string;
  /**
   * modes (answer: the picked indexes, a mode once per time chosen): whether a mode may be chosen more than once,
   * whether `max` counts pawprints (each option's `weight`), whether these are a spell's optional costs (kicker…),
   * the spell's own cost and escalate's cost per mode after the first (for the total).
   */
  repeat?: boolean;
  weighted?: boolean;
  /** choose: what it's about, when a type or color is chosen as a card enters ("Cavern of Souls is entering"). */
  about?: string;
  optional?: boolean;
  base?: string;
  escalate?: string;
  /** number (choose X…; answer: [n], or [] to cancel), modes (answer null to cancel): whether it can be cancelled (backs out of casting). */
  cancel?: boolean;
  /** number, for an X in a mana cost: the cost with its X ("{X}{R}"), how many X it has, the most X you can pay now, your floating mana. */
  cost?: string;
  xShards?: number;
  most?: number;
  floating?: number;
  /** split, piles (Fact or Fiction): the player whose card it is. */
  from?: string;
  /** choose, venturing on: the dungeon (card id) and its owner; each option has its `room`. */
  dungeon?: number;
  dungeonOwner?: string;
  /** split: who will take one of the piles. */
  chooser?: string;
  /** piles: who split them. */
  splitter?: string;
  /** piles: how many cards each pile has, and whether its cards show (options: pile 1's shown cards, then pile 2's). */
  sizes?: [number, number];
  shown?: [boolean, boolean];
  /** scry (a scry or surveil window): where the cards not kept on top go. Answer: top indexes (top first), -1, the others. */
  away?: "bottom" | "graveyard";
  /** arrange (scry…): whether cards may go on top / on the bottom of the library. */
  toTop?: boolean;
  toBottom?: boolean;
  /** order: what the first position means ("Closest to top"…). */
  top?: string;
  /** distribute: the total to divide, and whether each option needs at least 1. */
  amount?: number;
  atLeastOne?: boolean;
  /** damage: trample (the defender only once every blocker has lethal), "as though it weren't blocked" (any split), Forge's old ordered rule. */
  trample?: boolean;
  free?: boolean;
  ordered?: boolean;
  title?: string;
  message: string;
  options?: AskOption[];
  selected?: number[];
  min: number;
  max: number;
  card?: CardView;
  /** A yes/no question (Forge's confirm): asked in the Decision panel, not a window. */
  yesNo?: boolean;
  /** Every option is a color of mana: asked by the card being tapped (ManaChoice). */
  mana?: boolean;
  /** Which of a card's abilities to use (cast it or cycle it): asked by the card (AbilityChoice). */
  abilities?: boolean;
  initial?: string;
  numeric?: boolean;
}

/** One thing a card can do (Forge's wording), from the game server's `actions` answer. */
export interface CardAction {
  ability: number;
  label: string;
  enabled: boolean;
  /** It can be put off to a step (docs/use-later.md); "sorcery": only to your own main phases. */
  later?: "any" | "sorcery";
}
/** One way to tap a card for mana (ManaTaps.java): its own ability, or another card's "tap an untapped …" one (`via`). */
export interface ManaPick {
  source: number;
  ability: number;
  /** Forge's color choice ("U", "G G"), empty when there's none. */
  choice: string;
  /** What it adds, as symbols: "W", "CC". */
  mana: string;
  /** The other card whose ability this is. */
  via?: string;
  /** Damage it deals you (pain lands, City of Brass). */
  damage?: number;
  /** Life you pay or lose (Mana Confluence). */
  life?: number;
}
export interface ManaOptions {
  /** Cards that can be tapped for mana, with their ways; cards left out can't. */
  options: { id: number; picks: ManaPick[] }[];
  reason?: string;
}

export interface CardActions {
  actions: CardAction[];
  /** Why nothing can be done with it right now, when that's the case. */
  reason?: string;
  /** Its triggered abilities, for their settings. */
  triggers?: CardAbility[];
}

/** Forge's own text for a card (rules text plus what's changed in this game), from `details`. */
export interface CardDetails {
  text?: string;
  sick?: boolean;
  owner?: string;
  commanderCasts?: number;
  /** Its triggered abilities, for their markers. */
  triggers?: CardAbility[];
}

/** Manual overrides from a card's menu (the server checks they're your cards). */
export type ManualAction =
  | "tap" | "untap" | "faceDown" | "faceUp" | "skipUntap" | "neverUntap" | "untapNormally" | "tokenCopy"
  | "toBattlefield" | "toHand" | "toGraveyard" | "toExile" | "toCommand" | "toLibraryTop" | "toLibraryBottom" | "reveal"
  /** Combat by hand: put your creature into combat attacking (`to`: the player), or take any creature out. */
  | "attack" | "removeFromCombat"
  /** More by hand: goad (someone else's creature), phase out, transform, and from hand plot or discard. */
  | "goad" | "phaseOut" | "transform" | "plot" | "discard"
  /** Exile face down; only the players in `to` may look at it (you, for foretell or hideaway). */
  | "exileFaceDown"
  /** From hand: foretell (face down, foretold), or suspend with N time counters (`suspend:3`). */
  | "foretell" | `suspend:${number}`
  /** Let yourself cast it from exile or your graveyard: `cast:pay`, `cast:free`, or `cast:cost:2 U`. */
  | `cast:${string}`
  /** Until end of turn, on any permanent: `eot:<key>` (see EOT_GROUPS in pages/LiveGame.tsx) or `eot:pt:+2:+2`. */
  | `eot:${string}`;

/** Manual actions on your own library (free play): the top `n` cards, or reveal the top card. */
export type LibraryAction = "draw" | "mill" | "exile" | "revealTop" | "shuffle";

/** Your library's cards as the server last listed them for you (`top` 0: all of it), top first. */
export interface LibraryList {
  top: number;
  cards: CardView[];
  /** Whose library (yours, or one you're searching). */
  owner?: string;
}

/**
 * `reconnecting`: the connection dropped mid-game; the table stays up while it comes back.
 * `moved`: the game is open in another tab now (`takeBack` brings it here).
 */
export type LiveStatus = "connecting" | "signing-in" | "ready" | "starting" | "playing" | "reconnecting" | "over" | "offline" | "moved";

/** Heartbeat: ping this often, and treat the connection as dead after this long without a word. */
const PING_MS = 10_000;
const SILENT_MS = 25_000;

/** A card the engine doesn't have, from Scryfall: the game server plays it as a stand-in with free play. */
export interface StandIn {
  name: string;
  manaCost: string;
  typeLine: string;
  oracleText: string;
  power?: string;
  toughness?: string;
  loyalty?: string;
  defense?: string;
  layout: string;
  faces?: Omit<StandIn, "layout" | "faces">[];
}

export interface TableWaiting {
  joined: number;
  total: number;
  /** Names of the players who haven't come in yet. */
  waitingFor: string[];
  /** How long the game waits for them before starting without them. */
  seconds: number;
}

export interface DeckPayload {
  /** The saved deck's id, so the game can save ability settings with it (also after a reload). */
  id?: string;
  name: string;
  /** Ability settings saved with the deck. */
  abilities?: { text: string; autoYield?: boolean; decision?: "ACCEPT" | "DECLINE" }[];
  /** `set` / `collectorNumber`: the printing you picked (Scryfall codes), so Forge uses it too. */
  /** Abilities saved with the deck to be used later. */
  later?: SavedLater[];
  /** `scryfallId`: the exact printing, so the table shows its art (a precon's own art). */
  cards: { name: string; quantity: number; board: string; set?: string; collectorNumber?: string; scryfallId?: string; standIn?: StandIn }[];
  /** The deck's token art: token identity (src/tokens.ts) -> Scryfall id. */
  tokens?: Record<string, string>;
}

/** The server's warning before a cast: something will counter this spell as soon as it's cast. */
export interface CastWarning {
  id: number;
  ability?: number;
  label?: string;
  message: string;
}

export function useLiveGame() {
  const token = useAuthToken();
  const [status, setStatus] = useState<LiveStatus>("connecting");
  const [view, setView] = useState<GameView | null>(null);
  const [prompt, setPrompt] = useState<LivePrompt | null>(null);
  const [ask, setAsk] = useState<LiveAsk | null>(null);
  const [error, setError] = useState<string | null>(null);
  /** Why the last click did nothing (a `notice`), with a counter so the same text shows again. */
  const [libraryList, setLibraryList] = useState<LibraryList | null>(null);
  /** Another player's library you're searching (they let you). */
  const [searchList, setSearchList] = useState<LibraryList | null>(null);
  const searchOwner = useRef<string | null>(null);
  const [notice, setNotice] = useState<{ message: string; n: number } | null>(null);
  // A spell a permanent would counter the moment it's cast (Chalice of the Void): the server asks
  // before casting it; castAnyway sends the click again, confirmed.
  const [castWarning, setCastWarning] = useState<CastWarning | null>(null);
  /** Revealed cards waiting to be looked at, oldest first. */
  const [shown, setShown] = useState<LiveShown[]>([]);
  const shownCount = useRef(0);
  /** A table's game waiting for its players (docs/tables.md): who's still to come. */
  const [tableWaiting, setTableWaiting] = useState<TableWaiting | null>(null);
  /** The table's game this page asked to join isn't on (any more). */
  const [tableGone, setTableGone] = useState<string | null>(null);
  /** When the server restarts for an update (local clock, ms), once announced. */
  const [restartAt, setRestartAt] = useState<number | null>(null);
  const restartRef = useRef<number | null>(null);
  /** The restart ends games in progress instead of bringing them back (production's updates). */
  const [restartEnds, setRestartEnds] = useState(false);
  const actionWaiters = useRef(new Map<number, ((a: CardActions) => void)[]>());
  const detailWaiters = useRef(new Map<number, ((d: CardDetails) => void)[]>());
  const manaWaiters = useRef<((o: ManaOptions) => void)[]>([]);
  const reportWaiters = useRef<((r: ServerReport) => void)[]>([]);
  const [autoPass, setAutoPassState] = useState<AutoPassMode | null>(null);
  // The server says when an auto-pass has ended (reached its step, or something needed you):
  // light its button only while it's going.
  const wasPassing = useRef(false);
  useEffect(() => {
    const passing = !!view?.autoPassing;
    if (wasPassing.current && !passing) setAutoPassState(null);
    wasPassing.current = passing;
  }, [view?.autoPassing]);
  const ws = useRef<WebSocket | null>(null);
  const tokenRef = useRef(token);
  tokenRef.current = token;
  const statusRef = useRef(status);
  statusRef.current = status;
  /** Opens a fresh socket now (set by the connection effect). */
  const reconnect = useRef<() => void>(() => {});
  /** The last start or table join sent: asked again on the newer server when a draining one refuses it. */
  const lastStart = useRef<object | null>(null);

  // A staging deploy doesn't reload the page under a game (src/app/UpdateNotice.tsx).
  useEffect(() => {
    setGameInProgress(status === "starting" || status === "playing" || status === "reconnecting" || status === "over" || status === "moved");
  }, [status]);
  useEffect(() => () => setGameInProgress(false), []);

  /** False if there's no connection to send it on. */
  const send = useCallback((m: object): boolean => {
    const s = ws.current;
    if (!s || s.readyState !== WebSocket.OPEN) return false;
    s.send(JSON.stringify(m));
    return true;
  }, []);

  // Buttons you've pressed that the server hasn't answered yet (src/game/sending.ts): one for the
  // prompt you're answering, one for rewinding.
  const [sent, setSent] = useState<Sent | null>(null);
  const [rewindSent, setRewindSent] = useState<Sent | null>(null);
  const [sending] = useState(() => {
    const noAnswer = (what: string) =>
      setNotice((n) => ({ message: what === "answer" ? "The game server hasn't answered yet." : "The game server hasn't answered. You can try that again.", n: (n?.n ?? 0) + 1 }));
    return { prompt: new Sending(setSent, noAnswer), rewind: new Sending(setRewindSent, noAnswer) };
  });
  /** Sends a button press, unless the server is still dealing with the last one. */
  const press = useCallback((on: Sending, what: string, m: object, byState = false) => {
    if (on.busy) return;
    if (send(m)) on.begin(what, byState);
    else setNotice((n) => ({ message: "Not connected to the game server. Try that again in a moment.", n: (n?.n ?? 0) + 1 }));
  }, [send]);

  useEffect(() => {
    let closed = false;
    /** Another tab has the game: stay disconnected until `takeBack`. */
    let parked = false;
    let retry: number | undefined;
    let retryMs = 1000;
    let heard = Date.now();
    /** The deploy slot this socket is on (null: no slots). */
    let socketSlot: Slot | null = null;
    /** A draining server refused a new game: avoid it, and ask the newer one again once signed in. */
    let avoid: Slot | null = null;
    let resend: object | null = null;
    let failures = 0;
    const lost = (s: WebSocket) => {
      s.onopen = s.onmessage = s.onclose = null;
      s.close();
      if (ws.current !== s) return;
      ws.current = null;
      sending.prompt.clear();
      sending.rewind.clear();
      if (closed) return;
      setPrompt(null);
      setAsk(null);
      if (parked) {
        setStatus("moved");
        return;
      }
      // Mid-game, keep the table up: signing in again resumes the game.
      setStatus((st) => (st === "playing" || st === "reconnecting" ? "reconnecting" : "offline"));
      failures++;
      clearTimeout(retry);
      retry = window.setTimeout(connect, retryMs);
      retryMs = Math.min(retryMs * 2, 15_000);
    };
    const connect = async () => {
      clearTimeout(retry);
      const old = ws.current;
      if (old) {
        old.onopen = old.onmessage = old.onclose = null;
        old.close();
        ws.current = null;
      }
      setStatus((st) => (st === "reconnecting" ? st : "connecting"));
      // A server that keeps failing (it finished its games and stopped): forget the game was there.
      if (failures >= 2) setGameSlot(null);
      const picked = await pickServer(avoid);
      if (closed || ws.current) return;   // closed, or another connect got there first
      socketSlot = picked.slot;
      const s = new WebSocket(picked.url);
      ws.current = s;
      heard = Date.now();
      s.onopen = () => {
        retryMs = 1000;
        failures = 0;
        heard = Date.now();
        setStatus((st) => (st === "reconnecting" ? st : "signing-in"));
        if (tokenRef.current) s.send(JSON.stringify({ t: "hello", token: tokenRef.current }));
      };
      s.onmessage = (e) => {
        heard = Date.now();
        const m = JSON.parse(e.data as string);
        sending.prompt.heard(m.t);
        sending.rewind.heard(m.t);
        switch (m.t) {
          case "hello":
            // `game`: we're back in a running game; its state, prompt and questions follow.
            setPrompt(null);
            setAsk(null);
            if (resend && !m.game) {
              // The game we asked a draining server for: ask this one.
              s.send(JSON.stringify(resend));
              resend = null;
              setStatus("starting");
              break;
            }
            if (m.game) {
              setStatus("playing");
              setAutoPassState(m.autoPass ?? null);
            } else if (statusRef.current === "reconnecting") {
              const restarted = restartRef.current !== null && Date.now() > restartRef.current - 5000;
              setError(restarted ? "The server restarted for an update, so the game ended." : "You were away too long, so the game ended.");
              setStatus("over");
            } else {
              setStatus("ready");
            }
            break;
          case "moved":
            parked = true;
            lost(s);
            break;
          case "serverMoved":
            // This server is handing over to a newer one (a deploy): start the game there.
            avoid = socketSlot;
            resend = lastStart.current;
            setGameSlot(null);
            void connect();
            break;
          case "tableWaiting":
            setTableWaiting({ joined: m.joined, total: m.total, waitingFor: m.waitingFor ?? [], seconds: m.seconds ?? 60 });
            break;
          case "tableGone":
            setTableGone(m.message ?? "This table's game isn't on any more.");
            setTableWaiting(null);
            if (statusRef.current === "starting") setStatus("ready");
            break;
          case "state":
            setTableWaiting(null);
            setView(m.view as GameView);
            setStatus(m.view.gameOver ? "over" : "playing");
            // Remember which server the game is on, so a reload during a handover comes back to it.
            setGameSlot(m.view.gameOver ? null : socketSlot);
            if (m.view.gameOver) {
              setPrompt(null);
              setAsk(null);
            }
            break;
          case "pong":
            break;
          case "restart": {
            const at = Date.now() + (m.seconds ?? 0) * 1000; // by the server's countdown, not its clock
            restartRef.current = at;
            setRestartAt(at);
            setRestartEnds(!!m.ends);
            break;
          }
          case "prompt":
            if (statusRef.current === "over") break; // the game has ended: nothing to answer
            setPrompt({ message: m.message, ok: m.ok, cancel: m.cancel, pay: m.pay, card: m.card, blocks: m.blocks });
            break;
          case "waiting":
            setPrompt(null);
            break;
          case "ask":
            setAsk(m as LiveAsk);
            break;
          case "over":
            setStatus("over");
            setPrompt(null);
            setAsk(null);
            break;
          case "replaced":
            setError("You started a game somewhere else, so this one ended.");
            setStatus("over");
            break;
          case "libraryCards":
            if (m.owner && m.owner === searchOwner.current) setSearchList({ top: 0, cards: m.cards ?? [], owner: m.owner });
            else setLibraryList({ top: m.top ?? 0, cards: m.cards ?? [], owner: m.owner });
            break;
          case "castWarning":
            setCastWarning({ id: m.id, ability: m.ability, label: m.label, message: m.message });
            break;
          case "notice":
            setNotice((n) => ({ message: m.message, n: (n?.n ?? 0) + 1 }));
            break;
          case "shown":
            setShown((q) => addShown(q, m, ++shownCount.current));
            break;
          case "actions": {
            const waiters = actionWaiters.current.get(m.id) ?? [];
            actionWaiters.current.delete(m.id);
            for (const w of waiters) w({ actions: m.actions ?? [], reason: m.reason, triggers: m.triggers });
            break;
          }
          case "manaOptions":
            manaWaiters.current.shift()?.({ options: m.options ?? [], reason: m.reason });
            break;
          case "report":
            reportWaiters.current.shift()?.({ actions: m.actions ?? [], errors: m.errors ?? [], engine: m.engine ?? [], token: m.token });
            break;
          case "details": {
            const waiters = detailWaiters.current.get(m.id) ?? [];
            detailWaiters.current.delete(m.id);
            for (const w of waiters) w({ text: m.text, sick: m.sick, owner: m.owner, commanderCasts: m.commanderCasts, triggers: m.triggers });
            break;
          }
          case "error":
            setError(m.message);
            setTableWaiting(null);
            if (statusRef.current === "starting") setStatus("ready");
            break;
        }
      };
      s.onclose = () => lost(s);
    };
    // A connection can die without closing (sleep, Wi-Fi drop): ping, and give up on silence.
    // Browsers run a background tab's timers only about once a minute, so a late tick means we
    // weren't pinging, not that the server went quiet: just ping, and judge on a later tick.
    let lastTick = Date.now();
    const heartbeat = window.setInterval(() => {
      const now = Date.now();
      const late = now - lastTick > PING_MS * 2;
      lastTick = now;
      const s = ws.current;
      if (!s || s.readyState !== WebSocket.OPEN) return;
      if (!late && now - heard > SILENT_MS) lost(s);
      else s.send(JSON.stringify({ t: "ping" }));
    }, PING_MS);
    // Back online, or back to the tab: retry now rather than after the backoff.
    const retryNow = () => {
      if (!parked && !ws.current && document.visibilityState === "visible") {
        retryMs = 1000;
        connect();
      }
    };
    window.addEventListener("online", retryNow);
    document.addEventListener("visibilitychange", retryNow);
    reconnect.current = () => {
      parked = false;
      retryMs = 1000;
      setStatus("reconnecting"); // keeps the table up until the game comes back
      connect();
    };
    connect();
    return () => {
      closed = true;
      clearTimeout(retry);
      clearInterval(heartbeat);
      window.removeEventListener("online", retryNow);
      document.removeEventListener("visibilitychange", retryNow);
      if (ws.current) lost(ws.current);
    };
  }, []);

  // The token can arrive after the socket opens (or refresh): sign in when both are there.
  useEffect(() => {
    if (token && (status === "signing-in" || status === "reconnecting")) send({ t: "hello", token });
  }, [token, status, send]);

  return {
    status,
    view,
    prompt,
    ask,
    error,
    notice,
    castWarning,
    /** Cast it after all (castWarning), or not. */
    castAnyway(go: boolean): void {
      const w = castWarning;
      setCastWarning(null);
      if (!w || !go) return;
      void send(w.ability !== undefined ? { t: "ability", id: w.id, ability: w.ability, label: w.label, confirmed: true } : { t: "card", id: w.id, confirmed: true });
    },
    shown,
    /** The prompt's button the server is taking a while to answer, if any: it spins and the others wait. */
    sent,
    /** The same for the rewind panel. */
    rewindSent,
    /** The server is still dealing with the prompt button you pressed: another press does nothing. */
    busy: () => sending.prompt.busy,
    /** Closes revealed-cards window `n`. */
    dismissShown: (n: number) => setShown((q) => q.filter((s) => s.n !== n)),
    autoPass,
    libraryList,
    searchList,
    signedIn: !!token,
    tableWaiting,
    tableGone,
    restartAt,
    restartEnds,
    clearError: () => setError(null),
    /** Brings the game back to this tab after it was opened in another one. */
    takeBack: () => reconnect.current(),
    /** `freePlay`: allow manual overrides (tap, move, counters…) and paying mana costs with nothing. */
    start(deck: DeckPayload, name: string, opponents = 3, freePlay = true, rewind: RewindLevel = 0) {
      setError(null);
      setView(null);
      setPrompt(null);
      setAsk(null);
      setAutoPassState(null);
      setShown([]);
      setStatus("starting");
      lastStart.current = { t: "start", deck, name, opponents, freePlay, rewind };
      send(lastStart.current);
    },
    /** Join a table's game with your deck (`key`: the table's game key, from tables.get). */
    joinTable(key: string, deck: DeckPayload) {
      setError(null);
      setTableGone(null);
      setView(null);
      setPrompt(null);
      setAsk(null);
      setAutoPassState(null);
      setShown([]);
      setStatus("starting");
      lastStart.current = { t: "table", key, deck };
      send(lastStart.current);
    },
    ok: () => press(sending.prompt, "ok", { t: "ok" }),
    /** Picks made on the table, sent together (each as a click on Forge's prompt, so a chosen one comes back out), then OK. */
    picks: (picks: Pick[]) => press(sending.prompt, "ok", { t: "picks", picks, ok: true }),
    cancel: () => press(sending.prompt, "cancel", { t: "cancel" }),
    /** Free play: draw, mill or exile the top `n` cards of your library, reveal its top card to `to`, or shuffle it. */
    library: (action: LibraryAction, n = 1, to?: string[]) => send({ t: "library", action, n, to: to?.map(Number) }),
    /** Scry or surveil by hand: `top` (top first) stays, `away` goes to the bottom / graveyard. */
    arrange: (kind: "scry" | "surveil", top: number[], away: number[]) => send({ t: "library", action: kind, top, away }),
    /** Free play: list your library for you (`top` 0: search all of it). `log`: tell the table (when you open it). */
    listLibrary: (top: number, log: boolean) => send({ t: "libraryCards", top, log }),
    clearLibraryList: () => setLibraryList(null),
    /** Let another player search your library (free play). */
    letSearch: (to: string) => send({ t: "letSearch", to: Number(to) }),
    /** List the library of a player who lets you search it; `log` when you open it. */
    listSearch: (owner: string, log: boolean) => {
      searchOwner.current = owner;
      send({ t: "libraryCards", top: 0, log, owner: Number(owner) });
    },
    /** Finish searching that player's library (it's shuffled). */
    endSearch: (owner: string) => {
      searchOwner.current = null;
      setSearchList(null);
      send({ t: "endSearch", owner: Number(owner) });
    },
    /** Free play: pay the mana cost you're paying now with nothing. */
    payFree: () => press(sending.prompt, "payFree", { t: "payFree" }),
    /** The ways these cards can be tapped for mana now. */
    manaOptions(ids: number[]): Promise<ManaOptions> {
      return new Promise((resolve) => {
        manaWaiters.current.push(resolve);
        send({ t: "manaOptions", ids });
        window.setTimeout(() => {
          const i = manaWaiters.current.indexOf(resolve);
          if (i >= 0) {
            manaWaiters.current.splice(i, 1);
            resolve({ options: [], reason: "The game server didn't answer." });
          }
        }, 5000);
      });
    },
    /** Tap cards for mana, each as picked (its mana goes to your pool). */
    tapForMana: (picks: { card: number; source: number; ability: number; choice: string }[]) => send({ t: "tapForMana", picks }),
    /** While paying: use floating mana of one color ("W"…"C"), or "all" it can. */
    payPool: (color: string) => press(sending.prompt, `payPool:${color}`, { t: "payPool", color }),
    clickCard: (id: number): void => void send({ t: "card", id }),
    /** What this card can do right now (for its right-click menu). */
    actions(id: number): Promise<CardActions> {
      return new Promise((resolve) => {
        const list = actionWaiters.current.get(id) ?? [];
        list.push(resolve);
        actionWaiters.current.set(id, list);
        send({ t: "actions", id });
        window.setTimeout(() => {
          const l = actionWaiters.current.get(id);
          if (l?.includes(resolve)) {
            actionWaiters.current.set(id, l.filter((x) => x !== resolve));
            resolve({ actions: [], reason: "The game server didn't answer." });
          }
        }, 5000);
      });
    },
    /** Auto-yield to an ability (by its key), and for a "you may", always yes / no / ask; for every copy, or this card's only. */
    setYield(key: string, change: { autoYield?: boolean; decision?: Decision; everyCopy?: boolean }) {
      send({ t: "yield", key, ...change });
    },
    /** Record and run combos (docs/combos.md); `times` 0: until stopped. */
    combos: {
      record: () => void send({ t: "combo", action: "record" }),
      keep: (name?: string, ref?: string) => void send({ t: "combo", action: "keep", name, ref }),
      discard: () => void send({ t: "combo", action: "discard" }),
      run: (id: number, times: number) => void send({ t: "combo", action: "run", id, times }),
      stop: () => void send({ t: "combo", action: "stop" }),
      rename: (id: number, name: string) => void send({ t: "combo", action: "rename", id, name }),
      remove: (id: number) => void send({ t: "combo", action: "remove", id }),
    },
    /** Put an ability off to a step (docs/use-later.md). */
    setLater: (id: number, label: string, spec: LaterSpec) => send({ t: "later", action: "set", id, label, ...spec }),
    cancelLater: (id: number) => send({ t: "later", action: "cancel", id }),
    leaveLater: (id: number) => send({ t: "later", action: "leave", id }),
    /**
     * For a bug report (src/feedback/): what the game server knows, and with `replay` a token for the
     * game so far, which it uploads itself. Resolves with `noAnswer` if it doesn't answer in time.
     */
    report(replay: boolean): Promise<ServerReport> {
      return new Promise((resolve) => {
        const none: ServerReport = { actions: [], errors: [], engine: [], noAnswer: true };
        if (!send({ t: "report", replay })) return resolve(none);
        reportWaiters.current.push(resolve);
        window.setTimeout(() => {
          const i = reportWaiters.current.indexOf(resolve);
          if (i >= 0) {
            reportWaiters.current.splice(i, 1);
            resolve(none);
          }
        }, 45_000);
      });
    },
    /** Forge's text for a card, for its details view. */
    details(id: number): Promise<CardDetails> {
      return new Promise((resolve) => {
        const list = detailWaiters.current.get(id) ?? [];
        list.push(resolve);
        detailWaiters.current.set(id, list);
        send({ t: "details", id });
        window.setTimeout(() => {
          const l = detailWaiters.current.get(id);
          if (l?.includes(resolve)) {
            detailWaiters.current.set(id, l.filter((x) => x !== resolve));
            resolve({});
          }
        }, 5000);
      });
    },
    /** Manual override on one of your cards; `to`: player ids to reveal to. */
    manual: (id: number, action: ManualAction, to?: string[]) => send({ t: "manual", id, action, to: to?.map(Number) }),
    /** Manual override: put counters on a permanent (`delta` < 0 takes them off). Logged in the game log. */
    counter: (id: number, type: string, delta: number) => send({ t: "counter", id, type, delta }),
    /** Turn all your auto-yields off (or back on) without forgetting them. */
    setYieldsOff: (off: boolean) => send({ t: "yieldsOff", off }),
    /** Use one of the card's abilities (from `actions`). */
    useAbility: (id: number, a: CardAction) => send({ t: "ability", id, ability: a.ability, label: a.label }),
    clickPlayer: (id: string) => send({ t: "player", id: Number(id) }),
    /** Pick a spell or ability on the stack (by its stack id) as a target: a counterspell's. */
    clickStack: (id: number) => send({ t: "stack", id }),
    concede: () => send({ t: "concede" }),
    /** Ask to rewind to a point of `view.rewind.options` (everyone else in the game has to agree). */
    rewindTo: (point: number, kind: "timeline" | "attackers" | "blockers" = "timeline") => press(sending.rewind, `ask:${kind}:${point}`, { t: "rewind", action: "ask", point, kind }, true),
    /** Put these creatures of yours in or out of this combat's attack (or blocks): a rewind to redeclare, with the rest as declared. */
    rewindChange: (cards: number[]) => press(sending.rewind, "change", { t: "rewind", action: "change", cards }, true),
    /** Answer someone else's rewind request. */
    rewindVote: (yes: boolean) => press(sending.rewind, yes ? "yes" : "no", { t: "rewind", action: yes ? "yes" : "no" }, true),
    /** Take back your own rewind request. */
    rewindCancel: () => press(sending.rewind, "cancel", { t: "rewind", action: "cancel" }, true),
    answer(id: number, choice: number[] | null, text?: string) {
      // Not sent (no connection): keep the question up, to answer again.
      if (!send({ t: "answer", id, choice: choice ?? [], text })) {
        setNotice((n) => ({ message: "Not connected to the game server. Try that again in a moment.", n: (n?.n ?? 0) + 1 }));
        return;
      }
      setAsk(null);
      sending.prompt.begin("answer", true);
    },
    /** Where you stop, per player id: the steps on that player's turn where you want priority. */
    setStops(stops: Record<string, StepId[]>) {
      send({ t: "stops", stops });
    },
    setAutoPass(mode: AutoPassMode) {
      const next = autoPass === mode ? null : mode;
      setAutoPassState(next);
      send({ t: "autopass", mode: next });
    },
  };
}

export type LiveGame = ReturnType<typeof useLiveGame>;
