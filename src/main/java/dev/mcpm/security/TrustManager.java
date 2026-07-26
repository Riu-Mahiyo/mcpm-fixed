package dev.mcpm.security;

import dev.mcpm.source.PluginRepository;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Enforces the security policy for MCPM:
 *
 *   1. Trusted repository whitelist
 *      When security.require-trusted-repos = true, only repos listed in
 *      security.trusted-repos are allowed to install plugins.
 *
 *   2. Checksum verification policy
 *      When security.verify-checksums = true (default), AbstractRepository
 *      verifies the SHA-256 after every download.
 *      This class exposes whether verification is currently enforced.
 *
 *   3. Platform enforcement
 *      Whether incompatible plugins (e.g., Folia-only on Paper) are blocked.
 */
public class TrustManager {

    private final Logger log;
    private final boolean requireTrustedRepos;
    private final boolean verifyChecksums;
    private final boolean enforcePlatform;
    private final Set<String> trustedRepoIds;

    public TrustManager(FileConfiguration config, Logger log) {
        this.log                 = log;
        this.requireTrustedRepos = config.getBoolean("security.require-trusted-repos", false);
        this.verifyChecksums     = config.getBoolean("security.verify-checksums", true);
        this.enforcePlatform     = config.getBoolean("compatibility.enforce-platform", true);

        List<String> trustedList = config.getStringList("security.trusted-repos");
        this.trustedRepoIds = new HashSet<>(trustedList);

        if (requireTrustedRepos) {
            log.info("[MCPM] Trusted-repo enforcement ON. Trusted: " + trustedRepoIds);
        }
        if (verifyChecksums) {
            log.info("[MCPM] Checksum verification enabled.");
        }
    }

    /**
     * Check whether a repository is allowed to install plugins.
     * Always returns true when require-trusted-repos is false.
     *
     * @throws SecurityException if the repo is not trusted
     */
    public void assertTrusted(PluginRepository repo) throws SecurityException {
        if (!requireTrustedRepos) return;
        if (repo.isTrusted() || trustedRepoIds.contains(repo.getId())) return;
        throw new SecurityException(
                "Repository §e" + repo.getId() + "§c is not in the trusted repos list.\n" +
                "§7Add it to security.trusted-repos in config.yml, " +
                "or set security.require-trusted-repos: false.");
    }

    /**
     * Returns true if checksums must be verified after download.
     */
    public boolean isChecksumRequired() { return verifyChecksums; }

    /**
     * Returns true if incompatible plugins should be blocked.
     */
    public boolean isPlatformEnforced() { return enforcePlatform; }

    /**
     * Mark a repo as trusted at runtime (e.g., after /mcpm repo trust <id>).
     */
    public void trustRepo(String repoId) {
        trustedRepoIds.add(repoId);
        log.info("[MCPM] Repo '" + repoId + "' added to trusted set.");
    }

    public void untrustRepo(String repoId) {
        trustedRepoIds.remove(repoId);
        log.info("[MCPM] Repo '" + repoId + "' removed from trusted set.");
    }

    public Set<String> getTrustedRepoIds() { return Set.copyOf(trustedRepoIds); }
    public boolean isRequiringTrustedRepos() { return requireTrustedRepos; }
}
