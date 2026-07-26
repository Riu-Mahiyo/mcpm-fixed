package dev.mcpm.util;

import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.logging.Logger;

/**
 * Manages the user-facing {@code mcpm-backup/} directory.
 *
 * <h2>Why this exists separately from {@code jar-cache/}</h2>
 * <p>The mcpm-internal {@code dataFolder/jar-cache/} is a hidden
 * transient store used by {@code /mcpm rollback} — only the previous
 * version is kept, the user shouldn't poke at it. The
 * {@code mcpm-backup/} directory at the server root is different:
 * it's user-facing, history-preserving, and intended to be the place
 * the operator can {@code ls} when they want to know "what's about to
 * be replaced by my next upgrade?"</p>
 *
 * <h2>Layout</h2>
 * <pre>
 * &lt;server-root&gt;/
 *   mcpm-backup/
 *     core/
 *       20260715-095544-paper-1.20.4.jar     ← the OLD core, kept on every
 *                                              syu --core download
 *     plugins/
 *       vault/
 *         20260715-095544-vault-1.7.2.jar    ← the OLD plugin jar, kept on
 *         20260601-123012-vault-1.6.0.jar      every syu / upgrade
 *       essentialsx/
 *         20260715-095544-EssentialsX-2.20.0.jar
 *     incoming/
 *       paper-1.21.4.jar                     ← NEW artifacts dropped here
 *       vault-1.7.3.jar                        for manual placement
 * </pre>
 *
 * <p>The {@code incoming/} subdirectory is where new artifacts are
 * staged when the operator explicitly opts in to "don't replace the
 * core automatically" — e.g. {@code syu --core --latest} downloads
 * the new core to {@code mcpm-backup/core/incoming/} and the operator
 * does the {@code mv} themselves.</p>
 */
public final class BackupManager {

    /** Subdirectory at the server root holding all backups. */
    public static final String BACKUP_ROOT = "mcpm-backup";

    private final Plugin plugin;
    private final Logger log;
    private final Path root;
    private final Path coreDir;
    private final Path pluginsDir;
    private final Path incomingCoreDir;
    private final Path incomingPluginsDir;

    public BackupManager(Plugin plugin) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
        // Server root is the parent of the plugins/ dir where the mcpm
        // jar lives. Paper's getServer().getWorldContainer() also points
        // there in practice, but the parent of dataFolder is the
        // canonical, version-independent answer.
        Path serverRoot = plugin.getDataFolder().toPath().getParent();
        this.root = serverRoot.resolve(BACKUP_ROOT);
        this.coreDir = root.resolve("core");
        this.pluginsDir = root.resolve("plugins");
        this.incomingCoreDir = root.resolve("core").resolve("incoming");
        this.incomingPluginsDir = root.resolve("plugins").resolve("incoming");
    }

    /** Test seam: inject a custom root directory. */
    BackupManager(Plugin plugin, Path root) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
        this.root = root;
        this.coreDir = root.resolve("core");
        this.pluginsDir = root.resolve("plugins");
        this.incomingCoreDir = root.resolve("core").resolve("incoming");
        this.incomingPluginsDir = root.resolve("plugins").resolve("incoming");
    }

    public Path getRoot()               { return root; }
    public Path getCoreDir()            { return coreDir; }
    public Path getPluginsDir()         { return pluginsDir; }
    public Path getIncomingCoreDir()    { return incomingCoreDir; }
    public Path getIncomingPluginsDir() { return incomingPluginsDir; }

    /** What category a backup belongs to. */
    public enum Category { CORE, PLUGIN }

    /**
     * Move {@code source} into the user-facing backup directory and
     * return the destination path.
     *
     * <p>For {@link Category#PLUGIN}, the plugin id is required so the
     * backup nests under {@code mcpm-backup/plugins/<pluginId>/}.
     * For {@link Category#CORE}, {@code pluginId} is ignored.</p>
     *
     * <p>The destination filename is prefixed with a timestamp so
     * repeated backups of the same plugin don't collide. If a file
     * with the same timestamp+name already exists, a counter suffix is
     * added (defensive — same-second backups are very rare).</p>
     *
     * @return destination path on success, null on I/O failure (the
     *         source file is left in place so the caller can decide
     *         whether to abort or proceed)
     */
    public Path backup(File source, Category category, String pluginId) {
        if (source == null || !source.exists()) return null;
        try {
            Path categoryDir = switch (category) {
                case CORE   -> coreDir;
                case PLUGIN -> pluginId == null
                        ? incomingPluginsDir
                        : pluginsDir.resolve(safeName(pluginId));
            };
            Files.createDirectories(categoryDir);

            String ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            String fname = ts + "-" + source.getName();
            Path dest = categoryDir.resolve(fname);
            int suffix = 1;
            while (Files.exists(dest)) {
                dest = categoryDir.resolve(ts + "-" + suffix + "-" + source.getName());
                suffix++;
            }
            // REPLACE_EXISTING over ATOMIC_MOVE: we just generated a
            // unique name, so we don't need atomic semantics, and
            // ATOMIC_MOVE is rejected on some filesystems (e.g. when
            // crossing mount points in a containerised server).
            Files.move(source.toPath(), dest, StandardCopyOption.REPLACE_EXISTING);
            log.fine("[MCPM:Backup] " + source + " → " + dest);
            return dest;
        } catch (IOException e) {
            log.warning("[MCPM:Backup] Failed to backup " + source + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * Stage a downloaded artifact in the {@code incoming/} subdirectory
     * without touching anything else. Used by {@code syu --core} to
     * drop the new jar without replacing the running one — the
     * operator does the swap manually.
     */
    public Path stageIncoming(File source, Category category) {
        if (source == null || !source.exists()) return null;
        try {
            Path dir = category == Category.CORE ? incomingCoreDir : incomingPluginsDir;
            Files.createDirectories(dir);
            Path dest = dir.resolve(source.getName());
            Files.copy(source.toPath(), dest, StandardCopyOption.REPLACE_EXISTING);
            log.fine("[MCPM:Backup] Staged " + source + " → " + dest);
            return dest;
        } catch (IOException e) {
            log.warning("[MCPM:Backup] Failed to stage " + source + ": " + e.getMessage());
            return null;
        }
    }

    /** Build a path inside {@code mcpm-backup/incoming/} without
     *  copying yet — caller writes the file themselves. */
    public Path reserveIncomingPath(String filename, Category category) {
        Path dir = category == Category.CORE ? incomingCoreDir : incomingPluginsDir;
        try { Files.createDirectories(dir); } catch (IOException ignored) { }
        return dir.resolve(filename);
    }

    /**
     * List all backups for a given plugin id (core if {@code pluginId}
     * is null). Returns newest-first by filename. Does not recurse.
     */
    public java.util.List<Path> listBackups(Category category, String pluginId) {
        Path dir = switch (category) {
            case CORE   -> coreDir;
            case PLUGIN -> pluginId == null
                    ? pluginsDir
                    : pluginsDir.resolve(safeName(pluginId));
        };
        if (!Files.isDirectory(dir)) return java.util.List.of();
        try (var stream = Files.list(dir)) {
            return stream
                    .filter(p -> !Files.isDirectory(p))
                    .filter(p -> !p.getFileName().toString().equals("incoming"))
                    .sorted((a, b) -> b.getFileName().toString().compareTo(a.getFileName().toString()))
                    .toList();
        } catch (IOException e) {
            log.warning("[MCPM:Backup] listBackups failed for " + dir + ": " + e.getMessage());
            return java.util.List.of();
        }
    }

    /** Sanitize a plugin id for use as a directory name. */
    private static String safeName(String raw) {
        if (raw == null || raw.isBlank()) return "_unknown";
        // Allow alnum, dash, underscore, dot. Everything else → underscore.
        return raw.replaceAll("[^A-Za-z0-9._-]", "_");
    }
}
