package dev.mcpm.model;

import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.logging.Logger;

/**
 * Persistent record of the currently tracked server core jar.
 *
 * PURPOSE
 * ───────
 * Without this record, MCPM has no reliable way to know:
 *   - Which jar file is the actual server core being used
 *   - What Minecraft version it corresponds to
 *   - Which software (Paper / Folia / Purpur / etc.) is in use
 *   - When it was last updated by MCPM
 *
 * Without these facts, /mcpm core status is guesswork and /mcpm syu cannot
 * accurately compare the running build against the latest available one.
 *
 * STORAGE
 * ───────
 * Written to {@code <dataFolder>/core-record.yml} atomically.
 *
 * <pre>
 * version: 1
 * file: server.jar              # filename relative to server root
 * mc-version: "1.21.4"
 * software: paper               # paper / folia / purpur / leaf / leaves / spigot
 * build: "100"                  # build number if known, empty string if not
 * updated-at: 1712345678        # epoch seconds of last MCPM-managed update
 * </pre>
 */
public final class CoreRecord {

    private static final int SCHEMA_VERSION = 1;
    private static final String RECORD_FILE = "core-record.yml";
    private static final String TMP_SUFFIX  = ".tmp";

    // ── Fields ────────────────────────────────────────────────────────────────

    /** Filename of the core jar (relative to server root, e.g. "server.jar"). */
    private String fileName;

    /** Minecraft version string, e.g. "1.21.4" or "26.1". */
    private String mcVersion;

    /** Lowercase software name: paper, folia, purpur, leaf, leaves, spigot. */
    private String software;

    /** Build number string, or empty if not known. */
    private String build;

    /** Epoch seconds of the last MCPM-managed update. */
    private long updatedAt;

    // ── Constructors ──────────────────────────────────────────────────────────

    public CoreRecord() {}

    public CoreRecord(String fileName, String mcVersion, String software, String build) {
        this.fileName  = fileName;
        this.mcVersion = mcVersion;
        this.software  = software != null ? software.toLowerCase() : "";
        this.build     = build != null ? build : "";
        this.updatedAt = System.currentTimeMillis() / 1000L;
    }

    // ── Accessors ─────────────────────────────────────────────────────────────

    public String getFileName()  { return fileName;  }
    public String getMcVersion() { return mcVersion; }
    public String getSoftware()  { return software;  }
    public String getBuild()     { return build;     }
    public long   getUpdatedAt() { return updatedAt; }

    public void setFileName(String v)  { this.fileName  = v; }
    public void setMcVersion(String v) { this.mcVersion = v; }
    public void setSoftware(String v)  { this.software  = v != null ? v.toLowerCase() : ""; }
    public void setBuild(String v)     { this.build     = v != null ? v : ""; }
    public void setUpdatedAt(long v)   { this.updatedAt = v; }

    // ── Load / Save ───────────────────────────────────────────────────────────

    /**
     * Load the core record from {@code <dataFolder>/core-record.yml}.
     * Returns null if the file does not exist or cannot be parsed.
     */
    public static CoreRecord load(File dataFolder, Logger log) {
        File f = new File(dataFolder, RECORD_FILE);
        if (!f.exists()) return null;
        try {
            YamlConfiguration yml = YamlConfiguration.loadConfiguration(f);
            int ver = yml.getInt("version", 0);
            if (ver != SCHEMA_VERSION) {
                log.fine("[MCPM:CoreRecord] Schema version mismatch (" + ver + "), ignoring old record.");
                return null;
            }
            CoreRecord cr = new CoreRecord();
            cr.fileName  = yml.getString("file", "server.jar");
            cr.mcVersion = yml.getString("mc-version", "");
            cr.software  = yml.getString("software", "").toLowerCase();
            cr.build     = yml.getString("build", "");
            cr.updatedAt = yml.getLong("updated-at", 0);
            return cr;
        } catch (Exception e) {
            log.warning("[MCPM:CoreRecord] Failed to load core-record.yml: " + e.getMessage());
            return null;
        }
    }

    /**
     * Persist this record to disk atomically.
     * A .tmp file is written first, then renamed, to avoid partial writes.
     */
    public void save(File dataFolder, Logger log) {
        dataFolder.mkdirs();
        File outFile = new File(dataFolder, RECORD_FILE);
        File tmpFile = new File(dataFolder, RECORD_FILE + TMP_SUFFIX);

        YamlConfiguration yml = new YamlConfiguration();
        yml.set("version",    SCHEMA_VERSION);
        yml.set("file",       fileName  != null ? fileName  : "server.jar");
        yml.set("mc-version", mcVersion != null ? mcVersion : "");
        yml.set("software",   software  != null ? software  : "");
        yml.set("build",      build     != null ? build     : "");
        yml.set("updated-at", updatedAt);

        try {
            yml.save(tmpFile);
            try {
                Files.move(tmpFile.toPath(), outFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ex) {
                Files.move(tmpFile.toPath(), outFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            }
            log.fine("[MCPM:CoreRecord] Saved core record: " + software + " " + mcVersion
                    + (build.isBlank() ? "" : " build " + build));
        } catch (IOException e) {
            log.warning("[MCPM:CoreRecord] Failed to save core-record.yml: " + e.getMessage());
            tmpFile.delete();
        }
    }

    @Override
    public String toString() {
        return "CoreRecord{file=" + fileName + ", mc=" + mcVersion
                + ", software=" + software + ", build=" + build + "}";
    }
}
