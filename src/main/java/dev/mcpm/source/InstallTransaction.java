package dev.mcpm.source;

import dev.mcpm.model.InstallRecord;
import dev.mcpm.util.FileUtils;

import java.io.File;
import java.util.*;
import java.util.logging.Logger;

/**
 * Transactional wrapper for plugin install/update operations.
 *
 * PROBLEM
 * ───────
 * Without transactions, a failure halfway through a multi-plugin install leaves
 * the server in an inconsistent state: some jars downloaded, database partially
 * written, scanner cache stale.  The user has no way to recover cleanly.
 *
 * SOLUTION — stage → commit | rollback
 * ─────────────────────────────────────
 * 1. {@link #stage(File, File, InstallRecord)} — download to temp file, record
 *    the intent.  No permanent changes yet.
 * 2. {@link #commit()} — atomically move all staged jars to their final locations
 *    and return the prepared records to be flushed to the database.
 * 3. {@link #rollback()} — delete all staged temp files and any partially moved
 *    jars.  Called automatically if commit() throws.
 *
 * USAGE
 * ─────
 * <pre>
 *   InstallTransaction tx = new InstallTransaction(log);
 *   try {
 *       for each plugin:
 *           repo.download(v, tx.stagingFile(dest));
 *           tx.stage(stagingFile, dest, record);
 *       List<InstallRecord> committed = tx.commit();
 *       // write committed records to DB
 *   } catch (Exception e) {
 *       tx.rollback();
 *       throw e;
 *   }
 * </pre>
 */
public final class InstallTransaction {

    private final Logger log;

    /** One item per plugin being installed in this transaction. */
    private final List<StageEntry> stages = new ArrayList<>();

    /** Entries that have been physically moved to their final destination. */
    private final List<File> committed = new ArrayList<>();

    private boolean done = false;

    public InstallTransaction(Logger log) {
        this.log = log;
    }

    // ── Stage ─────────────────────────────────────────────────────────────────

    /**
     * Register a staged download.
     *
     * @param tempFile   The file as downloaded to a .mcpm-download temp path.
     * @param finalDest  The intended final jar path in plugins/.
     * @param record     The {@link InstallRecord} to persist on commit.
     */
    public void stage(File tempFile, File finalDest, InstallRecord record) {
        assertNotDone();
        stages.add(new StageEntry(tempFile, finalDest, record));
        log.fine("[MCPM:Tx] Staged: " + finalDest.getName() + " (temp=" + tempFile.getName() + ")");
    }

    /**
     * Convenience: returns a temp file path adjacent to {@code finalDest}
     * following the MCPM naming convention.
     */
    public static File stagingFile(File finalDest) {
        return new File(finalDest.getParentFile(), finalDest.getName() + ".mcpm-download");
    }

    // ── Commit ────────────────────────────────────────────────────────────────

    /**
     * Atomically move all staged temp files to their final destinations.
     *
     * @return The list of committed {@link InstallRecord}s ready to be written
     *         to the installed.yml database.
     * @throws Exception if any atomic move fails (triggers rollback).
     */
    public List<InstallRecord> commit() throws Exception {
        assertNotDone();
        List<InstallRecord> records = new ArrayList<>(stages.size());

        for (StageEntry e : stages) {
            try {
                FileUtils.atomicReplace(e.finalDest(), e.tempFile());
                committed.add(e.finalDest());
                records.add(e.record());
                log.fine("[MCPM:Tx] Committed: " + e.finalDest().getName());
            } catch (Exception ex) {
                log.warning("[MCPM:Tx] Commit failed for " + e.finalDest().getName()
                        + ": " + ex.getMessage() + " — rolling back.");
                done = true;
                rollback();
                throw ex;
            }
        }

        done = true;
        log.fine("[MCPM:Tx] Transaction committed " + records.size() + " plugin(s).");
        return records;
    }

    // ── Rollback ──────────────────────────────────────────────────────────────

    /**
     * Undo everything: delete temp files and any already-committed jars.
     * Safe to call multiple times (idempotent after first call).
     */
    public void rollback() {
        // Delete staged temp files
        for (StageEntry e : stages) {
            if (e.tempFile().exists() && e.tempFile().delete()) {
                log.fine("[MCPM:Tx] Rolled back temp: " + e.tempFile().getName());
            }
        }
        // Delete jars that were already moved during a partial commit
        for (File f : committed) {
            if (f.exists() && f.delete()) {
                log.fine("[MCPM:Tx] Rolled back committed: " + f.getName());
            }
        }
        stages.clear();
        committed.clear();
        done = true;
        log.fine("[MCPM:Tx] Rollback complete.");
    }

    // ── State query ───────────────────────────────────────────────────────────

    /** Returns the number of plugins staged (not yet committed). */
    public int stagedCount() { return stages.size(); }

    /** Returns true after commit() or rollback() has been called. */
    public boolean isDone() { return done; }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private void assertNotDone() {
        if (done) throw new IllegalStateException("Transaction already completed.");
    }

    private record StageEntry(File tempFile, File finalDest, InstallRecord record) {}
}
