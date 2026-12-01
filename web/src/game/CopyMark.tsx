// The top-left marker on a card that looks just like a real card but isn't: a dashed blue pill with
// the token symbol (a token copy: TOKEN) or the copy symbol (a clone: COPY). A plain token gets none:
// its token art already says it's a token. Hovering it says what it copies; a small card shows just
// the symbol.
import { useState } from "react";
import { cardImage, useCardLookup, useTableCards } from "./cards";
import { HoverTip } from "./GainedMarks";
import type { CardView } from "./view";

/** What the marker says, or nothing for a card that's just itself. */
export function copyKind(card: Pick<CardView, "token" | "copyOf" | "original" | "name">): { token: boolean; copy: boolean; copied?: string } | null {
  if (card.token) return { token: true, copy: !!card.copyOf, copied: card.copyOf };
  if (card.original) return { token: false, copy: true, copied: card.copyOf ?? card.name };
  return null;
}

/** "Token copy of Caller of the Pack", "Clone, copying Caller of the Pack", "Token". */
export function copyTitle(card: CardView): string | undefined {
  const k = copyKind(card);
  if (!k) return undefined;
  if (k.token) return k.copied ? `Token copy of ${k.copied}` : "Token";
  return `${card.original!.name}, copying ${k.copied}`;
}

export function CopyMark({ card }: { card: CardView }) {
  const [at, setAt] = useState<DOMRect | null>(null);
  const k = copyKind(card);
  if (!k?.copy || card.hidden) return null; // a plain token's own art already says "token"
  const title = copyTitle(card)!;
  return (
    <>
      <span
        className="copy-mark"
        aria-label={title}
        onPointerEnter={(e) => setAt(e.currentTarget.getBoundingClientRect())}
        onPointerLeave={() => setAt(null)}
      >
        <i className={`ms ${k.token ? "ms-token" : "ms-ability-copy"}`} />
        <b>{k.token ? "TOKEN" : "COPY"}</b>
      </span>
      {at && (
        <HoverTip at={at} className="copy">
          <strong><i className={`ms ${k.token ? "ms-token" : "ms-ability-copy"}`} />{title}</strong>
          <p>
            {k.token
              ? "Not a card. If it leaves the battlefield, it stops existing."
              : `It's really ${card.original!.name}. If it leaves the battlefield, it's ${card.original!.name} again.`}
          </p>
        </HoverTip>
      )}
    </>
  );
}

/**
 * Under a copy's hover zoom and in its details: the card it really is (Clone), small, beside what
 * it's copying; for a token copy, a line saying so.
 */
export function OriginalCard({ card, large }: { card: CardView; large?: boolean }) {
  useTableCards();
  const original = card.original;
  useCardLookup(original?.name, original?.art);
  if (card.hidden) return null;
  if (!original) {
    const t = card.token && card.copyOf ? copyTitle(card) : undefined;
    return t ? <p className="hz-note copy-note"><i className="ms ms-token" /> {t}. Not a card.</p> : null;
  }
  const src = cardImage(original.name, "normal", original.art);
  return (
    <div className={`copy-original${large ? " large" : ""}`}>
      {src ? <img src={src} alt={original.name} /> : <span className="co-blank">{original.name}</span>}
      <span>
        <small>The card itself</small>
        <b>{original.name}</b>
        <span>copying {card.copyOf ?? card.name}</span>
      </span>
    </div>
  );
}
