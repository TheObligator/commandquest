import { useConvexAuth } from "convex/react";

export function Landing() {
  const { isAuthenticated } = useConvexAuth();
  return (
    <>
      <section className="hero">
        <div className="hero-art" aria-hidden="true" />
        <div className="hero-body">
          <p className="eyebrow">Four-player Commander in your browser</p>
          <h1>Gather your pod. <span className="accent">Let the rules engine judge.</span></h1>
          <p className="lead">
            Free, in any browser, nothing to install. You bring the deck, and the Forge rules engine handles the stack, the triggers and the combat math for more than 30,000 cards. Your decks are saved to your account, so they follow you to any device.
          </p>
          <div className="cta">
            <a href="#/play" className="btn big">Play</a>
            <a href="#/decks" className="btn big ghost">Build a deck</a>
            {!isAuthenticated && <a href="#/signin" className="link">or sign in with email, Google or Discord →</a>}
          </div>
        </div>
      </section>
      <section className="features">
        <Feature icon="⚔" title="Tables with friends" text="Make a table and send the invite link. Forge AI can fill empty seats with a Commander precon, and the table has chat and spectators." />
        <Feature icon="🤖" title="Quick games against AI" text="No pod tonight? Sit down with up to three Forge AI opponents under Commander rules." />
        <Feature icon="✋" title="Free play" text="Like a paper table: tap, move or copy your cards by hand, add counters, search your library, cast a card free. Logged as “by hand”." />
        <Feature icon="↶" title="Rewind" text="Misclicked or forgot a blocker? Take the game back to an earlier moment once everyone agrees." />
        <Feature icon="🗂" title="Deck builder" text="Search every card on Scryfall, group by type or category, pick printings, check your curve, color identity and bracket. Start from any Commander precon." />
        <Feature icon="⇩" title="Bring your list" text="Create a deck from a pasted list, a file, or a Moxfield, Archidekt or CommandQuest link." />
        <Feature icon="🌐" title="Share and browse" text="Make a deck public, unlisted or private. Browse other players' decks, like them and leave comments." />
        <Feature icon="∞" title="Combos" text="See the combos in your deck from Commander Spellbook, in the editor and during games." />
        <Feature icon="▶" title="Replays" text="Watch your finished games back on a timeline, turn by turn." />
      </section>
    </>
  );
}

function Feature({ icon, title, text }: { icon: string; title: string; text: string }) {
  return (
    <div className="feature">
      <span className="feature-icon" aria-hidden="true">{icon}</span>
      <h3>{title}</h3>
      <p>{text}</p>
    </div>
  );
}
