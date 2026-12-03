// Votes (Council's Judgment…): words for the vote on the table.
import type { VoteState } from "./view";

/**
 * One line for the bar while you vote on the table: the count so far and the order
 * ("Sol Ring 1 · Alex voted, you're voting, then Kim").
 */
export function voteLine(vote: VoteState, viewer: string, nameOf: (id: string) => string): string {
  const counted = vote.options.filter((o) => o.votes.length > 0).map((o) => `${o.label} ${o.votes.length}`);
  const nowAt = vote.voters.findIndex((v) => v.now);
  const who = (id: string) => (id === viewer ? "you" : nameOf(id));
  const done = vote.voters.filter((v, i) => i < nowAt || (nowAt < 0 && v.votes.length > 0)).map((v) => who(v.player));
  const next = nowAt >= 0 ? vote.voters.slice(nowAt + 1).map((v) => who(v.player)) : [];
  const now = nowAt >= 0 ? vote.voters[nowAt].player : undefined;
  const order = [
    done.length ? `${done.join(", ")} voted` : "",
    now ? (now === viewer ? "you're voting" : `${nameOf(now)} is voting`) : "",
    next.length ? `then ${next.join(", ")}` : "",
  ].filter(Boolean).join(", ");
  return [counted.length ? `Votes: ${counted.join(", ")}` : "No votes yet", order].filter(Boolean).join(" · ");
}
