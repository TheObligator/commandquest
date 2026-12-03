# Feedback: bug reports, feature requests and suggestions

Players send feedback from one popup with four tabs: **Bug**, **Feature**, **Suggestion** and
**My reports**. When a report is done, its player gets a notice on their next visit.

- Site: `web/src/feedback/`. `FeedbackDialog.tsx` is the popup, `FeedbackNotice.tsx` the notice,
  `store.ts` holds the shared state (who opened it, the game's reporter, recent errors) and
  `context.ts` writes what a report records automatically.
- Convex: `web/convex/feedback.ts`, with the rules in `model/feedback.ts` and the `feedback` table
  in `schema.ts`.
- Reading and closing reports: `npm run feedback` in `web/` (`scripts/feedback.ts`).

## Where it opens

- The **Feedback** button in the top bar, on every page, games included.
- In a game: **🐞 Report a bug** in the game's toolbar, the same item in the game menu (☰), and
  **🐞 Report a problem with this card…** at the end of a card's right-click menu.
- In the deck editor: the same card item in a card's menu, and in card search's **▾** menu.

Only signed-in players can send feedback, so a notice can find them. Each player can send up to 10
reports a day.

## What a report records

The player types what went wrong (a bug's title comes from its first line) or a title and a
description. The rest is added automatically and kept in the report's `context` (Markdown):

- **Everywhere:** the page's address, the site build, browser and screen, and the tab's last 20
  errors: uncaught errors, rejected promises and error toasts shown to the player.
- **In a game** (the game page registers a reporter with `setGameReporter`): the moment (turn,
  whose turn, step, the prompt or question on screen, the stack with targets), every player's
  life, cards in hand, library size and permanents, the reported card's state, and the last 100
  log lines.
- **Likely causes:** a rewind or a manual (by hand) action in the last 15 log lines, the card
  being only partly supported (`cardsupport.json`), free play, and browser errors.
- **From the game server** (`GameHub.report`, asked over the game socket with `{t:"report"}` when a
  bug report from a game is sent): the player's last 20 messages to the server (what they clicked
  and chose; questions like `details` left out), their errors there (actions that threw, errors the
  server sent them), and Forge's crash reports since the game started (`EngineErrors`; Forge doesn't
  say which game one is from, so they may be another game's). These go in `context` too.
- **Game snapshot** (a checkbox, ticked by default): the whole `GameView` as the player saw it,
  gzipped in file storage (at most 5 MB). `npm run feedback -- show <id>` saves it as JSON.
- **Game so far** (the same checkbox): the game's recording up to now (`Recording.soFar`, the replay
  format in `docs/replays.md`: every move, every hand face up). It's too big for the socket, so the
  game server uploads it to the player's Convex deployment itself (`POST /feedback/replay`, with
  `REPLAY_SECRET`, like finished replays), which keeps it in `feedbackUploads` and answers a token.
  The server sends the browser the token, and `feedback.send` claims it with `replayToken` (only the
  player it was uploaded for can). Unclaimed uploads are deleted after an hour (`crons.ts`), a player
  has at most 3 waiting, and the server uploads one at most every 15 seconds per game. Games are only
  recorded when the server has `REPLAY_SECRET`; without it a report goes without this.
  `npm run feedback -- show <id>` saves the replay and its last frame with the whole log.

## Statuses and notices

| Status | Meaning | Player sees |
|---|---|---|
| `open` | New, or not done | Open |
| `soon` | Fixed on staging, ships in the next release | In next update |
| `fixed` | Live on the player's site | Fixed (Added for features and suggestions), plus a notice |
| `wontfix` | Not doing it, with a note saying why | Won't do, plus a notice |
| `duplicate` | Already reported | Duplicate, plus a notice |

The three done statuses set `unseen`, which shows the notice (bottom right, never over a running
game) and a green count on the My reports tab. Opening My reports, or **Nice** on the notice, clears
it.

## Working through reports

Staging and production have separate databases, so each site has its own reports. The script
reads both through `npx convex run --deployment …`, which needs `npx convex login` on the machine.

```sh
npm run feedback                          # open and "in next update", both sites
npm run feedback -- show <id>             # everything, and saves the game snapshot to a file
npm run feedback -- fix <id> --note "Targeted damage now goes to what you picked."
npm run feedback -- wontfix <id> --note "Why not"
npm run feedback -- duplicate <id>
npm run feedback -- reopen <id>
npm run feedback -- delete <id>           # spam or a test: deletes it and its files, no notice
```

`fix` on a staging report marks it fixed right away. On a production report it sets `soon`.
`npm run release` then marks every `soon` report fixed once it has pushed production
(`npm run feedback -- release` does the same by hand). Write notes for players: what they'll
notice, like a changelog entry.

Deleting an account deletes the player's reports, their snapshots and replays, and any upload
waiting for a report (`convex/account.ts`).
