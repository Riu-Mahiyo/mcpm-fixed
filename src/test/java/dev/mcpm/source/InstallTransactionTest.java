package dev.mcpm.source;

import dev.mcpm.model.InstallRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link InstallTransaction}.
 *
 * <p>The transaction is the linchpin of MCPM's "no half-installed plugins"
 * guarantee. We test the full stage → commit → rollback lifecycle, including
 * failure-during-commit recovery, idempotency, and post-completion state.</p>
 */
class InstallTransactionTest {

    private File tempDir;
    private Logger log;

    @BeforeEach
    void setUp() throws IOException {
        tempDir = Files.createTempDirectory("mcpm-tx-").toFile();
        log = Logger.getLogger("test");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(tempDir);
    }

    // ── stagingFile helper ────────────────────────────────────────────────────

    @Test
    void stagingFile_appendsMcpmDownloadSuffix() {
        File dest = new File("/tmp/plugins/vault-1.7.3.jar");
        File temp = InstallTransaction.stagingFile(dest);
        assertEquals("vault-1.7.3.jar.mcpm-download", temp.getName());
        // Sibling, not nested
        assertEquals(dest.getParentFile(), temp.getParentFile());
    }

    // ── Stage + state ────────────────────────────────────────────────────────

    @Test
    void stage_addsEntryAndStagedCountMatches() {
        InstallTransaction tx = new InstallTransaction(log);
        File dest = new File(tempDir, "vault.jar");
        File temp = new File(tempDir, "vault.jar.mcpm-download");
        writeFile(temp, "fake");

        InstallRecord rec = rec("vault", "1.0", "vault.jar");

        assertEquals(0, tx.stagedCount());
        assertFalse(tx.isDone());
        tx.stage(temp, dest, rec);
        assertEquals(1, tx.stagedCount());
        assertFalse(tx.isDone());
    }

    @Test
    void stage_afterCommitThrows() throws Exception {
        InstallTransaction tx = new InstallTransaction(log);
        stageAndCommit(tx, "vault.jar", "1.0");

        File temp = new File(tempDir, "vault2.jar.mcpm-download");
        File dest = new File(tempDir, "vault2.jar");
        writeFile(temp, "x");
        InstallRecord rec = rec("vault2", "2.0", "vault2.jar");

        assertThrows(IllegalStateException.class, () -> tx.stage(temp, dest, rec));
    }

    @Test
    void stage_afterRollbackThrows() {
        InstallTransaction tx = new InstallTransaction(log);
        File dest = new File(tempDir, "vault.jar");
        File temp = new File(tempDir, "vault.jar.mcpm-download");
        writeFile(temp, "x");
        InstallRecord rec = rec("vault", "1.0", "vault.jar");
        tx.stage(temp, dest, rec);

        tx.rollback();
        // After rollback, no more staging
        assertThrows(IllegalStateException.class,
                () -> tx.stage(temp, dest, rec));
    }

    // ── Commit happy path ────────────────────────────────────────────────────

    @Test
    void commit_movesStagedFilesToFinalDest() throws Exception {
        InstallTransaction tx = new InstallTransaction(log);
        stageAndCommit(tx, "vault.jar", "1.0");

        File dest = new File(tempDir, "vault.jar");
        File temp = new File(tempDir, "vault.jar.mcpm-download");
        assertTrue(dest.exists(), "final jar should be moved to plugins/");
        assertEquals("fake vault.jar content", readFile(dest));
        assertFalse(temp.exists(), "temp file should be removed after commit");
        assertTrue(tx.isDone());
    }

    @Test
    void commit_returnsRecordsInStagedOrder() throws Exception {
        // Single transaction with 2 stages, then one commit.
        InstallTransaction tx = new InstallTransaction(log);
        File temp1 = new File(tempDir, "alpha.jar.mcpm-download");
        File dest1 = new File(tempDir, "alpha.jar");
        writeFile(temp1, "alpha content");
        tx.stage(temp1, dest1, rec("alpha", "1.0", "alpha.jar"));

        File temp2 = new File(tempDir, "beta.jar.mcpm-download");
        File dest2 = new File(tempDir, "beta.jar");
        writeFile(temp2, "beta content");
        tx.stage(temp2, dest2, rec("beta", "2.0", "beta.jar"));

        List<InstallRecord> committed = tx.commit();
        assertEquals(2, committed.size());
        assertEquals("alpha", committed.get(0).getName());
        assertEquals("beta",  committed.get(1).getName());
    }

    @Test
    void commit_twiceThrows() throws Exception {
        InstallTransaction tx = new InstallTransaction(log);
        stageAndCommit(tx, "vault.jar", "1.0");
        assertThrows(IllegalStateException.class, tx::commit);
    }

    // ── Commit failure path ──────────────────────────────────────────────────

    @Test
    void commit_failureOnSecondEntry_rollsBackFirst() throws Exception {
        InstallTransaction tx = new InstallTransaction(log);

        // Stage 1 — will succeed on its own
        File temp1 = new File(tempDir, "ok.jar.mcpm-download");
        File dest1 = new File(tempDir, "ok.jar");
        writeFile(temp1, "ok content");
        InstallRecord rec1 = rec("ok", "1.0", "ok.jar");
        tx.stage(temp1, dest1, rec1);

        // Stage 2 — point temp at a path that does NOT exist.
        // FileUtils.atomicReplace calls Files.move(incoming→current); with a
        // missing source the move throws NoSuchFileException, which surfaces
        // from commit() and triggers the rollback path.
        File dest2 = new File(tempDir, "broken.jar");
        File temp2 = new File(tempDir, "broken.jar.mcpm-download");
        // do NOT writeFile(temp2, ...) — temp2 is intentionally missing
        InstallRecord rec2 = rec("broken", "2.0", "broken.jar");
        tx.stage(temp2, dest2, rec2);

        // Commit must throw, AND must roll back stage 1 (delete the moved jar).
        assertThrows(Exception.class, tx::commit);

        // Stage 1 was moved then rolled back
        assertFalse(dest1.exists(), "ok.jar must be deleted by rollback");
        // Stage 2 temp was already missing — should still be missing
        assertFalse(temp2.exists(), "broken.jar.mcpm-download should be deleted (or never existed)");
        // dest2 should NOT have been created
        assertFalse(dest2.exists(), "broken.jar must not have been created");
        // Tx is now done
        assertTrue(tx.isDone());
    }

    // ── Rollback ──────────────────────────────────────────────────────────────

    @Test
    void rollback_deletesStagedTempFiles() {
        InstallTransaction tx = new InstallTransaction(log);
        File temp = new File(tempDir, "vault.jar.mcpm-download");
        File dest = new File(tempDir, "vault.jar");
        writeFile(temp, "content");
        InstallRecord rec = rec("vault", "1.0", "vault.jar");
        tx.stage(temp, dest, rec);

        tx.rollback();
        assertFalse(temp.exists(), "temp file must be removed");
        assertFalse(dest.exists(), "final dest must NOT be created by rollback before commit");
        assertTrue(tx.isDone());
    }

    @Test
    void rollback_isIdempotent() {
        InstallTransaction tx = new InstallTransaction(log);
        File temp = new File(tempDir, "vault.jar.mcpm-download");
        File dest = new File(tempDir, "vault.jar");
        writeFile(temp, "x");
        InstallRecord rec = rec("vault", "1.0", "vault.jar");
        tx.stage(temp, dest, rec);

        // First rollback deletes the temp file
        tx.rollback();
        assertFalse(temp.exists());

        // Second rollback must not blow up
        assertDoesNotThrow(tx::rollback);
        assertTrue(tx.isDone());
    }

    @Test
    void rollback_withMissingTempFileIsSafe() {
        // If rollback is called and the temp file was already removed
        // (e.g. download failed before stage), no NPE / exception.
        InstallTransaction tx = new InstallTransaction(log);
        // Stage pointing to a non-existent temp file
        File temp = new File(tempDir, "ghost.jar.mcpm-download");
        File dest = new File(tempDir, "ghost.jar");
        InstallRecord rec = rec("ghost", "1.0", "ghost.jar");
        tx.stage(temp, dest, rec);

        assertDoesNotThrow(tx::rollback);
    }

    // ── Empty edge cases ─────────────────────────────────────────────────────

    @Test
    void commit_withNoStagedEntriesReturnsEmpty() throws Exception {
        InstallTransaction tx = new InstallTransaction(log);
        List<InstallRecord> committed = tx.commit();
        assertTrue(committed.isEmpty());
        assertTrue(tx.isDone());
    }

    @Test
    void rollback_withNoStagedEntriesIsNoOp() {
        InstallTransaction tx = new InstallTransaction(log);
        assertDoesNotThrow(tx::rollback);
        assertTrue(tx.isDone());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private void stageAndCommit(InstallTransaction tx, String name, String ver) throws Exception {
        File temp = new File(tempDir, name + ".mcpm-download");
        File dest = new File(tempDir, name);
        writeFile(temp, "fake " + name + " content");
        InstallRecord rec = rec(name.replace(".jar", ""), ver, name);
        tx.stage(temp, dest, rec);
        tx.commit();
    }

    private static InstallRecord rec(String pluginId, String ver, String fileName) {
        return new InstallRecord(pluginId, pluginId, ver, "test", fileName, null, null);
    }

    private static void writeFile(File f, String content) {
        try (FileWriter w = new FileWriter(f)) {
            w.write(content);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static String readFile(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()));
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteRecursively(c);
        }
        f.delete();
    }
}
