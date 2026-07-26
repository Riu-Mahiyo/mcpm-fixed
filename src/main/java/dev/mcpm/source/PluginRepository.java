package dev.mcpm.source;

import dev.mcpm.model.PluginEntry;
import dev.mcpm.model.PluginVersion;
import dev.mcpm.model.ServerPlatform;

import java.io.File;
import java.util.List;

/**
 * Contract for all MCPM plugin repository sources.
 *
 * All implementations must be safe to call from async threads.
 * Implementations should not block the Minecraft main thread.
 */
public interface PluginRepository {

    // ── Identity ─────────────────────────────────────────────────────────────

    /** Unique identifier (e.g., "spigotmc", "modrinth"). */
    String getId();

    /** Human-readable display name. */
    String getDisplayName();

    /** Whether this repo is marked trusted in config. */
    boolean isTrusted();

    // ── Discovery ────────────────────────────────────────────────────────────

    /**
     * Search for plugins matching a keyword.
     *
     * @param keyword  Search term
     * @param platform Filter results to only those compatible with this server.
     *                 May be null to return all results.
     * @param limit    Max results to return
     * @return Matching plugins, possibly empty, never null.
     *         Returned entries may not have versions populated yet.
     */
    List<PluginEntry> search(String keyword, ServerPlatform platform, int limit);

    /**
     * Retrieve full metadata for a specific plugin by its repository ID.
     *
     * @return Full {@link PluginEntry}, or null if not found
     */
    PluginEntry getPlugin(String id);

    // ── Version management ────────────────────────────────────────────────────

    /**
     * Retrieve all available versions for a plugin, most-recent first.
     *
     * @param pluginId  Repository plugin ID
     * @param platform  Filter to versions compatible with this platform (nullable = no filter)
     * @param mcVersion Filter to versions supporting this MC version   (nullable = no filter)
     * @return Version list, possibly empty
     */
    List<PluginVersion> getVersions(String pluginId, ServerPlatform platform, String mcVersion);

    /**
     * Returns the latest version that is compatible with the given server.
     *
     * @return Latest compatible version, or null if none found
     */
    PluginVersion getLatestVersion(String pluginId, ServerPlatform platform, String mcVersion);

    // ── Download ──────────────────────────────────────────────────────────────

    /**
     * Download a specific plugin version's jar to the given destination file.
     *
     * Implementations must:
     *   1. Stream the jar from {@link PluginVersion#getDownloadUrl()}
     *   2. Verify SHA-256 checksum if {@link PluginVersion#getChecksum()} is non-null
     *   3. Write atomically (temp file → rename)
     *
     * @param version  The version to download
     * @param dest     Destination file (will be created/overwritten)
     * @throws java.io.IOException              on network or I/O failure
     * @throws SecurityException                on checksum mismatch
     * @throws UnsupportedOperationException    if this repo doesn't support direct download
     * @return The dest file (same as parameter, for chaining)
     */
    File download(PluginVersion version, File dest) throws Exception;

    // ── Health ────────────────────────────────────────────────────────────────

    /**
     * Check whether this repository is currently reachable.
     * Should return quickly (use a short timeout).
     */
    boolean isAvailable();
}
