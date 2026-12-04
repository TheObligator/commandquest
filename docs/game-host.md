# Game server host (the Mac)

Live games run on the Mac Studio. Everything else (the site, accounts, decks, stop presets) is on
Cloudflare and Convex, so when the Mac is off only live games stop.

```
browser: commandquest.app                     browser: staging.commandquest.app
   │  wss://game.commandquest.app/ws             │  wss://game-staging.commandquest.app/ws
   ▼                                             ▼
Cloudflare Tunnel ── one tunnel, outbound from the Mac, no open ports, home IP never exposed
   │  http://localhost:8091                      │  http://localhost:8090
   ▼                                             ▼
production server, built from `production`    staging server, built from `staging`
(launchd: com.commandquest.game-production)   (launchd: com.commandquest.game)
```

Two servers, so the public site always talks to the same code it was built from. Staging's server
follows `staging` and redeploys whenever `staging` moves. Production's follows `production` and only
changes when `production` is promoted. Each accepts only its own site's origin and its own Convex deployment's sign-ins.
An idle server takes about 300 MB of memory and no CPU. Its heap is capped at 3 GB (`GAME_HEAP`,
e.g. `GAME_HEAP=4g … deploy`, if `MAX_GAMES` goes up), and it hands memory back a few minutes after
the games that needed it are over (`JVM_OPTS` in `game-service.sh`); without those settings Java
keeps whatever it once used, up to a quarter of the Mac's memory.

| | `SITE=staging` (default) | `SITE=production` |
|---|---|---|
| Builds | `origin/staging` | `origin/production` |
| Port | 8090 | 8091 |
| Address | `game-staging.commandquest.app` | `game.commandquest.app` |
| Allowed origin | `https://staging.commandquest.app` | `https://commandquest.app` |
| Convex sign-ins | `robust-barracuda-45` | `impressive-manatee-540` |
| Folder | `~/.commandquest/game` | `~/.commandquest/game-production` |
| launchd jobs | `com.commandquest.game`, `.autodeploy` | `com.commandquest.game-production`, `.autodeploy-production` |
| Logs (`~/Library/Logs/`) | `commandquest-game.log`, `commandquest-autodeploy.log` | `commandquest-game-production.log`, `commandquest-autodeploy-production.log` |

The tunnel (`com.commandquest.tunnel`), its token and the replay secret are shared, and live in
`~/.commandquest/game`.

## The service

`forge-web-server/scripts/game-service.sh` (run from anywhere in the repo). Every command acts on the
staging server unless it's prefixed with `SITE=production`, e.g. `SITE=production forge-web-server/scripts/game-service.sh status`.

| Command | What it does |
|---|---|
| `deploy` | Fetches and checks out the site's branch (or `REF=<branch or sha>`) in the server's own worktree (`<folder>/src`), builds it with tests (auto-deploy leaves the tests to GitHub CI), installs the jar and (re)starts the server. Starts the tunnel if it isn't running, but never restarts it. A failed build leaves the running server alone. |
| `status` | The server's jobs and the tunnel, the commit running, and `/health` on localhost and through the tunnel |
| `logs` | Follows the server's log and `commandquest-tunnel.log` |
| `restart` | Restarts the server |
| `restart-tunnel` | Restarts the tunnel, which briefly drops both servers' games |
| `set-token` | Saves the tunnel token to `~/.commandquest/game/tunnel-token` (mode 600, never in the repo) |
| `auto-on` | Every 15 minutes, deploys the site's branch if it's newer than what's running and no game is in progress (see Updating) |
| `auto-off` | Stops the auto-deploy job |
| `uninstall` | Removes the server and its auto-deploy job, and the tunnel too if the other server isn't installed |

Deploying builds a commit, not this working tree, so switching branches here doesn't change what
players are on. It's separate from the dev service (`web/scripts/dev-service.sh`, port 8080).

Server settings (set by the script, per server, from the table above): `PORT`, `ALLOWED_ORIGINS`
(only that site can open a game socket or read `/health`), `CONVEX_ISSUERS`, and `GIT_SHA` (shown by
`/health`).

The site finds the server through `VITE_GAME_SERVER` in `web/.env.production` and
`web/.env.staging`. In dev it's unset, and Vite proxies `/ws` to the local dev server.

## One-time setup

1. **Tunnel** (Cloudflare dashboard, the account that has `commandquest.app`):
   Zero Trust → Networks → Tunnels → **Create a tunnel** → Cloudflared → name it `commandquest`.
   Copy the token from the install command it shows (the long string after `--token`). Don't run
   that install command: it would install a system-wide cloudflared service. Then, under
   **Public hostnames**, add `game-staging` . `commandquest.app` → Service `HTTP` `localhost:8090`
   and `game` . `commandquest.app` → Service `HTTP` `localhost:8091`.
   This tunnel is separate from the existing `pdf-extract` one.
2. On the Mac:
   ```sh
   forge-web-server/scripts/game-service.sh set-token    # paste the token, Ctrl-D
   forge-web-server/scripts/game-service.sh deploy && forge-web-server/scripts/game-service.sh auto-on
   SITE=production forge-web-server/scripts/game-service.sh deploy && SITE=production forge-web-server/scripts/game-service.sh auto-on
   ```
   `status` (and `SITE=production … status`) should then show `public: {"status":"ok",…}`.
3. **Keep the Mac available.** These are login services (no root), so they start when you log
   in. In System Settings, turn on automatic login for this user and, under Energy, "Prevent
   automatic sleeping when the display is off" and "Start up automatically after a power failure".

## Updating

### Handing over (games carry on)

Each site has two **slots**, two copies of its server: slot `a` on the port above, and slot `b`
on that port plus 2 (8092 for staging, 8093 for production; launchd `com.commandquest.game-b` and
`com.commandquest.game-production-b`, logs `commandquest-game-b.log` and
`commandquest-game-production-b.log`). A deploy starts the new build in the idle slot. Once the
tunnel reaches it at `<address>/<slot>/`, it tells the old slot to drain: the old server takes no new
games, finishes the ones it has (players reconnect to it as before), then stops. New games, and
everyone opening the Play page, go to the newer server. The browser finds out which that is from
`/a/health` and `/b/health` (`slot`, `draining`, `startedAt`; `web/src/game/gameServer.ts`),
and remembers which slot its game is on. `<folder>/slot` says which slot is current. A server
started while the other slot is current (after logging in again, or launchd restarting a crashed
one) drains straight away.

This needs two path routes per site in the tunnel. Until they're there, `status` says
"deploys restart in place", and deploys restart slot `a` as below. To add them (Cloudflare
dashboard, Zero Trust → Networks → Tunnels → `commandquest` → Public hostnames), add four public
hostnames:

| Subdomain | Domain | Path | Service |
|---|---|---|---|
| `game-staging` | `commandquest.app` | `^/a/` | `HTTP` `localhost:8090` |
| `game-staging` | `commandquest.app` | `^/b/` | `HTTP` `localhost:8092` |
| `game` | `commandquest.app` | `^/a/` | `HTTP` `localhost:8091` |
| `game` | `commandquest.app` | `^/b/` | `HTTP` `localhost:8093` |

They must come **before** the existing `game-staging` and `game` hostnames without a path, which
catch everything else. The tunnel tries the routes from the top. If the dashboard lists the new ones
last, move them up, or delete the two plain ones and add them again so they end up last. Then
`game-service.sh status` (and `SITE=production … status`) should say "the tunnel routes /a/ and /b/".
The first deploy after that still restarts in place, because the running server doesn't answer
under `/a/` yet. Every deploy after it hands over.

### Crashes and restarts of the Mac

Each slot saves its games in progress to `<folder>/saves-<slot>/` (one folder per game: its decks
and `game.json`, replaced at each quiet moment: a player getting priority with nothing on the
stack, outside combat, at most every 3 seconds; `GameSave`, `SavedGames`). A game that ends is
deleted. When a server starts, it puts back the games left in its folder from the last 12 hours.
Each starts again from its last save and waits 15 minutes for its players, and signing in waits
until they're back. Players are told the game was restored and that effects lasting until end of
turn are gone. Forge's game-state format keeps every zone in order, counters, attachments, face-down
cards, life, mana pools, the turn and the step, and `GameSave` adds commander damage and tax, the
monarch, the initiative and day or night. It loses effects from resolved spells, delayed triggers,
counts like spells cast this turn, and rewind history. If the server is restarted on purpose
(`restart`, or an in-place deploy), its games come back too, except a production deploy's (below). Only games that end, or are older than
12 hours, aren't put back.

### Restarting in place

Without the slot routes (or with `NO_HANDOVER=1`), games in progress end when the server restarts.

With `auto-on`, a launchd job per server (`com.commandquest.autodeploy` and `…autodeploy-production`,
logs in `~/Library/Logs/`) checks for a new commit on the server's branch (`origin/staging` or
`origin/production`). It doesn't run the tests itself: GitHub CI runs them on every push. It builds
the commit without them (seconds, since Maven reuses Forge's modules when they haven't changed),
waits for that commit's `Web` workflow run to pass (`gh run list`, so `gh` must be logged in), then
installs it. A commit CI failed isn't deployed: rerunning the failed job, once it passes, deploys it,
and so does a newer commit. With no CI run to go by 10 minutes after the commit (`gh` not logged in,
say), it builds and tests the commit on the Mac as before (once more if the tests fail, since a
timing-sensitive test can fail while the Mac is busy).

- A new commit that changes nothing the game server runs (only `web/`, which the site deploys on its own,
  `docs/`, `.github/` or top-level `*.md` files) is counted as deployed without a restart: nobody is warned and
  no game ends or is put back. `/health` keeps reporting the build that's running.
- With the slot routes, both sites hand over (above): nobody waits and nobody is warned.
- Otherwise neither site waits for games to end (**staging** checks every minute, **production** every 15
  minutes). If games are in progress after the build, it warns them (`POST /admin/restart-notice?seconds=300`,
  with the secret in `<folder>/restart-token`; the server sends every signed-in browser a `restart` countdown
  banner), waits 5 minutes, then restarts.
- On **staging** those games come back from their saves after the restart. On **production** they end
  (`END_GAMES`, on by default there: the warning says `&end=1`, so the banner says the game will end, and the
  deploy stops the server and clears `saves-a/` before starting the new build). Saves still bring production's
  games back after a crash or a restart of the Mac.

A commit whose build (or, when it tests here, tests) fails twice isn't retried (it's recorded in `<folder>/failed`) until a
newer one lands, and the running server stays as it was. The job runs a copy of this script,
`<folder>/game-service.sh`, refreshed by each deploy (run `auto-on` again to pick up a new interval).

This is how the nightly Forge sync (docs/deploy.md) reaches staging's games. To deploy right away instead,
run `game-service.sh deploy`, which doesn't wait for games to finish.

## The engine inside the server

`forge-web-server/src/main/java/forge/web/engine/`:

- `ForgeEngine` starts Forge once per process with no desktop GUI (`HeadlessGui`). It finds the card
  scripts in `forge-gui/res` (`FORGE_ASSETS` overrides), and loads them lazily: a name index at
  startup (about 5 s), each card parsed the first time a game uses it. Forge keeps its user files in
  `~/Library/Application Support/Forge`.
- `GameSession` runs one Commander game. Human seats use Forge's own human controller
  (`PlayerControllerHuman`, from upstream `forge-gui`), the same one desktop Forge and its network
  play use, so every rules prompt (targets, modes, blockers, mulligans…) is Forge's. Its prompts reach
  a seat through an `IRemote`. In production that's the player's WebSocket, and in the tests a
  scripted stand-in. Other seats are Forge AI.
- Human seats are created by `WebLobbyPlayer` with `WebPlayerController`, a small subclass of
  Forge's controller that plays the mulligan as Commander does: the first mulligan is free even
  1v1 (Forge only frees it with 3+ players or in Brawl), and cards go to the bottom once you keep,
  not straight after each mulligan (London mulligan, CR 103.5).
- `HeadlessGui` gives Forge the single UI thread it expects (`forge-ui`). Browser answers are applied
  on that thread.

`GameSessionTest` plays a real four-player Commander game (one scripted human, three AI) for
several turns, and `GameHubTest` does the same through the WebSocket, as a browser would.
The socket protocol is in docs/game-protocol.md.

Server settings for games: `CONVEX_ISSUERS` (whose sign-ins are accepted; defaults to staging and
production), `MAX_GAMES` (default 4), `REPLAY_SECRET_FILE` (set by `game-service.sh` to
`~/.commandquest/game/replay-secret`: replays are recorded and sent to Convex, docs/replays.md).
