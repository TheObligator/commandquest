package forge.web;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;

/**
 * What a player did in their game lately, and what went wrong for them, for their bug reports
 * (docs/feedback.md): their last {@value #KEEP} messages to the server and their last errors (actions
 * that failed, errors the server sent them). Thread-safe.
 */
final class ReportTrail {

    static final int KEEP = 20;
    static final int MAX_LINE = 200;
    /** Questions to the server, not things the player did. */
    private static final Set<String> QUIET = Set.of("ping", "details", "actions", "manaOptions", "libraryCards", "report");

    final long startedAt = System.currentTimeMillis();
    private final Deque<String> actions = new ArrayDeque<>();
    private final Deque<String> errors = new ArrayDeque<>();

    /** A message the player sent; {@code text} is it as sent. */
    void action(String type, String text) {
        if (QUIET.contains(type)) {
            return;
        }
        add(actions, text);
    }

    void error(String message) {
        add(errors, message);
    }

    void error(Throwable e) {
        StringBuilder b = new StringBuilder(String.valueOf(e));
        StackTraceElement[] st = e.getStackTrace();
        for (int i = 0; i < Math.min(6, st.length); i++) {
            b.append("\n    at ").append(st[i]);
        }
        add(errors, b.toString(), 1500);
    }

    synchronized List<String> actions() {
        return new ArrayList<>(actions);
    }

    synchronized List<String> errors() {
        return new ArrayList<>(errors);
    }

    private void add(Deque<String> to, String text) {
        add(to, text, MAX_LINE);
    }

    private synchronized void add(Deque<String> to, String text, int max) {
        String t = text == null ? "" : text.replace('\n', ' ');
        if (max > MAX_LINE) {
            t = text;    // a stack trace keeps its lines
        }
        if (t.length() > max) {
            t = t.substring(0, max) + "…";
        }
        to.addLast(Instant.now().toString().substring(11, 19) + " " + t);
        while (to.size() > KEEP) {
            to.removeFirst();
        }
    }
}
