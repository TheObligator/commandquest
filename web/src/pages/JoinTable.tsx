// An invite link (#/join/<code>): sit down at the table, or watch it (docs/tables.md).
import { useMutation, useQuery } from "convex/react";
import { useEffect, useState } from "react";
import { api } from "../../convex/_generated/api";
import { errorMessage } from "../app/errors";
import { navigate } from "../app/router";
import { Loading } from "../components/Spinner";

export function JoinTable({ code }: { code: string }) {
  const table = useQuery(api.tables.preview, { code });
  const join = useMutation(api.tables.join);
  const watch = useMutation(api.tables.watch);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // Already seated there (an old link): straight to the table.
  useEffect(() => {
    if (table?.seated) navigate(table.status === "playing" ? `/game?table=${table._id}` : `/tables/${table._id}`, true);
  }, [table]);

  const go = async (how: "sit" | "watch") => {
    setBusy(true);
    setError(null);
    try {
      const id = how === "sit" ? await join({ code }) : await watch({ code });
      navigate(how === "watch" && table?.status === "playing" ? `/watch?table=${id}` : `/tables/${id}`, true);
    } catch (e) {
      setError(errorMessage(e));
      setBusy(false);
    }
  };

  if (table === undefined) return <Loading text="Opening the invite…" />;
  if (table === null || table.kicked) {
    return (
      <div className="card live-start">
        <h2>Couldn't open the invite</h2>
        <p>{table?.kicked ? "The host removed you from this table." : "This invite isn't valid any more. Ask the host for a new link."}</p>
        <p><a className="btn" href="#/play">Back to Play</a></p>
      </div>
    );
  }
  if (table.seated) return <Loading text="Opening the table…" />;
  const playing = table.status === "playing";
  const full = table.taken >= table.seats;
  return (
    <div className="card live-start join-table">
      <h2>{table.name}</h2>
      <p className="muted">
        {table.host ? `${table.host}'s table · ` : ""}
        {playing ? "Game in progress" : `${table.taken} of ${table.seats} seats taken`}
      </p>
      <div className="join-choices">
        <button className="btn" disabled={busy || playing || full} onClick={() => void go("sit")}>Sit down</button>
        <button className="btn ghost" disabled={busy || !table.allowSpectators} onClick={() => void go("watch")}>Watch</button>
      </div>
      <p className="muted small">
        {playing ? "The game has started: you can sit down once it's over, or watch it now." : full ? "Every seat is taken: you can watch." : "Watching works in the lobby and during the game."}
        {!table.allowSpectators && " This table doesn't allow spectators."}
      </p>
      {error && <p className="form-error">{error}</p>}
    </div>
  );
}
