package dev.mcpm.model;

import java.util.Set;

/**
 * Server platform / implementation types.
 * Used to enforce compatibility between plugins and the running server.
 *
 * Hierarchy (what each platform can run):
 *
 *   FOLIA   – only Folia-specific or platform-agnostic plugins
 *   PAPER   – Paper, Spigot, Bukkit plugins + platform-agnostic
 *   SPIGOT  – Spigot + Bukkit plugins
 *   BUKKIT  – only pure Bukkit plugins
 */
public enum ServerPlatform {
    FOLIA,
    PAPER,
    PURPUR,
    LEAF,
    LEAVES,
    SPIGOT,
    BUKKIT,
    /**
     * Youer — Paper fork that supports Bukkit/Spigot plugins AND
     * Forge mods side-by-side via the /mods directory. We treat
     * Youer as Paper-compatible for plugin purposes and additionally
     * expose the /mods dir for export.
     */
    YOUER,
    /**
     * Magma — another Paper/Forge hybrid (older). Same dual-jar
     * treatment as Youer.
     */
    MAGMA,
    UNKNOWN;

    /**
     * The set of {@link PluginPlatform}s that are compatible with this server.
     */
    public Set<PluginPlatform> compatiblePluginPlatforms() {
        return switch (this) {
            case FOLIA  -> Set.of(PluginPlatform.FOLIA, PluginPlatform.ANY);
            case PAPER, PURPUR, LEAF, LEAVES, YOUER, MAGMA ->
                           Set.of(PluginPlatform.PAPER, PluginPlatform.SPIGOT,
                                  PluginPlatform.BUKKIT, PluginPlatform.ANY);
            case SPIGOT -> Set.of(PluginPlatform.SPIGOT, PluginPlatform.BUKKIT, PluginPlatform.ANY);
            case BUKKIT -> Set.of(PluginPlatform.BUKKIT, PluginPlatform.ANY);
            case UNKNOWN-> Set.of(PluginPlatform.values()); // permissive for unknowns
        };
    }

    /**
     * @return true for platforms that natively load Forge/Spigot
     *         hybrid mods from a {@code /mods} directory (Youer, Magma,
     *         Mohist, Arclight, CatServer). For these we expose the
     *         mod list as well as the plugin list.
     */
    public boolean supportsMods() {
        return this == YOUER || this == MAGMA;
    }

    public static ServerPlatform detect(String serverName, String serverVersion) {
        String n = (serverName + serverVersion).toLowerCase();
        if (n.contains("folia"))   return FOLIA;
        if (n.contains("leaves"))  return LEAVES;
        if (n.contains("leaf"))    return LEAF;
        if (n.contains("purpur"))  return PURPUR;
        if (n.contains("youer"))   return YOUER;
        if (n.contains("magma"))   return MAGMA;
        if (n.contains("mohist"))  return MAGMA;       // Mohist forks from Magma
        if (n.contains("arclight"))return MAGMA;
        // Check Paper class before name (some forks report "Paper" in version string)
        try {
            Class.forName("io.papermc.paper.configuration.Configuration");
            return PAPER;
        } catch (ClassNotFoundException ignored) {}
        if (n.contains("paper"))   return PAPER;
        if (n.contains("spigot"))  return SPIGOT;
        if (n.contains("craftbukkit")) return BUKKIT;
        return UNKNOWN;
    }
}
