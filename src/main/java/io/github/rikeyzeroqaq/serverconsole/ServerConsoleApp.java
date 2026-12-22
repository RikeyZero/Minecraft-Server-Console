package io.github.rikeyzeroqaq.serverconsole;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.BufferedInputStream;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * A Java Swing wrapper around the Minecraft server's run.bat (Windows) or run.sh (Linux).
 *
 * The GUI starts the server script, captures its console, shows CPU/RAM/online players,
 * and sends "stop" when the window is closed so the server saves before exit.
 */
public class ServerConsoleApp extends JFrame {
    private static final long serialVersionUID = 1L;

    private static final String OS_NAME = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    private static final boolean IS_WINDOWS = OS_NAME.contains("win");
    private static final boolean IS_LINUX = OS_NAME.contains("linux");
    private static final String RUN_SCRIPT = IS_WINDOWS ? "run.bat" : "run.sh";
    private static final String UI_FONT = IS_WINDOWS ? "Microsoft YaHei UI" : "SansSerif";
    private static final String MONO_FONT = IS_WINDOWS ? "Microsoft YaHei UI" : "Monospaced";
    private static final int MAX_CONSOLE_LINES = 5000;

    private static final Color BG = new Color(0xF4, 0xF6, 0xFA);
    private static final Color CARD_BG = Color.WHITE;
    private static final Color BORDER = new Color(0xD8, 0xDF, 0xE8);
    private static final Color TEXT = new Color(0x24, 0x2A, 0x33);
    private static final Color MUTED = new Color(0x6B, 0x75, 0x85);
    private static final Color GREEN = new Color(0x18, 0x9C, 0x5B);
    private static final Color ORANGE = new Color(0xC9, 0x7A, 0x15);
    private static final Color RED = new Color(0xC0, 0x39, 0x2B);

    private final JLabel statusLabel = new JLabel("● 未启动");
    private final JLabel hostLabel = new JLabel();
    private final JLabel pidLabel = new JLabel("PID —");
    private final JLabel uptimeLabel = new JLabel(" ");
    private final JLabel cpuValue = new JLabel("—");
    private final JLabel cpuSub = new JLabel("整机占用 · 每 2 秒刷新");
    private final JLabel memoryValue = new JLabel("—");
    private final JLabel memorySub = new JLabel("工作集 / 私有提交");
    private final JLabel playersValue = new JLabel("0 / 20");
    private final JLabel playersSub = new JLabel("实时同步 · 每 15 秒校对");

    private final JTextArea consoleArea = new JTextArea();
    private final JScrollPane consoleScroll;
    private final DefaultListModel<String> playerModel = new DefaultListModel<>();
    private final JList<String> playerList = new JList<>(playerModel);
    private final JTextField commandField = new JTextField();
    private final JButton sendButton = new JButton("发送");
    private final JLabel hintLabel = new JLabel("关闭窗口会保存并停止服务器");

    private final ScheduledExecutorService scheduler;
    private final Timer uptimeTimer;

    private volatile Process process;
    private volatile BufferedWriter stdin;
    private volatile boolean serverStopped;
    private volatile boolean closing;
    private volatile long startNanos;
    private volatile long serverPid = -1;
    private volatile ProcessHandle trackedServer;
    private volatile ShutdownCoordinator coordinator;
    private volatile JDialog shutdownDialog;

    private final PlayerRoster roster = new PlayerRoster();

    private long monitoredPid = -1;
    private long previousCpu100ns = -1;
    private long previousSampleNanos;

    private int consoleLineCount;

    private final Path serverDir;
    private final ServerProperties.Endpoint endpoint;
    private final Path runScript;

    private static final String USAGE = """
            Minecraft Server Console
            Usage: java -jar MinecraftServerConsole.jar [--server-dir <directory>] [--port <port>]

              --server-dir <directory>  Directory containing run.bat (Windows) or run.sh (Linux)
                                        (default: current directory, or the jar's directory when
                                        the launcher script is next to the jar)
              --port <port>             Override server-port for the running-server check
                                        (default: server-port in server.properties, then 25565)
              --help                    Show this help
            """;

    private static final class Args {
        final Path serverDir;
        final Integer port;
        final boolean help;

        Args(Path serverDir, Integer port, boolean help) {
            this.serverDir = serverDir;
            this.port = port;
            this.help = help;
        }

        static Args parse(String[] args) {
            Path dir = null;
            Integer port = null;
            boolean help = false;
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                if (arg.equals("--help") || arg.equals("-h")) {
                    help = true;
                } else if (arg.equals("--server-dir") || arg.startsWith("--server-dir=")) {
                    String value;
                    if (arg.startsWith("--server-dir=")) {
                        value = arg.substring("--server-dir=".length());
                    } else {
                        if (++i >= args.length) throw new IllegalArgumentException("--server-dir needs a directory");
                        value = args[i];
                    }
                    if (value.trim().isEmpty()) throw new IllegalArgumentException("--server-dir needs a directory");
                    dir = Paths.get(value).toAbsolutePath().normalize();
                } else if (arg.equals("--port") || arg.startsWith("--port=")) {
                    String value;
                    if (arg.startsWith("--port=")) {
                        value = arg.substring("--port=".length());
                    } else {
                        if (++i >= args.length) throw new IllegalArgumentException("--port needs a number");
                        value = args[i];
                    }
                    try {
                        int parsedPort = Integer.parseInt(value);
                        port = parsedPort;
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException("--port must be a number from 1 to 65535");
                    }
                    if (port < 1 || port > 65535) {
                        throw new IllegalArgumentException("--port must be a number from 1 to 65535");
                    }
                } else {
                    throw new IllegalArgumentException("Unknown argument: " + arg);
                }
            }
            if (dir == null) {
                dir = findDefaultServerDir();
            }
            return new Args(dir, port, help);
        }

        private static Path findDefaultServerDir() {
            Path cwd = Paths.get("").toAbsolutePath().normalize();
            if (Files.isRegularFile(cwd.resolve(RUN_SCRIPT))) {
                return cwd;
            }
            try {
                URL location = ServerConsoleApp.class.getProtectionDomain().getCodeSource().getLocation();
                if (location != null) {
                    Path source = Paths.get(location.toURI());
                    Path jarDir = Files.isDirectory(source) ? source : source.getParent();
                    if (jarDir != null) {
                        jarDir = jarDir.toAbsolutePath().normalize();
                        if (Files.isRegularFile(jarDir.resolve(RUN_SCRIPT))) {
                            return jarDir;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            return cwd;
        }
    }

    public static void main(String[] args) {
        Args options;
        try {
            options = Args.parse(args);
        } catch (IllegalArgumentException e) {
            JOptionPane.showMessageDialog(null, e.getMessage() + "\n\n" + USAGE,
                    "Minecraft Server Console", JOptionPane.ERROR_MESSAGE);
            return;
        }
        if (options.help) {
            System.out.println(USAGE);
            return;
        }
        ServerProperties.Endpoint endpoint = ServerProperties.resolve(options.serverDir, options.port);
        if (isPortOpen(endpoint.probeHost(), endpoint.port())) {
            String warnings = endpoint.warnings().isEmpty() ? ""
                    : "\n\n配置提示：\n" + String.join("\n", endpoint.warnings());
            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(
                    null,
                    endpoint.addressAndPort()
                            + " 端口已经被占用，服务器可能已经在运行。\n请先关闭原来的服务器 / "
                            + RUN_SCRIPT + " 窗口，再打开本控制台。" + warnings,
                    "无法启动服务器控制台",
                    JOptionPane.WARNING_MESSAGE));
            return;
        }
        try {
            UIManager.setLookAndFeel("javax.swing.plaf.nimbus.NimbusLookAndFeel");
        } catch (Exception ignored) {
        }
        SwingUtilities.invokeLater(() -> {
            ServerConsoleApp app = new ServerConsoleApp(options.serverDir, endpoint);
            app.setVisible(true);
            app.startServer();
        });
    }

    public ServerConsoleApp(Path serverDir, ServerProperties.Endpoint endpoint) {
        super("Minecraft 服务器控制台");
        this.serverDir = serverDir.toAbsolutePath().normalize();
        this.endpoint = endpoint;
        this.runScript = this.serverDir.resolve(RUN_SCRIPT);
        hostLabel.setText(endpoint.addressAndPort() + "  ·  端口来自 " + endpoint.portSource().label()
                + "  ·  " + this.serverDir);
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(960, 620));
        setSize(new Dimension(1160, 760));
        setLocationRelativeTo(null);

        Font uiFont = new Font(UI_FONT, Font.PLAIN, 13);
        Font smallFont = new Font(UI_FONT, Font.PLAIN, 12);
        Font valueFont = new Font(UI_FONT, Font.BOLD, 24);
        Font consoleFont = new Font(MONO_FONT, Font.PLAIN, 13);

        JPanel root = new JPanel(new BorderLayout(12, 10));
        root.setBackground(BG);
        root.setBorder(new EmptyBorder(12, 14, 10, 14));
        setContentPane(root);

        // ---- Header / status ----
        JPanel header = new JPanel(new BorderLayout(10, 0));
        header.setOpaque(false);
        JPanel titleBox = new JPanel();
        titleBox.setOpaque(false);
        titleBox.setLayout(new BoxLayout(titleBox, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Minecraft 服务器控制台");
        title.setFont(new Font(UI_FONT, Font.BOLD, 19));
        title.setForeground(TEXT);
        statusLabel.setFont(uiFont);
        statusLabel.setForeground(MUTED);
        titleBox.add(title);
        titleBox.add(Box.createVerticalStrut(3));
        titleBox.add(statusLabel);
        header.add(titleBox, BorderLayout.WEST);

        JPanel headerRight = new JPanel();
        headerRight.setOpaque(false);
        headerRight.setLayout(new BoxLayout(headerRight, BoxLayout.Y_AXIS));
        uptimeLabel.setFont(uiFont);
        uptimeLabel.setForeground(TEXT);
        uptimeLabel.setAlignmentX(Component.RIGHT_ALIGNMENT);
        pidLabel.setFont(smallFont);
        pidLabel.setForeground(MUTED);
        pidLabel.setAlignmentX(Component.RIGHT_ALIGNMENT);
        headerRight.add(uptimeLabel);
        headerRight.add(Box.createVerticalStrut(3));
        headerRight.add(pidLabel);
        header.add(headerRight, BorderLayout.EAST);

        // ---- Metric cards ----
        JPanel cards = new JPanel(new GridLayout(1, 3, 10, 0));
        cards.setOpaque(false);
        cards.add(makeCard("CPU 占用", cpuValue, cpuSub, valueFont, smallFont));
        cards.add(makeCard("内存占用", memoryValue, memorySub, valueFont, smallFont));
        cards.add(makeCard("在线玩家", playersValue, playersSub, valueFont, smallFont));

        JPanel top = new JPanel(new BorderLayout(0, 9));
        top.setOpaque(false);
        top.add(header, BorderLayout.NORTH);
        top.add(cards, BorderLayout.CENTER);
        JLabel host = hostLabel;
        host.setFont(smallFont);
        host.setForeground(MUTED);
        top.add(host, BorderLayout.SOUTH);
        root.add(top, BorderLayout.NORTH);

        // ---- Console ----
        JPanel consolePanel = new JPanel(new BorderLayout());
        consolePanel.setOpaque(false);
        consolePanel.setBorder(BorderFactory.createTitledBorder(
                new LineBorder(BORDER, 1, true), "Console", TitledBorder.LEFT, TitledBorder.TOP,
                new Font(UI_FONT, Font.BOLD, 13), TEXT));

        consoleArea.setEditable(false);
        consoleArea.setLineWrap(true);
        consoleArea.setWrapStyleWord(false);
        consoleArea.setFont(consoleFont);
        consoleArea.setBackground(new Color(0x1E, 0x22, 0x29));
        consoleArea.setForeground(new Color(0xE3, 0xE8, 0xEF));
        consoleArea.setCaretColor(new Color(0xE3, 0xE8, 0xEF));
        consoleArea.setBorder(new EmptyBorder(8, 10, 8, 10));
        consoleScroll = new JScrollPane(consoleArea);
        consoleScroll.setBorder(new LineBorder(new Color(0x2B, 0x31, 0x3B), 1));
        consoleScroll.getVerticalScrollBar().setUnitIncrement(18);
        consoleScroll.getHorizontalScrollBar().setUnitIncrement(18);
        consolePanel.add(consoleScroll, BorderLayout.CENTER);

        JPanel commandPanel = new JPanel(new BorderLayout(8, 0));
        commandPanel.setOpaque(false);
        commandPanel.setBorder(new EmptyBorder(8, 0, 0, 0));
        JLabel cmdLabel = new JLabel("命令");
        cmdLabel.setFont(uiFont);
        cmdLabel.setForeground(TEXT);
        commandField.setFont(new Font(MONO_FONT, Font.PLAIN, 13));
        commandField.setToolTipText("输入服务器控制台命令，例如 list、save-all、stop");
        commandField.setEnabled(false);
        sendButton.setFont(uiFont);
        sendButton.setEnabled(false);
        commandPanel.add(cmdLabel, BorderLayout.WEST);
        commandPanel.add(commandField, BorderLayout.CENTER);
        commandPanel.add(sendButton, BorderLayout.EAST);
        consolePanel.add(commandPanel, BorderLayout.SOUTH);

        // ---- Online player list ----
        JPanel playerPanel = new JPanel(new BorderLayout());
        playerPanel.setOpaque(false);
        playerPanel.setBorder(BorderFactory.createTitledBorder(
                new LineBorder(BORDER, 1, true), "在线玩家", TitledBorder.LEFT, TitledBorder.TOP,
                new Font(UI_FONT, Font.BOLD, 13), TEXT));
        playerList.setFont(new Font(UI_FONT, Font.PLAIN, 14));
        playerList.setForeground(TEXT);
        playerList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        playerList.setFixedCellHeight(28);
        JScrollPane playerScroll = new JScrollPane(playerList);
        playerScroll.setBorder(new LineBorder(BORDER, 1));
        JPanel playerInner = new JPanel(new BorderLayout());
        playerInner.setOpaque(false);
        playerInner.setBorder(new EmptyBorder(6, 6, 6, 6));
        playerInner.add(playerScroll, BorderLayout.CENTER);
        playerPanel.add(playerInner, BorderLayout.CENTER);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, consolePanel, playerPanel);
        split.setResizeWeight(0.78);
        split.setDividerSize(7);
        split.setContinuousLayout(true);
        split.setBorder(null);
        root.add(split, BorderLayout.CENTER);

        JPanel footer = new JPanel(new BorderLayout());
        footer.setOpaque(false);
        hintLabel.setFont(smallFont);
        hintLabel.setForeground(MUTED);
        footer.add(hintLabel, BorderLayout.WEST);
        root.add(footer, BorderLayout.SOUTH);

        // ---- Listeners ----
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                beginClose();
            }
        });
        sendButton.addActionListener(e -> sendUserCommand());
        commandField.addActionListener(e -> sendUserCommand());

        ThreadFactory daemonFactory = r -> {
            Thread t = new Thread(r, "server-console-monitor");
            t.setDaemon(true);
            return t;
        };
        scheduler = Executors.newScheduledThreadPool(3, daemonFactory);
        uptimeTimer = new Timer(1000, e -> updateUptime());
        uptimeTimer.setRepeats(true);
        appendConfigWarnings();
    }

    private JPanel makeCard(String title, JLabel value, JLabel sub, Font valueFont, Font smallFont) {
        JPanel card = new JPanel();
        card.setOpaque(true);
        card.setBackground(CARD_BG);
        card.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(BORDER, 1, true), new EmptyBorder(10, 14, 10, 14)));
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        JLabel t = new JLabel(title);
        t.setFont(smallFont);
        t.setForeground(MUTED);
        t.setAlignmentX(Component.LEFT_ALIGNMENT);
        value.setFont(valueFont);
        value.setForeground(TEXT);
        value.setAlignmentX(Component.LEFT_ALIGNMENT);
        sub.setFont(smallFont);
        sub.setForeground(MUTED);
        sub.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.add(t);
        card.add(Box.createVerticalStrut(2));
        card.add(value);
        card.add(Box.createVerticalStrut(2));
        card.add(sub);
        return card;
    }

    private static boolean isPortOpen(String host, int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 350);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void appendConfigWarnings() {
        for (String warning : endpoint.warnings()) {
            appendConsole("配置提示：" + warning);
        }
    }

    private void startServer() {
        if (!Files.isRegularFile(runScript)) {
            appendConsole("找不到 " + runScript + "。请用 --server-dir 指向包含 "
                    + RUN_SCRIPT + " 的服务端目录。");
            setStatus("未启动", RED);
            return;
        }
        try {
            ProcessBuilder pb;
            if (IS_WINDOWS) {
                pb = new ProcessBuilder("cmd.exe", "/c", runScript.toString());
            } else if (Files.isExecutable(runScript)) {
                pb = new ProcessBuilder(runScript.toString());
            } else {
                pb = new ProcessBuilder("/bin/sh", runScript.toString());
            }
            pb.directory(serverDir.toFile());
            pb.redirectErrorStream(true);
            String pathKey = pb.environment().keySet().stream()
                    .filter(k -> k.equalsIgnoreCase("PATH"))
                    .findFirst().orElse("PATH");
            String javaBin = Paths.get(System.getProperty("java.home"), "bin").toString();
            pb.environment().put(pathKey,
                    javaBin + File.pathSeparator + pb.environment().getOrDefault(pathKey, ""));

            consoleArea.setText("");
            appendConfigWarnings();
            appendConsole("正在启动服务器：" + runScript);
            setStatus("启动中...", ORANGE);
            serverStopped = false;
            closing = false;
            trackedServer = null;
            startNanos = System.nanoTime();

            Process started = pb.start();
            process = started;
            stdin = new BufferedWriter(new OutputStreamWriter(started.getOutputStream(), StandardCharsets.UTF_8));
            ShutdownCoordinator newCoordinator = new ShutdownCoordinator(
                    ServerLogEvents.fromSystemProperties(),
                    ShutdownCoordinator.Timings.DEFAULT,
                    System::nanoTime,
                    new ShutdownCoordinator.Effects() {
                        @Override
                        public boolean sendStop() {
                            return sendCommand("stop", false);
                        }

                        @Override
                        public ServerProcesses.TerminationResult forceTerminate() {
                            return forceTerminateTree();
                        }

                        @Override
                        public boolean isTreeAlive() {
                            return isServerTreeAlive();
                        }
                    },
                    new ShutdownCoordinator.Listener() {
                        @Override
                        public void onStateChanged(ShutdownCoordinator.State previous,
                                                   ShutdownCoordinator.State current) {
                            onCoordinatorStateChanged(previous, current);
                        }

                        @Override
                        public void onStopped(ShutdownCoordinator.ShutdownResult result) {
                            SwingUtilities.invokeLater(() -> handleServerStopped(result));
                        }
                    });
            coordinator = newCoordinator;
            started.onExit().thenRun(newCoordinator::onProcessExited);
            startReader(started);

            scheduler.scheduleAtFixedRate(this::tickShutdown, 200, 200, TimeUnit.MILLISECONDS);
            scheduler.scheduleAtFixedRate(this::updateMetrics, 0, 2, TimeUnit.SECONDS);
            scheduler.scheduleAtFixedRate(this::requestPlayerList, 5, 15, TimeUnit.SECONDS);
            uptimeTimer.start();
            updateUptime();
        } catch (Exception e) {
            Process started = process;
            if (started != null && started.isAlive()) {
                ServerProcesses.killTree(started.toHandle());
            }
            markLaunchFailed();
            appendConsole("启动失败：" + e);
            setStatus("启动失败", RED);
        }
    }

    private void startReader(Process p) {
        Thread thread = new Thread(() -> {
            try (BufferedInputStream in = new BufferedInputStream(p.getInputStream())) {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                int b;
                while ((b = in.read()) != -1) {
                    if (b == '\n') {
                        String line = ConsoleText.clean(ConsoleText.decode(buffer.toByteArray()));
                        buffer.reset();
                        handleServerLine(line);
                        appendConsole(line);
                    } else {
                        buffer.write(b);
                    }
                }
                if (buffer.size() > 0) {
                    String line = ConsoleText.clean(ConsoleText.decode(buffer.toByteArray()));
                    handleServerLine(line);
                    appendConsole(line);
                }
            } catch (IOException e) {
                if (!closing) {
                    appendConsole("读取控制台输出结束：" + e.getMessage());
                }
            }
        }, "server-console-reader");
        thread.setDaemon(true);
        thread.start();
    }

    private void handleServerLine(String line) {
        ShutdownCoordinator current = coordinator;
        if (current != null) {
            current.onLogLine(line);
        }

        PlayerRoster.RosterSnapshot updated = roster.applyLine(line);
        if (updated != null) {
            updatePlayersUi(updated);
        }
    }

    private void updatePlayersUi(PlayerRoster.RosterSnapshot rosterNow) {
        List<String> names = rosterNow.names();
        int count = rosterNow.count();
        int max = rosterNow.maxPlayers();
        SwingUtilities.invokeLater(() -> {
            playerModel.clear();
            for (String name : names) playerModel.addElement(name);
            playersValue.setText(count + " / " + max);
            playersSub.setText(count == 0 ? "当前无人在线" : "实时同步 · 每 15 秒校对");
        });
    }

    private void requestPlayerList() {
        ShutdownCoordinator current = coordinator;
        Process running = process;
        if (closing || serverStopped || current == null || current.getState() != ShutdownCoordinator.State.RUNNING
                || running == null || !running.isAlive()) return;
        sendCommand("list", false);
    }

    private void sendUserCommand() {
        String command = commandField.getText().trim();
        if (command.isEmpty()) return;
        ShutdownCoordinator current = coordinator;
        if (serverStopped || closing || current == null
                || current.getState() != ShutdownCoordinator.State.RUNNING) {
            appendConsole("服务器尚未就绪，命令未发送。");
            return;
        }
        if (sendCommand(command, true)) {
            commandField.setText("");
        }
    }

    private boolean sendCommand(String command, boolean echo) {
        BufferedWriter writer = stdin;
        if (writer == null) return false;
        if (echo) appendConsole("> " + command);
        synchronized (this) {
            try {
                writer.write(command);
                writer.newLine();
                writer.flush();
                return true;
            } catch (IOException e) {
                appendConsole("发送命令失败：" + e.getMessage());
                return false;
            }
        }
    }

    private void updateMetrics() {
        if (closing) return;
        Process launcher = process;
        ProcessHandle root = launcher == null ? null : launcher.toHandle();
        long pid = ServerProcesses.findServerPid(root);
        if (pid > 0) {
            trackedServer = ProcessHandle.of(pid).orElse(null);
        } else {
            ProcessHandle tracked = trackedServer;
            if (tracked != null && tracked.isAlive()) {
                pid = tracked.pid();
            }
        }
        NativeMetrics.ProcessSample sample = null;
        if (pid > 0) {
            sample = NativeMetrics.sample(pid);
        }
        if (pid != monitoredPid) {
            monitoredPid = pid;
            previousCpu100ns = -1;
            previousSampleNanos = 0;
        }

        double cpu = -1;
        long now = System.nanoTime();
        if (sample != null) {
            if (previousCpu100ns >= 0 && previousSampleNanos > 0) {
                double deltaCpuSec = (sample.cpu100ns() - previousCpu100ns) / 10_000_000.0;
                double deltaWallSec = (now - previousSampleNanos) / 1_000_000_000.0;
                if (deltaWallSec > 0) {
                    int cores = Runtime.getRuntime().availableProcessors();
                    cpu = Math.max(0.0, deltaCpuSec / deltaWallSec / cores * 100.0);
                }
            }
            previousCpu100ns = sample.cpu100ns();
            previousSampleNanos = now;
        }

        final double cpuValueNow = cpu;
        final NativeMetrics.ProcessSample sampleNow = sample;
        final long pidNow = pid;
        SwingUtilities.invokeLater(() -> {
            serverPid = pidNow;
            pidLabel.setText(pidNow > 0 ? "PID " + pidNow : "PID —");
            cpuValue.setText(cpuValueNow < 0 ? "—" : String.format(Locale.ROOT, "%.1f%%", cpuValueNow));
            if (sampleNow != null) {
                memoryValue.setText(formatBytes(sampleNow.workingSet()));
                memorySub.setText("私有提交 " + formatBytes(sampleNow.privateBytes()));
            } else {
                memoryValue.setText("—");
                memorySub.setText("工作集 / 私有提交");
            }
        });

    }

    private void markLaunchFailed() {
        serverStopped = true;
        closing = false;
        process = null;
        stdin = null;
        coordinator = null;
        trackedServer = null;
        commandField.setEnabled(false);
        sendButton.setEnabled(false);
        updatePlayersUi(roster.clear());
    }

    private void tickShutdown() {
        ShutdownCoordinator current = coordinator;
        if (current != null) {
            current.tick();
        }
    }

    private boolean isServerTreeAlive() {
        Process launcher = process;
        if (launcher != null && launcher.isAlive()) {
            return true;
        }
        ProcessHandle tracked = trackedServer;
        return tracked != null && tracked.isAlive();
    }

    private ServerProcesses.TerminationResult forceTerminateTree() {
        Process launcher = process;
        ProcessHandle root = launcher == null ? null : launcher.toHandle();
        return ServerProcesses.killTree(root, trackedServer);
    }

    private void onCoordinatorStateChanged(ShutdownCoordinator.State previous,
                                           ShutdownCoordinator.State current) {
        if (current == ShutdownCoordinator.State.STOPPED) {
            return; // handleServerStopped() runs on the EDT after onStopped().
        }
        if (current == ShutdownCoordinator.State.RUNNING) {
            SwingUtilities.invokeLater(this::enableServerControls);
            return;
        }
        if (current == ShutdownCoordinator.State.STALLED) {
            SwingUtilities.invokeLater(this::showStallDialog);
            return;
        }
        ShutdownCoordinator active = coordinator;
        if (active != null && active.isCloseRequested()) {
            SwingUtilities.invokeLater(() -> updateShutdownUi(current));
        }
    }

    private void enableServerControls() {
        if (closing || serverStopped) return;
        dismissShutdownDialog();
        setStatus("运行中", GREEN);
        hintLabel.setText("关闭窗口会保存并停止服务器");
        commandField.setEnabled(true);
        sendButton.setEnabled(true);
        commandField.requestFocusInWindow();
    }

    private void updateShutdownUi(ShutdownCoordinator.State current) {
        if (current == ShutdownCoordinator.State.STOPPED) return;
        dismissShutdownDialog();
        switch (current) {
            case WAITING_FOR_READY -> {
                setStatus("等待服务端就绪...", ORANGE);
                hintLabel.setText("服务端仍在启动，就绪后会自动发送 stop；不会提前强制结束。");
            }
            case STOP_REQUESTED -> {
                setStatus("正在停止服务器...", ORANGE);
                hintLabel.setText("已发送 stop，等待服务端响应...");
            }
            case STOPPING -> {
                setStatus("正在保存并停止服务器...", ORANGE);
                hintLabel.setText("服务端正在保存世界，请等待进程自行退出...");
            }
            case SAVE_CONFIRMED -> {
                setStatus("存档已完成，等待退出...", GREEN);
                hintLabel.setText("服务端已确认存档完成，正在等待进程结束...");
            }
            case FORCING -> {
                setStatus("正在结束服务端进程...", RED);
                hintLabel.setText("正在清理本次启动的服务端进程树，并确认退出结果...");
            }
            default -> {
            }
        }
    }

    private void showStallDialog() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::showStallDialog);
            return;
        }
        ShutdownCoordinator current = coordinator;
        if (current == null || current.getState() != ShutdownCoordinator.State.STALLED
                || !current.isCloseRequested()) {
            dismissShutdownDialog();
            return;
        }
        dismissShutdownDialog();
        setStatus("停服需要你的决定", ORANGE);
        hintLabel.setText("服务端尚未退出，请选择继续等待或强制结束。");

        JDialog dialog = new JDialog(this, "停服需要你的决定", false);
        dialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        JTextArea message = new JTextArea(stallMessage(current));
        message.setEditable(false);
        message.setFocusable(false);
        message.setOpaque(false);
        message.setLineWrap(true);
        message.setWrapStyleWord(true);
        message.setColumns(38);
        message.setRows(5);
        message.setBorder(new EmptyBorder(4, 4, 4, 4));

        JButton waitButton = new JButton("继续等待");
        JButton forceButton = new JButton("强制结束…");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.add(waitButton);
        buttons.add(forceButton);
        JPanel content = new JPanel(new BorderLayout(0, 12));
        content.setBorder(new EmptyBorder(16, 16, 12, 16));
        content.setBackground(CARD_BG);
        message.setForeground(TEXT);
        buttons.setOpaque(false);
        content.add(message, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);

        waitButton.addActionListener(e -> {
            ShutdownCoordinator active = coordinator;
            if (active != null && active.getState() == ShutdownCoordinator.State.STALLED) {
                active.continueWaiting();
            }
        });
        forceButton.addActionListener(e -> {
            ShutdownCoordinator active = coordinator;
            if (active == null || active.getState() != ShutdownCoordinator.State.STALLED) {
                return;
            }
            int choice = JOptionPane.showConfirmDialog(dialog,
                    "强制结束本次启动的服务端进程树，可能丢失尚未保存的数据。\n\n"
                            + "建议先继续等待，除非你确认服务端已经卡住。\n确定要强制结束吗？",
                    "确认强制结束",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.WARNING_MESSAGE);
            if (choice != JOptionPane.YES_OPTION) {
                return;
            }
            waitButton.setEnabled(false);
            forceButton.setEnabled(false);
            message.setText("正在强制结束服务端进程树，并等待进程退出...");
            Thread worker = new Thread(() -> {
                ShutdownCoordinator target = coordinator;
                if (target != null) {
                    target.forceQuit();
                }
            }, "server-console-force");
            worker.setDaemon(true);
            worker.start();
        });

        shutdownDialog = dialog;
        dialog.pack();
        dialog.setMinimumSize(new Dimension(460, dialog.getHeight()));
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
        waitButton.requestFocusInWindow();
    }

    private void dismissShutdownDialog() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::dismissShutdownDialog);
            return;
        }
        JDialog dialog = shutdownDialog;
        shutdownDialog = null;
        if (dialog != null) {
            dialog.setVisible(false);
            dialog.dispose();
        }
    }

    private static String stallMessage(ShutdownCoordinator current) {
        ShutdownCoordinator.StallReason reason = current.getStallReason();
        String detail;
        if (reason == null) {
            detail = "服务端仍在运行，还没有完成停服。";
        } else {
            detail = switch (reason) {
                case STARTUP_TIMEOUT -> "服务端仍在启动，尚未报告就绪。为避免在启动过程中损坏存档，"
                        + "控制台不会提前发送 stop 或强制结束。";
                case STOP_NOT_ACKNOWLEDGED -> "已经发送 stop，但还没看到服务端开始停止的日志。"
                        + "服务端可能正在处理耗时任务，或主线程已经卡住。";
                case SAVE_NOT_CONFIRMED -> "服务端已经开始停止，但还没有确认存档完成。"
                        + "这时强制结束可能丢失尚未写入磁盘的数据。";
                case COMMAND_FAILED -> "停止命令没有成功写入服务端标准输入。"
                        + "可能是进程已经退出或输入管道已关闭；继续等待会再尝试发送一次。";
                case FORCE_FAILED -> "已经发出强制结束请求，但仍有进程存活：PID "
                        + (current.getSurvivingPids().isEmpty() ? "未知"
                        : current.getSurvivingPids().toString())
                        + "。可以继续等待，或再次尝试强制结束。";
            };
        }
        return detail + "\n\n继续等待不会强制结束服务端。只有你明确确认后，才会强制结束本次启动的进程树；"
                + "这可能丢失尚未保存的数据。";
    }

    private void handleServerStopped(ShutdownCoordinator.ShutdownResult result) {
        if (serverStopped) return;
        serverStopped = true;
        closing = result.closeRequested();
        updatePlayersUi(roster.clear());
        dismissShutdownDialog();
        commandField.setEnabled(false);
        sendButton.setEnabled(false);
        cpuValue.setText("—");
        cpuSub.setText("整机占用 · 每 2 秒刷新");
        memoryValue.setText("—");
        memorySub.setText("工作集 / 私有提交");
        if (closing) {
            appendConsole(shutdownSummary(result.outcome()));
            dispose();
            System.exit(0);
        } else {
            setStatus("已停止", RED);
            hintLabel.setText("服务端进程已退出");
        }
    }

    private static String shutdownSummary(ShutdownCoordinator.Outcome outcome) {
        return switch (outcome) {
            case GRACEFUL_STOP -> "服务端已自行退出（已发送 stop，未强制结束进程）。";
            case EXITED_BEFORE_STOP -> "服务端在发送 stop 之前已经自行退出。";
            case FORCED_AFTER_SAVE -> "服务端已确认存档完成；已结束未按时退出的残留进程。";
            case FORCED_BY_USER -> "已按你的明确选择强制结束本次启动的服务端进程。";
            case EXITED_UNEXPECTEDLY -> "服务端进程已退出。";
        };
    }

    private void updateUptime() {
        if (process == null || serverStopped || startNanos == 0) {
            uptimeLabel.setText(" ");
            return;
        }
        long elapsed = (System.nanoTime() - startNanos) / 1_000_000_000L;
        long h = elapsed / 3600;
        long m = (elapsed % 3600) / 60;
        long s = elapsed % 60;
        uptimeLabel.setText(String.format("运行 %02d:%02d:%02d", h, m, s));
    }

    private void setStatus(String text, Color color) {
        SwingUtilities.invokeLater(() -> {
            statusLabel.setText("● " + text);
            statusLabel.setForeground(color);
        });
    }

    private void appendConsole(String line) {
        if (SwingUtilities.isEventDispatchThread()) {
            appendConsole0(line);
        } else {
            SwingUtilities.invokeLater(() -> appendConsole0(line));
        }
    }

    private void appendConsole0(String line) {
        JScrollBar bar = consoleScroll.getVerticalScrollBar();
        boolean atBottom = bar.getValue() + bar.getVisibleAmount() >= bar.getMaximum() - 8;
        consoleArea.append(line);
        consoleArea.append("\n");
        consoleLineCount++;
        if (consoleLineCount > MAX_CONSOLE_LINES) {
            try {
                int lineCount = consoleArea.getLineCount();
                int cutLine = Math.max(0, lineCount - 4000);
                if (cutLine > 0) {
                    int cut = consoleArea.getLineStartOffset(cutLine);
                    consoleArea.replaceRange("", 0, cut);
                    consoleLineCount = consoleArea.getLineCount();
                }
            } catch (Exception ignored) {
            }
        }
        if (atBottom) {
            consoleArea.setCaretPosition(consoleArea.getDocument().getLength());
        }
    }

    private void beginClose() {
        if (closing) return;
        ShutdownCoordinator current = coordinator;
        if (process == null || current == null
                || current.getState() == ShutdownCoordinator.State.STOPPED) {
            closing = true;
            dispose();
            System.exit(0);
            return;
        }
        closing = true;
        commandField.setEnabled(false);
        sendButton.setEnabled(false);
        setStatus("正在停止服务器...", ORANGE);
        hintLabel.setText("正在等待服务端安全停止，请稍候...");
        current.onCloseRequested();
    }

    private static String formatBytes(long bytes) {
        if (bytes < 0) return "—";
        double value = bytes;
        if (value >= 1024.0 * 1024.0 * 1024.0) {
            return String.format(Locale.ROOT, "%.2f GB", value / (1024.0 * 1024.0 * 1024.0));
        }
        if (value >= 1024.0 * 1024.0) {
            return String.format(Locale.ROOT, "%.1f MB", value / (1024.0 * 1024.0));
        }
        return String.format(Locale.ROOT, "%.0f KB", value / 1024.0);
    }
}
