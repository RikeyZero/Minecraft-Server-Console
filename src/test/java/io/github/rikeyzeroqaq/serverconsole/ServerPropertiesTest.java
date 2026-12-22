package io.github.rikeyzeroqaq.serverconsole;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerPropertiesTest {
    @TempDir
    Path serverDir;

    @Test
    void parsesPortAndBindAddressAndIgnoresCommentsAndQueryPort() throws Exception {
        ServerProperties.FileValues values = parse("""
                #Minecraft server properties
                ! another comment style
                query.port=25566
                server-port = 25570
                server-ip = 127.0.0.1
                motd=A Minecraft Server
                """);

        assertEquals("25570", values.serverPort());
        assertEquals("127.0.0.1", values.serverIp());
    }

    @Test
    void emptyOrMissingValuesAreReturnedAsNull() throws Exception {
        ServerProperties.FileValues empty = parse("server-port=\nserver-ip=   \n");
        assertNull(empty.serverPort());
        assertNull(empty.serverIp());

        ServerProperties.FileValues missing = parse("level-name=world\n");
        assertNull(missing.serverPort());
        assertNull(missing.serverIp());
    }

    @Test
    void validFileConfigIsUsedOverBuiltInDefault() throws Exception {
        writeProperties("server-port=25566\nserver-ip=127.0.0.1\n");
        ServerProperties.Endpoint endpoint = ServerProperties.resolve(serverDir, null);

        assertEquals(25566, endpoint.port());
        assertEquals("127.0.0.1", endpoint.probeHost());
        assertEquals(ServerProperties.Source.SERVER_PROPERTIES, endpoint.portSource());
        assertTrue(endpoint.warnings().isEmpty());
        assertEquals("127.0.0.1:25566", endpoint.addressAndPort());
    }

    @Test
    void explicitCommandLinePortOverridesFileEvenWhenFilePortIsInvalid() throws Exception {
        writeProperties("server-port=broken\nserver-ip=127.0.0.1\n");
        ServerProperties.Endpoint endpoint = ServerProperties.resolve(serverDir, 25572);

        assertEquals(25572, endpoint.port());
        assertEquals(ServerProperties.Source.COMMAND_LINE, endpoint.portSource());
        assertTrue(endpoint.warnings().isEmpty());
    }

    @Test
    void invalidOrMissingFilePortFallsBackWithWarning() throws Exception {
        writeProperties("server-port=70000\n");
        assertInvalidPortFallback(ServerProperties.resolve(serverDir, null));

        writeProperties("server-port=abc\n");
        assertInvalidPortFallback(ServerProperties.resolve(serverDir, null));

        writeProperties("server-port=0\n");
        assertInvalidPortFallback(ServerProperties.resolve(serverDir, null));

        writeProperties("level-name=world\n");
        ServerProperties.Endpoint missing = ServerProperties.resolve(serverDir, null);
        assertEquals(25565, missing.port());
        assertEquals(ServerProperties.Source.DEFAULT, missing.portSource());
        assertEquals("127.0.0.1", missing.probeHost());
        assertTrue(missing.warnings().stream().anyMatch(w -> w.contains("未设置 server-port")));
    }

    @Test
    void missingFileOrDirectoryUsesDefaultsAndWarns() {
        ServerProperties.Endpoint missing = ServerProperties.resolve(serverDir, null);
        assertEquals(25565, missing.port());
        assertEquals("127.0.0.1", missing.probeHost());
        assertEquals(ServerProperties.Source.DEFAULT, missing.portSource());
        assertTrue(missing.warnings().stream().anyMatch(w -> w.contains("未找到 server.properties")));

        Path configAsDirectory = serverDir.resolve("server.properties");
        assertTrue(configAsDirectory.toFile().mkdir());
        ServerProperties.Endpoint notFile = ServerProperties.resolve(serverDir, null);
        assertEquals(25565, notFile.port());
        assertTrue(notFile.warnings().stream().anyMatch(w -> w.contains("不是普通文件")));
    }

    @Test
    void wildcardBindAddressesProbeTheMatchingLoopback() throws Exception {
        writeProperties("server-port=25565\nserver-ip=0.0.0.0\n");
        ServerProperties.Endpoint ipv4Any = ServerProperties.resolve(serverDir, null);
        assertEquals("127.0.0.1", ipv4Any.probeHost());
        assertTrue(ipv4Any.warnings().isEmpty());

        writeProperties("server-port=25565\nserver-ip=::\n");
        ServerProperties.Endpoint ipv6Any = ServerProperties.resolve(serverDir, null);
        assertEquals("::1", ipv6Any.probeHost());
        assertEquals("[::1]:25565", ipv6Any.addressAndPort());
        assertTrue(ipv6Any.warnings().isEmpty());

        writeProperties("server-port=25565\nserver-ip=::1\n");
        ServerProperties.Endpoint ipv6Loopback = ServerProperties.resolve(serverDir, null);
        assertEquals(InetAddress.getByName("::1").getHostAddress(), ipv6Loopback.probeHost());
        assertTrue(ipv6Loopback.warnings().isEmpty());
    }

    @Test
    void invalidOrNonLocalBindAddressFallsBackToLoopbackWithWarning() throws Exception {
        writeProperties("server-port=25565\nserver-ip=not a valid address !!!\n");
        ServerProperties.Endpoint invalid = ServerProperties.resolve(serverDir, null);
        assertEquals("127.0.0.1", invalid.probeHost());
        assertTrue(invalid.warnings().stream().anyMatch(w -> w.contains("server-ip") && w.contains("无效")));

        writeProperties("server-port=25565\nserver-ip=203.0.113.1\n");
        ServerProperties.Endpoint nonLocal = ServerProperties.resolve(serverDir, null);
        assertEquals("127.0.0.1", nonLocal.probeHost());
        assertTrue(nonLocal.warnings().stream().anyMatch(w -> w.contains("不是本机绑定的地址")));
    }

    @Test
    void endpointRejectsOutOfRangePortsAtConstruction() {
        assertThrows(IllegalArgumentException.class, () -> new ServerProperties.Endpoint(
                0, "127.0.0.1", ServerProperties.Source.DEFAULT, java.util.List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ServerProperties.Endpoint(
                65536, "127.0.0.1", ServerProperties.Source.DEFAULT, java.util.List.of()));
        ServerProperties.Endpoint endpoint = new ServerProperties.Endpoint(
                1, "127.0.0.1", ServerProperties.Source.DEFAULT, java.util.List.of());
        assertNotNull(endpoint.warnings());
    }

    private static void assertInvalidPortFallback(ServerProperties.Endpoint endpoint) {
        assertEquals(25565, endpoint.port());
        assertEquals(ServerProperties.Source.DEFAULT, endpoint.portSource());
        assertEquals("127.0.0.1", endpoint.probeHost());
        assertTrue(endpoint.warnings().stream().anyMatch(w -> w.contains("server-port") && w.contains("无效")));
    }

    private void writeProperties(String content) throws IOException {
        Files.writeString(serverDir.resolve("server.properties"), content, StandardCharsets.ISO_8859_1);
    }

    private static ServerProperties.FileValues parse(String content) throws IOException {
        try (Reader reader = new StringReader(content)) {
            return ServerProperties.parse(reader);
        }
    }
}
