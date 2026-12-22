package io.github.rikeyzeroqaq.serverconsole;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerLogEventsTest {
    @Test
    void recognizesForgeAndVanillaReadinessLines() {
        assertEquals(Set.of(ServerLogEvents.Event.SERVER_READY),
                ServerLogEvents.defaults().parse(
                        "[12:00:00] [Server thread/INFO] [minecraft/DedicatedServer]: Done (12.780s)! For help, type \"help\""));
        assertEquals(Set.of(ServerLogEvents.Event.SERVER_READY),
                ServerLogEvents.defaults().parse(
                        "[07:31:52] [Server thread/INFO]: Done (3,123.456s)! For help, type \"help\""));
    }

    @Test
    void recognizesStopVariantsAndSaveConfirmation() {
        ServerLogEvents parser = ServerLogEvents.defaults();
        assertEquals(Set.of(ServerLogEvents.Event.STOP_ACKNOWLEDGED),
                parser.parse("[12:01:00] [Server thread/INFO]: Stopping server"));
        assertEquals(Set.of(ServerLogEvents.Event.STOP_ACKNOWLEDGED),
                parser.parse("[12:01:00] [Server thread/INFO]: Stopping the server"));
        assertEquals(Set.of(ServerLogEvents.Event.SAVE_COMPLETED),
                parser.parse("[12:01:02] [Server thread/INFO]: All dimensions are saved"));
        assertEquals(Set.of(ServerLogEvents.Event.SAVE_COMPLETED),
                parser.parse("[2312年12月23日 07:35:47.993] [Server thread/INFO] "
                        + "[net.minecraft.server.MinecraftServer/]: ThreadedAnvilChunkStorage: All dimensions are saved"));
        assertTrue(parser.parse("[12:01:02] [Server thread/INFO]: <Steve> ThreadedAnvilChunkStorage: "
                + "All dimensions are saved").isEmpty());
    }

    @Test
    void ordinaryConsoleLinesDoNotTriggerEvents() {
        ServerLogEvents parser = ServerLogEvents.defaults();
        assertTrue(parser.parse("[12:00:10] [Server thread/INFO]: Steve joined the game").isEmpty());
        assertTrue(parser.parse("Done something else without a readiness marker").isEmpty());
        assertTrue(parser.parse("[12:00:11] [Server thread/INFO]: <Steve> All dimensions are saved").isEmpty());
        assertTrue(parser.parse("[12:00:11] [Server thread/INFO]: <Steve> Stopping server").isEmpty());
        assertTrue(parser.parse("[12:00:11] [Server thread/INFO]: <Steve> Done (1.0s)! For help").isEmpty());
        assertTrue(parser.parse("").isEmpty());
        assertTrue(parser.parse(null).isEmpty());
    }

    @Test
    void extraPatternsCanBeAppendedForModdedOrLocalizedServers() {
        ServerLogEvents parser = ServerLogEvents.withExtraPatterns(
                "World ready on port \\d+",
                "Server is entering shutdown;",
                "世界保存完成|World save flushed");

        assertEquals(Set.of(ServerLogEvents.Event.SERVER_READY), parser.parse("World ready on port 25565"));
        assertEquals(Set.of(ServerLogEvents.Event.STOP_ACKNOWLEDGED),
                parser.parse("Server is entering shutdown; goodbye"));
        assertEquals(Set.of(ServerLogEvents.Event.SAVE_COMPLETED), parser.parse("世界保存完成"));
        assertEquals(Set.of(ServerLogEvents.Event.SERVER_READY),
                parser.parse("Done (1.0s)! For help, type \"help\""));
    }

    @Test
    void invalidExtraRegexFailsWithActionableMessage() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> ServerLogEvents.withExtraPatterns("(", "", ""));
        assertTrue(error.getMessage().contains("ready"));
        assertTrue(error.getMessage().contains("("));
    }
}
