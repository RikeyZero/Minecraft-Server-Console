package io.github.rikeyzeroqaq.serverconsole;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Observable lifecycle events in the server's console output.
 *
 * <p>These events are hints only: process exit remains the source of truth. Extra regexes can be
 * appended with the {@code serverconsole.log.ready}, {@code serverconsole.log.stopAck} and
 * {@code serverconsole.log.saved} system properties, separated by semicolons.</p>
 */
public final class ServerLogEvents {
    public enum Event {
        SERVER_READY,
        STOP_ACKNOWLEDGED,
        SAVE_COMPLETED
    }

    // Match the message itself (after the logger prefix), not chat or plugin text quoted inside it.
    private static final String READY = "(?:\\]: |^)Done \\([^)]*\\)! For help(?:, type \"help\")?\\s*$";
    private static final String STOP_ACK = "(?:\\]: |^)Stopping (?:the )?server\\s*$";
    // Forge 1.20.1 logs "[...] [MinecraftServer/]: ThreadedAnvilChunkStorage: All dimensions are saved".
    // Keep the optional logger prefix restricted to that token so player chat cannot spoof the marker.
    private static final String SAVED =
            "(?:\\]: |^)(?:ThreadedAnvilChunkStorage: )?All dimensions are saved\\s*$";

    private static final ServerLogEvents DEFAULTS = new ServerLogEvents(
            List.of(READY), List.of(STOP_ACK), List.of(SAVED));

    private final List<Pattern> readyPatterns;
    private final List<Pattern> stopAckPatterns;
    private final List<Pattern> savedPatterns;

    private ServerLogEvents(List<String> readyPatterns, List<String> stopAckPatterns,
                            List<String> savedPatterns) {
        this.readyPatterns = compile("ready", readyPatterns);
        this.stopAckPatterns = compile("stopAck", stopAckPatterns);
        this.savedPatterns = compile("saved", savedPatterns);
    }

    public static ServerLogEvents defaults() {
        return DEFAULTS;
    }

    /** Returns a parser with additional regex fragments appended to the defaults. */
    public static ServerLogEvents withExtraPatterns(String readyExtra, String stopAckExtra, String savedExtra) {
        List<String> ready = new ArrayList<>(List.of(READY));
        List<String> stopAck = new ArrayList<>(List.of(STOP_ACK));
        List<String> saved = new ArrayList<>(List.of(SAVED));
        ready.addAll(splitExtra(readyExtra));
        stopAck.addAll(splitExtra(stopAckExtra));
        saved.addAll(splitExtra(savedExtra));
        return new ServerLogEvents(ready, stopAck, saved);
    }

    public static ServerLogEvents fromSystemProperties() {
        return withExtraPatterns(
                System.getProperty("serverconsole.log.ready", ""),
                System.getProperty("serverconsole.log.stopAck", ""),
                System.getProperty("serverconsole.log.saved", ""));
    }

    public Set<Event> parse(String line) {
        if (line == null || line.isEmpty()) {
            return Set.of();
        }
        EnumSet<Event> events = EnumSet.noneOf(Event.class);
        if (matches(readyPatterns, line)) {
            events.add(Event.SERVER_READY);
        }
        if (matches(stopAckPatterns, line)) {
            events.add(Event.STOP_ACKNOWLEDGED);
        }
        if (matches(savedPatterns, line)) {
            events.add(Event.SAVE_COMPLETED);
        }
        return events.isEmpty() ? Set.of() : Set.copyOf(events);
    }

    private static boolean matches(List<Pattern> patterns, String line) {
        for (Pattern pattern : patterns) {
            if (pattern.matcher(line).find()) {
                return true;
            }
        }
        return false;
    }

    private static List<String> splitExtra(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String part : raw.split(";")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        return result;
    }

    private static List<Pattern> compile(String name, List<String> regexes) {
        List<Pattern> patterns = new ArrayList<>();
        for (String regex : regexes) {
            try {
                patterns.add(Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("Invalid " + name + " log pattern: " + regex, e);
            }
        }
        return List.copyOf(patterns);
    }
}
