package dev.mcpm.model;

import java.util.List;

/**
 * The package index served by an MCPM-compatible repository.
 *
 * MCPM Repo Protocol v1
 * ─────────────────────
 * A custom repo exposes a static or dynamic JSON endpoint:
 *
 *   GET {baseUrl}/index.json
 *
 * Response shape:
 * {
 *   "protocol": 1,
 *   "name": "MyNetwork Plugins",
 *   "description": "Private plugin repo for MyNetwork",
 *   "plugins": [
 *     {
 *       "id": "worldguard-fork",
 *       "name": "WorldGuard Fork",
 *       "description": "...",
 *       "author": "DevName",
 *       "homepage": "https://...",
 *       "license": "GPL-3.0",
 *       "versions": [
 *         {
 *           "version": "7.1.0",
 *           "download_url": "https://.../worldguard-fork-7.1.0.jar",
 *           "checksum": "sha256:abc123...",
 *           "size": 2048000,
 *           "mc_versions": ["1.20", "1.21"],
 *           "platforms": ["paper", "spigot"],
 *           "dependencies": ["vault@1.7", "protocollib"],
 *           "conflicts": [],
 *           "published_at": 1712345678,
 *           "changelog": "Fixed region bugs"
 *         }
 *       ]
 *     }
 *   ]
 * }
 *
 * Search endpoint (optional, for large repos):
 *   GET {baseUrl}/search?q={query}&limit={n}
 * Returns the same format but filtered.
 */
public record RepoIndex(
        int protocol,
        String name,
        String description,
        List<PluginEntry> plugins
) {
    public static final int CURRENT_PROTOCOL = 1;
}
