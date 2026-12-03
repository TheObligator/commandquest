// Votes (Council's Judgment, Expropriate, Tempt with…): who has voted for what. The voter answers in
// the vote window (VoteWindow in DecisionWindow.tsx); while someone else votes, everyone else sees
// VoteWatch, a small panel at the top of the table with the count so far.
import type { VoteState } from "./view";

const initials = (name: string) => name.split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w[0]!.toUpperCase()).join("") || "?";

/** A player's colored initials. */
export function VoterDot({ id, nameOf, colorOf }: { id: string; nameOf: (id: string) => string; colorOf: (id: string) => string }) {
  return (
    <span className="vote-dot" style={{ background: colorOf(id) }} title={nameOf(id)}>
      {initials(nameOf(id))}
    </span>
  );
}

/** The voters in turn order: what each voted, who's voting, who's still to vote. */
export function VoterList({ voters, viewer, nameOf, colorOf }: {
  voters: VoteState["voters"];
  viewer: string;
  nameOf: (id: string) => string;
  colorOf: (id: string) => string;
}) {
  const nowAt = voters.findIndex((v) => v.now);
  return (
    <ul className="vote-voters">
      {voters.map((v, i) => (
        <li key={v.player}>
          <VoterDot id={v.player} nameOf={nameOf} colorOf={colorOf} />
          <span>{v.player === viewer ? "You" : nameOf(v.player)}</span>
          <span className="vote-what">
            {v.votes.length ? v.votes.join(", ") : v.now ? <em>voting…</em> : nowAt >= 0 && i > nowAt ? <em>to vote</em> : <em>no vote</em>}
          </span>
        </li>
      ))}
    </ul>
  );
}

/** Someone else is voting: the count so far, at the top of the table. */
export function VoteWatch({ vote, viewer, nameOf, colorOf }: {
  vote: VoteState;
  viewer: string;
  nameOf: (id: string) => string;
  colorOf: (id: string) => string;
}) {
  return (
    <div className="vote-watch" role="status" aria-live="polite">
      <header>
        <strong>{vote.cardName ?? "Vote"}</strong>
        <span>{nameOf(vote.voter)} is voting</span>
      </header>
      <ul className="vote-count">
        {vote.options.map((o, i) => (
          <li key={i}>
            <span className="vote-label">{o.label}</span>
            <span className="vote-dots">{o.votes.map((p, k) => <VoterDot key={k} id={p} nameOf={nameOf} colorOf={colorOf} />)}</span>
            <b>{o.votes.length}</b>
          </li>
        ))}
      </ul>
      <VoterList voters={vote.voters} viewer={viewer} nameOf={nameOf} colorOf={colorOf} />
    </div>
  );
}

