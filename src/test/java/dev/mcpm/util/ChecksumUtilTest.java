package dev.mcpm.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link ChecksumUtil}.
 *
 * <p>Verifies the hash outputs against known RFC test vectors and the
 * edge cases the install path actually hits (empty file, large file,
 * missing file, hex formatting).</p>
 */
class ChecksumUtilTest {

    private File tempDir;

    @BeforeEach
    void setUp() throws IOException {
        tempDir = Files.createTempDirectory("mcpm-cs-").toFile();
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(tempDir);
    }

    // ── sha256Hex(byte[]) ────────────────────────────────────────────────────

    @Test
    void sha256OfEmptyArray_isKnownConstant() {
        // SHA-256("") = e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855
        assertEquals(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                ChecksumUtil.sha256Hex(new byte[0]));
    }

    @Test
    void sha256OfAbc_matchesNistVector() {
        // SHA-256("abc") = ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad
        assertEquals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                ChecksumUtil.sha256Hex("abc".getBytes()));
    }

    @Test
    void sha256_returnsLowercaseHex() {
        String hash = ChecksumUtil.sha256Hex("test".getBytes());
        assertEquals(hash.toLowerCase(), hash, "hex must be lowercase");
        assertEquals(64, hash.length(), "SHA-256 hex is 64 chars");
    }

    // ── sha256Hex(File) ──────────────────────────────────────────────────────

    @Test
    void sha256OfFile_matchesByteArray() throws IOException {
        File f = new File(tempDir, "data.bin");
        writeFile(f, "hello plugin");
        String byBytes = ChecksumUtil.sha256Hex("hello plugin".getBytes());
        String byFile  = ChecksumUtil.sha256Hex(f);
        assertEquals(byBytes, byFile);
    }

    @Test
    void sha256OfEmptyFile_isKnownConstant() throws IOException {
        File empty = new File(tempDir, "empty.bin");
        assertTrue(empty.createNewFile());
        assertEquals(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                ChecksumUtil.sha256Hex(empty));
    }

    @Test
    void sha256OfMissingFile_throwsIOException() {
        File ghost = new File(tempDir, "ghost.bin");
        assertThrows(IOException.class, () -> ChecksumUtil.sha256Hex(ghost));
    }

    @Test
    void sha256OfLargeFile_streamsCorrectly() throws IOException {
        // Larger than the 8KB internal buffer to exercise the streaming path.
        File big = new File(tempDir, "big.bin");
        byte[] data = new byte[100_000];
        for (int i = 0; i < data.length; i++) data[i] = (byte) (i & 0xFF);
        Files.write(big.toPath(), data);
        assertEquals(ChecksumUtil.sha256Hex(data), ChecksumUtil.sha256Hex(big));
    }

    // ── sha1Hex(File) ────────────────────────────────────────────────────────

    @Test
    void sha1OfAbc_matchesNistVector() throws IOException {
        File f = new File(tempDir, "abc.txt");
        writeFile(f, "abc");
        // SHA-1("abc") = a9993e364706816aba3e25717850c26c9cd0d89d (brittle; relies
        // on the algorithm staying put)
        assertEquals(
                "a9993e364706816aba3e25717850c26c9cd0d89d",
                ChecksumUtil.sha1Hex(f));
    }

    @Test
    void sha1OfEmptyFile_isKnownConstant() throws IOException {
        File empty = new File(tempDir, "empty.bin");
        assertTrue(empty.createNewFile());
        // SHA-1("") = da39a3ee5e6b4b0d3255bfef95601890afd80709
        assertEquals(
                "da39a3ee5e6b4b0d3255bfef95601890afd80709",
                ChecksumUtil.sha1Hex(empty));
    }

    @Test
    void sha1OfMissingFile_throwsIOException() {
        File ghost = new File(tempDir, "ghost.bin");
        assertThrows(IOException.class, () -> ChecksumUtil.sha1Hex(ghost));
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private static void writeFile(File f, String content) throws IOException {
        try (FileWriter w = new FileWriter(f)) { w.write(content); }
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
