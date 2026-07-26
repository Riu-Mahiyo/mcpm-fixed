package dev.mcpm.model;

/**
 * A dependency declaration on another plugin.
 */
public record Dependency(
        /** Plugin ID in the source repository. */
        String pluginId,
        /** Minimum required version, or null for any. */
        String minVersion,
        /** Whether this dependency is required (true) or optional (false). */
        boolean required
) {
    /** Parse a simple "pluginId" or "pluginId@1.2.3" string. */
    public static Dependency parse(String raw) {
        if (raw.contains("@")) {
            String[] parts = raw.split("@", 2);
            return new Dependency(parts[0].trim(), parts[1].trim(), true);
        }
        return new Dependency(raw.trim(), null, true);
    }

    @Override
    public String toString() {
        return pluginId + (minVersion != null ? "@" + minVersion : "") + (required ? "" : " (optional)");
    }
}
