package dev.mcpm.model;

/**
 * The type of a package found in the plugins/ directory.
 *
 * Determined during startup scan by inspecting jar contents:
 *   - PLUGIN:       has a valid plugin.yml (or paper-plugin.yml) with name field
 *   - LIBRARY:      has no plugin.yml but matches known library names, or has
 *                   MANIFEST.MF with Bundle-SymbolicName / Implementation-Title
 *   - DATAPACK:     contains pack.mcmeta with type=data
 *   - RESOURCEPACK: contains pack.mcmeta with type=resources (or ambiguous)
 *   - UNKNOWN:      could not determine type (no plugin.yml, not a known library,
 *                   no pack.mcmeta — just a jar sitting there)
 */
public enum PackageType {

    /** Standard Bukkit/Paper/Spigot plugin with plugin.yml. */
    PLUGIN,

    /**
     * Shared library jar (Vault, ProtocolLib, etc.).
     * No plugin.yml, but provides APIs consumed by other plugins.
     */
    LIBRARY,

    /** Minecraft datapack bundled as a jar (contains pack.mcmeta, data/). */
    DATAPACK,

    /** Resource pack bundled as a jar (contains pack.mcmeta, assets/). */
    RESOURCEPACK,

    /** Type could not be determined. Treat with caution. */
    UNKNOWN;

    /** Human-readable label for in-game display. */
    public String label() {
        return switch (this) {
            case PLUGIN      -> "plugin";
            case LIBRARY     -> "library";
            case DATAPACK    -> "datapack";
            case RESOURCEPACK-> "resourcepack";
            case UNKNOWN     -> "unknown";
        };
    }

    /** Chat colour tag for display. */
    public String colorTag() {
        return switch (this) {
            case PLUGIN      -> "§a";
            case LIBRARY     -> "§b";
            case DATAPACK    -> "§d";
            case RESOURCEPACK-> "§5";
            case UNKNOWN     -> "§8";
        };
    }
}
