package dev.mcpm.rbac;

import dev.mcpm.McpmPlugin;
import dev.mcpm.rbac.RoleManager.Role;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link RoleManager}.
 */
class RoleManagerTest {

    @TempDir Path tempDir;
    private McpmPlugin plugin;
    private RoleManager rm;
    private CommandSender sender;

    @BeforeEach
    void setUp() throws Exception {
        plugin = mock(McpmPlugin.class);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("test"));
        sender = mock(CommandSender.class);
        when(sender.getName()).thenReturn("Tester");
        rm = new RoleManager(plugin, Logger.getLogger("test"));
    }

    @Test
    void role_fromString_resolvesAllValues() {
        assertEquals(Role.VIEWER, Role.fromString("viewer"));
        assertEquals(Role.ADMIN,  Role.fromString("admin"));
        assertEquals(Role.SENIOR, Role.fromString("senior"));
        assertEquals(Role.VIEWER, Role.fromString("VIEWER"));     // case-insensitive
        assertNull(Role.fromString("unknown"));
        assertNull(Role.fromString(null));
    }

    @Test
    void resolveRole_nonOpDefault_isViewer() {
        when(sender.isOp()).thenReturn(false);
        assertEquals(Role.VIEWER, rm.resolveRole(sender));
    }

    @Test
    void resolveRole_opDefault_isAdmin() {
        when(sender.isOp()).thenReturn(true);
        assertEquals(Role.ADMIN, rm.resolveRole(sender));
    }

    @Test
    void resolveRole_explicitAssignment_overridesDefault() {
        when(sender.isOp()).thenReturn(true);
        when(sender.getName()).thenReturn("Tester");
        rm.set("Tester", Role.VIEWER);
        assertEquals(Role.VIEWER, rm.resolveRole(sender));
    }

    @Test
    void resolveRole_clearFallsBackToDefault() {
        when(sender.isOp()).thenReturn(true);
        when(sender.getName()).thenReturn("Tester");
        rm.set("Tester", Role.VIEWER);
        assertEquals(Role.VIEWER, rm.resolveRole(sender));
        rm.clear("Tester");
        assertEquals(Role.ADMIN, rm.resolveRole(sender));
    }

    @Test
    void has_grantsPermissionBasedOnRole() {
        when(sender.isOp()).thenReturn(false);
        // Non-OP viewer: mcpm.use only
        assertTrue(rm.has(sender, "mcpm.use"));
        assertFalse(rm.has(sender, "mcpm.admin"));
        assertFalse(rm.has(sender, "mcpm.core"));

        when(sender.isOp()).thenReturn(true);
        // OP admin: use + admin
        assertTrue(rm.has(sender, "mcpm.use"));
        assertTrue(rm.has(sender, "mcpm.admin"));
        assertFalse(rm.has(sender, "mcpm.core"));

        when(sender.getName()).thenReturn("SeniorOp");
        when(sender.isOp()).thenReturn(true);
        rm.set("SeniorOp", Role.SENIOR);
        // Senior: use + admin + core
        assertTrue(rm.has(sender, "mcpm.use"));
        assertTrue(rm.has(sender, "mcpm.admin"));
        assertTrue(rm.has(sender, "mcpm.core"));
    }

    @Test
    void has_nullPermission_isAlwaysTrue() {
        assertTrue(rm.has(sender, null));
    }

    @Test
    void assignments_persistAcrossInstances() throws Exception {
        rm.set("alice", Role.SENIOR);
        rm.set("bob",   Role.VIEWER);
        // New instance reads the same file
        RoleManager rm2 = new RoleManager(plugin, Logger.getLogger("test"));
        var map = rm2.getAssignments();
        assertEquals(Role.SENIOR, map.get("alice"));
        assertEquals(Role.VIEWER, map.get("bob"));
    }

    @Test
    void assignments_areCaseInsensitive() {
        rm.set("Alice", Role.ADMIN);
        // Use the public get() helper for case-insensitive lookup.
        assertEquals(Role.ADMIN, rm.get("alice"));
        assertEquals(Role.ADMIN, rm.get("ALICE"));
        assertEquals(Role.ADMIN, rm.get("Alice"));
    }

    @Test
    void clear_unknownPlayer_isNoop() {
        // Should not throw
        rm.clear("nobody");
        assertTrue(rm.getAssignments().isEmpty());
    }

    @Test
    void emptyRolesJson_doesNotCrash() throws Exception {
        // The default @TempDir has no roles.json. Load must succeed.
        RoleManager fresh = new RoleManager(plugin, Logger.getLogger("test"));
        assertTrue(fresh.getAssignments().isEmpty());
    }
}
