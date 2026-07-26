package dev.mcpm.source;

import dev.mcpm.model.PluginVersion;
import dev.mcpm.util.ChecksumUtil;
import dev.mcpm.util.HttpClient;

import java.io.File;
import java.util.logging.Logger;

/**
 * Base class providing shared download, checksum verification,
 * and HTTP client configuration for all repository implementations.
 */
public abstract class AbstractRepository implements PluginRepository {

    protected final Logger log;
    protected final HttpClient http;
    protected final boolean trusted;

    protected AbstractRepository(Logger log, HttpClient http, boolean trusted) {
        this.log     = log;
        this.http    = http;
        this.trusted = trusted;
    }

    @Override
    public boolean isTrusted() { return trusted; }

    /**
     * Shared download + optional checksum verification.
     * Subclasses call this from their {@code download()} implementation.
     */
    @Override
    public File download(PluginVersion version, File dest) throws Exception {
        String url = version.getDownloadUrl();
        if (url == null || url.isBlank()) {
            throw new UnsupportedOperationException(
                    "No download URL for " + version.getPluginId() + "@" + version.getVersion());
        }

        log.info("[MCPM] Downloading " + version + " from " + url);
        http.downloadToFile(url, dest);

        // Verify checksum if provided
        String expected = version.getChecksum();
        if (expected != null && !expected.isBlank()) {
            if (expected.startsWith("sha1:")) {
                // Modrinth provides sha1 hashes — verify with SHA-1
                String exp    = expected.substring(5);
                String actual = ChecksumUtil.sha1Hex(dest);
                if (!exp.equalsIgnoreCase(actual)) {
                    dest.delete();
                    throw new SecurityException(
                            "SHA-1 mismatch for " + version + "!\n" +
                            "  expected: " + exp + "\n" +
                            "  actual:   " + actual);
                }
            } else {
                // Default: SHA-256 (strip optional "sha256:" prefix)
                String exp    = expected.startsWith("sha256:") ? expected.substring(7) : expected;
                String actual = ChecksumUtil.sha256Hex(dest);
                if (!exp.equalsIgnoreCase(actual)) {
                    dest.delete();
                    throw new SecurityException(
                            "SHA-256 mismatch for " + version + "!\n" +
                            "  expected: " + exp + "\n" +
                            "  actual:   " + actual);
                }
            }
            log.info("[MCPM] Checksum verified ✔ " + version);
        } else {
            log.warning("[MCPM] No checksum available for " + version + " – skipping verification.");
        }

        return dest;
    }

    @Override
    public boolean isAvailable() {
        try {
            http.get(pingUrl());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** URL to hit for availability check. Subclasses override this. */
    protected abstract String pingUrl();
}
