// The notice a player gets on their next visit once a report of theirs is done (fixed, added, won't
// do, duplicate), shown once (docs/feedback.md). Not over a game: it waits until they leave it.
import { useConvexAuth, useMutation, useQuery } from "convex/react";
import { useEffect, useState } from "react";
import { api } from "../../convex/_generated/api";
import { noticeTitle } from "../../convex/model/feedback";
import { gameInProgress, onBusyChange } from "../app/busy";
import { openFeedback, useFeedbackOpen } from "./store";
import "./feedback.css";

export function FeedbackNotice() {
  const { isAuthenticated } = useConvexAuth();
  const notices = useQuery(api.feedback.notices, isAuthenticated ? {} : "skip");
  const markSeen = useMutation(api.feedback.markSeen);
  const popupOpen = !!useFeedbackOpen();
  const [busy, setBusy] = useState(gameInProgress());
  useEffect(() => onBusyChange(() => setBusy(gameInProgress())), []);
  if (!notices?.length || busy || popupOpen) return null;
  const first = notices[0];
  const more = notices.length - 1;
  const dismiss = () => void markSeen({ ids: notices.map((n) => n._id) });
  return (
    <div className={`fb-notice ${first.status}`} role="status">
      <span className="fb-notice-icon" aria-hidden="true">{first.status === "fixed" ? "✅" : "💬"}</span>
      <div>
        <b>{noticeTitle(first.status, first.kind)}</b>
        <div className="muted">“{first.title}”</div>
        {first.note && <div className="fb-note">{first.note}</div>}
        {more > 0 && <div className="muted small">…and {more} more update{more === 1 ? "" : "s"} on your reports.</div>}
        <div className="fb-notice-actions">
          <button className="btn small" onClick={dismiss}>Nice</button>
          <button className="btn ghost small" onClick={() => openFeedback({ tab: "mine" })}>See all</button>
        </div>
      </div>
    </div>
  );
}
