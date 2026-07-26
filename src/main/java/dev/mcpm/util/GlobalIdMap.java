package dev.mcpm.util;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.util.*;
import java.util.logging.Logger;

/**
 * Global plugin ID mapping table.
 *
 * PURPOSE
 * ───────
 * Plugin IDs derived from plugin.yml names are not stable across the ecosystem.
 * The same plugin can be distributed under multiple names:
 *   - "Essentials" (legacy) and "EssentialsX" (modern fork) are the same family.
 *   - A repository returns "essentialsx", the local jar says "essentials".
 *   - Without unification, install-record lookups, update checks, and dependency
 *     resolution all silently fail for these plugins.
 *
 * SOLUTION
 * ────────
 * A bi-directional alias table maps every known variant to a single canonical ID.
 *
 *   canonical: essentialsx
 *   aliases:   [essentials, essentialsxlegacy, ess, essx, ex]
 *
 * All code should call {@link #canonical(String)} before storing or comparing IDs.
 * The canonical form is always lowercase.
 *
 * CONFIGURATION
 * ─────────────
 * Built-in mappings cover the most common Minecraft plugin families.
 * Server admins can extend them in config.yml:
 *
 *   global-id-mappings:
 *     myplugin:                    # canonical ID
 *       aliases: [mypluginlegacy, mypluginfork]
 *
 * This class is initialised once at startup and treated as immutable thereafter.
 */
public final class GlobalIdMap {

    // ── Built-in canonical → aliases ──────────────────────────────────────────

    /**
     * Built-in alias groups.  Key = canonical id (lowercase).
     * Values = all known alternate spellings (lowercase).
     */
    private static final Map<String, List<String>> BUILTIN;
    static {
        Map<String, List<String>> m = new LinkedHashMap<>();
        // EssentialsX family
        m.put("essentialsx",        List.of("essentials", "essentialsxlegacy", "ess", "essx", "ex"));
        // WorldEdit / FastAsyncWorldEdit
        m.put("worldedit",          List.of("we", "fastasyncworldedit", "fawe", "asyncworldedit"));
        m.put("worldguard",         List.of("wg"));
        // Vault
        m.put("vault",              List.of("v", "va"));
        // LuckPerms
        m.put("luckperms",          List.of("lp", "luck", "perms", "luckpermsvelocity"));
        // ProtocolLib
        m.put("protocollib",        List.of("plib", "pl", "proto"));
        // Citizens / NPCs
        m.put("citizens",           List.of("npc", "cit", "citizens2"));
        // Multiverse
        m.put("multiverse-core",    List.of("mv", "mvc", "multiversecore"));
        m.put("multiverse-portals", List.of("mvp", "multiverseportals"));
        m.put("multiverse-inventories", List.of("mvi", "multiverseinventories"));
        // ViaVersion family
        m.put("viaversion",         List.of("vp", "via"));
        m.put("viabackwards",       List.of("vb", "viab"));
        m.put("viaforge",           List.of("vf"));
        // HolographicDisplays / DecentHolograms
        m.put("holographicdisplays", List.of("holo", "hd", "holodisplays"));
        m.put("decentholograms",    List.of("dh"));
        // Skript
        m.put("skript",             List.of("sk", "skript2"));
        // AuthMe
        m.put("authme",             List.of("auth", "authme-reloaded", "authme_reloaded"));
        // CMI
        m.put("cmi",                List.of("cmilib"));
        // GriefPrevention
        m.put("griefprevention",    List.of("gp"));
        // PlaceholderAPI
        m.put("placeholderapi",     List.of("papi", "placeholder"));
        // Residence
        m.put("residence",          List.of("res"));
        // ShopGUI+
        m.put("shopguiplus",        List.of("shop", "shopgui"));
        // CrazyCrates
        m.put("crazycrates",        List.of("cr", "crates"));
        // Leaves / Leaf (server cores, sometimes treated as plugin dependency markers)
        m.put("leaves",             List.of("leavesmc"));
        BUILTIN = Collections.unmodifiableMap(m);
    }

    // ── Instance state ────────────────────────────────────────────────────────

    /** alias (any case) → canonical id (lowercase) */
    private final Map<String, String> aliasToCanonical = new HashMap<>();

    /** canonical id → sorted alias list (for display / pluginlist.yml) */
    private final Map<String, List<String>> canonicalToAliases = new LinkedHashMap<>();

    private final Logger log;

    // ── Constructor ───────────────────────────────────────────────────────────

    /**
     * @param config      Bukkit config (may be null — built-ins still loaded).
     * @param log         Plugin logger.
     */
    public GlobalIdMap(org.bukkit.configuration.Configuration config, Logger log) {
        this.log = log;

        // Load built-ins first
        for (Map.Entry<String, List<String>> e : BUILTIN.entrySet()) {
            register(e.getKey(), e.getValue());
        }

        // Load user-defined overrides from config.yml
        if (config != null) {
            ConfigurationSection section = config.getConfigurationSection("global-id-mappings");
            if (section != null) {
                for (String canonical : section.getKeys(false)) {
                    List<String> aliases = section.getStringList(canonical + ".aliases");
                    if (!aliases.isEmpty()) {
                        register(canonical.toLowerCase(), aliases);
                        log.fine("[MCPM:GlobalIdMap] Loaded user mapping: " + canonical
                                + " → " + aliases);
                    }
                }
            }
        }

        log.fine("[MCPM:GlobalIdMap] Loaded " + canonicalToAliases.size()
                + " canonical IDs covering " + aliasToCanonical.size() + " aliases.");
    }

    // ── Public API ────────────────────────────────────────────────────────────

    /**
     * Resolve any plugin ID (raw from plugin.yml, filename, or repository) to its
     * canonical form.  Returns the input (lowercased) unchanged if no mapping exists.
     *
     * <pre>
     *   canonical("Essentials")    → "essentialsx"
     *   canonical("EssentialsX")   → "essentialsx"
     *   canonical("vault")         → "vault"
     *   canonical("MyUnknownPl")   → "myunknownpl"
     * </pre>
     */
    public String canonical(String rawId) {
        if (rawId == null || rawId.isBlank()) return rawId;
        String lower = rawId.trim().toLowerCase();
        return aliasToCanonical.getOrDefault(lower, lower);
    }

    /**
     * Returns true if two IDs refer to the same canonical plugin.
     *
     * <pre>
     *   matches("essentials", "essentialsx")  → true
     *   matches("vault", "vault")             → true
     *   matches("vault", "worldedit")         → false
     * </pre>
     */
    public boolean matches(String a, String b) {
        return canonical(a).equals(canonical(b));
    }

    /**
     * Returns all known alias strings for the given ID (after canonical resolution),
     * or an empty list if the ID has no registered aliases.
     */
    public List<String> aliasesFor(String rawId) {
        return canonicalToAliases.getOrDefault(canonical(rawId), List.of());
    }

    /**
     * Returns the full alias-to-canonical map (unmodifiable).
     * Useful for the DuplicateDetector family-duplicate check.
     */
    public Map<String, String> getAliasToCanonical() {
        return Collections.unmodifiableMap(aliasToCanonical);
    }

    // ── Registration ──────────────────────────────────────────────────────────

    private void register(String canonicalRaw, List<String> aliases) {
        String canonical = canonicalRaw.trim().toLowerCase();

        // The canonical form maps to itself
        aliasToCanonical.put(canonical, canonical);

        List<String> allAliases = new ArrayList<>();
        for (String a : aliases) {
            String al = a.trim().toLowerCase();
            if (al.isEmpty() || al.equals(canonical)) continue;
            String prev = aliasToCanonical.put(al, canonical);
            if (prev != null && !prev.equals(canonical)) {
                log.warning("[MCPM:GlobalIdMap] Alias conflict: '" + al
                        + "' was mapped to '" + prev + "', overriding with '" + canonical + "'");
            }
            allAliases.add(al);
        }

        // Merge with any previously registered aliases for this canonical id
        List<String> existing = canonicalToAliases.getOrDefault(canonical, new ArrayList<>());
        for (String a : allAliases) {
            if (!existing.contains(a)) existing.add(a);
        }
        Collections.sort(existing);
        canonicalToAliases.put(canonical, Collections.unmodifiableList(existing));
    }
}
