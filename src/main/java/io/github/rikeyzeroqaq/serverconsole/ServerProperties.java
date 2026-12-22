package io.github.rikeyzeroqaq.serverconsole;

import java.io.IOException;
import java.io.Reader;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * Reads only the endpoint-related keys of a Minecraft server.properties file. The file has no PID
 * or Java command line, so it is used for the pre-launch port check and never for process binding.
 */
public final class ServerProperties {
    public static final int DEFAULT_PORT = 25565;
    public static final String DEFAULT_HOST = "127.0.0.1";

    public enum Source {
        COMMAND_LINE("命令行 --port"),
        SERVER_PROPERTIES("server.properties"),
        DEFAULT("默认值");

        private final String label;

        Source(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** Raw values relevant to the endpoint check, before validation or defaults. */
    public record FileValues(String serverPort, String serverIp) {
    }

    /** Effective endpoint for the "is something already listening?" check. */
    public record Endpoint(int port, String probeHost, Source portSource, List<String> warnings) {
        public Endpoint {
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("port must be from 1 to 65535");
            }
            if (probeHost == null || probeHost.isBlank()) {
                throw new IllegalArgumentException("probeHost must not be blank");
            }
            warnings = List.copyOf(warnings);
        }

        public String addressAndPort() {
            return probeHost.contains(":") ? "[" + probeHost + "]:" + port : probeHost + ":" + port;
        }
    }

    private ServerProperties() {
    }

    /**
     * Parses Java-properties syntax (comments, escapes, continuation lines). Missing keys are
     * returned as null; values are trimmed because Minecraft treats surrounding whitespace as noise.
     */
    public static FileValues parse(Reader reader) throws IOException {
        Properties properties = new Properties();
        properties.load(reader);
        return new FileValues(trimToNull(properties.getProperty("server-port")),
                trimToNull(properties.getProperty("server-ip")));
    }

    /**
     * Resolves the effective check endpoint. Precedence is explicit CLI port, then a valid
     * server-port, then 25565. Any fallback is reported in {@link Endpoint#warnings()}.
     */
    public static Endpoint resolve(Path serverDir, Integer commandLinePort) {
        List<String> warnings = new ArrayList<>();
        FileValues values = null;
        if (serverDir != null) {
            Path file = serverDir.resolve("server.properties");
            if (Files.isRegularFile(file)) {
                try (Reader reader = Files.newBufferedReader(file, StandardCharsets.ISO_8859_1)) {
                    values = parse(reader);
                } catch (IOException | RuntimeException e) {
                    warnings.add("读取 server.properties 失败（" + safeMessage(e)
                            + "），端口与检查地址使用默认值或命令行参数。");
                }
            } else if (Files.exists(file)) {
                warnings.add("server.properties 不是普通文件，端口与检查地址使用默认值或命令行参数。");
            } else {
                warnings.add("未找到 server.properties，端口与检查地址使用默认值或命令行参数。");
            }
        }

        int port;
        Source source;
        if (commandLinePort != null) {
            port = commandLinePort;
            source = Source.COMMAND_LINE;
        } else if (values != null && values.serverPort() != null) {
            Integer parsed = parsePort(values.serverPort());
            if (parsed != null) {
                port = parsed;
                source = Source.SERVER_PROPERTIES;
            } else {
                warnings.add("server.properties 的 server-port 值无效（" + values.serverPort()
                        + "），改用默认端口 " + DEFAULT_PORT + "。");
                port = DEFAULT_PORT;
                source = Source.DEFAULT;
            }
        } else {
            if (values != null) {
                warnings.add("server.properties 未设置 server-port，使用默认端口 " + DEFAULT_PORT + "。");
            }
            port = DEFAULT_PORT;
            source = Source.DEFAULT;
        }

        String probeHost = resolveProbeHost(values == null ? null : values.serverIp(), warnings);
        return new Endpoint(port, probeHost, source, warnings);
    }

    static Integer parsePort(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            int value = Integer.parseInt(raw.trim());
            return value >= 1 && value <= 65535 ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String resolveProbeHost(String configuredIp, List<String> warnings) {
        if (configuredIp == null) {
            return DEFAULT_HOST;
        }
        try {
            InetAddress address = InetAddress.getByName(configuredIp);
            if (address.isAnyLocalAddress()) {
                // A wildcard bind accepts both families on dual-stack systems; use the matching loopback.
                return address instanceof Inet6Address ? "::1" : DEFAULT_HOST;
            }
            boolean local = address.isLoopbackAddress() || NetworkInterface.getByInetAddress(address) != null;
            if (!local) {
                warnings.add("server.properties 的 server-ip（" + configuredIp
                        + "）不是本机绑定的地址，端口检查改用 " + DEFAULT_HOST + "。");
                return DEFAULT_HOST;
            }
            return address.getHostAddress();
        } catch (UnknownHostException | SocketException | SecurityException e) {
            warnings.add("server.properties 的 server-ip 值无效（" + configuredIp
                    + "），端口检查改用 " + DEFAULT_HOST + "。");
            return DEFAULT_HOST;
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String safeMessage(Exception e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }
}
