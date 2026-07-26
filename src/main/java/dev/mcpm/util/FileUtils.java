package dev.mcpm.util;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * File I/O utilities: backup, atomic upgrade rename, format helpers.
 *
 * Windows file lock strategy
 * ──────────────────────────
 * On Windows, a running plugin's jar is held open by the JVM ClassLoader.
 * Attempting to delete or overwrite it produces "The process cannot access
 * the file because it is being used by another process."
 *
 * Solution: instead of overwrite, we:
 *   1. Rename the old jar to &lt;name&gt;.jar.old   (rename is allowed even when locked)
 *   2. Place the new jar as &lt;name&gt;.jar
 *   3. On next startup, clean up any *.jar.old files
 *
 * This keeps the upgrade atomic and safe on both Unix and Windows.
 */
public final class FileUtils {

    private FileUtils() {}

    // ── Backup ────────────────────────────────────────────────────────────────

    /**
     * Copy a file to the backup directory with a timestamp suffix.
     * Returns the backup file, or null if backup failed.
     */
    public static File backup(File source, File backupDir) {
        if (!source.exists()) return null;
        backupDir.mkdirs();
        String ts   = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        String base = source.getName().replace(".jar", "");
        File dest   = new File(backupDir, base + "-" + ts + ".jar");
        try {
            Files.copy(source.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return dest;
        } catch (IOException e) {
            return null;
        }
    }

    // ── Atomic upgrade ────────────────────────────────────────────────────────

    /**
     * Atomically replace {@code current} with {@code incoming} using
     * rename-based strategy that works on Windows (locked jar).
     *
     * Algorithm:
     *   1. If current exists → rename to current.jar.old  (always allowed even when locked)
     *   2. Rename incoming   → current
     *   3. Leave .old cleanup to {@link #cleanupOldJars(File)}
     *
     * @param current   The existing (possibly locked) jar to replace
     * @param incoming  The newly downloaded jar (temp name)
     * @throws IOException if the rename operations fail
     */
    public static void atomicReplace(File current, File incoming) throws IOException {
        if (current.exists()) {
            File oldMarker = new File(current.getParent(), current.getName() + ".old");
            // Remove stale .old from a previous run if present
            if (oldMarker.exists()) oldMarker.delete();
            // Rename current → .old (works even when locked on Windows)
            if (!current.renameTo(oldMarker)) {
                // If rename failed (e.g. cross-filesystem), try copy-delete
                Files.copy(current.toPath(), oldMarker.toPath(), StandardCopyOption.REPLACE_EXISTING);
                current.delete();
            }
        }
        // Move incoming → current
        Files.move(incoming.toPath(), current.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Delete all {@code *.jar.old} leftover files in a directory.
     * Call this during startup to clean up after a previous upgrade.
     */
    public static int cleanupOldJars(File directory) {
        if (!directory.isDirectory()) return 0;
        int count = 0;
        File[] olds = directory.listFiles((d, n) -> n.endsWith(".jar.old"));
        if (olds != null) {
            for (File f : olds) {
                if (f.delete()) {
                    count++;
                }
            }
        }
        return count;
    }

    // ── Format helpers ────────────────────────────────────────────────────────

    /** Human-readable byte count. */
    public static String formatSize(long bytes) {
        if (bytes < 0)           return "unknown size";
        if (bytes < 1_024)       return bytes + " B";
        if (bytes < 1_048_576)   return String.format("%.1f KB", bytes / 1_024.0);
        return String.format("%.1f MB", bytes / 1_048_576.0);
    }

    /** Human-readable download count. */
    public static String formatCount(long n) {
        if (n >= 1_000_000) return String.format("%.1fM", n / 1_000_000.0);
        if (n >= 1_000)     return String.format("%.1fK", n / 1_000.0);
        return String.valueOf(n);
    }
}

