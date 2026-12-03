// The Feedback popup (docs/feedback.md): Bug, Feature and Suggestion tabs to send a report, and My
// reports to see where yours stand. Opened from the top bar's Feedback button, a card's right-click
// menu (in a game or the deck editor), or the game menu.
import { useConvexAuth, useMutation, useQuery } from "convex/react";
import { useEffect, useRef, useState } from "react";
import { api } from "../../convex/_generated/api";
import type { Id } from "../../convex/_generated/dataModel";
import { MAX_BODY, MAX_TITLE, statusLabel, type FeedbackKind, type FeedbackStatus } from "../../convex/model/feedback";
import { errorMessage } from "../app/errors";
import { useRoute } from "../app/router";
import { closeOnBackdrop } from "../carddetails";
import { useCardSupport } from "../cardsupport";
import { toast } from "../dom";
import { buildContext } from "./context";
import { closeFeedback, gameReporter, recentErrors, useFeedbackOpen, type FeedbackOpen, type FeedbackTab } from "./store";
import "./feedback.css";

const TABS: { id: FeedbackTab; label: string; icon: string }[] = [
  { id: "bug", label: "Bug", icon: "🐞" },
  { id: "feature", label: "Feature", icon: "✨" },
  { id: "suggestion", label: "Suggestion", icon: "💡" },
  { id: "mine", label: "My reports", icon: "📋" },
];

const KIND_LABEL: Record<FeedbackKind, string> = { bug: "Bug", feature: "Feature", suggestion: "Idea" };

/** Rendered once by the layout; shows the popup while it's open. */
export function FeedbackRoot() {
  const open = useFeedbackOpen();
  return open ? <FeedbackDialog key={`${open.tab}|${open.card?.name ?? ""}`} open={open} /> : null;
}

function FeedbackDialog({ open }: { open: FeedbackOpen }) {
  const ref = useRef<HTMLDialogElement>(null);
  const { isAuthenticated, isLoading } = useConvexAuth();
  const [tab, setTab] = useState<FeedbackTab>(open.tab);
  const notices = useQuery(api.feedback.notices, isAuthenticated ? {} : "skip");
  useEffect(() => ref.current?.showModal(), []);

  return (
    <dialog ref={ref} className="new-deck feedback-dialog" onClose={closeFeedback} onClick={(e) => closeOnBackdrop(e.nativeEvent, ref.current)} aria-label="Feedback">
      <button className="dialog-close" aria-label="Close" onClick={() => ref.current?.close()}>×</button>
      <h3>Feedback</h3>
      <div className="fb-tabs" role="tablist">
        {TABS.map((t) => (
          <button key={t.id} role="tab" aria-selected={tab === t.id} className={`fb-tab${tab === t.id ? " on" : ""}${t.id === "mine" ? " mine" : ""}`} onClick={() => setTab(t.id)}>
            <span aria-hidden="true">{t.icon}</span> {t.label}
            {t.id === "mine" && !!notices?.length && <span className="fb-badge" aria-label={`${notices.length} new`}>{notices.length}</span>}
          </button>
        ))}
      </div>
      <div className="fb-body" role="tabpanel">
        {isLoading ? null : !isAuthenticated ? (
          <p className="muted">
            <a href="#/signin" className="link" onClick={() => ref.current?.close()}>Sign in</a> to send feedback, so we can tell you when it's fixed.
          </p>
        ) : tab === "mine" ? (
          <MyReports />
        ) : (
          <ReportForm key={tab} kind={tab} open={open} onSent={() => setTab("mine")} onCancel={() => ref.current?.close()} />
        )}
      </div>
    </dialog>
  );
}

/** The site build, browser and screen, for the report. */
function clientInfo(): string {
  return `${import.meta.env.MODE} build ${__BUILD_ID__} · ${navigator.userAgent} · ${innerWidth}×${innerHeight}@${devicePixelRatio}`;
}

async function gzipJson(value: unknown): Promise<Blob> {
  const stream = new Blob([JSON.stringify(value)]).stream().pipeThrough(new CompressionStream("gzip"));
  return new Response(stream, { headers: { "Content-Type": "application/gzip" } }).blob();
}

function ReportForm({ kind, open, onSent, onCancel }: { kind: FeedbackKind; open: FeedbackOpen; onSent: () => void; onCancel: () => void }) {
  const { path, query } = useRoute();
  const support = useCardSupport();
  const send = useMutation(api.feedback.send);
  const uploadUrl = useMutation(api.feedback.uploadUrl);
  const reporter = gameReporter();
  const card = kind === "bug" ? open.card : undefined;
  const [title, setTitle] = useState("");
  const [body, setBody] = useState("");
  const [expected, setExpected] = useState("");
  const [attach, setAttach] = useState(true);
  const [busy, setBusy] = useState<false | "sending" | "attaching">(false);
  const bodyRef = useRef<HTMLTextAreaElement>(null);
  useEffect(() => bodyRef.current?.focus(), []);

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    if (busy || !body.trim()) return;
    setBusy("sending");
    try {
      const st = card && support?.status(card.name);
      const moment = reporter && kind === "bug" ? reporter.moment() : undefined;
      if (moment && card?.view) moment.card = card.view;
      // The game server's side: the player's last actions, errors, and the game so far (as a token).
      if (moment && reporter?.server) setBusy("attaching");
      const server = moment && reporter?.server ? await reporter.server(attach) : undefined;
      setBusy("sending");
      const context = buildContext({ game: moment, server, errors: recentErrors(), support: st && !st.works ? st.reason : undefined });
      let attachment: Id<"_storage"> | undefined;
      if (moment && attach) {
        try {
          const blob = await gzipJson({ version: 1, at: Date.now(), view: moment.view, prompt: moment.prompt, ask: moment.ask });
          const res = await fetch(await uploadUrl(), { method: "POST", headers: { "Content-Type": "application/gzip" }, body: blob });
          if (res.ok) attachment = ((await res.json()) as { storageId: Id<"_storage"> }).storageId;
        } catch {
          // The report still goes, without the snapshot (its context has the moment and the log).
        }
      }
      const q = query.toString();
      await send({
        kind,
        title,
        body,
        expected: expected || undefined,
        card: card ? { name: card.name, scryfallId: card.scryfallId, where: card.where } : undefined,
        source: reporter ? "game" : path.startsWith("/decks/") || path.startsWith("/packages/") ? "deck" : "site",
        page: `#${path}${q ? `?${q}` : ""}`,
        client: clientInfo(),
        context: context || undefined,
        attachment,
        replayToken: server?.token,
      });
      toast(kind === "bug" ? "Thanks! Bug report sent." : "Thanks! Sent.");
      onSent();
    } catch (err) {
      toast(errorMessage(err), "error");
    } finally {
      setBusy(false);
    }
  }

  return (
    <form className="fb-form" onSubmit={(e) => void submit(e)}>
      {card && (
        <div className="fb-card">
          {card.scryfallId && <img src={`https://cards.scryfall.io/small/front/${card.scryfallId[0]}/${card.scryfallId[1]}/${card.scryfallId}.jpg`} alt="" onError={(e) => (e.currentTarget.style.display = "none")} />}
          <div>
            <b>{card.name}</b>
            {card.where && <div className="muted small">{card.where}</div>}
          </div>
        </div>
      )}
      {kind !== "bug" && (
        <label>
          <span className="fb-label">Title</span>
          <input value={title} maxLength={MAX_TITLE} onChange={(e) => setTitle(e.target.value)} placeholder={kind === "feature" ? "Let me pin cards in the deck editor" : "A short summary"} />
        </label>
      )}
      <label>
        <span className="fb-label">{kind === "bug" ? "What went wrong?" : "Describe it"}</span>
        <textarea ref={bodyRef} value={body} maxLength={MAX_BODY} rows={kind === "bug" ? 3 : 5} onChange={(e) => setBody(e.target.value)} required />
      </label>
      {kind === "bug" && (
        <label>
          <span className="fb-label">What did you expect? <span className="muted">(optional)</span></span>
          <textarea value={expected} maxLength={MAX_BODY} rows={2} onChange={(e) => setExpected(e.target.value)} />
        </label>
      )}
      {kind === "bug" && reporter && (
        <label className="fb-attach">
          <input type="checkbox" checked={attach} onChange={(e) => setAttach(e.target.checked)} />
          <span>Attach this game so far (every move, the log and the cards in every hand) so it can be reproduced. Only the developers see it.</span>
        </label>
      )}
      {kind === "bug" && !reporter && <p className="muted small">The page you're on and any recent errors are sent with it.</p>}
      <div className="actions fb-actions">
        <button type="button" className="btn ghost" onClick={onCancel}>Cancel</button>
        <button className="btn" disabled={!!busy || !body.trim()}>{busy === "attaching" ? "Attaching the game…" : busy ? "Sending…" : kind === "bug" ? "Send report" : "Send"}</button>
      </div>
    </form>
  );
}

type Filter = "all" | "open" | "done";

function MyReports() {
  const rows = useQuery(api.feedback.mine, {});
  const markSeen = useMutation(api.feedback.markSeen);
  const [filter, setFilter] = useState<Filter>("all");
  // Seeing the list is seeing the news: clear the badge (the rows keep their highlight until next time).
  const [fresh] = useState(() => new Set<string>());
  useEffect(() => {
    const unseen = rows?.filter((r) => r.unseen) ?? [];
    if (!unseen.length) return;
    for (const r of unseen) fresh.add(r._id);
    void markSeen({ ids: unseen.map((r) => r._id) });
  }, [rows, markSeen, fresh]);
  if (rows === undefined) return <p className="muted">Loading…</p>;
  if (!rows?.length) return <p className="muted">Nothing sent yet. Reports you send show up here with what's been done about them.</p>;
  const done = (s: FeedbackStatus) => s !== "open" && s !== "soon";
  const shown = rows.filter((r) => filter === "all" || (filter === "done") === done(r.status));
  return (
    <div className="fb-mine">
      <div className="fb-filters" role="radiogroup" aria-label="Show">
        {(["all", "open", "done"] as const).map((f) => (
          <button key={f} role="radio" aria-checked={filter === f} className={`fb-filter${filter === f ? " on" : ""}`} onClick={() => setFilter(f)}>
            {f === "all" ? "All" : f === "open" ? "Open" : "Done"}
          </button>
        ))}
      </div>
      {!shown.length && <p className="muted small">None here.</p>}
      <ul className="fb-list">
        {shown.map((r) => (
          <li key={r._id} className={`fb-rep${fresh.has(r._id) ? " new" : ""}`}>
            <div className="fb-rep-top">
              <span className={`fb-kind ${r.kind}`}>{KIND_LABEL[r.kind]}</span>
              <b>{r.title}</b>
              <span className={`fb-status ${r.status}`}>{r.status === "fixed" ? "✓ " : ""}{statusLabel(r.status, r.kind)}</span>
            </div>
            <div className="muted small">
              {r.source === "game" ? "From a game · " : ""}{r.card ? `${r.card} · ` : ""}{day(r.createdAt)}
              {r.statusAt && r.status !== "open" ? ` · ${statusLabel(r.status, r.kind).toLowerCase()} ${day(r.statusAt)}` : ""}
            </div>
            {r.note && <div className={`fb-note ${r.status}`}>{r.note}</div>}
          </li>
        ))}
      </ul>
    </div>
  );
}

function day(ms: number): string {
  return new Date(ms).toLocaleDateString(undefined, { month: "short", day: "numeric" });
}
