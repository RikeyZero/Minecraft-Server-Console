# Minecraft Server Console

[![CI](https://github.com/RikeyZero/Minecraft-Server-Console/actions/workflows/ci.yml/badge.svg)](https://github.com/RikeyZero/Minecraft-Server-Console/actions/workflows/ci.yml)
[![Latest release](https://img.shields.io/github/v/release/RikeyZero/Minecraft-Server-Console)](https://github.com/RikeyZero/Minecraft-Server-Console/releases)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

一个用来启动和管理 Minecraft 服务端的 Java Swing 小窗口，中英文说明见下。

A small Java Swing console for a Minecraft server. Chinese and English documentation are below.

[中文说明](#中文说明) · [English](#english)

当前版本：**v1.0.0**（变更记录见 [CHANGELOG.md](CHANGELOG.md)）。这一版已在真实运行的 Forge 1.20.1 服务端上验证启动、控制台命令、安全关窗、保存识别和外层启动器清理。

---

## 中文说明

一个 Java Swing 小窗口，把 Minecraft 服务端的 `run.bat`（Windows）或 `run.sh`（Linux）包起来：启动服务器、显示 CPU / 内存 / 在线玩家，并把服务器控制台实时显示在窗口里。

> **支持 Windows 和 Linux。** Windows 下通过 `cmd.exe` 启动，并用 JNA 调用 `kernel32` / `psapi` 读取进程指标；Linux 下通过 `run.sh` 启动，直接读取 `/proc`。需要 JDK 17 或更高版本。

### 功能

- **CPU 占用**：显示整机 CPU 百分比，每 2 秒刷新一次。
- **内存占用**：显示服务端 Java 进程的工作集，下面小字显示私有内存。
- **在线玩家**：玩家进出时实时更新，每 15 秒用服务端的 `list` 命令校对一次。
- **控制台（Console）**：实时显示 stdout / stderr；底部输入框可以向服务端 stdin 发送命令。
- **安全关闭**：由独立状态机协调停服。启动中关窗会等服务端就绪后再发送 `stop`；进程真实退出才算完成。超时没有确认保存时只会提示你选择“继续等待／强制结束”，**不会自动强杀**。只有服务端明确输出 `All dimensions are saved` 后，才会在宽限期后清理仍未退出的残留进程。
- **端口检查**：启动控制台时读取 `<server-dir>/server.properties` 的 `server-port` 和 `server-ip`，再探测对应地址；端口被占用时提示你先关闭已有服务器，而不是重复启动。`--port` 可覆盖文件中的端口。
- **不需要 mod**：通过正常的启动脚本运行服务器，不会往 `mods/` 或游戏客户端里添加任何东西。

### 环境要求

- Windows 10 / 11，或 Linux（带 `/proc` 的普通发行版）。
- JDK 17 或更高版本（`java`；构建还需要 `javac`、`jar`）。
- 服务端目录：
  - Windows：包含 `run.bat` 的 Forge / NeoForge 服务端目录。
  - Linux：包含 `run.sh` 的 Forge / NeoForge 服务端目录。
- 控制台需要能通过 stdin / stdout 读取和写入。Windows 执行 `cmd.exe /c run.bat`；Linux 优先直接执行可执行的 `run.sh`，否则执行 `/bin/sh run.sh`。

### 构建

项目使用 **Maven** 管理依赖、编译、测试和打包，并提供 Maven Wrapper（`mvnw` / `mvnw.cmd`），本机不需要预装 Maven。首次构建需要联网从 Maven Central 下载 Maven 和依赖。

Windows（PowerShell）：

```powershell
.\mvnw.cmd -B clean verify
```

Linux / macOS：

```bash
./mvnw -B clean verify
```

`clean verify` 会依次编译、运行全部 JUnit 测试、打出 fat jar；任何测试失败都会中止构建。原有的 `build.ps1` / `build.sh` 仍保留为便捷入口，作用等价于调用 `mvnw clean verify`。

产物位于 `target/MinecraftServerConsole.jar`，是自包含的 fat jar：JNA 的类和原生库（包含 Windows 和 Linux 版本）由 Maven Shade 打进 jar，运行时不需要额外依赖目录。`target/` 已被 `.gitignore` 忽略。建议把 jar 作为 GitHub Release 的附件发布，而不是提交进源码。

持续集成与发布：

- `.github/workflows/ci.yml`：每次 push 到 `main` 和每个 Pull Request 在 Ubuntu、Windows 两个平台运行 `mvnw verify`，测试是合并门禁。
- `.github/workflows/release.yml`：推送 `v*` 标签时在 Ubuntu 上测试并构建，再用 GitHub CLI 创建 Release、上传 `target/MinecraftServerConsole.jar`。

### 运行

先把 `MinecraftServerConsole.jar` 放到服务端目录里，和启动脚本放在一起：

- Windows：和 `run.bat` 放在一起，然后直接双击 jar。Windows 会用 `javaw.exe -jar` 打开它，不会弹出额外的控制台黑框。
- Linux：和 `run.sh` 放在一起，然后运行：
  ```bash
  java -jar MinecraftServerConsole.jar
  ```
  如果文件管理器把 `.jar` 关联到了 Java，也可以直接双击。

`--server-dir` 是可选的。省略时，程序先检查当前工作目录是否包含当前平台的启动脚本（Windows 是 `run.bat`，Linux 是 `run.sh`）；如果没有，再检查 jar 所在目录。所以只要 jar 和启动脚本在一起，即使工作目录不同也能正常启动。

也可以显式指定目录：

```powershell
# Windows
javaw -jar MinecraftServerConsole.jar --server-dir "C:\path\to\your\server"
```

```bash
# Linux
java -jar MinecraftServerConsole.jar --server-dir "/path/to/your/server"
```

其他选项：

```text
--port <port>   覆盖 server.properties 的 server-port，仅用于“是否已经在运行”检查
                （默认读取 server.properties，缺失或无效时回退 25565）
--help          显示帮助
```

端口优先级是：**显式 `--port` > `server.properties` 的 `server-port` > 默认 25565**。`server.properties` 不存在、读取失败、端口不是 1–65535 或 `server-ip` 无效时，控制台会回退到安全默认值并在控制台输出“配置提示”，不会因此崩溃。`server-ip` 为空、`0.0.0.0` 或 `::` 时探测对应回环地址（`127.0.0.1` / `::1`）；填写了本机绑定的具体地址时探测该地址；`query.port` 不用于这里的游戏端口检查。配置只在启动控制台时读取一次，运行中修改它不会热切换。

`server.properties` 只用于端口与绑定地址检查，不包含 PID 或 Java 启动命令；监控对象始终是本次启动的根进程及其 Java 子进程。服务端实际监听的端口仍由它自己启动时读取的 `server.properties` 决定；`--port` 只影响窗口里的端口检查。如果双击 jar 打开的是压缩包浏览界面，把 `.jar` 的默认程序设置为 Java（Windows 可用 `javaw.exe -jar "%1" %*`），或者用上面的命令行启动。

### 注意事项

- 不会修改 `run.bat` / `run.sh`。原来的控制台窗口会被隐藏，输出显示在这个窗口里。
- 只有正常关闭窗口（X / Alt+F4）才会执行保存并停服的流程；从任务管理器强制结束窗口属于硬杀，不能保证服务器正常停止。
- 停服过程中界面会显示“等待就绪／已发送 stop／正在保存／存档已完成”等阶段。启动、等待停止响应或等待存档确认超过提示时限时，会弹出对话框说明原因；选择**继续等待**不会碰进程，选择**强制结束**并再次确认后才会强制清理本次启动的进程树。若仍有进程无法结束，会显示滞留 PID，而不是假装成功退出。
- 本版已在真实运行的 Forge 1.20.1 服务端上回归：服务端就绪、`list` 命令、关窗发送 `stop`、识别 `ThreadedAnvilChunkStorage: All dimensions are saved`、等待存档完成，以及清理 `run.bat` 因 `pause` 残留的 `cmd.exe` 包装层并退出 GUI，全部通过。
- 默认日志识别针对英文 Forge / NeoForge / Vanilla 控制台消息（`Done (...s)! For help`、`Stopping server` / `Stopping the server`、`All dimensions are saved`）。如果服务端或模组改写了日志，可用 JVM 参数追加正则，多个表达式用分号分隔：`-Dserverconsole.log.ready="你的就绪正则"`、`-Dserverconsole.log.stopAck="你的停止响应正则"`、`-Dserverconsole.log.saved="你的存档完成正则"`。日志只是观察信号，进程是否退出才是最终判断。
- CPU 百分比按整机计算：例如 8 核 CPU 上跑满一个核心，大约显示 12.5%。
- **Windows 内存指标**：工作集来自 `GetProcessMemoryInfo`，私有内存来自 `PrivateUsage`。
- **Linux 内存指标**：工作集取 `/proc/<pid>/status` 的 `VmRSS`，私有内存取 `VmData`（近似值）；CPU 时间取 `/proc/<pid>/stat` 的 utime + stime。需要能读取 `/proc`，通常不需要 root。
- 控制台文本会自动识别 UTF-8 或 GB18030（GBK）；Linux 上通常是 UTF-8。如果看到替换字符（`�`），说明服务端用了别的编码，可以带一行样例提 issue。
- 界面在 Windows 使用 `Microsoft YaHei UI`，在 Linux 使用逻辑字体；Linux 上需要系统安装中文字体，否则中文界面可能仍然缺字。
- 在线玩家功能依赖 Minecraft 的 `list` 命令和 `joined the game` / `left the game` 日志；它是给 Minecraft 服务端控制台用的，不适用于任意进程。
- 这个 GUI 是独立于服务端 JVM 的进程，**不是 Forge mod**，不需要放进 `mods/`。

### 目录结构

```text
.
├─ pom.xml                     # Maven：依赖、JUnit、Shade fat jar
├─ mvnw / mvnw.cmd             # Maven Wrapper
├─ .mvn/wrapper/               # Wrapper 配置
├─ src/main/java/io/github/rikeyzeroqaq/serverconsole/
│  ├─ ServerConsoleApp.java    # Swing 窗口与运行编排
│  ├─ PlayerRoster.java        # 在线玩家状态（加入/离开/list 校对）
│  ├─ ConsoleText.java         # 控制台解码与清理
│  ├─ ServerLogEvents.java     # 就绪/停止响应/存档完成日志事件（可追加正则）
│  ├─ ShutdownCoordinator.java # 可测试的停服状态机，超时不自动强杀
│  ├─ ServerProperties.java    # 读取 server-port / server-ip，带校验和回退提示
│  ├─ ServerProcesses.java     # 本次启动的进程定位、进程树清理与退出确认
│  └─ NativeMetrics.java       # Windows JNA / Linux /proc 指标
├─ src/test/java/...           # JUnit 5 回归测试
├─ .github/workflows/          # CI 与 Release
├─ .github/dependabot.yml      # Maven / Actions 依赖更新
├─ .editorconfig
├─ LICENSES/JNA-LICENSE.txt
├─ THIRD_PARTY_NOTICES.md
├─ build.ps1 / build.sh        # Maven 便捷入口
├─ .gitattributes
├─ .gitignore
├─ LICENSE
└─ README.md
```

### 开发与测试

- 需要 JDK 17 及以上；`pom.xml` 固定 Java 17 编译目标和依赖版本。
- 只跑测试：`.\mvnw.cmd -B test`（Linux 用 `./mvnw -B test`）。
- 只打包并跳过测试：`.\mvnw.cmd -B -DskipTests package`（不建议作为发布做法）。
- 依赖升级由 Dependabot 每月检查 Maven 依赖和 GitHub Actions。
- `.editorconfig` 与 `.gitattributes` 统一为 UTF-8、LF、4 空格缩进。

### 许可证

项目代码使用 MIT License，见 [LICENSE](LICENSE)。

第三方组件：JNA 5.14.0 采用 Apache-2.0 OR LGPL-2.1 双许可；见 [LICENSES/JNA-LICENSE.txt](LICENSES/JNA-LICENSE.txt) 和 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

---

## English

A small Java Swing front-end for a Minecraft server's `run.bat` (Windows) or `run.sh` (Linux). It starts the server, shows live CPU / RAM / online players, and mirrors the server console in a window.

> **Windows and Linux.** On Windows it launches through `cmd.exe` and reads process metrics via JNA (`kernel32` / `psapi`). On Linux it launches through `run.sh` and reads `/proc` directly. Requires JDK 17 or newer.

### Features

- **CPU usage** — whole-machine percentage, refreshed every 2 seconds.
- **Memory** — working set of the server Java process, with private memory shown below it.
- **Online players** — updates on join/leave and reconciles with the server's `list` command every 15 seconds.
- **Console** — live stdout/stderr; the command box at the bottom sends commands to the server's stdin.
- **Safe close** — an event-driven coordinator waits for the server to be ready before sending `stop` if you close during startup, and treats actual process exit as completion. A timeout without save confirmation only opens a **Keep waiting / Force quit** dialog; it never force-kills automatically. Only after the explicit `All dimensions are saved` confirmation may a still-running remnant be cleaned up after a short grace period.
- **Port check** — reads `server-port` and `server-ip` from `<server-dir>/server.properties` and probes the corresponding address; if occupied, it tells you to close the existing server instead of starting a duplicate. `--port` overrides the file's port.
- **No mod required** — the server starts through its normal launcher script; nothing is added to `mods/` or the game client.

### Requirements

- Windows 10 / 11, or Linux (a standard distribution with `/proc`).
- JDK 17+ (`java`; building also needs `javac` and `jar`).
- Server directory:
  - Windows: contains `run.bat` (the usual Forge / NeoForge launcher).
  - Linux: contains `run.sh` (the usual Forge / NeoForge launcher).
- The console must be readable and writable through stdin/stdout. Windows runs `cmd.exe /c run.bat`; Linux executes `run.sh` directly if it is executable, otherwise runs `/bin/sh run.sh`.

### Build

The project uses **Maven** for dependency management, compilation, tests and packaging, and ships the Maven Wrapper (`mvnw` / `mvnw.cmd`) so Maven does not need to be installed globally. The first build needs network access to download Maven and dependencies from Maven Central.

Windows (PowerShell):

```powershell
.\mvnw.cmd -B clean verify
```

Linux / macOS:

```bash
./mvnw -B clean verify
```

`clean verify` compiles the sources, runs all JUnit tests and builds the fat jar; any failing test fails the build. The legacy `build.ps1` / `build.sh` entry points remain as convenience wrappers equivalent to `mvnw clean verify`.

The artifact is written to `target/MinecraftServerConsole.jar`: a self-contained fat jar with JNA classes and native libraries (Windows and Linux) unpacked into it by Maven Shade, so no extra dependency directory is needed at runtime. `target/` is ignored by Git. Prefer attaching the jar to a GitHub Release instead of committing it.

Continuous integration and releases:

- `.github/workflows/ci.yml` runs `mvnw verify` on Ubuntu and Windows for every push to `main` and every pull request, making tests a merge gate.
- `.github/workflows/release.yml` runs on a pushed `v*` tag: it tests and builds on Ubuntu, then creates the GitHub Release and uploads `target/MinecraftServerConsole.jar` with the GitHub CLI.

### Run

Put `MinecraftServerConsole.jar` in your server directory next to the launcher script:

- Windows: next to `run.bat`; double-click the jar. Windows opens it with `javaw.exe -jar`, without a console window.
- Linux: next to `run.sh`; run:
  ```bash
  java -jar MinecraftServerConsole.jar
  ```
  Double-clicking also works if your file manager associates `.jar` with Java.

`--server-dir` is optional. When omitted, the app uses the current working directory if it contains the launcher script for this platform (`run.bat` on Windows, `run.sh` on Linux); otherwise it checks the directory containing the jar. So the jar works next to the launcher even if the working directory is different.

You can also pass the directory explicitly:

```powershell
# Windows
javaw -jar MinecraftServerConsole.jar --server-dir "C:\path\to\your\server"
```

```bash
# Linux
java -jar MinecraftServerConsole.jar --server-dir "/path/to/your/server"
```

Other options:

```text
--port <port>   Override server-port from server.properties for the "already running" check
                (default: server.properties, otherwise 25565)
--help          Print usage
```

Port precedence is **explicit `--port` > `server-port` in `server.properties` > default 25565**. If the file is missing or unreadable, the port is outside 1–65535, or `server-ip` is invalid, the console falls back to safe defaults and prints a configuration notice in its console instead of crashing. Empty, `0.0.0.0` and `::` bind addresses probe `127.0.0.1` or `::1`; a specific local bind address probes that address; `query.port` is not used for this game-port check. The file is read once when the console starts and is not hot-reloaded.

`server.properties` is used only for the endpoint check: it contains no PID or Java command line, so metrics and shutdown tracking stay scoped to this launch's root process and its Java children. The server still chooses its real listening port from its own `server.properties` when it starts; `--port` only affects the window's port check. If double-clicking opens an archive view, associate `.jar` with Java (on Windows, `javaw.exe -jar "%1" %*`) or use the command above.

### Notes

- `run.bat` / `run.sh` is not modified. The original console window is hidden; its output is captured by this window.
- Closing the window normally (X / Alt+F4) runs the save-and-stop path. Killing the GUI from Task Manager is a hard kill and is not guaranteed to stop the server.
- During shutdown the window reports its current stage (waiting for readiness, `stop` sent, saving, save confirmed). A notice period expiring opens a dialog with **Keep waiting** (which never touches the process) and **Force quit…** (which requires a second confirmation before terminating this launch's process tree). If any process survives a forced attempt, its PID is shown instead of pretending the shutdown succeeded.
- This release was exercised end-to-end against a real running Forge 1.20.1 server: startup and readiness, the `list` command, `stop` on window close, recognition of `ThreadedAnvilChunkStorage: All dimensions are saved`, the save-confirmed grace period, and cleanup of the lingering `cmd.exe` created by `run.bat`'s `pause`. The GUI then exited normally.
- Default log markers target English Forge / NeoForge / vanilla console messages (`Done (...s)! For help`, `Stopping server` / `Stopping the server`, `All dimensions are saved`). If a server or mod changes them, append regexes with JVM options, separating multiple expressions with semicolons: `-Dserverconsole.log.ready="your ready regex"`, `-Dserverconsole.log.stopAck="your stop-ack regex"`, `-Dserverconsole.log.saved="your save-confirmed regex"`. Logs are hints only; process exit is the final truth.
- CPU is normalised to the whole machine: on an 8-core CPU, one saturated core reads about 12.5%.
- **Windows memory metrics**: working set from `GetProcessMemoryInfo`, private memory from `PrivateUsage`.
- **Linux memory metrics**: working set from `VmRSS` in `/proc/<pid>/status`, private memory from `VmData` (an approximation); CPU time from utime + stime in `/proc/<pid>/stat`. `/proc` must be readable; root is usually not required.
- Console text is auto-detected as UTF-8 or GB18030 (GBK); UTF-8 is typical on Linux. If you see replacement characters (`�`), the server is probably using another encoding; open an issue with a sample line.
- The UI uses `Microsoft YaHei UI` on Windows and logical fonts on Linux; install CJK fonts on Linux to avoid missing Chinese glyphs.
- The player list relies on Minecraft's `list` command and `joined the game` / `left the game` messages. It is intended for Minecraft server consoles, not arbitrary processes.
- The GUI process is separate from the server JVM. It is **not** a Forge mod and does not need to be placed in `mods/`.

### Layout

```text
.
├─ pom.xml                     # Maven: dependencies, JUnit, Shade fat jar
├─ mvnw / mvnw.cmd             # Maven Wrapper
├─ .mvn/wrapper/               # Wrapper configuration
├─ src/main/java/io/github/rikeyzeroqaq/serverconsole/
│  ├─ ServerConsoleApp.java    # Swing window and runtime orchestration
│  ├─ PlayerRoster.java        # Online-player state (join/leave/list reconciliation)
│  ├─ ConsoleText.java         # Console decoding and cleanup
│  ├─ ServerLogEvents.java     # Ready/stop-ack/saved log events (extra regexes supported)
│  ├─ ShutdownCoordinator.java # Testable shutdown state machine; timeouts never force-kill
│  ├─ ServerProperties.java    # Validated server-port / server-ip with fallback notices
│  ├─ ServerProcesses.java     # Scoped process lookup, force cleanup and exit confirmation
│  └─ NativeMetrics.java       # Windows JNA / Linux /proc metrics
├─ src/test/java/...           # JUnit 5 regression tests
├─ .github/workflows/          # CI and release automation
├─ .github/dependabot.yml      # Maven / Actions dependency updates
├─ .editorconfig
├─ LICENSES/JNA-LICENSE.txt
├─ THIRD_PARTY_NOTICES.md
├─ build.ps1 / build.sh        # Convenience Maven entry points
├─ .gitattributes
├─ .gitignore
├─ LICENSE
└─ README.md
```

### Development and testing

- JDK 17 or newer is required; `pom.xml` pins the Java 17 release target and dependency versions.
- Tests only: `.\mvnw.cmd -B test` (or `./mvnw -B test` on Linux).
- Package without tests: `.\mvnw.cmd -B -DskipTests package` (not recommended for releases).
- Dependabot checks Maven dependencies and GitHub Actions monthly.
- `.editorconfig` and `.gitattributes` standardise UTF-8, LF and four-space indentation.

### License

Project code: MIT License, see [LICENSE](LICENSE).

Third-party: JNA 5.14.0 is distributed under Apache-2.0 OR LGPL-2.1; see [LICENSES/JNA-LICENSE.txt](LICENSES/JNA-LICENSE.txt) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
