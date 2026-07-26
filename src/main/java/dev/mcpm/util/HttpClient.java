package dev.mcpm.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Thin HTTP client for MCPM.
 *
 * Features:
 *   - JSON/HTML fetching via Jsoup
 *   - Binary downloads via java.net with:
 *       - Automatic HTTP→HTTPS redirect following
 *       - Configurable maximum download size (security: prevents 3 GB jars)
 *       - Atomic file writes (temp → rename)
 *       - Progress-friendly streaming (constant memory)
 */
public class HttpClient {

    private static final int BUFFER = 8192;

    /** Default max download: 200 MB. Can be overridden via {@link #setMaxDownloadBytes}. */
    private static final long DEFAULT_MAX_BYTES = 200L * 1024 * 1024;

    private final int    timeoutMs;
    private final String userAgent;
    private final Map<String, String> defaultHeaders = new HashMap<>();

    /** Maximum bytes allowed per download. 0 = unlimited. */
    private long maxDownloadBytes = DEFAULT_MAX_BYTES;

    /**
     * Minimum milliseconds between consecutive GET requests for a given host.
     * 0 = no throttling. Set per-source to avoid Cloudflare / API rate-limit bans.
     */
    private final Map<String, Long> hostRateLimitMs = new HashMap<>();
    private final Map<String, Long> lastRequestTime  = new HashMap<>();

    public HttpClient(int timeoutMs, String userAgent) {
        this.timeoutMs = timeoutMs;
        this.userAgent = userAgent;
    }

    public void addDefaultHeader(String key, String value) {
        defaultHeaders.put(key, value);
    }

    /**
     * Returns an unmodifiable snapshot of the default headers attached to
     * every request. Useful for diagnostics and tests; the underlying map
     * is intentionally not exposed for mutation.
     */
    public Map<String, String> getDefaultHeaders() {
        return Collections.unmodifiableMap(new HashMap<>(defaultHeaders));
    }

    /**
     * Set the maximum allowed download size in bytes.
     * Set to 0 to disable the check.
     */
    public void setMaxDownloadBytes(long maxBytes) {
        this.maxDownloadBytes = maxBytes;
    }

    /**
     * Set a per-host rate limit. All GET requests to URLs whose host contains
     * {@code hostSubstring} will be delayed to ensure at least {@code minDelayMs}
     * milliseconds between consecutive requests to that host.
     *
     * Example: setHostRateLimit("spiget.org", 1500)
     */
    public void setHostRateLimit(String hostSubstring, long minDelayMs) {
        hostRateLimitMs.put(hostSubstring.toLowerCase(), minDelayMs);
    }

    /**
     * Enforce the configured rate limit for the given URL.
     * Blocks the calling thread if necessary.
     */
    private void throttle(String url) {
        String urlLower = url.toLowerCase();
        for (Map.Entry<String, Long> entry : hostRateLimitMs.entrySet()) {
            if (!urlLower.contains(entry.getKey())) continue;
            long minDelay = entry.getValue();
            long last     = lastRequestTime.getOrDefault(entry.getKey(), 0L);
            long wait     = minDelay - (System.currentTimeMillis() - last);
            if (wait > 0) {
                try { Thread.sleep(wait); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
            lastRequestTime.put(entry.getKey(), System.currentTimeMillis());
            break; // only apply first matching rule
        }
    }

    /**
     * Perform a GET and return the response body as a string.
     * Follows redirects. Respects configured per-host rate limits.
     */
    public String get(String url) throws IOException {
        throttle(url);
        var conn = Jsoup.connect(url)
                .userAgent(userAgent)
                .timeout(timeoutMs)
                .ignoreContentType(true)
                .ignoreHttpErrors(false);
        defaultHeaders.forEach(conn::header);
        Document doc = conn.get();
        return doc.body().text();
    }

    /**
     * GET returning parsed Jsoup document (useful for HTML scraping).
     */
    public Document getDocument(String url) throws IOException {
        var conn = Jsoup.connect(url)
                .userAgent(userAgent)
                .timeout(timeoutMs)
                .ignoreHttpErrors(false);
        defaultHeaders.forEach(conn::header);
        return conn.get();
    }

    /**
     * Download binary content to a file.
     *
     * Security: refuses downloads exceeding {@link #maxDownloadBytes}.
     * Atomic: writes to a temp file, renames on completion.
     * Follows HTTP → HTTPS redirects up to 10 hops.
     */
    public void downloadToFile(String urlString, File dest) throws IOException {
        dest.getParentFile().mkdirs();
        File tmp = new File(dest.getParentFile(), dest.getName() + ".mcpm-download");
        try {
            downloadInternal(urlString, tmp, 0);
            Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            tmp.delete(); // clean up temp on failure
            throw e;
        }
    }

    private void downloadInternal(String urlString, File tmp, int redirects) throws IOException {
        if (redirects > 10) throw new IOException("Too many redirects: " + urlString);

        URL url = new URL(urlString);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs * 5);
        conn.setRequestProperty("User-Agent", userAgent);
        conn.setRequestProperty("Accept", "*/*");
        defaultHeaders.forEach(conn::setRequestProperty);
        conn.setInstanceFollowRedirects(true);

        int status = conn.getResponseCode();

        // Manual redirect for HTTP → HTTPS protocol change
        if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
            String loc = conn.getHeaderField("Location");
            conn.disconnect();
            if (loc != null) { downloadInternal(loc, tmp, redirects + 1); return; }
        }

        if (status < 200 || status >= 300) {
            conn.disconnect();
            throw new IOException("HTTP " + status + " downloading " + urlString);
        }

        // ── Size check via Content-Length header ──────────────────────────────
        if (maxDownloadBytes > 0) {
            long contentLength = conn.getContentLengthLong();
            if (contentLength > maxDownloadBytes) {
                conn.disconnect();
                throw new IOException(
                        "Download refused: Content-Length " + FileUtils.formatSize(contentLength)
                        + " exceeds limit of " + FileUtils.formatSize(maxDownloadBytes)
                        + " for " + urlString);
            }
        }

        // ── Stream with live size check ───────────────────────────────────────
        try (InputStream in  = new BufferedInputStream(conn.getInputStream());
             OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp))) {
            byte[] buf  = new byte[BUFFER];
            long   total = 0L;
            int    n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
                total += n;
                // Double-check even if Content-Length was absent or lied
                if (maxDownloadBytes > 0 && total > maxDownloadBytes) {
                    throw new IOException(
                            "Download aborted: exceeded size limit of "
                            + FileUtils.formatSize(maxDownloadBytes)
                            + " while downloading " + urlString);
                }
            }
        } finally {
            conn.disconnect();
        }
    }
}
