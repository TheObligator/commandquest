// A table's chat (convex/tables.ts messages / say): players and spectators talk in the lobby and
// during the game, and the table adds notes ("Sam is watching"). It's a tab beside the game's Log,
// and a card in the lobby. You can mute someone (kept in this browser). Spectators can write when
// the host lets them.
import { useMutation, useQuery } from "convex/react";
import { useEffect, useMemo, useRef, useState } from "react";
import { api } from "../../convex/_generated/api";
import type { Id } from "../../convex/_generated/dataModel";
import { errorMessage } from "../app/errors";
import { toast } from "../dom";
import { chatUnread, loadMuted, QUICK_PHRASES, saveMuted } from "./chat";

const MAX = 300;

export interface ChatMessage {
  _id: string;
  userId: string | null;
  name: string;
  text: string;
  watcher: boolean;
  at: number;
}

export interface TableChatState {
  messages: ChatMessage[];
  /** Messages from others since you last had the chat open. */
  unread: number;
  /** You've seen everything so far. */
  markRead: () => void;
  say: (text: string) => Promise<void>;
  muted: Set<string>;
  toggleMute: (userId: string) => void;
}

const readKey = (id: string) => `cq.chat.read.${id}`;

/** A table's chat, for one person at it (`me`: their user id). */
export function useTableChat(tableId: string | null | undefined, me: string | null | undefined): TableChatState {
  const list = useQuery(api.tables.messages, tableId ? { id: tableId } : "skip");
  const sayMutation = useMutation(api.tables.say);
  const [readAt, setReadAt] = useState(0);
  useEffect(() => {
    try {
      setReadAt(tableId ? Number(localStorage.getItem(readKey(tableId)) ?? 0) : 0);
    } catch {
      setReadAt(0);
    }
  }, [tableId]);
  const [muted, setMuted] = useState<Set<string>>(() => loadMuted());
  const messages = useMemo(() => (list ?? []).filter((m) => !m.userId || !muted.has(m.userId)), [list, muted]);
  const unread = chatUnread(messages, readAt, me ?? null);
  return {
    messages,
    unread,
    markRead: () => {
      const last = messages[messages.length - 1]?.at ?? 0;
      if (last <= readAt) return;
      setReadAt(last);
      try {
        if (tableId) localStorage.setItem(readKey(tableId), String(last));
      } catch {
        // private window: unread counts start over next time
      }
    },
    say: async (text) => {
      if (!tableId) return;
      await sayMutation({ id: tableId as Id<"tables">, text });
    },
    muted,
    toggleMute: (userId) =>
      setMuted((m) => {
        const n = new Set(m);
        if (n.has(userId)) n.delete(userId);
        else n.add(userId);
        saveMuted(n);
        return n;
      }),
  };
}

/** The chat itself: messages, quick phrases and the box to write in (`canWrite` false: read only, with why). */
export function ChatPanel({ chat, me, canWrite, readOnlyNote, colorOf, watchers }: {
  chat: TableChatState;
  me: string | null | undefined;
  canWrite: boolean;
  readOnlyNote?: string;
  /** A player's seat color by user id, when known (in the game). */
  colorOf?: (userId: string) => string | undefined;
  /** Who's watching, by name. */
  watchers?: string[];
}) {
  const [text, setText] = useState("");
  const [sending, setSending] = useState(false);
  const listRef = useRef<HTMLOListElement>(null);
  const [menuFor, setMenuFor] = useState<string | null>(null);
  useEffect(() => {
    listRef.current?.scrollTo({ top: listRef.current.scrollHeight });
    chat.markRead();
  }, [chat.messages.length]); // eslint-disable-line react-hooks/exhaustive-deps

  const send = async (t = text) => {
    const clean = t.trim();
    if (!clean || sending) return;
    setSending(true);
    try {
      await chat.say(clean);
      if (t === text) setText("");
    } catch (e) {
      toast(errorMessage(e), "error");
    } finally {
      setSending(false);
    }
  };

  return (
    <div className="chat">
      {!!watchers?.length && <p className="chat-watchers" title={watchers.join(", ")}>👁 {watchers.length} watching: {watchers.join(", ")}</p>}
      <ol ref={listRef} className="chat-list" aria-live="polite">
        {chat.messages.length === 0 && <li className="chat-empty">No messages yet.</li>}
        {chat.messages.map((m) =>
          !m.userId ? (
            <li key={m._id} className="chat-note">{m.text}</li>
          ) : (
            <li key={m._id} className={m.userId === me ? "mine" : undefined}>
              <button
                type="button"
                className="chat-name"
                style={{ color: colorOf?.(m.userId) }}
                title={m.userId === me ? "You" : chat.muted.has(m.userId) ? "Unmute" : "Mute"}
                onClick={() => m.userId !== me && setMenuFor(menuFor === m._id ? null : m._id)}
              >
                {m.name}
              </button>
              {m.watcher && <span className="chat-tag">watching</span>}
              <span className="chat-text">{m.text}</span>
              {menuFor === m._id && (
                <button type="button" className="btn small ghost chat-mute" onClick={() => (chat.toggleMute(m.userId!), setMenuFor(null))}>
                  Mute {m.name}
                </button>
              )}
            </li>
          ),
        )}
      </ol>
      {chat.muted.size > 0 && (
        <p className="chat-muted muted small">
          {chat.muted.size} muted ·{" "}
          <button type="button" className="link" onClick={() => [...chat.muted].forEach(chat.toggleMute)}>unmute all</button>
        </p>
      )}
      {canWrite ? (
        <>
          <div className="chat-quick">
            {QUICK_PHRASES.map((q) => (
              <button key={q} type="button" className="chat-chip" disabled={sending} onClick={() => void send(q)}>{q}</button>
            ))}
          </div>
          <form
            className="chat-input"
            onSubmit={(e) => {
              e.preventDefault();
              void send();
            }}
          >
            <textarea
              value={text}
              rows={1}
              maxLength={MAX}
              placeholder="Say something…"
              aria-label="Chat message"
              onChange={(e) => setText(e.target.value)}
              onKeyDown={(e) => {
                e.stopPropagation(); // game hotkeys don't fire while you type
                if (e.key === "Enter" && !e.shiftKey) {
                  e.preventDefault();
                  void send();
                }
              }}
            />
            <button className="btn small" disabled={!text.trim() || sending}>Send</button>
          </form>
          {text.length > MAX - 40 && <p className="muted small">{MAX - text.length} characters left</p>}
        </>
      ) : (
        readOnlyNote && <p className="muted small chat-readonly">{readOnlyNote}</p>
      )}
    </div>
  );
}
