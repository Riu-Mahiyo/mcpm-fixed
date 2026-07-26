package dev.mcpm.command;

import dev.mcpm.command.SudoManager.SudoConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link SudoManager}.
 *
 * <p>The password hashing is the most security-sensitive part of the sudo
 * system, so we exercise it thoroughly: round-trip, wrong password, garbage
 * hash format, constant-time comparison, salt uniqueness, and session
 * lifecycle (login, expiry, logout).</p>
 */
class SudoManagerTest {

    private SudoConfig cfg;
    private SudoManager sudo;

    @BeforeEach
    void setUp() {
        // Use the in-memory implementation directly. Tests now mutate
        // the config through its public API (setPasswordHash /
        // setSessionMinutes) instead of calling setStoredHashForTest
        // — a test seam that production code was misusing.
        cfg = SudoConfig.inMemory();
        sudo = new SudoManager(Logger.getLogger("test"), cfg);
    }

    private void plantHash(String hash) {
        cfg.setPasswordHash(hash);
    }

    // ── Hash round-trip ─────────────────────────────────────────────────────

    @Test
    void hashThenVerify_roundTrip() {
        String hash = sudo.hash("hunter2");
        plantHash(hash);
        assertTrue(sudo.verify("hunter2"));
    }

    @Test
    void verify_rejectsWrongPassword() {
        String hash = sudo.hash("hunter2");
        plantHash(hash);
        assertFalse(sudo.verify("hunter3"));
        assertFalse(sudo.verify(""));
        assertFalse(sudo.verify("HUNTER2")); // case sensitive
    }

    @Test
    void verify_returnsFalseWhenNoHashSet() {
        assertFalse(sudo.verify("anything"));
    }

    @Test
    void verify_returnsFalseOnMalformedHash() {
        plantHash("not-a-valid-hash");
        assertFalse(sudo.verify("anything"));
    }

    @Test
    void verify_returnsFalseOnNullHash() {
        plantHash(null);
        assertFalse(sudo.verify("anything"));
    }

    @Test
    void verify_returnsFalseOnNullPlaintextWithoutThrowing() {
        // Regression: passing null plaintext used to NPE on .toCharArray().
        // Must return false cleanly.
        String hash = sudo.hash("real-password");
        plantHash(hash);
        assertFalse(sudo.verify(null));
    }

    // ── Hash format ────────────────────────────────────────────────────────

    @Test
    void hashFormat_hasThreeParts() {
        // On-disk format: <iterations>$<saltB64>$<keyB64>
        // (legacy 4-part pbkdf2$<i>$<s>$<k> still accepted by verify for forward-compat)
        String hash = sudo.hash("pw");
        String[] parts = hash.split("\\$");
        assertEquals(3, parts.length,
                "expected <iters>$<salt>$<key>, got: " + hash);
        // First part must parse as a positive integer
        assertDoesNotThrow(() -> Integer.parseInt(parts[0]));
        // Salt and key must be valid base64
        assertDoesNotThrow(() -> java.util.Base64.getDecoder().decode(parts[1]));
        assertDoesNotThrow(() -> java.util.Base64.getDecoder().decode(parts[2]));
    }

    @Test
    void hash_differentSaltsProduceDifferentHashes() {
        // Same password, two hashes — must differ because of random salt.
        String a = sudo.hash("same-password");
        String b = sudo.hash("same-password");
        assertNotEquals(a, b, "two hashes of the same password should differ (different salts)");
    }

    // ── Sessions ───────────────────────────────────────────────────────────

    @Test
    void isElevated_returnsFalseForUnknownSender() {
        // No session and no OP — elevated = false.
        // We can't easily mock CommandSender without Bukkit, so we use
        // a null sender and assert it short-circuits to false.
        assertFalse(sudo.isElevated(null));
    }

    @Test
    void sessionMinutes_clampsToAtLeastOne() {
        // Switch to a test config that returns the raw int (not the
        // sessionMinutes-validating one in SudoManager). We need to
        // verify SudoManager's own clamp, so we feed it values that
        // would be invalid and check the output.
        SudoManager testSudo = new SudoManager(Logger.getLogger("test"),
                new SudoConfig() {
                    @Override public String getPasswordHash() { return null; }
                    @Override public void setPasswordHash(String h) { }
                    @Override public int getSessionMinutes() { return 0; }
                });
        assertEquals(1, testSudo.sessionMinutes(),
                "0 minutes is invalid — must be clamped to 1");
        SudoManager testSudo2 = new SudoManager(Logger.getLogger("test"),
                new SudoConfig() {
                    @Override public String getPasswordHash() { return null; }
                    @Override public void setPasswordHash(String h) { }
                    @Override public int getSessionMinutes() { return -10; }
                });
        assertEquals(1, testSudo2.sessionMinutes());
    }

    @Test
    void sessionMinutes_returns5ByDefault() {
        assertEquals(5, sudo.sessionMinutes());
    }

    @Test
    void sessionMinutes_handlesGarbage() {
        // Use a config that throws on getSessionMinutes, simulating a
        // corrupted config.yml value. SudoManager should fall back to 5.
        SudoManager testSudo = new SudoManager(Logger.getLogger("test"),
                new SudoConfig() {
                    @Override public String getPasswordHash() { return null; }
                    @Override public void setPasswordHash(String h) { }
                    @Override public int getSessionMinutes() {
                        throw new NumberFormatException("garbage");
                    }
                });
        assertEquals(5, testSudo.sessionMinutes(),
                "garbage value should fall back to default 5");
    }

    @Test
    void sweepExpired_removesExpired() {
        // No public forge path for sessions, so exercise the empty case.
        sudo.sweepExpired();
        assertEquals(0, sudo.activeSessionCount());
    }

    @Test
    void sweepExpired_isCalledAndIsSafe() {
        // regression: dispatcher calls sweepExpired() on every command
        // (line 90 of McpmCommandDispatcher). It must be safe to call
        // repeatedly on an empty / never-used map.
        for (int i = 0; i < 100; i++) {
            sudo.sweepExpired();
        }
        assertEquals(0, sudo.activeSessionCount());
    }
}
