package dev.mcpm.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generates start scripts for updated server cores.
 *
 * PROBLEMS SOLVED
 * ───────────────
 *
 * FIX #4 — Unparseable start scripts no longer cause silent failures.
 *
 * Real-world server start scripts frequently use shell variables that MCPM
 * cannot statically evaluate:
 *   java $JAVA_OPTS -jar server.jar
 *   source env.sh && java ... -jar paper.jar
 *   ./start.sh
 *
 * Previously MCPM would fail silently or produce a broken script. Now:
 *   1. We try to parse the existing script (extract -jar, -Xmx, -Xms, etc.)
 *   2. If the script uses variables / sourcing / indirection we cannot resolve,
 *      we fall back to a safe default template and log a clear warning.
 *
 * FIX #8 — Scripts are never silently overwritten.
 *
 * Multiple calls to /mcpm core update previously produced:
 *   Start-1.21.sh  (first update)
 *   Start-1.21.sh  (second update — OVERWRITTEN)
 *
 * Now every generated script carries a timestamp suffix:
 *   Start-1.21-20260412-143022.sh
 *
 * Old scripts are kept so admins can reference them or roll back.
 */
public final class StartScriptGenerator {

    // ── Patterns for parsing existing start scripts ───────────────────────────

    /** Matches shell variable references like $VAR or ${VAR} */
    private static final Pattern SHELL_VAR = Pattern.compile("\\$(?:\\{[^}]+}|[A-Za-z_][A-Za-z0-9_]*)");

    /** Matches -jar <filename> (the server jar argument) */
    private static final Pattern JAR_ARG   = Pattern.compile("-jar\\s+(\\S+\\.jar)");

    /** Matches -Xmx<size> */
    private static final Pattern XMX       = Pattern.compile("-Xmx(\\S+)");

    /** Matches -Xms<size> */
    private static final Pattern XMS       = Pattern.compile("-Xms(\\S+)");

    private static final DateTimeFormatter TIMESTAMP_FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final Logger log;
    private final boolean isWindows;

    public StartScriptGenerator(Logger log) {
        this.log       = log;
        this.isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    // ── Public API ────────────────────────────────────────────────────────────

    /**
     * Generate a start script for the newly downloaded core jar.
     *
     * <ol>
     *   <li>Scans the server root for an existing start script.</li>
     *   <li>Attempts to parse JVM args from it.</li>
     *   <li>If parsing succeeds, merges the updated jar name in.</li>
     *   <li>If parsing fails (shell vars, sourcing, etc.), uses a safe default.</li>
     *   <li>Writes the result with a timestamp suffix to avoid overwrites. (FIX #8)</li>
     * </ol>
     *
     * @param serverRoot   Server root directory (where jars and scripts live).
     * @param newJarName   Filename of the newly downloaded core jar.
     * @param mcVersion    Minecraft version string (used in the output filename).
     * @return             The generated script {@link File}, or null on write failure.
     */
    public File generate(File serverRoot, String newJarName, String mcVersion) {
        ParsedArgs parsed = tryParseExistingScript(serverRoot);

        String xmx     = parsed != null ? parsed.xmx()     : "4G";
        String xms     = parsed != null ? parsed.xms()     : "1G";
        boolean usedFallback = (parsed == null);

        if (usedFallback) {
            log.warning("[MCPM:StartScript] Could not parse existing start script "
                    + "(contains shell variables or indirection). "
                    + "Generating default template — review the output and adjust as needed.");
        }

        String scriptContent = buildScript(newJarName, xmx, xms);

        // FIX #8: Always append a timestamp to avoid overwriting previous scripts.
        String timestamp  = LocalDateTime.now().format(TIMESTAMP_FMT);
        String extension  = isWindows ? ".bat" : ".sh";
        String scriptName = "Start-" + mcVersion + "-" + timestamp + extension;
        File   outFile    = new File(serverRoot, scriptName);

        try {
            Files.writeString(outFile.toPath(), scriptContent, StandardCharsets.UTF_8);
            if (!isWindows) outFile.setExecutable(true);
            log.info("[MCPM:StartScript] Generated: " + outFile.getName()
                    + (usedFallback ? " §e(default template — review before using)" : ""));
            return outFile;
        } catch (IOException e) {
            log.warning("[MCPM:StartScript] Failed to write script: " + e.getMessage());
            return null;
        }
    }

    // ── Script parsing ────────────────────────────────────────────────────────

    /**
     * Try to find and parse an existing start script in {@code serverRoot}.
     *
     * FIX #4: Returns null (triggering default template) if:
     *   - No script is found
     *   - The script uses shell variables ($VAR / ${VAR})
     *   - The script sources another file
     *   - The -jar argument cannot be located
     */
    private ParsedArgs tryParseExistingScript(File serverRoot) {
        File script = findExistingScript(serverRoot);
        if (script == null) return null;

        String content;
        try {
            content = Files.readString(script.toPath(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.fine("[MCPM:StartScript] Could not read " + script.getName() + ": " + e.getMessage());
            return null;
        }

        // FIX #4: If the script sources another file, we cannot trace the full
        // argument chain — fall back to default template.
        if (content.contains("source ") || content.contains(". ./") || content.contains(". /")) {
            log.warning("[MCPM:StartScript] Script '" + script.getName()
                    + "' sources another file — cannot parse safely, using default template.");
            return null;
        }

        // FIX #4: If there are unresolved shell variable references, we cannot
        // statically determine the effective JVM arguments.
        Matcher varMatcher = SHELL_VAR.matcher(content);
        if (varMatcher.find()) {
            log.warning("[MCPM:StartScript] Script '" + script.getName()
                    + "' uses shell variable '" + varMatcher.group()
                    + "' — cannot parse safely, using default template.");
            return null;
        }

        // Extract -Xmx / -Xms
        Matcher xmxM = XMX.matcher(content);
        Matcher xmsM = XMS.matcher(content);
        String xmx   = xmxM.find() ? xmxM.group(1) : null;
        String xms   = xmsM.find() ? xmsM.group(1) : null;

        // Must have a -jar argument to be parseable
        if (!JAR_ARG.matcher(content).find()) {
            log.warning("[MCPM:StartScript] Script '" + script.getName()
                    + "' has no recognizable -jar argument — using default template.");
            return null;
        }

        return new ParsedArgs(
                xmx != null ? xmx : "4G",
                xms != null ? xms : "1G");
    }

    /** Find the most recent start script in serverRoot, or null. */
    private File findExistingScript(File serverRoot) {
        File[] candidates = serverRoot.listFiles(f -> {
            String n = f.getName().toLowerCase();
            return f.isFile() && (n.startsWith("start") || n.equals("run.sh") || n.equals("run.bat"))
                    && (n.endsWith(".sh") || n.endsWith(".bat") || n.endsWith(".cmd"));
        });
        if (candidates == null || candidates.length == 0) return null;
        // Prefer the most recently modified (likely the last MCPM-generated one)
        File newest = candidates[0];
        for (File f : candidates) {
            if (f.lastModified() > newest.lastModified()) newest = f;
        }
        return newest;
    }

    // ── Script generation ─────────────────────────────────────────────────────

    private String buildScript(String jarName, String xmx, String xms) {
        if (isWindows) {
            return "@echo off\r\n"
                + ":: Generated by MCPM — review and adjust JVM flags as needed\r\n"
                + "java -Xmx" + xmx + " -Xms" + xms + " -jar " + jarName + " --nogui\r\n"
                + "pause\r\n";
        } else {
            return "#!/usr/bin/env bash\n"
                + "# Generated by MCPM — review and adjust JVM flags as needed\n"
                + "exec java -Xmx" + xmx + " -Xms" + xms
                + " -XX:+UseG1GC -XX:+ParallelRefProcEnabled"
                + " -XX:MaxGCPauseMillis=200 -XX:+UnlockExperimentalVMOptions"
                + " -XX:+DisableExplicitGC -XX:+AlwaysPreTouch"
                + " -jar " + jarName + " --nogui\n";
        }
    }

    // ── Internal records ──────────────────────────────────────────────────────

    private record ParsedArgs(String xmx, String xms) {}
}
