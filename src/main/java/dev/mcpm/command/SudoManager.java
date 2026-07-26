package dev.mcpm.command;

import org.bukkit.command.CommandSender;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Password-protected "sudo" elevation for non-OP players.
 *
 * <h2>Why this exists</h2>
 * <p>Some servers deliberately avoid handing out the OP status to admins
 * — e.g. to keep audit logs honest. MCPM defaults to OP-only, but those
 * admins still need a way to install/remove plugins without going through
 * console. {@code /mcpm sudo <password> <subcommand> [args...]} lets them
 * authenticate with a shared password and run the command as if they were OP.</p>
 *
 * <h2>Two elevation modes</h2>
 * <ul>
 *   <li><b>One-shot</b> — {@code /mcpm sudo <pw> install vault 1.7.3}
 *       authenticates, runs the command, drops the session immediately.</li>
 *   <li><b>Session</b> — {@code /mcpm sudo <pw> --login} authenticates
 *       and grants a time-boxed elevated session ({@code session-minutes}
 *       from config). All MCPM commands in that window skip the OP check.</li>
 * </ul>
 *
 * <h2>Password storage</h2>
 * <p>Passwords are stored as PBKDF2-with-SHA-256 hashes with a per-install
 * salt. The hash and salt are kept in {@code config.yml} — the plaintext
 * password is never persisted. PBKDF2 is used instead of bcrypt so we have
 * zero external dependencies (the JDK ships the algorithm).</p>
 */
public final class SudoManager {

    /** PBKDF2 parameters baked into the hash so they can be reloaded later. */
    public static final String HASH_ALGO = "PBKDF2WithHmacSHA256";
    public static final int    HASH_BITS = 256;          // 256-bit derived key
    public static final int    DEFAULT_ITERATIONS = 100_000;

    /**
     * Hash format on disk: {@code iterations$salt$hash} (base64). 3 parts,
     * no prefix — a legacy 4-part {@code pbkdf2$<i>$<s>$<k>} format is
     * still accepted on the verify path for forward-compat with hashes
     * written by older builds.
     */

    private final Logger log;
    /**
     * Live read/write handle to the persisted sudo config. Going through
     * a handle (not a snapshot Map) means {@code /mcpm reload} re-reads
     * the disk and stale hashes are not held in memory. The
     * {@link SudoConfig} interface is the test seam; production code
     * never calls any {@code ...ForTest} method on this class.
     */
    private final SudoConfig config;
    private final Map<UUID, Long> sessions = new HashMap<>(); // sender UUID → expiry epoch ms
    private final SecureRandom rng = new SecureRandom();

    public SudoManager(Logger log, SudoConfig config) {
        this.log = log;
        this.config = config == null ? SudoConfig.empty() : config;
    }

    /**
     * Read/write handle to the persisted sudo config. Production binding
     * reads/writes {@code config.yml}; tests use an in-memory map.
     * Splitting this interface out of {@code McpmPlugin} keeps SudoManager
     * from pulling in the Bukkit FileConfiguration type and lets tests
     * plant hashes without reflection.
     */
    public interface SudoConfig {
        /** @return the current password hash, or null/blank if none. */
        String getPasswordHash();
        /** Persist a new password hash (or null/blank to clear). */
        void setPasswordHash(String hash);
        /** @return session length in minutes (must be positive). */
        int getSessionMinutes();

        /** An always-empty config (sudo effectively disabled). */
        static SudoConfig empty() {
            return new Empty();
        }

        /** A simple in-memory implementation for tests. */
        static SudoConfig inMemory() {
            return new InMemory();
        }
    }

    /** Static, immutable empty config. */
    static final class Empty implements SudoConfig {
        @Override public String getPasswordHash() { return null; }
        @Override public void setPasswordHash(String hash) { /* no-op */ }
        @Override public int getSessionMinutes() { return 5; }
    }

    /** Static in-memory implementation, safe to share across threads. */
    static final class InMemory implements SudoConfig {
        private volatile String hash = null;
        private volatile int minutes = 5;
        @Override public String getPasswordHash() { return hash; }
        @Override public void setPasswordHash(String h) { this.hash = h; }
        @Override public int getSessionMinutes() { return minutes; }
        public void setSessionMinutes(int m) { this.minutes = m; }
    }

    // ── Password management ────────────────────────────────────────────────

    /**
     * Whether a password has been set. Without a password set, sudo is
     * effectively disabled.
     */
    public boolean isEnabled() {
        return readStoredHash() != null;
    }

    /**
     * Hash a plaintext password and return a serialised hash that can be
     * dropped into {@code config.yml}. Uses a fresh random salt.
     */
    public String hash(String plaintext) {
        return hash(plaintext, DEFAULT_ITERATIONS, newSalt());
    }

    /**
     * Hash with explicit salt — used by tests for determinism.
     */
    String hash(String plaintext, int iterations, byte[] salt) {
        if (plaintext == null) throw new IllegalArgumentException("password is null");
        try {
            PBEKeySpec spec = new PBEKeySpec(
                    plaintext.toCharArray(), salt, iterations, HASH_BITS);
            SecretKeyFactory skf = SecretKeyFactory.getInstance(HASH_ALGO);
            byte[] key = skf.generateSecret(spec).getEncoded();
            return iterations + "$"
                    + Base64.getEncoder().encodeToString(salt) + "$"
                    + Base64.getEncoder().encodeToString(key);
        } catch (Exception e) {
            throw new RuntimeException("PBKDF2 failure", e);
        }
    }

    /**
     * Verify a plaintext password against the configured hash.
     * Constant-time comparison to avoid timing attacks.
     */
    public boolean verify(String plaintext) {
        String stored = readStoredHash();
        if (stored == null) return false;
        return verify(plaintext, stored);
    }

    boolean verify(String plaintext, String storedHash) {
        if (plaintext == null || storedHash == null) return false;
        try {
            // On-disk format: <iterations>$<saltB64>$<keyB64>
            // (legacy 4-part "pbkdf2$<i>$<s>$<k>" also accepted for forward-compat)
            String[] parts = storedHash.split("\\$");
            if (parts.length == 4 && parts[0].equals("pbkdf2")) {
                String[] rest = new String[3];
                System.arraycopy(parts, 1, rest, 0, 3);
                parts = rest;
            }
            if (parts.length != 3) return false;
            int iterations = Integer.parseInt(parts[0]);
            byte[] salt = Base64.getDecoder().decode(parts[1]);
            byte[] expected = Base64.getDecoder().decode(parts[2]);
            PBEKeySpec spec = new PBEKeySpec(
                    plaintext.toCharArray(), salt, iterations, expected.length * 8);
            byte[] actual = SecretKeyFactory.getInstance(HASH_ALGO)
                    .generateSecret(spec).getEncoded();
            return constantTimeEquals(expected, actual);
        } catch (Exception e) {
            log.warning("[MCPM:Sudo] Hash verification failed: " + e.getMessage());
            return false;
        }
    }

    private static boolean constantTimeEquals(byte[] a, byte[] b) {
        if (a.length != b.length) return false;
        int diff = 0;
        for (int i = 0; i < a.length; i++) diff |= a[i] ^ b[i];
        return diff == 0;
    }

    // ── Sessions ───────────────────────────────────────────────────────────

    /**
     * Authenticate a sender, return true on success. One-shot mode if
     * {@code oneshot == true}; otherwise grants a time-boxed session.
     */
    public boolean authenticate(CommandSender sender, String plaintext, boolean oneshot) {
        if (!verify(plaintext)) return false;
        // One-shot: caller (SudoCommand) will dispatch a single sub-command
        // and drop. No session needed; the elevation check in the dispatcher
        // is bypassed via SudoCommand's internal path, not via isElevated.
        if (oneshot) return true;
        long expiry = System.currentTimeMillis() + sessionMinutes() * 60_000L;
        sessions.put(senderUniqueId(sender), expiry);
        return true;
    }

    /**
     * True if {@code sender} currently has an elevated session, or is OP
     * (OP is the always-granted baseline).
     */
    public boolean isElevated(CommandSender sender) {
        if (sender == null) return false;
        if (sender.isOp()) return true; // OP is the baseline — never downgraded
        UUID id = senderUniqueId(sender);
        Long expiry = sessions.get(id);
        if (expiry == null) return false;
        if (expiry < System.currentTimeMillis()) {
            sessions.remove(id);
            return false;
        }
        return true;
    }

    /** Drop the session for a sender (logout). */
    public void logout(CommandSender sender) {
        if (sender == null) return;
        sessions.remove(senderUniqueId(sender));
    }

    /**
     * How long an authenticated session lasts (minutes). Re-reads from the
     * config on every call so config reloads take effect immediately.
     */
    public int sessionMinutes() {
        try {
            return Math.max(1, config.getSessionMinutes());
        } catch (Exception e) {
            log.warning("[MCPM:Sudo] Bad session-minutes value, using default 5: " + e.getMessage());
            return 5;
        }
    }

    /** Sweep expired sessions — call periodically (e.g. on each command). */
    public void sweepExpired() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, Long>> it = sessions.entrySet().iterator();
        while (it.hasNext()) if (it.next().getValue() < now) it.remove();
    }

    // ── Config helpers ────────────────────────────────────────────────────

    /**
     * Resolve the on-disk hash through the config handle. Null/blank
     * returns null so {@link #isEnabled()} can treat "no password set"
     * uniformly regardless of whether the config key is missing or
     * present-but-empty.
     */
    private String readStoredHash() {
        try {
            String v = config.getPasswordHash();
            if (v == null || v.isBlank()) return null;
            return v.trim();
        } catch (Exception e) {
            log.warning("[MCPM:Sudo] Failed to read stored hash: " + e.getMessage());
            return null;
        }
    }

    private byte[] newSalt() {
        byte[] salt = new byte[16];
        rng.nextBytes(salt);
        return salt;
    }

    private static UUID senderUniqueId(CommandSender s) {
        // Player has a stable UUID; console has a deterministic sentinel.
        if (s instanceof org.bukkit.entity.Player p) return p.getUniqueId();
        return CONSOLE_UUID;
    }

    private static final UUID CONSOLE_UUID = UUID.nameUUIDFromBytes("mcpm:console".getBytes(StandardCharsets.UTF_8));

    /** Lower-cased locale-insensitive hash tag for display ("•••"). */
    public static String maskPassword() {
        return "••••••••";
    }

    // ── Stored hash mutation (production API) ────────────────────────────
    //
    // The two methods below let the caller (SudoCommand) make a single
    // logical change — "the password is now X" or "the password is gone"
    // — and pair it with whatever persistence step (e.g. saveSudoHash) is
    // needed in the call site. They DO NOT touch config.yml themselves;
    // persistence is the caller's responsibility. This split keeps the
    // model layer free of FileConfiguration imports.

    /**
     * Replace the stored password with a hash of {@code newPassword}.
     * Writes through to the config handle so the next call to
     * {@link #verify(String)} sees the new value. Returns null if
     * {@code newPassword} is too short or null (callers should reject
     * with their own message).
     */
    public String changeStoredHash(String newPassword) {
        if (newPassword == null || newPassword.length() < 4) return null;
        String h = hash(newPassword);
        config.setPasswordHash(h);
        return h;
    }

    /**
     * Forget the stored hash. Clears the in-memory copy; caller is
     * responsible for clearing the on-disk copy via
     * {@code McpmPlugin.clearSudoPassword()}.
     */
    public void clearStoredHash() {
        config.setPasswordHash(null);
    }

    // ── Test seams ────────────────────────────────────────────────────────

    int activeSessionCount() { return sessions.size(); }
}
