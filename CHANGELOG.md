# Changelog

All notable changes to Minecraft Server Console are documented in this file.
The project follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and uses semantic versioning.
This repository starts its public history with v1.0.0, containing the complete, verified tool.

## [1.0.0] - 2026-12-23

### Fixed

- Player join/leave events update the online list immediately. The previous double `Matcher.find()` call skipped standard Forge/vanilla log lines, leaving the roster to rely on the 15-second `list` poll.
- Shutdown treats actual process exit as completion and only ends a lingering launcher after explicit save confirmation. Forge 1.20.1 logs `ThreadedAnvilChunkStorage: All dimensions are saved`; the default parser accepts that exact optional prefix while still rejecting player-chat lookalikes. This lets the window clean up a `run.bat`/`pause` wrapper and exit after the grace period.

### Added

- **Safe shutdown coordinator** — an event-driven `ShutdownCoordinator`. Closing during startup waits for readiness before writing `stop`. A timeout without save confirmation opens a **Keep waiting / Force quit…** dialog instead of killing automatically. Force quit requires another confirmation, terminates this launch's scoped process tree, waits for exit, and reports surviving PIDs on failure.
- **Configurable lifecycle log events** — default ready/stop/save markers live in `ServerLogEvents`; additional regexes can be appended with `-Dserverconsole.log.ready`, `-Dserverconsole.log.stopAck` and `-Dserverconsole.log.saved` (separate multiple expressions with semicolons).
- **Server endpoint detection** — `ServerProperties` reads `server-port` and `server-ip` from `<server-dir>/server.properties`. Explicit `--port` still wins. Missing/unreadable files, invalid ports, and invalid/non-local bind addresses fall back to 25565 / loopback with visible notices. `query.port` is ignored; IPv4/IPv6 wildcard and specific local bind addresses are handled.
- **Real-time local dashboard** — CPU use refreshed every 2 seconds, server working-set/private memory, online player count and names (live join/leave events plus a 15-second `list` reconciliation), live console output, and a command input box.
- **Scoped process metrics and cleanup** — process lookup follows this launch's root process and Java descendants (including `exec java`), keeps a handle to the tracked server child, and cleans up children before parents.
- **Regression coverage** — 45 JUnit 5 tests: fake-clock coordinator scenarios, real child-process stdin/stdout pipe tests, lifecycle log parser tests including player-chat spoof rejection, and server.properties parsing/resolution tests.
- **Project infrastructure** — Maven with Maven Wrapper, pinned JDK 17 build, JNA 5.14.0 shaded into the executable jar, JUnit 5, GitHub Actions CI on Ubuntu and Windows, tagged Maven release workflow, Dependabot, `.editorconfig`, `.gitattributes`, and bilingual README.

### End-to-end validation

Validated on a real running Forge 1.20.1-47.4.22 server: startup and readiness, the `list` command, CPU/memory/PID/port-source display, window close, `stop`, save markers, the save-confirmed grace period, cleanup of a lingering `run.bat`/`cmd.exe` wrapper, and GUI exit all passed. This is a local desktop tool; the server-side files are not modified by the console, and no runtime is bundled.

### Known limitations

- Shutdown needs at least one observable ready marker before sending `stop`; a server that never emits one (including a genuinely hung startup) requires the user's explicit decision. Forced termination can lose unsaved data.
- The save-confirmed grace path trusts the server's explicit save log. If a server or mod removes or renames that message, the console waits for the user instead of auto-killing; extra regexes can be configured.
- Launch scripts are currently `run.bat` (Windows) and `run.sh` (Linux), started in the foreground with inherited stdin/stdout. Servers started only by a panel/daemon or custom-named script need a separate launch option not included in this release.
- No JDK/JRE is bundled or downloaded. The system must already provide a Java runtime compatible with this console (Java 17+) and with the server.
- The console only tracks servers it launched itself; attaching to an already-running external server is not supported.
- The Windows build was exercised end-to-end; Linux code paths are compiled and unit/CI tested but not yet run on a real Linux server.

[1.0.0]: https://github.com/RikeyZero/Minecraft-Server-Console/releases/tag/v1.0.0
