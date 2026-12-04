// Watching a table's game (#/watch?table=<id>, docs/tables.md): the usual table, read only, as every
// player sees it (or every card face up, when the host allows it), with the table's chat beside the
// log. Before the game starts, the table's lobby shows instead.
import { useConvexAuth, useMutation, useQuery } from "convex/react";
import { useEffect, useMemo } from "react";
import { api } from "../../convex/_generated/api";
import type { Id } from "../../convex/_generated/dataModel";
import { navigate, useRoute } from "../app/router";
import { Loading } from "../components/Spinner";
import { useCardData } from "../game/cards";
import { ChatPanel, useTableChat } from "../game/TableChat";
import { LayoutPicker, TableBoard, useStored, useTableStops, type LayoutId } from "../game/TableBoard";
import { useTablePresence } from "../game/useTablePresence";
import { useWatchGame } from "../game/useWatchGame";
import type { GameView } from "../game/view";

export function WatchGame() {
  const { query } = useRoute();
  const tableId = query.get("table") ?? "";
  const { isAuthenticated } = useConvexAuth();
  const table = useQuery(api.tables.get, isAuthenticated && tableId ? { id: tableId } : "skip");
  useTablePresence(table?._id);
  const unwatch = useMutation(api.tables.unwatch);
  const playing = table?.status === "playing";
  const watch = useWatchGame(playing ? table.gameKey : null);
  const me = table ? (table.watchers.find((w) => w.me)?.userId ?? table.players.find((p) => p.me)?.userId ?? null) : null;
  const chat = useTableChat(table?._id, me);

  // Not playing (yet, or any more): the lobby. A player (not a spectator) goes to their game.
  useEffect(() => {
    if (!table) return;
    if (!table.watching) navigate(table.status === "playing" ? `/game?table=${table._id}` : `/tables/${table._id}`, true);
    else if (table.status === "open") navigate(`/tables/${table._id}`, true);
  }, [table]);

  const leave = async () => {
    if (table) await unwatch({ id: table._id as Id<"tables"> }).catch(() => undefined);
    navigate("/play");
  };

  if (table === undefined) return <Loading text="Loading the table…" />;
  if (table === null) {
    return (
      <div className="card live-start">
        <h2>You're not watching this table</h2>
        <p className="muted">It may have closed, or the host turned off spectators or removed you. Ask for the invite link again.</p>
        <p><a className="btn" href="#/play">Back to Play</a></p>
      </div>
    );
  }
  const canWrite = table.spectatorChat;
  const chatPanel = (
    <ChatPanel
      chat={chat}
      me={me}
      canWrite={canWrite}
      readOnlyNote="The host has turned off chat for spectators. You can still read it."
      watchers={table.watchers.map((w) => w.name)}
    />
  );
  return (
    <div className="game watch-game">
      <div className="game-toolbar">
        <h1>
          {table.name} <span className="muted small">watching · {watch.seeAll ? "every card face up" : "you see what every player sees"}</span>
        </h1>
        <span className="sb-spacer" />
        <button className="btn small ghost" onClick={leave}>Stop watching</button>
      </div>
      {watch.restartAt && watch.restartAt > Date.now() && (
        <div className="card notice-bar">The game server restarts for an update in {Math.max(1, Math.round((watch.restartAt - Date.now()) / 60000))} min{watch.restartEnds ? ", and this game ends then" : ""}.</div>
      )}
      {watch.view ? (
        <Board view={watch.view} chat={{ panel: chatPanel, unread: chat.unread }} over={watch.status === "over"} />
      ) : watch.status === "gone" || watch.status === "error" ? (
        <div className="card live-start"><p>{watch.error ?? "The game isn't on any more."}</p><p><a className="btn" href={`#/tables/${table._id}`}>Back to the table</a></p></div>
      ) : (
        <Loading text={watch.status === "waiting" ? "Waiting for the game to start…" : "Connecting to the game…"} />
      )}
    </div>
  );
}

function Board({ view, chat, over }: { view: GameView; chat: { panel: React.ReactNode; unread: number }; over: boolean }) {
  const [layout, setLayout] = useStored<LayoutId>("cq.table.layout", "pod");
  const st = useTableStops(view.viewer, view.players.slice(1).map((p) => p.id));
  const names = useMemo(() => {
    const all = new Set<string>();
    for (const p of view.players) for (const z of [p.hand, p.battlefield, p.graveyard, p.exile, p.command]) for (const c of z) if (c.name) all.add(c.name);
    for (const s of view.stack) if (s.card?.name) all.add(s.card.name);
    return [...all].sort();
  }, [view]);
  useCardData(names);
  const nameOf = (pid: string) => view.players.find((p) => p.id === pid)?.name ?? pid;
  return (
    <TableBoard
      view={view}
      layout={layout}
      stops={st}
      priority={false}
      spectating
      chat={chat}
      hand={{ onPlay: () => undefined, onClick: () => undefined }}
      onCardClick={() => undefined}
      rail={() => (
        <aside className="action-rail watch-rail">
          <section>
            <header><h3>{over ? "Game over" : "Watching"}</h3></header>
            <p className="small">{over ? "The game has ended." : `Turn ${view.turn} · ${nameOf(view.active)}'s turn`}</p>
            <ul className="watch-life">
              {view.players.map((p) => (
                <li key={p.id} className={p.lost ? "muted" : undefined}>
                  <span className="watch-dot" style={{ background: p.color }} /> {p.name} <span className="muted">♥ {p.life}</span>
                  {p.lost && <span className="muted"> · out</span>}
                </li>
              ))}
            </ul>
          </section>
          <section>
            <LayoutPicker layout={layout} onChange={setLayout} />
          </section>
        </aside>
      )}
    />
  );
}
