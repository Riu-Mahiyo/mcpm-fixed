package dev.mcpm.util;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;

import java.util.ArrayList;
import java.util.List;

/**
 * JSON helpers backed by Gson (relocated to dev.mcpm.libs.gson by the shade plugin).
 *
 * <p>This class is the single entry-point for JSON parsing inside MCPM. It exposes
 * a small, string-friendly API ({@code getString / getLong / getArray / splitObjects})
 * that is intentionally compatible with the previous hand-rolled implementation,
 * so existing call-sites (Modrinth, CurseForge, GitHub, SpigotMC, Custom, CoreUpdater,
 * SyuCommand, VersionTransitionCommand) need no changes.</p>
 *
 * <p><b>Why Gson instead of hand-rolled parsing?</b>
 * <ul>
 *   <li>Correctness on edge cases (escaped quotes, unicode, nested objects with colon keys).</li>
 *   <li>Battle-tested, no need to re-discover bugs in our own parser.</li>
 *   <li>The cost of the dependency is zero at runtime — we shade it.</li>
 * </ul>
 * </p>
 *
 * <p>All methods return {@code null} or an empty list (never throw) when the input
 * is missing or unparseable, so the calling repositories can degrade gracefully.</p>
 */
public final class JsonUtil {

    private JsonUtil() {}

    private static JsonElement parse(String json) {
        if (json == null) return null;
        try {
            return JsonParser.parseString(json);
        } catch (JsonSyntaxException e) {
            return null;
        }
    }

    // ── Scalar accessors ──────────────────────────────────────────────────────

    /**
     * Get a string-valued field. Returns {@code null} if missing or null-valued.
     * For non-string primitives the underlying Gson's {@link JsonPrimitive#getAsString()}
     * is used: this returns the raw text form ({@code "true"} / {@code "false"} /
     * numeric as decimal) which preserves backwards compatibility with call-sites
     * like {@code "true".equals(JsonUtil.getString(obj, "premium"))}.
     */
    public static String getString(String json, String key) {
        JsonObject obj = asObject(parse(json));
        if (obj == null) return null;
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) return null;
        if (el.isJsonPrimitive()) {
            return el.getAsJsonPrimitive().getAsString();
        }
        // For arrays / nested objects the previous API returned the raw text.
        // Preserve that behaviour: callers expect a string and we keep it parseable.
        return el.toString();
    }

    /** Get a long-valued field. Returns {@code defaultVal} if missing or unparsable. */
    public static long getLong(String json, String key, long defaultVal) {
        JsonObject obj = asObject(parse(json));
        if (obj == null) return defaultVal;
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) return defaultVal;
        try {
            if (el.isJsonPrimitive()) {
                JsonPrimitive p = el.getAsJsonPrimitive();
                if (p.isNumber()) return p.getAsLong();
                return (long) Double.parseDouble(p.getAsString());
            }
        } catch (NumberFormatException ignored) { /* fall through */ }
        return defaultVal;
    }

    /** Get a double-valued field. Returns {@code defaultVal} if missing or unparsable. */
    public static double getDouble(String json, String key, double defaultVal) {
        JsonObject obj = asObject(parse(json));
        if (obj == null) return defaultVal;
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) return defaultVal;
        try {
            if (el.isJsonPrimitive()) {
                JsonPrimitive p = el.getAsJsonPrimitive();
                if (p.isNumber()) return p.getAsDouble();
                return Double.parseDouble(p.getAsString());
            }
        } catch (NumberFormatException ignored) { /* fall through */ }
        return defaultVal;
    }

    // ── Object / array extraction ─────────────────────────────────────────────

    /**
     * Extract a nested JSON object as a string. Returns {@code null} if missing
     * or not an object.
     */
    public static String getObject(String json, String key) {
        JsonObject obj = asObject(parse(json));
        if (obj == null) return null;
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) return null;
        return el.isJsonObject() ? el.getAsJsonObject().toString() : null;
    }

    /**
     * Extract a JSON array as a raw string (including brackets).
     * Returns {@code null} if missing or not an array.
     */
    public static String getArray(String json, String key) {
        JsonObject obj = asObject(parse(json));
        if (obj == null) return null;
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) return null;
        return el.isJsonArray() ? el.getAsJsonArray().toString() : null;
    }

    /**
     * Split a JSON array into individual element strings.
     * Accepts both {@code "[…]"} and the array of top-level objects
     * (the previous API also handled a top-level object as a single-element list
     * for some repos — we keep that as a defensive fallback).
     */
    public static List<String> splitObjects(String arrayJson) {
        List<String> results = new ArrayList<>();
        if (arrayJson == null || arrayJson.isBlank()) return results;

        // First attempt: the caller handed us a raw array.
        JsonElement parsed = parse(arrayJson);
        JsonArray arr = null;
        if (parsed != null && parsed.isJsonArray()) {
            arr = parsed.getAsJsonArray();
        } else if (parsed != null && parsed.isJsonObject()) {
            // Defensive: a single object → treat as one-element list.
            results.add(parsed.getAsJsonObject().toString());
            return results;
        } else {
            return results;
        }

        for (JsonElement el : arr) {
            if (el.isJsonObject()) {
                results.add(el.getAsJsonObject().toString());
            } else {
                results.add(el.toString());
            }
        }
        return results;
    }

    /**
     * Split a JSON array of strings (e.g. {@code ["a","b"]}) into a list.
     * Non-string elements are converted via {@code toString()}.
     */
    public static List<String> splitStringArray(String arrayJson) {
        List<String> results = new ArrayList<>();
        if (arrayJson == null || arrayJson.isBlank()) return results;

        JsonElement parsed = parse(arrayJson);
        if (parsed == null || !parsed.isJsonArray()) return results;

        JsonArray arr = parsed.getAsJsonArray();
        for (JsonElement el : arr) {
            if (el.isJsonNull()) continue;
            if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                results.add(el.getAsString());
            } else {
                results.add(el.toString());
            }
        }
        return results;
    }

    // ── Convenience ──────────────────────────────────────────────────────────

    /** True if {@code json} parses to a JSON object. */
    public static boolean isObject(String json) {
        return asObject(parse(json)) != null;
    }

    /** True if {@code json} parses to a JSON array. */
    public static boolean isArray(String json) {
        JsonElement e = parse(json);
        return e != null && e.isJsonArray();
    }

    private static JsonObject asObject(JsonElement e) {
        return (e != null && e.isJsonObject()) ? e.getAsJsonObject() : null;
    }
}
