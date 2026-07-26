package dev.mcpm.scanner;

import java.io.File;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable snapshot of Bukkit's PluginManager state, captured on the main thread
 * before the async scan begins.
 *
 * WHY THIS EXISTS
 * ───────────────
 * {@code Bukkit.getPluginManager().getPlugins()} must be called on the main thread;
 * it is not thread-safe. However, the disk scan is run asynchronously to avoid
 * blocking server startup.
 *
 * Solution:
 *   1. Collect a {@code RuntimeSnapshot} on the main thread (in onEnable).
 *   2. Hand the snapshot to the async scan.
 *   3. The scanner merges disk results with this snapshot to set
 *      {@code loaded}, {@code enabled}, {@code runtimeName}, and {@code activeInGroup}.
 *
 * FIELDS
 * ──────
 * Each entry is keyed by lowercase plugin name (as Bukkit reports it).
 * Value is a {@link RuntimeEntry} holding loaded/enabled state and the jar file.
 */
public final class RuntimeSnapshot {

    /**
     * A single plugin's runtime state as seen by Bukkit.
     *
     * @param name      Plugin name exactly as Bukkit reports (Plugin#getName()).
     * @param enabled   Whether the plugin is currently enabled.
     * @param jarFile   The plugin's jar file (Plugin#getFile()), may be null for internal plugins.
     */
    public record RuntimeEntry(String name, boolean enabled, File jarFile) {}

    /** Key = lowercase plugin name. */
    private final Map<String, RuntimeEntry> byName;

    /** Key = canonical (realPath) jar file absolute path. */
    private final Map<String, RuntimeEntry> byJarPath;

    private RuntimeSnapshot(Map<String, RuntimeEntry> byName,
                            Map<String, RuntimeEntry> byJarPath) {
        this.byName    = Collections.unmodifiableMap(byName);
        this.byJarPath = Collections.unmodifiableMap(byJarPath);
    }

    /**
     * Build a snapshot from the current Bukkit runtime.
     * <p>
     * <b>MUST be called on the main server thread.</b>
     *
     * @param plugins Array from {@code Bukkit.getPluginManager().getPlugins()}.
     * @return Immutable snapshot.
     */
    public static RuntimeSnapshot capture(org.bukkit.plugin.Plugin[] plugins) {
        Map<String, RuntimeEntry> byName    = new LinkedHashMap<>();
        Map<String, RuntimeEntry> byJarPath = new LinkedHashMap<>();

        for (org.bukkit.plugin.Plugin p : plugins) {
            String nameLower = p.getName().toLowerCase();
            boolean enabled  = p.isEnabled();
            File jarFile     = null;

            // Paper / Bukkit exposes getFile() via JavaPlugin; use reflection to be safe
            if (p instanceof org.bukkit.plugin.java.JavaPlugin jp) {
                try {
                    java.lang.reflect.Method getFile =
                            org.bukkit.plugin.java.JavaPlugin.class
                                    .getDeclaredMethod("getFile");
                    getFile.setAccessible(true);
                    jarFile = (File) getFile.invoke(jp);
                } catch (Exception ignored) {
                    // Can't get jar file for this plugin — runtime merging by path won't work,
                    // but name-based merging still will.
                }
            }

            RuntimeEntry entry = new RuntimeEntry(p.getName(), enabled, jarFile);
            byName.put(nameLower, entry);

            if (jarFile != null) {
                try {
                    byJarPath.put(jarFile.getCanonicalPath(), entry);
                } catch (java.io.IOException e) {
                    byJarPath.put(jarFile.getAbsolutePath(), entry);
                }
            }
        }

        return new RuntimeSnapshot(byName, byJarPath);
    }

    /** Lookup by plugin name (case-insensitive). Returns null if not loaded. */
    public RuntimeEntry findByName(String name) {
        if (name == null) return null;
        return byName.get(name.toLowerCase());
    }

    /** Lookup by jar file absolute/canonical path. Returns null if not found. */
    public RuntimeEntry findByJarPath(String absolutePath) {
        if (absolutePath == null) return null;
        RuntimeEntry e = byJarPath.get(absolutePath);
        if (e != null) return e;
        // Try canonical path lookup
        try {
            return byJarPath.get(new File(absolutePath).getCanonicalPath());
        } catch (java.io.IOException ex) {
            return null;
        }
    }

    /** All loaded plugin names (lowercase). */
    public java.util.Set<String> loadedNames() {
        return byName.keySet();
    }

    /** Total number of plugins in this snapshot. */
    public int size() { return byName.size(); }

    /** Returns an empty snapshot (no plugins loaded). Used in post-install reconcile. */
    public static RuntimeSnapshot empty() {
        return new RuntimeSnapshot(
                java.util.Collections.emptyMap(),
                java.util.Collections.emptyMap());
    }
}
