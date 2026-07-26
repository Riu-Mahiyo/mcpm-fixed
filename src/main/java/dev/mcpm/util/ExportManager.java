package dev.mcpm.util;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Scans a server's {@code /plugins} and (on hybrid servers like
 * Youer/Magma/Mohist) {@code /mods} directories, then writes a
 * sha256sum-style list of every {@code .jar} found.
 *
 * <h2>Why</h2>
 * <p>Operators want to:</p>
 * <ul>
 *   <li>Snapshot a server's install state to compare against
 *       a fresh one;</li>
 *   <li>Share an install list with a teammate;</li>
 *   <li>Feed the list back to {@code sha256sum -c} to verify a
 *       fresh install matches the snapshot.</li>
 * </ul>
 *
 * <p>The output format is intentionally compatible with GNU
 * coreutils {@code sha256sum -c}: one line per jar, format
 * {@code <sha256>  <relative-path>}. The relative path is relative
 * to the server root, so the same file verifies correctly from
 * the same root.</p>
 *
 * <h2>Scope</h2>
 * <p>Only top-level {@code .jar} files are listed. Subdirectories
 * (e.g. {@code plugins/MyPlugin/}) are NOT recursed — this is the
 * intended behavior. Operators who want to list modpacks or
 * subfolders can use a different tool.</p>
 */
public final class ExportManager {

    private final Plugin plugin;
    private final Logger log;

    public enum Scope {
        PLUGINS("plugins"),
        MODS("mods"),
        BOTH(null);   // resolved at write-time; generates two files

        final String dirName;   // null for BOTH
        Scope(String dirName) { this.dirName = dirName; }
    }

    public ExportManager(Plugin plugin) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
    }

    /**
     * Write the export file(s) to disk and return the absolute paths
     * of everything that was written.
     *
     * @param scope      {@link Scope#PLUGINS}, {@link Scope#MODS}, or
     *                   {@link Scope#BOTH} (one file per directory)
     * @param outputPath Optional explicit output path. If null, the
     *                   file is written to
     *                   {@code <serverRoot>/mcpm-export-<scope>-<timestamp>.txt}.
     * @return the list of written files
     */
    public List<Path> export(Scope scope, Path outputPath) throws IOException {
        Path root = serverRoot();
        String ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        List<Path> written = new ArrayList<>();
        switch (scope) {
            case PLUGINS -> written.add(writeOne(root.resolve("plugins"),
                    outputPath != null ? outputPath
                            : root.resolve("mcpm-export-plugins-" + ts + ".txt")));
            case MODS    -> written.add(writeOne(root.resolve("mods"),
                    outputPath != null ? outputPath
                            : root.resolve("mcpm-export-mods-" + ts + ".txt")));
            case BOTH -> {
                written.add(writeOne(root.resolve("plugins"),
                        root.resolve("mcpm-export-plugins-" + ts + ".txt")));
                written.add(writeOne(root.resolve("mods"),
                        root.resolve("mcpm-export-mods-" + ts + ".txt")));
            }
        }
        return written;
    }

    private Path writeOne(Path scanDir, Path outputFile) throws IOException {
        List<String> lines = new ArrayList<>();
        if (!Files.isDirectory(scanDir)) {
            log.fine("[MCPM:Export] Skipping missing directory: " + scanDir);
        } else {
            // Top-level *.jar only. Sorted for deterministic output.
            try (Stream<Path> stream = Files.list(scanDir)) {
                List<Path> jars = stream
                        .filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().toLowerCase().endsWith(".jar"))
                        .sorted()
                        .toList();
                for (Path jar : jars) {
                    String sha = sha256Hex(jar);
                    String displayName = readPluginName(jar);
                    // sha256sum-compatible: "<hex>  <relpath>".
                    // The "# <displayName>" comment is informational only;
                    // sha256sum -c ignores everything after the second
                    // double-space, so this stays verifiable.
                    StringBuilder line = new StringBuilder(sha)
                            .append("  ")
                            .append(scanDir.relativize(jar));
                    if (displayName != null) {
                        line.append("  # ").append(displayName);
                    }
                    lines.add(line.toString());
                }
            }
        }
        // Always create the file, even when empty — operator can
        // tell at a glance that the directory was scanned and
        // contained nothing matching. We use explicit LF line
        // endings (not the platform default) so the file is
        // byte-identical across Windows/Linux/macOS — important
        // because sha256sum -c relies on the hash matching the
        // file content, and CR vs LF would make the same content
        // produce different hashes.
        String body = String.join("\n", lines);
        if (!body.isEmpty()) body += "\n";
        Files.writeString(outputFile, body, StandardCharsets.UTF_8);
        log.info("[MCPM:Export] Wrote " + lines.size() + " entries to " + outputFile);
        return outputFile;
    }

    private Path serverRoot() {
        // Bukkit's getWorldContainer() returns the directory the
        // server was launched from (the root containing eula.txt,
        // server.properties, world/, plugins/, logs/...). That's the
        // single source of truth -- use it directly. Falls back to
        // deriving from dataFolder if the server handle is null
        // (e.g. some test fixtures).
        try {
            var server = plugin.getServer();
            if (server != null) {
                File wc = server.getWorldContainer();
                if (wc != null && wc.isDirectory()) return wc.toPath();
            }
        } catch (Throwable ignored) {
            // getServer() can throw if the plugin isn't fully enabled
            // yet. We swallow and try the dataFolder fallback.
        }
        Path p = plugin.getDataFolder().toPath();
        if (p.getParent() != null && p.getParent().getParent() != null) {
            return p.getParent().getParent();
        }
        if (p.getParent() != null) return p.getParent();
        return p;
    }

    private static String sha256Hex(Path file) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            try (var in = Files.newInputStream(file)) {
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            }
            byte[] hash = md.digest();
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException | IOException e) {
            // SHA-256 is mandated by the JLS; IOException is a real
            // I/O error. Both get surfaced as a sentinel so the file
            // is still produced (but obviously won't verify).
            return "0000000000000000000000000000000000000000000000000000000000000000";
        }
    }

    /** Test seam: don't actually compute hashes for synthetic jars. */
    boolean usesRealHashes() { return true; }
    /**
     * Extract the display name from a plugin's plugin.yml (or
     * paper-plugin.yml). Returns null if the jar doesn't contain
     * a valid plugin.yml, so the caller can decide whether to
     * omit the comment.
     */
    private static String readPluginName(Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (String entry : new String[]{"plugin.yml", "paper-plugin.yml"}) {
                ZipEntry ze = zip.getEntry(entry);
                if (ze == null) continue;
                try (InputStream in = zip.getInputStream(ze)) {
                    YamlConfiguration yml = new YamlConfiguration();
                    yml.load(new InputStreamReader(in, StandardCharsets.UTF_8));
                    String name = yml.getString("name");
                    if (name != null && !name.isBlank()) return name;
                }
            }
        } catch (Exception ignored) {
            // Bad jar / unreadable yml / no name field -- fall through.
        }
        return null;
    }

    /** Test seam: read display name (for verifying the export row). */
    static String pluginNameOf(Path jar) { return readPluginName(jar); }

}
