import { formatLegality } from "../brackets.ts";
// The "Create a deck" popup (top bar's + Create): name the deck, pick its format and commander, and
// under Advanced options its folder, who can see it, and a decklist to start from (pasted, a file or
// a link). Creating saves the deck and opens it in the editor, which finishes importing the list.
import { useAction, useMutation, useQuery } from "convex/react";
import { useEffect, useRef, useState } from "react";
import { api } from "../../convex/_generated/api";
import type { Id } from "../../convex/_generated/dataModel";
import type { DeckCard } from "../../convex/model/deckRules";
import { MAX_FOLDER_NAME } from "../../convex/model/folderRules";
import { NEW_DECK_VISIBILITY, VISIBILITIES, type Visibility } from "../../convex/model/sharing";
import { errorMessage } from "../app/errors";
import { navigate } from "../app/router";
import { closeOnBackdrop } from "../carddetails";
import { useCardSupport } from "../cardsupport";
import { CardImg } from "../components/CardImg";
import { BusyLabel, ScryfallWaiting } from "../components/Spinner";
import { FlipButton, useFlips } from "../components/FlipButton";
import { CARD_LIST, FORMATS, formatLabel, hasCommander } from "../deckFormats";
import { mergeDuplicates, parseDecklist, type ParsedToken } from "../decklist";
import { cardLegality, commanderProblems } from "../formats/conquest";
import { setPendingImport } from "../pendingImport";
import * as scry from "../scryfall";
import { VISIBILITY } from "../sharing";
import { printingPref } from "../usePrintingPref";
import { canCommand } from "./EditorSearch";

const NEW_FOLDER = "__new__";
const MAX_RESULTS = 24;
const MAX_FILE = 1_000_000;

type ListSource = "none" | "text" | "file" | "url";
const SOURCES: { id: ListSource; label: string }[] = [
  { id: "none", label: "None" },
  { id: "text", label: "Paste in list" },
  { id: "file", label: "From file" },
  { id: "url", label: "From URL" },
];

/** A legal commander for the format: can lead the deck and isn't banned (as a card or as a commander). */
function legalCommander(c: scry.ScryCard, format: string): boolean {
  if (!canCommand(c, format)) return false;
  if (format === "conquest") return cardLegality(c).ok && !commanderProblems([c]).length;
  return formatLegality(c, "commander") === "legal";
}

interface Imported {
  name?: string;
  format?: string;
  cards: DeckCard[];
  tokens: ParsedToken[];
}

/** `list`: make a card list (the format is settled). */
export function NewDeckDialog({ folderId, list, onClose }: { folderId?: Id<"deckFolders">; list?: boolean; onClose: () => void }) {
  const ref = useRef<HTMLDialogElement>(null);
  const folders = useQuery(api.folders.list);
  const createDeck = useMutation(api.decks.create);
  const createFolder = useMutation(api.folders.create);
  const importFromUrl = useAction(api.importDeck.fromUrl);

  const [name, setName] = useState("");
  const [format, setFormat] = useState(list ? CARD_LIST : "commander");
  const [formatPicked, setFormatPicked] = useState(false);
  const [commander, setCommander] = useState<scry.ScryCard | null>(null);
  const [legalOnly, setLegalOnly] = useState(true);
  const [advanced, setAdvanced] = useState(!!folderId);
  const [folder, setFolder] = useState<string>(folderId ?? "");
  const [folderName, setFolderName] = useState("");
  const [visibility, setVisibility] = useState<Visibility>(NEW_DECK_VISIBILITY);
  const [source, setSource] = useState<ListSource>("none");
  const [text, setText] = useState("");
  const [file, setFile] = useState<{ name: string; text: string } | null>(null);
  const [url, setUrl] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");

  useEffect(() => ref.current?.showModal(), []);

  const needsCommander = hasCommander(format);
  const noun = format === CARD_LIST ? "list" : "deck";
  const untitled = format === CARD_LIST ? "Untitled list" : "Untitled deck";
  // A commander picked for Commander may not suit Conquest's stricter rules.
  useEffect(() => {
    if (commander && !(needsCommander && (legalOnly ? legalCommander(commander, format) : true))) setCommander(null);
  }, [format]); // eslint-disable-line react-hooks/exhaustive-deps

  async function readFile(f: File | undefined) {
    setError("");
    if (!f) return setFile(null);
    if (f.size > MAX_FILE) return setError("That file is too big for a decklist.");
    setFile({ name: f.name, text: await f.text() });
  }

  /** The list chosen under Advanced options, or null for none. Throws a message when it can't be read. */
  async function importedList(): Promise<Imported | null> {
    if (!advanced || source === "none") return null;
    if (source === "url") {
      if (!url.trim()) throw new Error("Paste a deck link, or pick None.");
      return importFromUrl({ url: url.trim() });
    }
    const raw = source === "text" ? text : file?.text;
    if (raw === undefined) throw new Error("Choose a decklist file, or pick None.");
    const parsed = parseDecklist(raw);
    if (!parsed.cards.length) {
      throw new Error(parsed.errors.length ? `Couldn't read any cards (first bad line: "${parsed.errors[0]}").` : "No cards found in that list.");
    }
    return { name: parsed.name ?? (source === "file" ? file?.name.replace(/\.[^.]+$/, "") : undefined), cards: parsed.cards, tokens: parsed.tokens };
  }

  async function commanderCard(): Promise<DeckCard> {
    const c = commander!;
    const cardName = scry.deckName(c);
    let print = c;
    if (printingPref() !== "default") {
      try {
        print = (await scry.preferredPrintings([cardName], printingPref())).get(cardName.toLowerCase()) ?? c;
      } catch {
        // Scryfall busy: keep the printing that was shown.
      }
    }
    return { name: cardName, quantity: 1, board: "commander", scryfallId: print.id, set: print.set, collectorNumber: print.collector_number };
  }

  async function create(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError("");
    try {
      // Read the list first: a bad link or list shouldn't leave an empty deck (or folder) behind.
      const imported = await importedList();
      let deckFormat = format;
      if (imported?.format && !list && !formatPicked && FORMATS.includes(imported.format)) deckFormat = imported.format;
      let cards: DeckCard[] = imported ? imported.cards.map((c) => (deckFormat === CARD_LIST ? { ...c, board: "main" as const } : c)) : [];
      // A commander in the list wins over the one picked here.
      if (commander && hasCommander(deckFormat) && !cards.some((c) => c.board === "commander")) cards = [await commanderCard(), ...cards];
      cards = mergeDuplicates(cards);
      const deckName = (name.trim() || imported?.name?.trim() || commander?.name || untitled).slice(0, 100);

      let folderToUse: Id<"deckFolders"> | undefined = folder && folder !== NEW_FOLDER ? (folder as Id<"deckFolders">) : undefined;
      if (folder === NEW_FOLDER) {
        folderToUse = await createFolder({ name: folderName });
        setFolder(folderToUse); // a retry after a failed deck save doesn't make the folder twice
      }
      const id = await createDeck({ name: deckName, format: deckFormat, cards, folderId: folderToUse, visibility });
      if (imported) setPendingImport(id, { cards, tokens: imported.tokens });
      ref.current?.close();
      navigate(`/decks/${id}`);
    } catch (err) {
      setError(errorMessage(err));
      setBusy(false);
    }
  }

  const formatField = !list && (
    <label>
      Format
      <select value={format} onChange={(e) => (setFormat(e.target.value), setFormatPicked(true))}>
        {FORMATS.map((f) => <option key={f} value={f}>{formatLabel(f)}</option>)}
      </select>
    </label>
  );

  return (
    <dialog ref={ref} className="new-deck" onClose={onClose} onClick={(e) => closeOnBackdrop(e.nativeEvent, ref.current)}>
      <button className="dialog-close" aria-label="Close" onClick={() => ref.current?.close()}>×</button>
      <form onSubmit={(e) => void create(e)}>
        <h3>{list ? "New list" : "New deck"}</h3>
        <label>
          Name
          <input value={name} maxLength={100} autoFocus placeholder={commander?.name ?? untitled} onChange={(e) => setName(e.target.value)} />
        </label>
        {needsCommander ? (
          <CommanderPicker format={format} formatField={formatField} picked={commander} onPick={setCommander} legalOnly={legalOnly} onLegalOnly={setLegalOnly} />
        ) : (
          formatField && <div className="new-deck-row">{formatField}</div>
        )}
        {format === CARD_LIST && <p className="muted small format-hint">Any cards, any number: no commander, deck size or legality checks. Lists can't be picked for games.</p>}

        <button type="button" className="advanced-toggle" aria-expanded={advanced} onClick={() => setAdvanced((a) => !a)}>
          <span className="advanced-chevron" aria-hidden="true">›</span> Advanced options
        </button>
        {advanced && (
          <div className="advanced-options">
            <label>
              Folder
              <select value={folder} onChange={(e) => setFolder(e.target.value)} disabled={folders === undefined}>
                <option value="">{folders === undefined ? "Loading folders…" : "No folder"}</option>
                {(folders ?? []).map((f) => <option key={f._id} value={f._id}>{f.name}</option>)}
                <option value={NEW_FOLDER}>+ New folder…</option>
              </select>
            </label>
            {folder === NEW_FOLDER && (
              <label>
                New folder name
                <input value={folderName} maxLength={MAX_FOLDER_NAME} required placeholder="e.g. Competitive, Casual, Testing" onChange={(e) => setFolderName(e.target.value)} />
              </label>
            )}
            <div className="field">
              <span className="field-label">Visibility</span>
              <div className="radio-pills" role="radiogroup" aria-label="Visibility">
                {VISIBILITIES.map((v) => (
                  <label key={v} className={visibility === v ? "on" : undefined}>
                    <input type="radio" name="visibility" checked={visibility === v} onChange={() => setVisibility(v)} /> {VISIBILITY[v].label}
                  </label>
                ))}
              </div>
              <p className="muted small">{VISIBILITY[visibility].hint}</p>
            </div>
            <div className="field">
              <span className="field-label">Existing {noun} list <i>(optional)</i></span>
              <div className="radio-pills" role="radiogroup" aria-label={`Existing ${noun} list`}>
                {SOURCES.map((s) => (
                  <label key={s.id} className={source === s.id ? "on" : undefined}>
                    <input type="radio" name="list-source" checked={source === s.id} onChange={() => (setSource(s.id), setError(""))} /> {s.label}
                  </label>
                ))}
              </div>
              {source === "text" && (
                <>
                  <textarea rows={7} aria-label="Decklist text" placeholder={"Commander\n1 Atraxa, Praetors' Voice\n\nDeck\n1 Sol Ring\n1 Arcane Signet\n…"} value={text} onChange={(e) => setText(e.target.value)} />
                  <p className="muted small">Moxfield, Archidekt, Arena or MTGO text exports. One card per line.</p>
                </>
              )}
              {source === "file" && (
                <>
                  <input type="file" accept=".txt,.dek,.dec,.csv,text/plain" aria-label="Decklist file" onChange={(e) => void readFile(e.target.files?.[0])} />
                  <p className="muted small">A .txt, .dek, .dec or .csv decklist.{!name.trim() && " Its file name becomes the name if you leave that blank."}</p>
                </>
              )}
              {source === "url" && (
                <>
                  <input type="url" placeholder="https://moxfield.com/decks/…" aria-label="Deck link" value={url} onChange={(e) => setUrl(e.target.value)} />
                  <p className="muted small">A shared CommandQuest deck, or a public Moxfield or Archidekt deck. Its name{!list && " and format"} fill in unless you set them.</p>
                </>
              )}
              {source !== "none" && needsCommander && commander && <p className="muted small">A commander in the list takes the place of {commander.name}.</p>}
            </div>
          </div>
        )}
        <p className="form-error">{error}</p>
        <div className="actions new-deck-actions">
          <button type="button" className="btn ghost" onClick={() => ref.current?.close()}>Cancel</button>
          <button className="btn" disabled={busy}><BusyLabel busy={busy} working={advanced && source !== "none" ? "Importing…" : "Creating…"}>{`Create ${noun}`}</BusyLabel></button>
        </div>
      </form>
    </dialog>
  );
}

/**
 * The format and commander row: search for a commander by name (with "Search only legal cards", on
 * by default, off for any card at all, like Un-set cards); the picked one shows as a card with a
 * button to change it.
 */
function CommanderPicker(props: {
  format: string;
  formatField: React.ReactNode;
  picked: scry.ScryCard | null;
  onPick: (c: scry.ScryCard | null) => void;
  legalOnly: boolean;
  onLegalOnly: (on: boolean) => void;
}) {
  const { format, picked, onPick, legalOnly } = props;
  const [q, setQ] = useState("");
  const [results, setResults] = useState<scry.ScryCard[] | null>(null);
  const [error, setError] = useState("");
  const [searching, setSearching] = useState(false);
  const [attempt, setAttempt] = useState(0);
  const support = useCardSupport();
  const flips = useFlips();
  const seq = useRef(0);

  useEffect(() => {
    const text = q.trim();
    const mine = ++seq.current;
    setError("");
    setSearching(text.length >= 2);
    if (text.length < 2) return setResults(null);
    const query = !legalOnly ? text : format === "conquest" ? `${text} t:legendary` : `${text} is:commander legal:commander`;
    const timer = window.setTimeout(() => {
      scry.search(query).then(
        (p) => mine === seq.current && (setResults((legalOnly ? p.cards.filter((c) => legalCommander(c, format)) : p.cards).slice(0, MAX_RESULTS)), setSearching(false)),
        (e) => mine === seq.current && (setError(scry.lookupError(e)), setSearching(false)),
      );
    }, 300);
    return () => window.clearTimeout(timer);
  }, [q, format, legalOnly, attempt]);

  const legalBox = (
    <label className="inline small legal-only">
      <input type="checkbox" checked={legalOnly} onChange={(e) => props.onLegalOnly(e.target.checked)} /> Search only legal cards
    </label>
  );

  if (picked) {
    const st = support?.status(picked);
    const legal = legalCommander(picked, format);
    return (
      <>
        <div className="new-deck-row">
          {props.formatField}
          <div className="field">
            <span className="field-label">Commander</span>
            <div className="picked-commander compact" title={picked.type_line}>
              {scry.imageUrl(picked, "small") && <CardImg tiny src={scry.imageUrl(picked, "small")!} name={picked.name} alt="" />}
              <div>
                <strong>{picked.name}</strong>
                <button type="button" className="text-link small" onClick={() => onPick(null)}>Change</button>
              </div>
            </div>
          </div>
        </div>
        {!legal && <p className="small form-error">Not a legal commander in {formatLabel(format)}. Games may refuse the deck.</p>}
        {st && !st.works && <p className="small form-error">{st.missing ? "Not playable yet" : "Known issue"}: {st.reason}</p>}
      </>
    );
  }

  return (
    <div className="field">
      <div className="new-deck-row">
        {props.formatField}
        <div className="field commander-field">
          <label>
            Commander
            <input type="search" value={q} placeholder="Who is your commander?" onChange={(e) => setQ(e.target.value)} onKeyDown={(e) => e.key === "Enter" && e.preventDefault()} />
          </label>
          {legalBox}
        </div>
      </div>
      {error ? (
        <p className="form-error">{error} <button type="button" className="text-link" onClick={() => setAttempt((n) => n + 1)}>Try again</button></p>
      ) : searching && !results?.length ? (
        <p className="small"><ScryfallWaiting text={`Searching for “${q.trim()}”…`} still="Still searching." /></p>
      ) : results === null ? (
        <p className="muted small">Optional: you can pick one later in the editor.</p>
      ) : !results.length ? (
        <p className="muted small">No {legalOnly ? "legal commanders" : "cards"} match “{q.trim()}”.</p>
      ) : (
        <div className={`commander-results${searching ? " refreshing" : ""}`} aria-busy={searching}>
          {results.map((c) => {
            const st = support?.status(c);
            const face = flips.face(c);
            const legal = legalOnly || legalCommander(c, format);
            return (
              <div key={c.id} className="flip-host">
                <button type="button" className="commander-result" title={st && !st.works ? `${c.name}: ${st.reason}` : `Make ${c.name} the commander`} onClick={() => onPick(c)}>
                  {scry.imageUrl(c, "normal", face) ? <CardImg src={scry.imageUrl(c, "normal", face)!} name={c.name} alt={c.name} loading="lazy" /> : <span className="noimg">{c.name}</span>}
                  {!legal ? <span className="small form-error">Not legal</span> : st && !st.works && <span className="small form-error">{st.missing ? "Not playable yet" : "Known issue"}</span>}
                </button>
                <FlipButton card={c} face={face} onFlip={flips.toggle} />
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}
