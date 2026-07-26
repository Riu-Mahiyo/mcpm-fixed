package dev.mcpm.rbac;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcpm.McpmPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Role-Based Access Control for MCPM commands.
 *
 * <h2>Roles</h2>
 * <ul>
 *   <li>{@link Role#VIEWER} &mdash; read-only. Can use {@code ls},
 *       {@code info}, {@code list}, {@code search}, {@code help}.
 *       Cannot install/remove/update.</li>
 *   <li>{@link Role#ADMIN} &mdash; full read/write. Adds install,
 *       remove, update, syu, lock, rollback, fetch, export, doctor,
 *       repo. <b>Excludes</b> core modify (downgrade/upgrade) &mdash;
 *       those need {@link Role#SENIOR}.</li>
 *   <li>{@link Role#SENIOR} &mdash; everything ADMIN can do, plus
 *       core modify (downgrade/upgrade, demote, core).</li>
 * </ul>
 *
 * <h2>Defaults</h2>
 * <p>OP players (Bukkit's {@code op}) default to ADMIN. Non-OP
 * players default to VIEWER. The role mapping is persistent
 * (JSON file under {@code plugins/mcpm/roles.json}) and overrides
 * the defaults.</p>
 *
 * <h2>Compat with mcpm.use / mcpm.admin</h2>
 * <p>Every role is a superset of {@code mcpm.use} permissions. ADMIN
 * is a superset of {@code mcpm.admin}. SENIOR additionally holds
 * the {@code mcpm.admin} permission AND a private {@code mcpm.core}
 * node that's checked at the dispatcher for the core-touching
 * subcommands. We don't replace the existing permission nodes
 * (backward compat); we layer on top.</p>
 */
public final class RoleManager {

    /** Built-in role presets. Ordered from least to most powerful. */
    public enum Role {
        VIEWER("viewer", List.of("mcpm.use")),
        ADMIN ("admin",  List.of("mcpm.use", "mcpm.admin")),
        SENIOR("senior", List.of("mcpm.use", "mcpm.admin", "mcpm.core"));

        public final String id;
        public final List<String> permissions;
        Role(String id, List<String> permissions) {
            this.id = id;
            this.permissions = Collections.unmodifiableList(permissions);
        }

        public static Role fromString(String s) {
            if (s == null) return null;
            for (Role r : values()) {
                if (r.id.equalsIgnoreCase(s)) return r;
            }
            return null;
        }
    }

    private final McpmPlugin plugin;
    private final Logger log;
    private final File storeFile;
    /** playerName -> Role. Player name lowercased for case-insensitive lookup. */
    private final Map<String, Role> assignments = new LinkedHashMap<>();

    public RoleManager(McpmPlugin plugin, Logger log) {
        this.plugin = plugin;
        this.log = log;
        this.storeFile = new File(plugin.getDataFolder(), "roles.json");
        load();
    }

    /**
     * Resolve the effective role for a sender. Falls back to:
     *   - assignments map if present
     *   - ADMIN if sender is OP
     *   - VIEWER otherwise
     */
    public Role resolveRole(org.bukkit.command.CommandSender sender) {
        if (sender == null) return Role.VIEWER;
        if (sender.isOp()) {
            // OP defaults to ADMIN unless explicitly downgraded.
            Role assigned = assignments.get(nameOf(sender));
            if (assigned == null) return Role.ADMIN;
            return assigned;
        }
        Role r = assignments.get(nameOf(sender));
        return r != null ? r : Role.VIEWER;
    }

    /** True if the sender's role grants the given permission. */
    public boolean has(org.bukkit.command.CommandSender sender, String permission) {
        if (permission == null) return true;
        // Sudo still works: in an active session, the effective role
        // jumps to whatever the original role had — but we don't track
        // that here, since the SudoManager short-circuits at the
        // dispatcher before reaching this check.
        Role r = resolveRole(sender);
        return r.permissions.contains(permission);
    }

    /** Explicitly assign a role to a player. */
    public void set(String playerName, Role role) {
        if (playerName == null || role == null) return;
        assignments.put(playerName.toLowerCase(Locale.ROOT), role);
        save();
    }

    /** Remove a player's role assignment; they fall back to defaults. */
    public void clear(String playerName) {
        if (playerName == null) return;
        assignments.remove(playerName.toLowerCase(Locale.ROOT));
        save();
    }

    /** Returns a snapshot of the current assignments (lowercased keys). */
    public Map<String, Role> getAssignments() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(assignments));
    }

    /** Look up a single assignment, case-insensitive. */
    public Role get(String playerName) {
        if (playerName == null) return null;
        return assignments.get(playerName.toLowerCase(Locale.ROOT));
    }

    // ── Persistence ──────────────────────────────────────────────────────────

    @SuppressWarnings("unchecked")
    private void load() {
        if (!storeFile.isFile()) return;
        try {
            String json = Files.readString(storeFile.toPath());
            if (json.isBlank()) return;
            JsonElement el = JsonParser.parseString(json);
            if (el == null || !el.isJsonObject()) return;
            JsonObject obj = el.getAsJsonObject();
            for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                if (!e.getValue().isJsonPrimitive()) continue;
                Role r = Role.fromString(e.getValue().getAsString());
                if (r != null) {
                    assignments.put(e.getKey().toLowerCase(Locale.ROOT), r);
                }
            }
            log.info("[MCPM:Role] Loaded " + assignments.size() + " role assignments.");
        } catch (Exception e) {
            log.warning("[MCPM:Role] Failed to load roles.json: " + e.getMessage());
        }
    }

    private void save() {
        try {
            storeFile.getParentFile().mkdirs();
            // Hand-roll a small JSON object so we don't depend on
            // Gson keeping insertion order across versions.
            StringBuilder sb = new StringBuilder("{\n");
            int i = 0;
            for (Map.Entry<String, Role> e : assignments.entrySet()) {
                if (i++ > 0) sb.append(",\n");
                sb.append("  \"").append(escape(e.getKey())).append("\": \"")
                        .append(e.getValue().id).append("\"");
            }
            sb.append("\n}\n");
            Files.writeString(storeFile.toPath(), sb.toString());
        } catch (IOException e) {
            log.warning("[MCPM:Role] Failed to save roles.json: " + e.getMessage());
        }
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String nameOf(org.bukkit.command.CommandSender s) {
        return s.getName() == null ? "" : s.getName().toLowerCase(Locale.ROOT);
    }
}
