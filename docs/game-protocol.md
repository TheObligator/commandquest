# Game protocol (browser ↔ game server)

One WebSocket, `wss://game.commandquest.app/ws` (in dev, `/ws` on the Vite server, proxied to the
local game server). Every message is a JSON object with a type in `t`. Server: `forge-web-server`
(`GameHub`, `engine/BrowserSeat`, `engine/ViewJson`). Client: `web/src/game/useLiveGame.ts`.

The server runs Forge's own human controller for your seat, so the prompts and questions are
Forge's, word for word. Forge AI plays the other seats, except at a multiplayer table (docs/tables.md), where each player has their own.

## Signing in

| Browser sends | Server answers |
|---|---|
| `{t:"hello", token}`: the Convex Auth token (`useAuthToken()`) | `{t:"hello", game, autoPass?}`, or `{t:"error"}` and close code 4401 |

The server checks the token itself (`ConvexAuth`): RS256, issued by one of `CONVEX_ISSUERS` (default:
the staging and production Convex site URLs), audience `convex`, not expired, signed by a key from
`<issuer>/.well-known/jwks.json`. Everything except `ping` needs a signed-in socket.

## Reconnecting

A game belongs to its player, not to the socket. When the socket closes mid-game, the game waits
5 minutes for that player (Forge simply waits for their next answer), then ends. Signing in again
within that time resumes it: `hello` comes back with `game: true` (and `autoPass`, the last mode
set), followed by the current `state`, the `prompt` on screen if there is one, and an `ask` for
every question still open. Stops and yields are kept on the server.

Signing in from a second tab takes the game over the same way; the first tab gets `{t:"moved"}`
and stays out of it until the player brings it back (the client signs in again).

The browser pings every 10 seconds and treats 25 seconds of silence as a dropped connection, since
a sleeping laptop or a dead Wi-Fi link can leave a socket that never reports closing. Browsers run
a background tab's timers only about once a minute, so a late heartbeat just pings and the silence
check waits for an on-time one: a tab in the background doesn't keep reconnecting. Restarting
the game server still ends every game: they're only in its memory.

## Starting a game

`{t:"start", deck: {name, cards: [{name, quantity, board, set?, collectorNumber?, standIn?}], tokens?, id?, abilities?, later?}, name, opponents, freePlay?}` starts a Commander
game against 1–3 Forge AI seats, each playing a random Commander precon that ships with Forge
(`forge-gui/res/quest/commanderprecons`). `board` is `commander` or `main` (others are ignored).
Card names are Scryfall's; double-faced cards resolve by their front face. `set` and
`collectorNumber` (Scryfall's) pick the printing, so the card's set, and the tokens it makes, match
the one in your deck; Forge's default printing is used when it doesn't have that one. `tokens` is
the deck's token art, `{"<token identity>": "<Scryfall id>"}` (identity as in `web/src/tokens.ts`,
e.g. `goblin|R|1/1`); your tokens are tagged with it. `id` is the saved deck's id (the view's `deckId`) and
`later` the abilities saved with it to be used later, `[{card, text, when, phase?, whose?, ask?}]` (`later` below),
`abilities` the ability settings saved with it, `[{text, autoYield?, decision?}]` (`yield` below), used
from the start. Decks have at most 1000 cards
(`Decks.MAX_DECK_SIZE`).

If Forge doesn't know a card, the answer is an `error` that lists them, unless `freePlay` is on and
the card has a `standIn`: Scryfall's data for it, `{name, manaCost, typeLine, oracleText, power?,
toughness?, loyalty?, defense?, layout, faces?}` (`faces`, the same fields, for transform and modal
double-faced cards). It then plays as a stand-in with that name, cost, types and stats and no
abilities: players do what its text says by hand (`StandIns.java`). Stand-ins belong to that deck
only and are never added to Forge's card database; malformed data is refused like an unknown card.

`rewind` (0–4, default 0) is how far back players may ask to rewind ([rewind.md](rewind.md)): 0 off,
1 your last action, 2 this turn until you learned something hidden, 3 this turn, 4 into the previous turn.

`freePlay` (default true) allows the things players do by hand at a paper table: `manual`,
`counter`, `payFree`, `library` and `libraryCards`. When it's false those are refused with a `notice`, and only the cards' own
effects change the game. Free play only ever acts for the browser's own seat, never for AI seats.

One game per user: starting another (or from another tab, which gets `{t:"replaced"}`) ends the
old one. Closing the socket doesn't (see Reconnecting). `MAX_GAMES` (default 4) caps games on the
server, counting games waiting for their player.

## Joining a table's game

`{t:"table", key, deck}` joins a multiplayer table's game (docs/tables.md). `key` is the table's
game key from Convex (`tables.get`), and `deck` is the same as for `start`. The server reads the
table's roster from the Convex deployment the player signed in with, and answers `error` if the
player isn't on it. While others are still to come, everyone already in gets
`{t:"tableWaiting", joined, total, waitingFor: [names], seconds}`. Once all are in, or after
`seconds`, the game starts and `state` follows as usual. `{t:"tableGone", message}` means there's
no such game (it ended, or it started without you). One game per user applies: joining ends any
other game you're in.

## Deploy handover

A server that a newer one has taken over from (docs/game-host.md) is **draining**. It keeps its
games, but answers `start`, a `table` join for a game it isn't running, and `watch` for a game it
doesn't have with `{t:"serverMoved"}`. The browser then connects to the newer server
(`/a/ws` or `/b/ws`) and asks again. `/health` has `slot`, `draining` and `startedAt`.

## Watching a table's game

`{t:"watch", key}` watches a table's game as a spectator (docs/tables.md). The server reads the
roster again and answers `error` unless the table lists you as watching (or if you're playing at
it). Before the game has started it answers `{t:"watchWaiting"}`, and the browser asks again.
Then `{t:"watching", seeAll}` and `state` messages follow as the game goes on. Their `view` has
`spectating: true` (and `seeAll` when every card is face up), and is laid out from the first
player's seat. `{t:"unwatch"}` stops.

## Server → browser

| `t` | Meaning |
|---|---|
| `state` | `view`: the game as you see it, in the client's `GameView` shape (`web/src/game/view.ts`), plus `gameOver` and `lost` on a player who is out of the game (lost or conceded; Forge keeps them in the seating), `playable` (your cards you can cast, play or activate right now and can pay for, not counting mana abilities; empty unless you have priority) and `landDrop` (it's your turn and a land in your hand could still be played this turn, timing aside, so the browser can ask before you pass your turn with it unplayed). `outcome`: once you've lost, how ("You conceded."); when every human seat has lost, the game ends for everyone (Forge's `AllHumansLost`). `autoYieldsOff`: you've disabled all your auto-yields. `freePlay`: this game allows manual overrides. `rewind` (when the game allows it): `{level, options, pending?, note?, noteId?}`, `options` the timeline you may rewind to, newest first, each `{point, level, label, turn, phase, player, stepStart, kind, last}` (`last`: just before your own last action, what "Undo last action" takes back; `kind` `timeline`, or `attackers` / `blockers` to declare them again until combat damage) (`label` like "Before: AI 1 cast Lightning Bolt"), `pending` a request waiting on players `{by, mine, label, approved, needsMe, waitingOn}`, `note` the last thing that happened to a request (its `noteId` changes each time). `autoPassing`: an auto-pass you started is still going (Forge ends it when it gets there or something needs you). `selection`: what Forge's current prompt lets you click, `{cards, players, stack, chosen, actionable, offer}` (ids; `offer`: the faces of offered cards from places the table doesn't show, like your library during a search; `seen`: the other cards you're looking at there, like the rest of the library you're searching; the browser shows both in a window). `revealed`: cards Forge is showing you right now (an opponent revealing their hand). Players carry `counters` (energy, experience, rad…) besides `poison`. Stack items carry `text` and `targets` (`[{label, cardId?, playerId?}]`); abilities on the stack also carry your yield settings: `yieldKey`, `autoYield`, and for your own "you may" triggers (asked by Forge, or by one of its effects) `optional` and `decision` (`ASK` / `ACCEPT` / `DECLINE`); `mine`: from a card you own, so its setting can be saved with your deck. `abilities`: all your ability settings, `{set: {<ability text, or key>: {autoYield, decision}}, cardOnly: [key]}` (an ability's setting is under its full key when `cardOnly` has the key, else under its text: the key after "Card (id): "). `deckId`: the deck's id from `start` / `table`. `later`: abilities you've put off to a step (docs/use-later.md), `[{id, card, cardId?, label, when, phase?, whose?, ask, everyTurn, everyCopy, text, due?, dueCard?, threat?}]`: `text` says when, `due` why you're asked about it now, `threat` that it's only a warning. `combos`: yours (docs/combos.md), `{recording?: [step], running?: {id, loop, times?}, list: [{id, name, steps, gains, loops, ref?}]}` (`ref`: the known combo it was recorded as). Sent whenever it changes. Hidden information is already removed (below). Tokens carry `tokenArt` (the Scryfall id from their owner's deck, when it has that kind of token), `tokenKey` (Forge's image key) and, when Forge knows the printing, `tokenSet` / `tokenNumber` (Scryfall's), for their art. Each player has `mana` (their floating mana by symbol, W U B R G C) when their pool isn't empty. `log`: the game log's last lines, oldest first, as Forge writes them except that each line names its own card as "Name (id)" (so the browser can link it) and a resolving spell or ability is just "Name (id) resolved." / "Name (id)'s ability resolved." rather than its whole rules text (`engine/LogLines`). |
| `restart` | `{at, seconds}`: the server restarts for an update in `seconds` (staging deploys, docs/game-host.md); also sent on sign-in while one is coming. The browser shows a countdown; games in progress end then. |
| `prompt` | Forge is waiting for you: `message`, and two buttons `ok` / `cancel`, each `{label, enabled}` with Forge's labels ("OK", "Keep", "Mulligan", "End Turn"…). Answer with a button or by clicking a card or player. Sent again with the new `message` when Forge sets a prompt's text after its buttons. While you pay mana for a spell or ability, it also has `pay`: `{cost, card, cardId, kind, free, sources, pool}` (`cost` like `{2}{G}`, still unpaid; `kind` `spell`, `ability` or `effect`; `free` when this game has free play; `sources`: your untapped permanents that can pay; `pool`: the kinds of floating mana, W U B R G C, that can pay some of it, so colorless isn't offered for {W/U}). Then `ok` is Auto-pay (enabled when your untapped sources can pay). The server plans it (`engine/AutoPay`): among sources that just tap for one mana (no damage, sacrifice or life), the cheapest set, preferring sources that can make fewer colors (basics before dual and any-color lands, a mana rock before a filter land), leaving creatures untapped, and leaving up what the spells in your hand need (a Plains for the Swords to Plowshares), that keeps a spell in your hand castable, taking 1 damage from a pain land or talisman. The first press taps the planned sources with their mana left floating (pain lands wait), and `pay` then has `autoPaid` (the names of what it tapped), `ok` is "Confirm" and `cancel` "Undo auto-pay": OK spends the mana (tapping any pain lands then) and finishes; Cancel, a card click or `payFree` untaps them first (`engine/ManaUndo`), and the payment is as it was. While a combo records or runs, one press pays straight through. Costs it can't plan (hybrid, Phyrexian, floating mana, only sources with drawbacks) fall back to Forge's own auto-payment, `cancel` stops the cast, clicking your mana sources pays by hand, and `payFree` pays nothing. Convoke, improvise and waterbend have no step of their own (`engine/Convoke`): while paying for such a spell, `pay` also has `helpers` ("Convoke", "Improvise", "Waterbend") and `helped` (card id → the symbol each helper paid, "G" or "1"), the untapped creatures or artifacts that can help are in `sources`, and those tapped so far are marked `convoked` (the symbol) on the battlefield. Clicking one taps it for a symbol of its color still needed (convoke), else {1}; clicking it again takes it back. When two of its colors fit, or it also has a mana ability of its own, an `ask` with `mana` asks which by the card, the helper's options tagged `tag: "Convoke"`. Auto-pay uses helpers only for what your mana sources can't pay (`ok` is enabled when helpers plus sources can pay), and Undo auto-pay untaps them too. A yes/no about a card has `entering`: `{card, player, name, title, reminder, question?, ok?, cancel?, pick?, heading?}`, asked in a window: as a permanent enters (Unleash, Riot, Devour, a clone's "enter as a copy"), or with `heading` (the card's name) for other two-answer questions about a card: Fabricate (counters or Servos), "pay to stop it" (Rhystic Study), echo and cumulative upkeep, tap or untap, odds or evens, heads or tails, and two answers of its own. `ok` / `cancel` there are plain words for what each button does. A "you may" (an optional trigger, which Forge asks as it resolves, or an effect asking) has `entering` too, with `youMay: true`, `title` the trigger's condition ("Whenever you cast a creature spell"), `question` in plain words ("Draw a card?"), `cause` (`{card, name}`: what set it off, when you can see it) and `preset` (`{key, text, mayAsk, mine?}`: the ability's always yes / always no setting, absent when it can't be set). A prompt that picks cards or answers yes/no with no card from Forge gets `card`, the spell or ability resolving or being cast. While you vote for a permanent or player (Council's Judgment), you click it on the table: the prompt has `vote` (the count, as below) and permanents voted for have `votes` (player ids) in everyone's view. |
| `waiting` | No prompt for you right now (others are deciding). |
| `ask` | A question that blocks the game: `{id, kind, title?, message, options?, selected?, min, max, card?, mana?, yesNo?}`. `yesNo`: Forge's yes/no confirm (the browser keeps these in its Decision panel unless it has a `card`, then it asks in a window showing the card; every other question gets a window). Asks about a card carry it in `card`; when Forge doesn't say, the server adds the spell or ability resolving or being cast. `mana`: every option is a color of mana to make (a filter land's or "any color" mana ability), each option carrying `mana` (W U B R G C), and the browser asks it in a small window by the card. `kind` is `choose` (pick `min`–`max` of `options`, each `{label, cardId?, playerId?, card?, mana?, max?}`), `info` (Forge reveals `options` to you: look, then answer with an empty `choice`), `text` (`initial`, `numeric`), `order` (put `options` in order, `top` naming the first place; answer with `min`–`max` option indexes in order: cards for the top of your library, triggers, damage order, or `distribute` (divide `amount` among `options`, each at least 1 when `atLeastOne` and at most its `max`; answer with one number per option), `damage` (split an attacker's `amount` combat damage among its blockers, each option carrying `lethal`, plus the player or permanent it attacks, marked `defender`, when it can take some: with `trample` only once every blocker has lethal damage, with `free` ("as though it weren't blocked") anywhere, with `ordered` (Forge's old ordered-combatants rule) each blocker lethal before the next gets any; answer with one number per option. A split that breaks the rules, or no answer, gets the suggested one: lethal to each blocker in order, the rest to the defender. A lone blocker that can't take more than lethal isn't asked). `arrange` (scry and the like: each of `options` to the top or the bottom of your library, as `toTop` / `toBottom` allow; answer with the indexes for the top, first = top, then -1, then the ones for the bottom, last = bottom). `scry` (a scry or surveil, any number of cards, in one window: each of `options` stays on top or goes `away`, `bottom` or `graveyard`; answer with the indexes for the top, first = top, then -1, then the ones going away; an answer that doesn't place every card exactly once is ignored, so it can be sent again). An answer that doesn't fit gets Forge's default. `kind: "modes"`: a modal spell's modes all at once, or a spell's optional costs (`optional`: kicker, buyback…); each option has its text (`label`), its extra cost (`cost`, spree and tiered; an optional cost's), what it does (`detail`, optional costs) and with `weighted` its pawprints (`weight`, `max` then counts pawprints); `repeat`: a mode may be chosen more than once; `base`: the spell's own mana cost and `escalate` the cost per mode after the first, for the total. Answer with the picked indexes, a mode once per time chosen (`min`..`max` of them). Modes Forge won't allow are listed with `off`, why ("No legal target", "Already chosen"), and can't be picked. `cancel`: the window may back out of casting the spell (answer with no `choice`); the server then refuses the next targeting or paying step for it, and Forge puts the card back. A type or color chosen as a card enters has `about` ("Cavern of Souls is entering"); colors chosen for mana (Utopia Sprawl, Caged Sun, a mana ability) carry `mana` on each option, other colors (protection, Painter's Servant) don't; creature type options have `count`, how many of your cards have that type. `kind: "vote"` (`engine/Votes`): a vote (Council's Judgment, Expropriate); each option has `votes` (the player ids who voted for it so far) and a card's its `card`; `voters` lists everyone in turn order from the caster (`{player, votes: [labels], now?}`), `text` the ability's text; answer with the option's index, or nothing when `min` is 0. While someone else votes, your view has `vote`: `{card, cardName, question, voter, options: [{label, cardId?, playerId?, votes}], voters}`. |
| `over` | The game ended. |
| `details` | Answer to `details` (below). Battlefield cards in `state` also carry `untapLock` (`next` or `never`) when kept from untapping by hand, and, all public: `phasedOut`, `goadedBy` (player ids), `suspected`, `saddled`, `exerted`, and on a mutated creature `merged` (the cards under its top card, top to bottom, each a card object; the creature's own card, when one mutated onto it, has `self`). A mutated creature's abilities from the cards under it are in its `gained` list with `source` (that card) and `mutate`; its "whenever this creature mutates" triggers also have `mutateTrigger`, and the table lists them on hover only. |
| `shown` | Cards revealed to you (an opponent's hand, a card someone revealed, a library searched with nothing found): `title` (Forge's, like "Looking at cards in AI 1's hand"), `cards` (their faces) and `note` when there are none. The game doesn't wait: the browser shows them in a window you close. |
| `notice` | `message`: why your last card click did nothing (e.g. "You can only play a land in a main phase. It's your Upkeep now: press OK to move on."). Forge itself ignores such clicks silently. |
| `actions` | Answer to `actions`: `{id, actions: [{ability, label, enabled, later?}], reason?, triggers?}`, everything the card can do in Forge's words, enabled if you can do it now, and `reason` when you can't do any of it. `later`: it can be put off to a step (`sorcery`: only to your own main phases). `triggers`: its triggered abilities and its activated ones (`activated`; not mana abilities, which never use the stack), for their settings (`yield`): `[{key, text, mayAsk?, mine?, activated?}]`, `mayAsk` when it can ask you a "you may", `mine` for a card you own. An activated ability's `key` is Forge's yield key for it on the stack. |
| `libraryCards` | Answer to `libraryCards`: `{top, cards}`, your library's cards top first (all of it when `top` is 0), shown face up to you only. |
| `error` | `message` to show. |
| `pong` | Reply to `ping`. |
| `tableWaiting` / `tableGone` | A table's game: who it's still waiting for / it isn't on (see Joining a table's game). |
| `moved` | Another tab of yours signed in and took this game. |

## Browser → server

| `t` | Meaning |
|---|---|
| `ok` / `cancel` | The prompt's buttons. OK passes priority. |
| `card` `{id}` | Click a card (play it, cast it, tap it for mana, choose it as a target or attacker…). Forge decides what the click means. |
| `actions` `{id}` | What can this card do? (its right-click menu). Answered with `actions`. |
| `ability` `{id, ability, label}` | Use that ability of the card (from `actions`): the same as clicking the card, but if Forge asks which ability, this one is picked (by id, else by `label`). |
| `yield` `{key, autoYield?, decision?, everyCopy?}` | Auto-yield to an ability (by its `yieldKey`, or its `key` from `actions` / `details`, so also when it isn't on the stack) and, for your "you may", `decision` `ACCEPT` / `DECLINE` / `ASK`. It's for every copy of the ability unless `everyCopy: false` made it this card only. For this game (`engine/AbilitySettings`), plus what the deck brings. |
| `manual` `{id, action, to?}` | Manual override on one of your own cards (on the battlefield: you control it; elsewhere: you own it), outside the rules, logged "(by hand)" (`engine/ManualActions`). `action`: `tap`, `untap`, `faceDown`, `faceUp`, `skipUntap` (doesn't untap during its next untap step), `neverUntap` (put back after every untap step), `untapNormally`, `tokenCopy` (Forge's CopyPermanent), `toBattlefield` (permanent cards only; not cast, so nothing goes on the stack), `toHand`, `toGraveyard`, `toExile`, `toCommand`, `toLibraryTop`, `toLibraryBottom`, or `reveal` to the player ids in `to`. On a permanent: `eot:<key>`, an until-end-of-turn effect, on any permanent (like counters): a keyword (`flying`, `firstStrike`, `doubleStrike`, `trample`, `haste`, `vigilance`, `lifelink`, `deathtouch`, `menace`, `reach`, `indestructible`, `hexproof`, `shroud`, `protWhite`/`Blue`/`Black`/`Red`/`Green`/`Everything`), `unblockable`, `cantBlock`, `cantAttack`, `cantAttackOrBlock`, `mustBeBlocked`, `lure`, `switchPT`, `preventDealtBy`, `preventDealtTo`, `pt:<±a>:<±d>` (±99), or `control` (someone else's permanent: yours until end of turn, untapped, with haste); the list is `ManualActions.EOT`. `attack`: put your creature into combat attacking the player in `to`, tapped, on your turn after attackers are declared. `removeFromCombat`: any attacking or blocking creature. `goad` (someone else's creature, Forge's Goad: until your next turn), `phaseOut`, `transform` (double-faced; the state marks these `transformable`), and from hand `plot` (exiled and plotted) or `discard` (a real discard, with its triggers). `foretell` and `suspend:<n>` (1–20 time counters; gains suspend) from hand. `cast:pay`, `cast:free`, `cast:cost:<Forge mana cost>`: you may cast it from exile or your graveyard that way until it leaves (a face-down exiled card you may look at counts too). `exileFaceDown`: exile it face down; only the player ids in `to` (you may be one) may look at it, none for nobody. Face-down cards in the state carry `visibleTo`, the players who may look at them. Moving a card between hidden zones (hand, library) doesn't name it in the log. If it doesn't apply, the answer is a `notice`. |
| `later` `{action, …}` | Abilities put off to a step (docs/use-later.md). `set` `{id, label, when, phase?, whose?, ask?, everyTurn?, everyCopy?}`: the card's ability with that text, `when` `BEFORE_MY_TURN`, `MY_UPKEEP`, `NEXT_END`, or `STEP` with Forge's `phase` name and `whose` turn (`ME`, `OPP` or a player id). `cancel` `{id}`, and `leave` `{id}` (asked about it now: not now), by the entry's id. |
| `combo` `{action, …}` | Your combos (docs/combos.md): `record`, `keep` `{name?, ref?}` (stop recording and keep it), `discard`; `run` `{id, times}` (`times` 0: until stopped), `stop`; `rename` `{id, name}`, `remove` `{id}`. While one runs, no prompts or questions are sent to you and your moves are ignored; after it, the prompt comes again. |
| `details` `{id}` | Forge's text for the card as you may see it (`CardDetailUtil.composeCardText`: rules text plus what's changed, like granted abilities). Answered with `details` `{id, text, sick, owner, commanderCasts?, triggers?}` (`triggers` as in `actions`). |
| `counter` `{id, type, delta}` | Manual override: put `delta` counters of `type` (Forge's counter name, e.g. `+1/+1`, `Loyalty`, `Charge`; letters, digits, `+ - /` and spaces, up to 24) on a permanent, or take them off when `delta` is negative (±99 at most). Outside the rules, on any permanent; the game log records it ("… (by hand)"). |
| `payFree` | Free play only: pay the rest of the mana cost you're paying now (a prompt with `pay`) with nothing, for a card whose "without paying its mana cost" isn't scripted right. Other costs (tapping, sacrificing, life) are still asked for. Logged "… without paying its mana cost (by hand)" (`engine/Payment`). If nothing's being paid, the answer is a `notice`. |
| `manaOptions` `{ids}` | How each of these cards (yours, untapped) can be tapped for mana now (`engine/ManaTaps`): its own mana abilities whose cost is {T} (perhaps with life to pay), and other permanents' "Tap an untapped <type> you control: Add …" abilities (Urza, Lord High Artificer) it can pay. Answered with `manaOptions` `{options: [{id, picks: [{source, ability, choice, mana, via?}]}], reason?}`: `mana` is what it adds as symbols ("W", "CC"), `choice` Forge's color choice, `via` the other card's name, `damage?` the damage it deals you and `life?` the life you pay or lose (pain lands, Ancient Tomb, Mana Confluence, City of Brass's "becomes tapped" trigger). Cards with no way are left out. Allowed whenever you have priority or are paying a cost, or any time with free play; otherwise empty with a `reason`. Abilities with other costs (mana, sacrifice) or special choices are left out. |
| `tapForMana` `{picks: [{card, source, ability, choice}]}` | Taps each card as picked (one of its `manaOptions`), as Forge's own mana ability: the cost is paid, the color chosen, and it resolves through the stack's mana-ability path, so mana triggers happen. The mana goes to your pool; one log line names the cards and the mana. A pick that's no longer possible is skipped with a `notice`. |
| `payPool` `{color}` | While paying a cost (a prompt with `pay`): pay with one mana of `color` (W U B R G C) from your pool, or `all` for as much as the pool can pay (Forge's `InputPayMana.useManaFromPool`). |
| `library` `{action, n?, to?, top?, away?}` | Free play, your own library, logged "(by hand)": `draw`, `mill` (to the graveyard) or `exile` the top `n` cards (1–99, default 1, names logged for mill and exile), `revealTop` to the player ids in `to`, or `shuffle`. `scry` / `surveil`: card ids, `top` (stays on top, top first) and `away` (to the bottom / the graveyard), together exactly your library's top cards; done as Forge's own scry or surveil (`WebPlayerController` answers its question with them), so triggers happen. If the library changed, the answer is a `notice`. If it doesn't apply (an empty library), the answer is a `notice`. |
| `letSearch` `{to}` / `endSearch` `{owner}` | Free play: let another person at the table search your library; the state's `searching` lists whose library you may search. They list it with `libraryCards` `{owner}` and may `manual` `exileFaceDown` (only they may look) or `toExile` its cards, into your exile. `endSearch` from the searcher ends it and shuffles that library. |
| `libraryCards` `{top, log?}` | Free play: list your library for you only (`top` 0: all of it, a search; else its top `top` cards). With `log`, the game log says you searched it or looked at the top cards; the client sends it when you open the list, and refreshes without it. Answered with `libraryCards`. Move a card out with `manual`, like any card you own. |
| `yieldsOff` `{off}` | Disable all your auto-yields (or turn them back on) without forgetting them. |
| `player` `{id}` | Click a player (targets, attacking a player). |
| `answer` `{id, choice, text?}` | Answer `ask` `id`: `choice` is a list of option indexes (empty for none/cancel), `text` for a `text` question. |
| `stops` `{stops: {"<player id>": ["UPKEEP", …]}}` | The steps on each player's turn where you want priority (Forge `PhaseType` names). Every other step is skipped. Sent at the start and on every change. |
| `autopass` `{mode}` | `END_OF_TURN`, `BEFORE_MY_TURN` (until the end step of the player before you), `UNTIL_MY_TURN` (until your next turn starts), `UNTIL_MY_TURN_ALL` (the same, but it keeps passing when someone uses the stack, like MTGO's F6), `ACTION_OR_END_STEP` (until this turn's end step), or `null` to cancel. Forge still stops when something needs you. |
| `concede` | Concede: you're out the next time someone is about to get priority (`WebPlayerController.concede`). Until then your own decisions are answered for you; another player's is waited for, and a `notice` says so. |
| `rewind` `{action, point?, kind?}` | Rewinding ([rewind.md](rewind.md)): `ask` to go back to `point` of `kind` (one of the view's `rewind.options`; `kind` defaults to `timeline`), `yes` / `no` to answer someone else's request, `cancel` to take yours back, `change` `{cards}` to put your creatures (all in it, or all out of it) in or out of this combat's attack or blocks (a rewind to redeclare, with the rest as declared). If it can't be done, the answer is a `notice`. |

## Hidden information

The server builds each player's view from Forge's views and removes what that player may not see
(`ViewJson`, using Forge's `CardView.canBeShownTo` and `canFaceDownBeShownTo`):

- Other players' hands and every library: counts only (`handCount`, `libraryCount`).
- A face-down card: `hidden` and `faceDown`, plus public facts (tapped, counters, its 2/2), unless
  Forge lets you look at it.
- Question options that are cards you can't see say "Hidden card".
- Forge's start-of-game list of AI-deck cards it plays badly is turned off
  (`GameRules.setWarnAboutAICards(false)`): it would show you the AI's decklist.

`GameHubTest` plays a game over the socket and checks that opponents' hands are never sent.

## Not yet

- Keeping the parts of a game Forge's saved state can't hold across a crash or a restart of the Mac
  (effects until end of turn, delayed triggers: docs/game-host.md).
