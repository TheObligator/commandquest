// What one player is allowed to see of a game, and how a battlefield is laid out on screen.
// Pure logic with no DOM, so `node --test` can run it (only type imports here).
//
// The full game state lives on the server (Forge). Each player gets a view of it with hidden
// information removed: other players' hands and every library show only a count, and a face-down
// card shows only that it is there (plus public facts like tapped or counters) unless the
// player is allowed to look at it (Forge: CardView.canBeShownTo).

import type { CombosView } from "./combos";
import type { LaterEntry } from "./later";
import type { AbilitySettings, Decision } from "./abilities";
import type { StepId } from "./phases";
import type { Affect, Gained } from "./gained";
import type { ExileStatus } from "./exileStatus";

export type ZoneId = "library" | "hand" | "stack" | "battlefield" | "graveyard" | "exile" | "command";

export interface CardState {
  id: number;
  name: string;
  owner: string;
  controller: string;
  zone: ZoneId;
  /** Card types from the type line: "Creature", "Land", "Artifact", … */
  types: string[];
  tapped?: boolean;
  token?: boolean;
  /** For a token: Forge's image key ("t:r_1_1_goblin|M19|12"), used to find its Scryfall art. */
  tokenKey?: string;
  /** For a token: its printing on Scryfall (set code, collector number), when Forge knows it. */
  tokenSet?: string;
  tokenNumber?: string;
  /** A copy (a token copy, a clone): the card it copies, whose art it shows, e.g. Mishra's Warform's artifact. */
  copyOf?: string;
  /** A nontoken copy (Clone as Caller of the Pack): the card it really is, and its printing. */
  original?: { name: string; art?: string };
  faceDown?: boolean;
  /** A face-down permanent: the token it's pictured as (see `CardView`). */
  faceDownKey?: string;
  faceDownSet?: string;
  faceDownNumber?: string;
  /** Players allowed to look at this card while it's face down or in a hidden zone, besides the zone's normal rules. */
  visibleTo?: string[];
  power?: number;
  toughness?: number;
  /** Damage marked on it this turn (a creature on the battlefield); gone at cleanup. */
  damage?: number;
  counters?: Record<string, number>;
  commander?: boolean;
  /** Came under its controller's control this turn. */
  sick?: boolean;
  /** The player this creature is attacking. */
  attacking?: string;
  /** The planeswalker or battle this creature is attacking (`attacking` is its controller). */
  attackingCard?: number;
  /** The attacker this creature blocks (its name). */
  blocking?: string;
  /** Every attacker this creature blocks, by card id. */
  blockingIds?: number[];
  /** Keywords and abilities other effects gave it, not printed on it (on the battlefield, in your hand, in graveyards…). */
  gained?: Gained[];
  /** On the battlefield: other cards' rules on it (Pacifism, Moat…), which Forge keeps on those cards. */
  affected?: Affect[];
  /** Its own keywords worth marking: all of them on the battlefield, elsewhere the ones that work from there (cycling, flashback…). */
  keywords?: Gained[];
  /** In exile: why it's there and what can be done with it (suspended, foretold, castable…), most important first. */
  exileStatus?: ExileStatus[];
  /** An aura, equipment or fortification: the permanent it's attached to (any player's). */
  attachedTo?: number;
  /** Its controller's Ring-bearer. */
  ringBearer?: boolean;
  /** Phased out: treated as though it doesn't exist until it phases in (it keeps its place on the table). */
  phasedOut?: boolean;
  /** Goaded: the players who goaded it (it attacks each combat, and not them if able). */
  goadedBy?: string[];
  suspected?: boolean;
  saddled?: boolean;
  /** Exerted this turn (it won't untap during its controller's next untap step). */
  exerted?: boolean;
  /** A mutated creature: the cards merged under its top card, top to bottom (`self`: the creature's own card, under one that mutated onto it). */
  merged?: CardView[];
  /** A card in a mutate pile: the creature's own card, under the top one. */
  self?: boolean;
}

/**
 * One targeting step of a spell (Decimate has four): what it's for ("artifact"), what it has chosen
 * ("c<card>", "p<player>", "s<stack item>"), whether it's being chosen now, and whether its targets
 * were chosen for you ("only": the only legal choice; "suggested": an "up to" pick you confirmed).
 */
export interface TargetStep {
  role?: string;
  targets: string[];
  current?: boolean;
  auto?: "only" | "suggested";
}

/** Combat damage one commander has dealt a player, and what its next attack would deal them. */
export interface CommanderDamage {
  owner: string;
  card: number;
  name: string;
  damage: number;
  /** Its combat damage in one attack (twice with double strike); off the battlefield, its own power. */
  hit?: number;
  double?: boolean;
  /** On the battlefield: anthems, counters and equipment are counted. */
  onField?: boolean;
}

export interface PlayerState {
  id: string;
  name: string;
  color: string;
  life: number;
  poison: number;
  /** The player's other counters (Energy, Experience, Rad, Ticket…), when they have any. */
  counters?: Record<string, number>;
  /** Combat damage taken from each player's commander, by the commander owner's id. */
  commanderDamage: Record<string, number>;
  /** Times the commander has been cast from the command zone (tax is 2 per cast). */
  commanderCasts: number;
  /** Live games: the same per commander (partners each count to 21 on their own), with its name. */
  commanderDamageFrom?: CommanderDamage[];
  /** Live games: what the player is or has besides cards (the initiative, the Ring, their dungeon…). */
  designations?: Designations;
}

/** A dungeon's room: what it does and the rooms it leads to (by name). */
export interface DungeonRoom {
  name: string;
  text?: string;
  next: string[];
}

export interface Designations {
  initiative?: boolean;
  monarch?: boolean;
  /** The city's blessing (ascend). */
  blessing?: boolean;
  /** 1 to 4 (4 is max speed). */
  speed?: number;
  /** The Ring: how many times it has tempted them, and their Ring-bearer (a card id) if they have one. */
  ring?: { level: number; bearer?: number; bearerName?: string };
  /** The dungeon they're in: `room` is the room they're in, `visited` every room so far (`room` last). */
  dungeon?: { id: number; name: string; room?: string; rooms: DungeonRoom[]; visited: string[] };
  /** Names of the dungeons they've completed. */
  completed?: string[];
  /** Their emblems (card ids in their command zone). */
  emblems?: number[];
}

export interface StackItem {
  id: number;
  controller: string;
  /** The spell's card, or undefined for an ability. */
  cardId?: number;
  name: string;
  /** "Spell", "Triggered ability", … */
  kind: string;
  /** Its rules text as it is on the stack (live games: Forge's, with the chosen targets). */
  text?: string;
  /** What it targets: cards (by id) and players, with what each is targeted as when it has several steps ("artifact"). */
  targets?: { label: string; cardId?: number; playerId?: string; roles?: string[] }[];
}

export interface GameState {
  /** In turn order. */
  players: PlayerState[];
  /** Every card. Order within a zone is array order; the last card is the top. */
  cards: CardState[];
  stack: StackItem[];
  turn: number;
  active: string;
  step: StepId;
  log: string[];
  /** Day or night, once a card has made it one. */
  dayNight?: "day" | "night";
}

/** A card as one player sees it. `hidden` means its face is unknown to that player. */
export interface CardView {
  id: number;
  owner: string;
  controller: string;
  zone: ZoneId;
  hidden?: boolean;
  faceDown?: boolean;
  /** A face-down permanent: the token it's pictured as (Forge's key "t:morph|KTK|11", Scryfall's set and number). Public. */
  faceDownKey?: string;
  faceDownSet?: string;
  faceDownNumber?: string;
  /**
   * Client only: the stand-in tucked under a face-down permanent you can see, showing its hidden
   * face (the permanent itself shows its Morph or Manifest token).
   */
  faceShown?: boolean;
  /** Client only: a card merged under this mutated creature (its id), tucked under it. */
  mergedInto?: number;
  name?: string;
  types?: string[];
  tapped?: boolean;
  token?: boolean;
  tokenKey?: string;
  tokenSet?: string;
  tokenNumber?: string;
  copyOf?: string;
  /** A nontoken copy (Clone as Caller of the Pack): the card it really is, and its printing. */
  original?: { name: string; art?: string };
  /** For a token: the printing its owner picked for their deck (Scryfall id). */
  tokenArt?: string;
  /**
   * For a card: the printing its owner's deck has (a precon's own art, or the one picked): a Scryfall
   * id, or "<Scryfall set>/<collector number>" for an AI's precon.
   */
  art?: string;
  power?: number;
  toughness?: number;
  /** Damage marked on it this turn (a creature on the battlefield); gone at cleanup. */
  damage?: number;
  counters?: Record<string, number>;
  commander?: boolean;
  sick?: boolean;
  /** Keywords and abilities other effects gave it, not printed on it (any zone where you can see it). */
  gained?: Gained[];
  /** Other cards' rules on it (see the live view's). */
  affected?: Affect[];
  /** Its own keywords worth marking (see the live view's). */
  keywords?: Gained[];
  /** In exile: why it's there and what can be done with it, most important first. */
  exileStatus?: ExileStatus[];
  /** An aura, equipment or fortification: the permanent it's attached to (any player's). */
  attachedTo?: number;
  /**
   * Set by the table, not the server: the cards tucked under this permanent (its auras and
   * equipment, and cards exiled with it, like Oblivion Ring's), bottom of the stack first.
   */
  tucked?: CardView[];
  /** Its type line now, when another card changed it (Opalescence: "Creature Enchantment"). */
  typeLine?: string;
  /** The words of `typeLine` that aren't printed ("Elk"; "All creature types"). */
  typeNew?: string[];
  /** When an effect took abilities it printed (Blood Moon, Humility): what it can do now ("" for nothing). */
  abilityText?: string;
  /** The cards that changed its type or abilities, when known. */
  changedBy?: string[];
  attacking?: string;
  /** The planeswalker or battle it attacks (`attacking` is its controller). */
  attackingCard?: number;
  blocking?: string;
  /** The attackers it blocks, by card id. */
  blockingIds?: number[];
  /** Live games: you tapped it for mana that's still unspent in your pool; clicking it untaps it and takes that mana back. */
  undoMana?: boolean;
  /** Tapped to help pay what you're paying for (convoke, improvise): the symbol it paid ("G", "1"). Click it to take it back. */
  convoked?: string;
  /** While a vote is on (Council's Judgment): the players who voted for this permanent. */
  votes?: string[];
  /**
   * Live games: a faded copy of your Treasure (Lotus Petal…) sacrificed for mana that's still unspent, where it was.
   * Clicking it takes that back: "free" at once, "rewind" (it set something off) as a rewind, by the game's rules.
   */
  ghost?: "free" | "rewind";
  /** Live games, lands on the battlefield: the mana it can make, in WUBRGC order ("UG"; "WUBRG" for any color). */
  mana?: string;
  /** Live games, lands on the battlefield: it does more than make mana (Rogue's Passage, Reliquary Tower, fetch lands). */
  utilityLand?: boolean;
  /** For a face-down card: the players who may look at it. Public, even when the face is hidden. */
  visibleTo?: string[];
  /** Live games: kept from untapping by hand, during its next untap step or never. */
  untapLock?: "next" | "never";
  /** Live games: a double-faced permanent that can transform (by hand). */
  transformable?: boolean;
  /** Live games: its controller's Ring-bearer. */
  ringBearer?: boolean;
  /** Phased out: treated as though it doesn't exist until it phases in (it keeps its place on the table). */
  phasedOut?: boolean;
  /** Goaded: the players who goaded it (it attacks each combat, and not them if able). */
  goadedBy?: string[];
  suspected?: boolean;
  saddled?: boolean;
  /** Exerted this turn (it won't untap during its controller's next untap step). */
  exerted?: boolean;
  /** A mutated creature: the cards merged under its top card, top to bottom (`self`: the creature's own card, under one that mutated onto it). */
  merged?: CardView[];
  /** A card in a mutate pile: the creature's own card, under the top one. */
  self?: boolean;
}

export interface PlayerView extends PlayerState {
  /** Live games: out of the game (lost or conceded); Forge keeps them in the seating. */
  lost?: boolean;
  /** Live games: mana in their pool (floating), by symbol W U B R G C. */
  mana?: Record<string, number>;
  libraryCount: number;
  /** Live games: the top card of the library, when a card lets the viewer see it (Future Sight, Lens of Clarity…). */
  libraryTop?: CardView;
  handCount: number;
  /** Only the viewer's own hand has cards; everyone else's is just `handCount`. */
  hand: CardView[];
  battlefield: CardView[];
  /** Top card last. */
  graveyard: CardView[];
  exile: CardView[];
  command: CardView[];
}

export interface StackItemView extends StackItem {
  card?: CardView;
  /** Live games, abilities only: Forge's key for "this ability of this card", for auto-yield. */
  yieldKey?: string;
  /** You pass priority on this ability (and later ones of the same card) automatically. */
  autoYield?: boolean;
  /** Your optional ("you may") trigger: whether Forge asks, or always says yes or no. */
  optional?: boolean;
  decision?: Decision;
  /** From a card you own: its setting can be saved with your deck. */
  mine?: boolean;
}

/** An exiled card you may play: how long you have ("Until the end of your next turn"; `soon`: it ends this turn) and what let you. */
export interface ExilePlay {
  id: number;
  until?: string;
  soon?: boolean;
  from?: string;
}

/** A vote in progress (Votes.java): the options with who voted for each, and the voters in turn order. */
export interface VoteState {
  card?: number;
  cardName?: string;
  question: string;
  /** Who votes now. */
  voter: string;
  options: { label: string; cardId?: number; playerId?: string; votes: string[] }[];
  voters: { player: string; votes: string[]; now?: boolean }[];
}

export interface GameView {
  viewer: string;
  /** Live games: someone else is voting; follow the count. */
  vote?: VoteState;
  /** Live games: your auto-yield and always yes / no settings. */
  abilities?: AbilitySettings;
  /** Live games: your combos. */
  combos?: CombosView;
  /** Live games: abilities you've put off to a step. */
  later?: LaterEntry[];
  /** Live games: the saved deck you're playing (its Convex id). */
  deckId?: string;
  /** Live games: you've turned off all your auto-yields. */
  autoYieldsOff?: boolean;
  /**
   * Live games: what Forge's current prompt lets you click. `cards` to pick or target, `players` and
   * `stack` items to target, `chosen` so far (card ids, or player ids as strings), and `actionable`
   * cards (while paying mana, the sources that can pay).
   */
  /** What Forge's prompt lets you pick. `min`/`max`: how many (0: not said). `batch`: picks wait in the
   *  browser until you confirm, then go together (the prompt only chooses things). */
  selection?: { cards: number[]; players: string[]; stack: number[]; chosen: (number | string)[]; chosenStack?: number[]; actionable: number[]; offer?: CardView[]; seen?: CardView[]; min?: number; max?: number; batch?: boolean;
    /** The spell being targeted or paid for, step by step (when it has several, or any chosen for you). */
    steps?: TargetStep[];
    /** What a pick prompt chose for you (proliferate). */
    note?: string };
  /** Live games: cards Forge is showing you right now (an opponent revealing their hand…). */
  revealed?: CardView[];
  /** Live games: an auto-pass you started is still going (Forge ends it when it gets there, or when something needs you). */
  autoPassing?: boolean;
  /** Free play is on in this game: manual overrides and paying mana costs with nothing. */
  freePlay?: boolean;
  /** Live games: rewinding (docs/rewind.md). Missing when the game doesn't allow it. */
  rewind?: RewindView;
  /** Live games: day or night, once a card has made it one. */
  dayNight?: "day" | "night";
  /** Players (ids) who let you search their library right now. */
  searching?: string[];
  /** Live games: your cards you can use right now (cast, play or activate). */
  playable?: number[];
  /** Live games: exiled cards (anyone's) you may play, for the "From exile" window. */
  fromExile?: ExilePlay[];
  /** Live games: how you left the game ("You conceded."), once you've lost. */
  outcome?: string;
  /** Live games: it's your turn and you could still play a land from your hand this turn. */
  landDrop?: boolean;
  /** In turn order, starting with the viewer. */
  players: PlayerView[];
  stack: StackItemView[];
  turn: number;
  active: string;
  step: StepId;
  log: string[];
}

/** How far back the host lets players rewind: 0 off … 4 into the previous turn. */
export type RewindLevel = 0 | 1 | 2 | 3 | 4;

/** One moment on the rewind timeline: rewinding there takes back what happened after it (`label`). */
export interface RewindPoint {
  point: number;
  /** The host level that allows going back this far. */
  level: number;
  label: string;
  turn: number;
  /** Forge's name for the step ("Main phase, precombat"). */
  phase: string;
  /** Whose turn it was. */
  player: string;
  /** The first moment of its step. */
  stepStart: boolean;
  /** `timeline`: a moment of the game. `attackers` / `blockers`: declare them again (until combat damage). */
  kind: "timeline" | "attackers" | "blockers";
  /** Just before your own last action this turn: what "Undo last action" goes back to. */
  last?: boolean;
}

export interface RewindView {
  level: RewindLevel;
  /** Newest first. */
  options?: RewindPoint[];
  /** A request waiting on the other players (`needsMe`: yours to answer; `mine`: you asked). */
  pending?: { by: string; mine: boolean; label: string; approved: boolean; needsMe: boolean; waitingOn: string[] };
  /** The last thing that happened ("Bob declined to rewind."), with an id that changes each time. */
  note?: string;
  noteId?: number;
}

/** May `viewer` see the face of this card? */
export function canSee(card: CardState, viewer: string): boolean {
  if (card.visibleTo?.includes(viewer)) return true;
  if (card.zone === "library") return false;
  if (card.zone === "hand") return card.owner === viewer;
  if (card.faceDown) return false;
  return true;
}

/**
 * The card as `viewer` sees it. A hidden card keeps only public facts. On the battlefield,
 * `power` / `toughness` are the current values with +1/+1 and -1/-1 counters included, which is how
 * the game server (Forge) reports them.
 */
export function redact(card: CardState, viewer: string): CardView {
  const v = redactFace(card, viewer);
  const n = (card.counters?.["+1/+1"] ?? 0) - (card.counters?.["-1/-1"] ?? 0);
  if (v.zone === "battlefield" && v.power !== undefined && n) {
    v.power += n;
    v.toughness = (v.toughness ?? 0) + n;
  }
  return v;
}

function redactFace(card: CardState, viewer: string): CardView {
  if (canSee(card, viewer)) {
    const { visibleTo, ...rest } = card;
    return card.faceDown ? { ...rest, visibleTo } : { ...rest };
  }
  const v: CardView = { id: card.id, owner: card.owner, controller: card.controller, zone: card.zone, hidden: true };
  if (card.faceDown) {
    v.faceDown = true;
    // Who may look is public (you know Gonti's controller looked), the face isn't.
    if (card.visibleTo) v.visibleTo = [...card.visibleTo];
  }
  // Why it's in exile (foretold, who may cast it…) is public; counters anywhere are too.
  if (card.exileStatus) v.exileStatus = card.exileStatus;
  if (card.counters) v.counters = card.counters;
  if (card.zone === "battlefield") {
    // Face-down permanents are 2/2 creatures with no name (CR 708.2); tapped and counters are public.
    v.types = ["Creature"];
    if (card.faceDownKey) Object.assign(v, { faceDownKey: card.faceDownKey, faceDownSet: card.faceDownSet, faceDownNumber: card.faceDownNumber });
    v.power = card.power ?? 2;
    v.toughness = card.toughness ?? 2;
    if (card.tapped) v.tapped = true;
    if (card.attacking) v.attacking = card.attacking;
    if (card.attackingCard !== undefined) v.attackingCard = card.attackingCard;
    if (card.blocking) v.blocking = card.blocking;
    if (card.blockingIds) v.blockingIds = [...card.blockingIds];
    if (card.attachedTo !== undefined) v.attachedTo = card.attachedTo;
    // Phased out, goaded, suspected, saddled, exerted: public, face down or not.
    if (card.phasedOut) v.phasedOut = true;
    if (card.goadedBy) v.goadedBy = [...card.goadedBy];
    if (card.suspected) v.suspected = true;
    if (card.saddled) v.saddled = true;
    if (card.exerted) v.exerted = true;
  }
  return v;
}

export function viewFor(state: GameState, viewer: string): GameView {
  const i = Math.max(0, state.players.findIndex((p) => p.id === viewer));
  const order = [...state.players.slice(i), ...state.players.slice(0, i)];
  const zone = (owner: string, z: ZoneId, by: "owner" | "controller" = "owner") =>
    state.cards.filter((c) => c.zone === z && (by === "owner" ? c.owner : c.controller) === owner);
  const cardById = new Map(state.cards.map((c) => [c.id, c]));
  return {
    viewer,
    players: order.map((p) => {
      const hand = zone(p.id, "hand");
      return {
        ...p,
        commanderDamage: { ...p.commanderDamage },
        libraryCount: zone(p.id, "library").length,
        handCount: hand.length,
        hand: p.id === viewer ? hand.map((c) => redact(c, viewer)) : [],
        battlefield: zone(p.id, "battlefield", "controller").map((c) => redact(c, viewer)),
        graveyard: zone(p.id, "graveyard").map((c) => redact(c, viewer)),
        exile: zone(p.id, "exile").map((c) => redact(c, viewer)),
        command: zone(p.id, "command").map((c) => redact(c, viewer)),
      };
    }),
    stack: state.stack.map((s) => {
      const card = s.cardId === undefined ? undefined : cardById.get(s.cardId);
      return card ? { ...s, card: redact(card, viewer) } : { ...s };
    }),
    turn: state.turn,
    active: state.active,
    step: state.step,
    log: state.log,
    dayNight: state.dayNight,
  };
}

// ---- Battlefield layout -----------------------------------------------------------------------
//
// Each battlefield has three rows (creatures, other permanents, lands), and each row is a grid of
// cells. A cell holds one card, a pile of identical cards, or a stack of different ones fanned out
// (SeatBoard). A new card goes in the first free cell of its default row, or onto a pile of
// identical cards there. Lands stack by themselves: a land joins the stack of lands that make the
// same mana (landGroup). Other cards only stack when a player drops one onto another. A player can
// drag cards to any cell of any row; that's only their own view of the table, so it never goes to
// the server.

export type Row = 0 | 1 | 2;
export const ROW_LABELS = ["Creatures", "Artifacts · enchantments · planeswalkers", "Lands"] as const;

const PERMANENT_TYPES = ["Creature", "Artifact", "Enchantment", "Land", "Planeswalker", "Battle"];

/** Is this a permanent card (one that can be on the battlefield)? */
export function isPermanentCard(c: { types?: string[] }): boolean {
  return (c.types ?? []).some((t) => PERMANENT_TYPES.includes(t));
}

export function defaultRow(c: { types?: string[] }): Row {
  const t = c.types ?? [];
  if (t.includes("Creature")) return 0;
  if (t.includes("Land")) return 2;
  return 1;
}

/** A card's cell; `stacked`: dropped onto another card, so it shares that card's cell as a stack. */
export interface Placement {
  row: Row;
  col: number;
  stacked?: boolean;
}
/** Manual placements by card id. Cards without one go in the first free cell of their default row. */
export type Arrangement = Record<number, Placement>;

/** Identical cards in one cell, shown as one pile. Several piles in one cell (the same `col`) are a stack. */
export interface Pile {
  key: string;
  col: number;
  cards: CardView[];
}

/**
 * The stack a land joins on the lands row: lands that make the same mana share one. The key sorts
 * the groups left to right: one color at a time (W U B R G), then lands of two, three and four colors,
 * then any color, colorless, lands that make nothing, and last the lands that do more than make mana.
 * Null for cards that don't group (not a land, a land with cards tucked under it, or one the
 * server didn't describe, as in replays from before this).
 */
export function landGroup(c: CardView): string | null {
  if (!(c.types ?? []).includes("Land") || c.hidden || c.commander || c.tucked?.length) return null;
  if (c.utilityLand) return "5";
  if (c.mana === undefined) return null;
  const colors = [..."WUBRG"].filter((x) => c.mana!.includes(x));
  const idx = colors.map((x) => "WUBRG".indexOf(x)).join("");
  if (colors.length === 5) return "2";
  if (colors.length) return colors.length === 1 ? `0${idx}` : `1${colors.length}${idx}`;
  return c.mana.includes("C") ? "3" : "4";
}

function pileKey(c: CardView): string {
  if (c.hidden || c.commander || c.tucked?.length || c.ghost) return `#${c.id}`;
  return JSON.stringify([c.name, !!c.tapped, !!c.token, c.copyOf ?? null, c.original?.name ?? null, !!c.sick, c.power, c.toughness, c.damage ?? 0, c.counters ?? null, c.attacking ?? null, c.attackingCard ?? null, c.blocking ?? null, c.blockingIds ?? null, c.gained?.map((g) => g.text) ?? null, c.affected?.map((a) => a.text) ?? null, c.keywords?.map((g) => g.text) ?? null, !!c.undoMana, c.convoked ?? null, c.votes ?? null, !!c.phasedOut, c.goadedBy ?? null, !!c.suspected, !!c.saddled, !!c.exerted]);
}

/**
 * Splits a battlefield into its three rows of piles, each row sorted by column (piles sharing a column
 * are a stack, in the order they joined it). Cards moved by hand keep their cell. On the lands row,
 * and wherever a card was dropped onto another (`stacked`), cards in one cell stack; elsewhere a card
 * whose cell holds other cards moves on to the next free one, as when one of a pile of identical
 * creatures gets tapped. `width`: the columns a row shows. Given, the other cards are centered: a row
 * nobody arranged is laid out in the middle, and a new card joins an arranged row in the free cell
 * nearest the middle. Without it (0), they fill the first free cells from the left.
 */
export function arrange(cards: CardView[], arr: Arrangement, width = 0): [Pile[], Pile[], Pile[]] {
  const cells: Map<number, Pile[]>[] = [new Map(), new Map(), new Map()];
  const stacking = new Set<string>(); // cells where a card was dropped onto another: "row:col"
  const pileOf = (c: CardView): Pile => ({ key: `${pileKey(c)}@${c.id}`, col: 0, cards: [c] });
  /** Onto a pile of identical cards in the stack, or as a new pile on top of it. */
  const join = (stack: Pile[], c: CardView) => {
    const same = stack.find((x) => pileKey(x.cards[0]) === pileKey(c));
    if (same) same.cards.push(c);
    else stack.push({ ...pileOf(c), col: stack[0].col });
  };
  const put = (row: Row, from: number, c: CardView, stacked?: boolean) => {
    for (let col = Math.max(0, Math.floor(from)); ; col++) {
      const there = cells[row].get(col);
      if (!there) {
        cells[row].set(col, [{ ...pileOf(c), col }]);
        if (stacked) stacking.add(`${row}:${col}`);
        return;
      }
      if (row === 2 || stacked || stacking.has(`${row}:${col}`) || there.some((x) => pileKey(x.cards[0]) === pileKey(c))) {
        if (stacked) stacking.add(`${row}:${col}`);
        join(there, c);
        return;
      }
    }
  };
  // Cards dropped onto another go last, so the card they were dropped on is there first.
  const unplaced: CardView[] = [];
  const placed = cards.filter((c) => arr[c.id] || (unplaced.push(c), false));
  placed.sort((a, b) => Number(!!arr[a.id].stacked) - Number(!!arr[b.id].stacked));
  for (const c of placed) put(arr[c.id].row, arr[c.id].col, c, arr[c.id].stacked);
  // Cards nobody has moved: join a pile of identical cards, or (lands) the stack of their group, or start a new one.
  const fresh: Pile[][][] = [[], [], []];
  const freshGroup: (string | null)[][] = [[], [], []];
  for (const c of unplaced) {
    const row = defaultRow(c);
    const key = pileKey(c);
    const stacks = [...cells[row].values(), ...fresh[row]];
    const pile = stacks.flat().find((x) => pileKey(x.cards[0]) === key);
    if (pile) {
      pile.cards.push(c);
      continue;
    }
    const group = row === 2 ? landGroup(c) : null;
    const stack = group === null ? undefined : stacks.find((st) => st.some((x) => landGroup(x.cards[0]) === group));
    if (stack) join(stack, c);
    else {
      fresh[row].push([pileOf(c)]);
      freshGroup[row].push(group);
    }
  }
  // New land stacks go in group order (lands that don't group after them).
  const order = fresh[2].map((_, i) => i).sort((a, b) => {
    const [x, y] = [freshGroup[2][a], freshGroup[2][b]];
    return x === y ? a - b : x === null ? 1 : y === null ? -1 : x < y ? -1 : 1;
  });
  fresh[2] = order.map((i) => fresh[2][i]);
  fresh.forEach((stacks, row) => {
    const place = (col: number, st: Pile[]) => cells[row].set(col, st.map((x) => ({ ...x, col })));
    if (!width) {
      // No width known: from the left, in the first free cells.
      for (const st of stacks) {
        let col = 0;
        while (cells[row].has(col)) col++;
        place(col, st);
      }
    } else if (cells[row].size === 0) {
      // Nothing moved by hand in this row: the row is centered.
      const start = Math.max(0, Math.floor((width - stacks.length) / 2));
      stacks.forEach((st, i) => place(start + i, st));
    } else {
      // Around cards placed by hand: the free cell nearest the middle of the cards already there,
      // then nearest the middle of the row, then the left one, so the group grows evenly.
      const boardMid = (width - 1) / 2;
      for (const st of stacks) {
        const used = [...cells[row].keys()];
        const mid = (Math.min(...used) + Math.max(...used)) / 2;
        const score = (col: number) => [Math.abs(col - mid), Math.abs(col - boardMid), col];
        let best = -1;
        for (let col = 0; col <= Math.max(width, ...used) + 1; col++) {
          if (cells[row].has(col)) continue;
          if (best < 0) best = col;
          else {
            const [a, b] = [score(col), score(best)];
            if (a[0] < b[0] || (a[0] === b[0] && (a[1] < b[1] || (a[1] === b[1] && a[2] < b[2])))) best = col;
          }
        }
        place(best, st);
      }
    }
  });
  return cells.map((m) => [...m.entries()].sort((a, b) => a[0] - b[0]).flatMap(([, st]) => st)) as [Pile[], Pile[], Pile[]];
}

/**
 * The rows a board shows, top to bottom: every row with cards in it, plus the first empty row as
 * room to play into. An empty board is one row; a board with only lands, two.
 */
export function shownRows(rows: Pile[][]): Row[] {
  const all: Row[] = [0, 1, 2];
  const spare = all.find((r) => !rows[r].length);
  return all.filter((r) => rows[r].length || r === spare);
}

/**
 * The row a card dropped on row `row` goes to. On the empty row, a card whose own row (lands,
 * creatures, other) is empty too goes there instead, so it lands where it's expected.
 */
export function dropRow(row: Row, rows: Pile[][], card?: { types?: string[] }): Row {
  if (rows[row].length || !card?.types?.length) return row;
  const own = defaultRow(card);
  return rows[own].length ? row : own;
}

/** Columns a row needs: up to its rightmost card. */
export const usedCols = (row: Pile[]) => (row.length ? row[row.length - 1].col + 1 : 0);

/**
 * Every card on the battlefield where it is now, so nothing shifts when one card moves. A card in a
 * stack outside the lands row stays `stacked` (the lands row stacks anyway).
 */
function pinAll(rows: Pile[][], arr: Arrangement): Arrangement {
  const next: Arrangement = { ...arr };
  rows.forEach((piles, r) => {
    const count = new Map<number, number>();
    for (const pile of piles) count.set(pile.col, (count.get(pile.col) ?? 0) + 1);
    for (const pile of piles) {
      const stacked = r !== 2 && (count.get(pile.col)! > 1 || !!arr[pile.cards[0].id]?.stacked);
      for (const c of pile.cards) next[c.id] = stacked ? { row: r as Row, col: pile.col, stacked } : { row: r as Row, col: pile.col };
    }
  });
  return next;
}

/** A new cell for a card, still `stacked` if it was. */
const keepStacked = (to: Placement, was?: Placement): Placement => (was?.stacked ? { ...to, stacked: true } : { row: to.row, col: to.col });

/** The cards already in a cell, other than `moving` ones. */
const cellOccupied = (rows: Pile[][], row: Row, col: number, moving: Set<number>) => rows[row].some((x) => x.col === col && !x.cards.some((c) => moving.has(c.id)));

/**
 * Moves cards (a pile from the battlefield, or a card played from hand) to a cell. Every card on
 * this battlefield is pinned where it is now, so nothing else shifts. If the cell is taken, its
 * cards swap to where the moved cards came from (or, coming from the hand, move one cell right).
 * `stack`: instead, the moved cards join the cards there as a stack.
 */
export function moveCards(cards: CardView[], arr: Arrangement, ids: number[], row: Row, col: number, width = 0, stack = false): Arrangement {
  const rows = arrange(cards, arr, width);
  const moving = new Set(ids);
  const next = pinAll(rows, arr);
  let from: Placement | undefined;
  let occupant: Pile | undefined;
  rows.forEach((piles, r) => {
    for (const pile of piles) {
      if (pile.cards.some((c) => moving.has(c.id))) from ??= { row: r as Row, col: pile.col };
      else if (r === row && pile.col === col) occupant ??= pile;
    }
  });
  col = Math.max(0, Math.floor(col));
  if (stack && occupant) {
    for (const id of ids) next[id] = { row, col, stacked: true };
    return next;
  }
  for (const id of ids) next[id] = { row, col };
  if (occupant) {
    let to: Placement = from ?? { row, col: col + 1 };
    if (!from) {
      const taken = new Set(rows[row].filter((p) => p !== occupant).map((p) => p.col));
      while (taken.has(to.col)) to = { row, col: to.col + 1 };
    }
    // The whole stack moves, not just the first pile in it.
    for (const pile of rows[row]) if (pile.col === col && !pile.cards.some((c) => moving.has(c.id))) for (const c of pile.cards) next[c.id] = keepStacked(to, next[c.id]);
  }
  return next;
}

/**
 * Moves a group of piles on the battlefield (the selected cards, or one pile) so the one grabbed
 * (`grab`) lands on a cell. Dropped on other cards, they all join those cards as a stack. Dropped on
 * an empty cell, the group keeps its shape: each pile keeps its row and column offset from the grabbed one.
 * `rows` are the rows the board shows, top to bottom; row offsets count in them, and the group shifts
 * back as a whole to stay inside them and off the left edge. A pile already in a cell the group takes
 * moves to the cell that group pile came from (following the chain, if another group pile took that
 * one, to a cell the group left empty), or failing that the nearest free cell in its row.
 * Everything else stays pinned.
 */
export function moveGroup(cards: CardView[], arr: Arrangement, ids: number[], grab: number, row: Row, col: number, width = 0, rows: readonly Row[] = [0, 1, 2]): Arrangement {
  const laid = arrange(cards, arr, width);
  const moving = new Set(ids);
  const next = pinAll(laid, arr);
  col = Math.max(0, Math.floor(col));
  if (cellOccupied(laid, row, col, moving)) {
    for (const id of ids) if (next[id]) next[id] = { row, col, stacked: true };
    return next;
  }
  const group: { pile: Pile; from: Placement }[] = [];
  const others: { pile: Pile; at: Placement }[] = [];
  laid.forEach((piles, r) => {
    for (const pile of piles) {
      const at = { row: r as Row, col: pile.col };
      if (pile.cards.some((c) => moving.has(c.id))) group.push({ pile, from: at });
      else others.push({ pile, at });
    }
  });
  if (!group.length) return next;
  const anchor = group.find((g) => g.pile.cards.some((c) => c.id === grab)) ?? group[0];
  const shown = [...new Set([...rows, row, ...group.map((g) => g.from.row)])].sort((a, b) => a - b) as Row[];
  const idx = (r: Row) => shown.indexOf(r);
  const gi = group.map((g) => idx(g.from.row));
  const dr = Math.min(shown.length - 1 - Math.max(...gi), Math.max(-Math.min(...gi), idx(row) - idx(anchor.from.row)));
  const dc = Math.max(-Math.min(...group.map((g) => g.from.col)), Math.floor(col) - anchor.from.col);
  const key = (p: Placement) => `${p.row}:${p.col}`;
  const dest = new Map<string, Placement>(); // a cell the group takes → where the pile taking it came from
  for (const g of group) {
    const to: Placement = { row: shown[idx(g.from.row) + dr], col: g.from.col + dc };
    // Moved out of a stack on its own, a card is on its own again; a stack moved whole stays one.
    const whole = laid[g.from.row].filter((x) => x.col === g.from.col).every((x) => x.cards.some((c) => moving.has(c.id)));
    for (const c of g.pile.cards) next[c.id] = whole && next[c.id].stacked ? { ...to, stacked: true } : to;
    dest.set(key(to), g.from);
  }
  const taken = new Set([...dest.keys(), ...others.map((o) => key(o.at))]);
  for (const o of others) {
    const from = dest.get(key(o.at));
    if (!from) continue;
    let to = from;
    // That cell was taken by another group pile: follow the chain to the cell the group left empty.
    for (let i = 0; i < group.length && taken.has(key(to)) && dest.has(key(to)); i++) to = dest.get(key(to))!;
    // Still taken: the nearest free cell in its own row, right first.
    for (let d = 1; taken.has(key(to)); d++) {
      to = { row: o.at.row, col: o.at.col + d };
      if (!taken.has(key(to))) break;
      if (o.at.col - d >= 0) to = { row: o.at.row, col: o.at.col - d };
    }
    taken.add(key(to));
    for (const c of o.pile.cards) next[c.id] = keepStacked(to, next[c.id]);
  }
  return next;
}

/** Drops placements for cards that left the battlefield (keeping `keep`, e.g. cards being played from hand). */
export function prune(arr: Arrangement, cards: CardView[], keep: Iterable<number> = []): Arrangement {
  const here = new Set([...cards.map((c) => c.id), ...keep]);
  const next: Arrangement = {};
  for (const [id, p] of Object.entries(arr)) if (here.has(Number(id))) next[Number(id)] = p;
  return next;
}

/**
 * The cards that sit tucked under a permanent instead of in their own cell: auras and equipment
 * under what they're attached to (whoever controls either), and cards exiled with a permanent that's
 * still on the battlefield (Oblivion Ring) under it. Keyed by the permanent at the bottom of the
 * pile (an aura on an equipment goes under the creature that equipment is on). Each list runs from
 * the back of the pile to the front, and a card's own cards sit right behind it: the land Strata
 * Scythe exiled peeks out from behind the Scythe, not between the Scythe and the creature it's on.
 */
export function tuckedUnder(players: { battlefield: CardView[]; exile: CardView[] }[]): Map<number, CardView[]> {
  const onField = new Map<number, CardView>();
  for (const p of players) for (const c of p.battlefield) onField.set(c.id, c);
  /** The cards directly under each card: its attachments first, then what it holds in exile. */
  const under = new Map<number, CardView[]>();
  const add = (host: number, c: CardView) => {
    if (host === c.id) return;
    const list = under.get(host);
    if (list) list.push(c);
    else under.set(host, [c]);
  };
  for (const p of players) for (const c of p.battlefield) {
    if (c.attachedTo !== undefined && onField.has(c.attachedTo)) add(c.attachedTo, c);
  }
  for (const p of players) for (const c of p.exile) {
    const w = c.exileStatus?.find((s) => s.kind === "with");
    if (w?.kind === "with" && w.sourceId !== undefined && onField.has(w.sourceId)) add(w.sourceId, c);
  }
  /** Back to front: each card's own pile, then the card itself (guarding against a loop). */
  const seen = new Set<number>();
  const pile = (id: number, out: CardView[]) => {
    for (const c of under.get(id) ?? []) {
      if (seen.has(c.id)) continue;
      seen.add(c.id);
      pile(c.id, out);
      out.push(c);
    }
    return out;
  };
  const out = new Map<number, CardView[]>();
  // The bottom permanents: on the battlefield and not attached to another one there.
  for (const [id, c] of onField) {
    if (!under.has(id) || (c.attachedTo !== undefined && onField.has(c.attachedTo) && c.attachedTo !== id)) continue;
    seen.add(id);
    out.set(id, pile(id, []));
  }
  return out;
}

/**
 * A player's battlefield as their board shows it: without the cards tucked under another permanent
 * (on this board or another), and with each permanent carrying the cards tucked under it.
 */
export function boardCards(battlefield: CardView[], tucked: Map<number, CardView[]>): CardView[] {
  const away = new Set<number>();
  for (const list of tucked.values()) for (const c of list) away.add(c.id);
  return battlefield.filter((c) => !away.has(c.id)).map((c) => {
    const under = tucked.get(c.id) ?? [];
    // A face-down permanent you can see: its token on top, its hidden face tucked right under it.
    const face = c.faceDown && !c.hidden ? [{ ...c, faceShown: true, tucked: undefined }] : [];
    // A mutated creature: the cards merged under its top card, the bottom one furthest back.
    const merged = (c.merged ?? []).map((m) => ({ ...m, mergedInto: c.id, tucked: undefined, phasedOut: c.phasedOut })).reverse();
    return under.length || face.length || merged.length ? { ...c, tucked: [...under, ...face, ...merged] } : c;
  });
}

/** A face-down permanent as itself (not its tucked hidden face): shown as its token, or the card back. */
export const isFaceDownPermanent = (c: CardView) => !!c.faceDown && c.zone === "battlefield" && !c.faceShown;

export const commanderTax = (p: PlayerState) => 2 * p.commanderCasts;

/**
 * The card whose art (and printed text) a card shows. A copy shows the card it copies, whatever its
 * own name: Myriad's token copies of Caller of the Pack, Mishra's Warform (a copy of an artifact).
 * A nontoken copy of a token (a Clone copying a Goblin) shows the token's art.
 */
export function artOf(card: CardView): CardView {
  if (card.copyOf) return { ...card, name: card.copyOf, token: false, art: undefined };
  if (card.tokenKey && !card.token) return { ...card, token: true };
  // An emblem ("Emblem — Elspeth, Sun's Champion") is pictured like a token, by Scryfall's emblem printing.
  if (!card.token && /^Emblem\s*[—-]/.test(card.name ?? "")) return { ...card, token: true };
  return card;
}

/** A permanent's states worth a ribbon, most important first: phased out, goaded, suspected, saddled, exerted. */
export type StateKind = "phased" | "goaded" | "suspected" | "saddled" | "exerted";
export function cardStates(c: Pick<CardView, "phasedOut" | "goadedBy" | "suspected" | "saddled" | "exerted">): StateKind[] {
  const out: StateKind[] = [];
  if (c.phasedOut) out.push("phased");
  if (c.goadedBy?.length) out.push("goaded");
  if (c.suspected) out.push("suspected");
  if (c.saddled) out.push("saddled");
  if (c.exerted) out.push("exerted");
  return out;
}

/** What each state means, for the card's hover: `whose` is its controller ("your", "Alex's"), `name` a player's name. */
export function stateLines(c: CardView, nameOf: (id: string) => string, viewer: string): string[] {
  const whose = c.controller === viewer ? "your" : `${nameOf(c.controller)}'s`;
  const who = (id: string) => (id === viewer ? "you" : nameOf(id));
  const list = (ids: string[]) => (ids.length < 3 ? ids.map(who).join(" and ") : `${ids.slice(0, -1).map(who).join(", ")} and ${who(ids[ids.length - 1])}`);
  const lines: string[] = [];
  if (c.phasedOut) lines.push(`Phased out: it's treated as though it doesn't exist (no abilities, can't be targeted, doesn't attack or block). It phases back in during ${whose} next untap step.`);
  if (c.goadedBy?.length) lines.push(`Goaded by ${list(c.goadedBy)}: it attacks each combat if able, and attacks a player other than ${list(c.goadedBy)} if able.`);
  if (c.suspected) lines.push("Suspected: it has menace and can't block.");
  if (c.saddled) lines.push("Saddled until end of turn.");
  if (c.exerted) lines.push(`Exerted: it won't untap during ${whose} next untap step.`);
  if (c.merged?.length) {
    const names = c.merged.map((m) => m.name ?? "a face-down card");
    lines.push(`Mutated: ${c.name ?? "this creature"} on top of ${list2(names)}. It has all their abilities, and they all leave the battlefield together.`);
  }
  return lines;
}
const list2 = (xs: string[]) => (xs.length < 3 ? xs.join(" and ") : `${xs.slice(0, -1).join(", ")} and ${xs[xs.length - 1]}`);
