package io.github.rikeyzeroqaq.serverconsole;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class PlayerRosterTest {
    private final PlayerRoster roster = new PlayerRoster();

    @Test
    void standardForgeJoinIsAppliedImmediately() {
        PlayerRoster.RosterSnapshot snapshot = roster.applyLine(
                "[22Dec2026 07:31:52.279] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: Steve joined the game");

        assertNotNull(snapshot);
        assertEquals(List.of("Steve"), snapshot.names());
        assertEquals(1, snapshot.count());
        assertEquals(20, snapshot.maxPlayers());
    }

    @Test
    void standardVanillaLeaveRemovesPlayer() {
        roster.applyLine("[07:31:52] [Server thread/INFO]: Alex_99 joined the game");
        PlayerRoster.RosterSnapshot snapshot = roster.applyLine(
                "[07:32:10] [Server thread/INFO]: Alex_99 left the game");

        assertNotNull(snapshot);
        assertEquals(0, snapshot.count());
        assertEquals(List.of(), snapshot.names());
    }

    @Test
    void rawFallbackFormatsAreSupported() {
        assertNotNull(roster.applyLine("Steve joined the game"));
        assertNotNull(roster.applyLine("[Server] Alex joined the game"));
        assertEquals(List.of("Alex", "Steve"), roster.snapshot().names());

        roster.applyLine("Steve left the game");
        roster.applyLine("[Server] Alex left the game");
        assertEquals(0, roster.snapshot().count());
    }

    @Test
    void duplicateJoinDoesNotCreateDuplicates() {
        roster.applyLine("[07:31:52] [Server thread/INFO]: Steve joined the game");
        PlayerRoster.RosterSnapshot snapshot = roster.applyLine(
                "[07:31:53] [Server thread/INFO]: Steve joined the game");

        assertEquals(List.of("Steve"), snapshot.names());
    }

    @Test
    void listReconcilesRosterSortsNamesAndUpdatesMaxPlayers() {
        PlayerRoster.RosterSnapshot snapshot = roster.applyLine(
                "[07:31:52] [Server thread/INFO]: There are 3 of a max of 30 players online: Charlie, alice, Bob");

        assertEquals(List.of("alice", "Bob", "Charlie"), snapshot.names());
        assertEquals(30, snapshot.maxPlayers());

        roster.applyLine("[07:31:53] [Server thread/INFO]: Dave joined the game");
        assertEquals(List.of("alice", "Bob", "Charlie", "Dave"), roster.snapshot().names());

        snapshot = roster.applyLine(
                "[07:31:54] [Server thread/INFO]: There are 2 of a max of 40 players online: Bob, alice");
        assertEquals(List.of("alice", "Bob"), snapshot.names());
        assertEquals(40, snapshot.maxPlayers());
    }

    @Test
    void emptyListResponseClearsRosterButKeepsCapacity() {
        roster.applyLine("[07:31:52] [Server thread/INFO]: There are 1 of a max of 50 players online: Steve");
        PlayerRoster.RosterSnapshot snapshot = roster.applyLine(
                "[07:32:07] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: There are 0 of a max of 50 players online: ");

        assertEquals(List.of(), snapshot.names());
        assertEquals(50, snapshot.maxPlayers());
    }

    @Test
    void unrelatedLinesDoNotChangeRoster() {
        assertNull(roster.applyLine("[07:31:52] [Server thread/INFO]: <Alice> hello everyone"));
        assertNull(roster.applyLine("[07:31:52] [Server thread/INFO]: Steve joined the game later"));
        assertNull(roster.applyLine("[07:31:52] [Server thread/INFO]: Steve left the game later"));
        assertNull(roster.applyLine(null));
        assertEquals(0, roster.snapshot().count());
    }

    @Test
    void clearReturnsEmptySnapshotWithCurrentCapacity() {
        roster.applyLine("There are 1 of a max of 30 players online: Steve");
        PlayerRoster.RosterSnapshot snapshot = roster.clear();

        assertEquals(List.of(), snapshot.names());
        assertEquals(30, snapshot.maxPlayers());
        assertEquals(0, roster.snapshot().count());
    }
}
