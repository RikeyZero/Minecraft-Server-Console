package io.github.rikeyzeroqaq.serverconsole;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;

/** Tiny protocol stub used by ShutdownCoordinatorProcessTest; it is not a real Minecraft server. */
public final class FakeMinecraftServer {
    private FakeMinecraftServer() {
    }

    public static void main(String[] args) throws Exception {
        boolean ignoreStop = false;
        long readyDelayMs = 0L;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--ignore-stop")) {
                ignoreStop = true;
            } else if (args[i].equals("--ready-delay-ms") && i + 1 < args.length) {
                readyDelayMs = Long.parseLong(args[++i]);
            }
        }
        PrintWriter out = new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        if (readyDelayMs > 0) {
            Thread.sleep(readyDelayMs);
        }
        out.println("[12:00:00] [Server thread/INFO]: Starting fake Minecraft server");
        out.println("[12:00:00] [Server thread/INFO]: Done (0.100s)! For help, type \"help\"");
        String line;
        while ((line = in.readLine()) != null) {
            if (!line.trim().equals("stop") || ignoreStop) {
                continue;
            }
            out.println("[12:01:00] [Server thread/INFO]: Stopping server");
            Thread.sleep(150);
            out.println("[12:01:01] [Server thread/INFO]: Saving worlds");
            Thread.sleep(100);
            out.println("[12:01:01] [Server thread/INFO]: All dimensions are saved");
            out.flush();
            Thread.sleep(100);
            return;
        }
    }
}
