package io.github.rikeyzeroqaq.serverconsole;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Thread-safe online-player state driven by the server console.
 *
 * <p>Join/leave lines update the roster immediately; the periodic {@code list}
 * response is treated as an authoritative snapshot to reconcile drift.</p>
 */
public final class PlayerRoster {
    private static final Pattern LIST_PATTERN = Pattern.compile(
            "There are (\\d+) of a max of (\\d+) players online:?\\s*(.*)$");
    private static final Pattern JOIN_PATTERN = Pattern.compile(
            "\\]: ([A-Za-z0-9_]{1,16}) joined the game\\s*$");
    private static final Pattern LEAVE_PATTERN = Pattern.compile(
            "\\]: ([A-Za-z0-9_]{1,16}) left the game\\s*$");
    private static final Pattern JOIN_RAW_PATTERN = Pattern.compile(
            "(?:^|\\s)([A-Za-z0-9_]{1,16}) joined the game\\s*$");
    private static final Pattern LEAVE_RAW_PATTERN = Pattern.compile(
            "(?:^|\\s)([A-Za-z0-9_]{1,16}) left the game\\s*$");

    private final Set<String> onlineNames = new LinkedHashSet<>();
    private int maxPlayers = 20;

    /**
     * Applies one server console line.
     *
     * @return the new roster snapshot when the line affected the roster, or
     *         {@code null} when the line is unrelated console output
     */
    public synchronized RosterSnapshot applyLine(String line) {
        if (line == null) {
            return null;
        }

        Matcher listMatcher = LIST_PATTERN.matcher(line);
        if (listMatcher.find()) {
            int count = parseIntSafe(listMatcher.group(1), 0);
            int max = parseIntSafe(listMatcher.group(2), maxPlayers);
            String namesPart = listMatcher.group(3).trim();
            maxPlayers = max;
            if (count == 0) {
                onlineNames.clear();
            } else if (!namesPart.isEmpty()) {
                onlineNames.clear();
                for (String name : namesPart.split(",\\s*")) {
                    String trimmed = name.trim();
                    if (!trimmed.isEmpty()) {
                        onlineNames.add(trimmed);
                    }
                }
            }
            return snapshot();
        }

        String joined = firstMatchGroup(JOIN_PATTERN, JOIN_RAW_PATTERN, line);
        if (joined != null) {
            onlineNames.add(joined);
            return snapshot();
        }

        String left = firstMatchGroup(LEAVE_PATTERN, LEAVE_RAW_PATTERN, line);
        if (left != null) {
            onlineNames.remove(left);
            return snapshot();
        }
        return null;
    }

    /** Returns an immutable, name-sorted snapshot of the current roster. */
    public synchronized RosterSnapshot snapshot() {
        List<String> names = new ArrayList<>(onlineNames);
        Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
        return new RosterSnapshot(names, maxPlayers);
    }

    /** Clears the roster and returns the empty snapshot. */
    public synchronized RosterSnapshot clear() {
        onlineNames.clear();
        return snapshot();
    }

    /**
     * Tries the strict Forge/vanilla log format first, then the raw fallback.
     * Each matcher is used for a single {@code find()} call: calling
     * {@code find()} twice on one matcher continues after the previous match,
     * which previously caused standard join/leave lines to be missed.
     */
    private static String firstMatchGroup(Pattern primary, Pattern fallback, String line) {
        Matcher matcher = primary.matcher(line);
        if (matcher.find()) {
            return matcher.group(1);
        }
        matcher = fallback.matcher(line);
        if (matcher.find()) {
            return matcher.group(1);
        }
        return null;
    }

    private static int parseIntSafe(String value, int fallback) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** Immutable view of the roster rendered by the UI. */
    public record RosterSnapshot(List<String> names, int maxPlayers) {
        public RosterSnapshot {
            names = List.copyOf(names);
        }

        public int count() {
            return names.size();
        }
    }
}
