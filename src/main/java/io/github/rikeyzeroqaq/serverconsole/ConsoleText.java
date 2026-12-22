package io.github.rikeyzeroqaq.serverconsole;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/** Decoding and cleanup of raw bytes read from a Minecraft server console. */
public final class ConsoleText {
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;?]*[ -/]*[@-~]");
    private static final Charset GB18030 = Charset.forName("GB18030");

    private ConsoleText() {
    }

    /**
     * Forge/Java console output can be UTF-8 or the Windows ANSI codepage
     * (GBK/GB18030). Prefer UTF-8 when the bytes are valid UTF-8; otherwise
     * fall back to GB18030.
     */
    public static String decode(byte[] bytes) {
        String utf8 = new String(bytes, StandardCharsets.UTF_8);
        if (utf8.indexOf('\uFFFD') < 0) {
            return utf8;
        }
        String gb = new String(bytes, GB18030);
        if (gb.indexOf('\uFFFD') < 0) {
            return gb;
        }
        return utf8;
    }

    /** Removes ANSI escape sequences, NUL bytes and carriage returns. */
    public static String clean(String rawLine) {
        if (rawLine == null) {
            return "";
        }
        String line = ANSI.matcher(rawLine).replaceAll("");
        return line.replace("\u0000", "").replace("\r", "");
    }
}
