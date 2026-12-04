// The game server announced it's about to restart for an update: a countdown across the top. On staging,
// games in progress are saved and put back after the restart (docs/game-host.md), as they were at the last
// quiet moment; on production (`ends`) they end then.
import { useEffect, useState } from "react";

export function RestartBanner({ at, ends = false }: { at: number | null; ends?: boolean }) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (at === null) return;
    const t = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(t);
  }, [at]);
  if (at === null || now > at + 120_000) return null;
  const left = Math.max(0, Math.ceil((at - now) / 1000));
  const clock = `${Math.floor(left / 60)}:${String(left % 60).padStart(2, "0")}`;
  return (
    <div className="restart-banner" role="status">
      {ends
        ? left > 0
          ? <>Server update in <b>{clock}</b>: games still going then will end.</>
          : <>The server is restarting for an update, so the game has ended.</>
        : left > 0
          ? <>Server update in <b>{clock}</b>: your game pauses for a moment, then carries on from its last quiet moment (effects until end of turn are lost).</>
          : <>The server is restarting for an update. Your game will be back in a moment…</>}
    </div>
  );
}
