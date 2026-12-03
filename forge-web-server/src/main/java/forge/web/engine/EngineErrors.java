package forge.web.engine;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Forge's crash reports ({@link HeadlessGui#showBugReportDialog}), the last few, for players' bug
 * reports (docs/feedback.md). They're server-wide: Forge doesn't say which game a report came from,
 * so a bug report gets the ones since its game started.
 */
public final class EngineErrors {

    static final int KEEP = 10;
    static final int MAX_TEXT = 3000;

    /** One crash report: when, Forge's title and its text (cut short). */
    public record Entry(long at, String title, String text) {
        public String line() {
            return Instant.ofEpochMilli(at).toString().substring(11, 19) + " " + title + "\n" + text;
        }
    }

    private static final Deque<Entry> entries = new ArrayDeque<>();

    private EngineErrors() { }

    public static synchronized void record(String title, String text) {
        String t = text == null ? "" : text;
        entries.addLast(new Entry(System.currentTimeMillis(), title == null ? "Forge error" : title,
                t.length() > MAX_TEXT ? t.substring(0, MAX_TEXT) + "…" : t));
        while (entries.size() > KEEP) {
            entries.removeFirst();
        }
    }

    /** The ones recorded at or after {@code since} (epoch ms), oldest first. */
    public static synchronized List<Entry> since(long since) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries) {
            if (e.at() >= since) {
                out.add(e);
            }
        }
        return out;
    }

    static synchronized void clear() {
        entries.clear();
    }
}
