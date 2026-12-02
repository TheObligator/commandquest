// Watching a table's game as a spectator (docs/tables.md): signs in to the game server, asks to
// watch the game with the table's key, and keeps the latest view of it. Before the game has started
// on the server it asks again every few seconds; a dropped connection reconnects by itself.
import { useAuthToken } from "@convex-dev/auth/react";
import { useEffect, useRef, useState } from "react";
import { gameSocketUrl } from "./useLiveGame";
import type { GameView } from "./view";

export type WatchStatus = "connecting" | "waiting" | "watching" | "over" | "gone" | "error";

export interface WatchState {
  status: WatchStatus;
  view: GameView | null;
  /** Every card face up (the host lets spectators see everything). */
  seeAll: boolean;
  error: string | null;
  /** The game server is about to restart (its countdown's end, ms). */
  restartAt: number | null;
}

const ASK_AGAIN_MS = 3000;
const PING_MS = 20_000;

export function useWatchGame(key: string | null): WatchState {
  const token = useAuthToken();
  const tokenRef = useRef(token);
  tokenRef.current = token;
  const [state, setState] = useState<WatchState>({ status: "connecting", view: null, seeAll: false, error: null, restartAt: null });

  useEffect(() => {
    if (!key || !token) return;
    let closed = false;
    let socket: WebSocket | null = null;
    let retry = 0;
    let again = 0;
    let ping = 0;
    let retryMs = 1000;
    const set = (patch: Partial<WatchState>) => !closed && setState((s) => ({ ...s, ...patch }));
    const watch = () => socket?.readyState === WebSocket.OPEN && socket.send(JSON.stringify({ t: "watch", key }));
    const connect = () => {
      const s = new WebSocket(gameSocketUrl());
      socket = s;
      s.onopen = () => {
        retryMs = 1000;
        if (tokenRef.current) s.send(JSON.stringify({ t: "hello", token: tokenRef.current }));
        clearInterval(ping);
        ping = window.setInterval(() => s.readyState === WebSocket.OPEN && s.send('{"t":"ping"}'), PING_MS);
      };
      s.onmessage = (e) => {
        const m = JSON.parse(e.data as string);
        switch (m.t) {
          case "hello":
            watch();
            break;
          case "watchWaiting":
            set({ status: "waiting" });
            clearTimeout(again);
            again = window.setTimeout(watch, ASK_AGAIN_MS);
            break;
          case "watching":
            set({ status: "watching", seeAll: !!m.seeAll, error: null });
            break;
          case "state":
            set({ view: m.view as GameView, status: m.view?.gameOver ? "over" : "watching" });
            break;
          case "tableGone":
            set({ status: "gone", error: m.message ?? null });
            break;
          case "restart":
            set({ restartAt: Date.now() + (m.seconds ?? 0) * 1000 });
            break;
          case "error":
            set({ status: "error", error: m.message ?? "Something went wrong" });
            break;
        }
      };
      s.onclose = () => {
        clearInterval(ping);
        if (closed || socket !== s) return;
        set({ status: "connecting" });
        retry = window.setTimeout(connect, retryMs);
        retryMs = Math.min(retryMs * 2, 15_000);
      };
    };
    connect();
    return () => {
      closed = true;
      clearTimeout(retry);
      clearTimeout(again);
      clearInterval(ping);
      if (socket) {
        socket.onclose = null;
        if (socket.readyState === WebSocket.OPEN) socket.send(JSON.stringify({ t: "unwatch" }));
        socket.close();
      }
    };
  }, [key, !!token]); // eslint-disable-line react-hooks/exhaustive-deps

  return state;
}
