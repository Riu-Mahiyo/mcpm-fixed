package dev.mcpm.model;

/**
 * The server platform a plugin is compiled/designed for.
 * Sourced from plugin metadata or repository tags.
 */
public enum PluginPlatform {
    /** Specifically requires Folia's region-based threading API. */
    FOLIA,
    /** Designed for Paper (may use Paper-specific API). */
    PAPER,
    /** Designed for Spigot (works on Spigot + Paper). */
    SPIGOT,
    /** Pure Bukkit API only. */
    BUKKIT,
    /** Platform-agnostic (no server-specific API used). */
    ANY;

    public static PluginPlatform fromString(String s) {
        if (s == null) return ANY;
        return switch (s.toLowerCase()) {
            case "folia"  -> FOLIA;
            case "paper"  -> PAPER;
            case "spigot" -> SPIGOT;
            case "bukkit" -> BUKKIT;
            default       -> ANY;
        };
    }
}
