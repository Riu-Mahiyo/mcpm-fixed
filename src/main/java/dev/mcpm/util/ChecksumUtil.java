package dev.mcpm.util;

import java.io.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** SHA-256 checksum utilities. */
public final class ChecksumUtil {

    private ChecksumUtil() {}

    private static final int BUFFER = 8192;

    /** Compute the SHA-256 hex digest of a file. */
    public static String sha256Hex(File file) throws IOException {
        return hexDigest("SHA-256", file);
    }

    /** Compute the SHA-1 hex digest of a file. */
    public static String sha1Hex(File file) throws IOException {
        return hexDigest("SHA-1", file);
    }

    /** Compute the SHA-256 hex digest of a byte array. */
    public static String sha256Hex(byte[] data) {
        try {
            return toHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 not available", e);
        }
    }

    private static String hexDigest(String algorithm, File file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance(algorithm);
            try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
                byte[] buf = new byte[BUFFER];
                int n;
                while ((n = in.read(buf)) >= 0) digest.update(buf, 0, n);
            }
            return toHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException(algorithm + " not available", e);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
