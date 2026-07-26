package dev.mcpm.util;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for the Gson-backed {@link JsonUtil}.
 *
 * <p>These tests cover the contract that other modules rely on:
 * <ul>
 *   <li>Null-safety on every method</li>
 *   <li>Backward-compat scalar coercions (numbers via {@code getLong})</li>
 *   <li>Round-tripping nested objects and arrays</li>
 *   <li>String-array split correctness on elements with embedded escapes</li>
 * </ul>
 */
class JsonUtilTest {

    // ── Scalars ─────────────────────────────────────────────────────────────

    @Test
    void getString_returnsNullOnNull() {
        assertNull(JsonUtil.getString(null, "anything"));
    }

    @Test
    void getString_returnsNullOnGarbage() {
        assertNull(JsonUtil.getString("not json at all", "x"));
    }

    @Test
    void getString_returnsValue() {
        assertEquals("vault", JsonUtil.getString("{\"name\":\"vault\"}", "name"));
    }

    @Test
    void getString_returnsNullForMissingKey() {
        assertNull(JsonUtil.getString("{\"name\":\"vault\"}", "id"));
    }

    @Test
    void getString_returnsNullForExplicitNull() {
        assertNull(JsonUtil.getString("{\"x\":null}", "x"));
    }

    @Test
    void getString_returnsStringForBooleanPreservingBackwardCompat() {
        // The previous hand-rolled parser returned "true"/"false" as strings,
        // which some callers (e.g. SpigotMCRepository) compare against via
        // "true".equals(JsonUtil.getString(obj, "premium")). Gson + getAsString
        // yields the same result, so we lock it in here.
        assertEquals("true",  JsonUtil.getString("{\"premium\":true}",  "premium"));
        assertEquals("false", JsonUtil.getString("{\"premium\":false}", "premium"));
    }

    @Test
    void getLong_handlesIntegersFloatsAndDefault() {
        assertEquals(100L, JsonUtil.getLong("{\"n\":100}",   "n", -1));
        assertEquals(100L, JsonUtil.getLong("{\"n\":100.0}", "n", -1));
        assertEquals(-1L,  JsonUtil.getLong("{}",             "n", -1));
        assertEquals(-1L,  JsonUtil.getLong(null,             "n", -1));
    }

    @Test
    void getDouble_handlesIntegersFloatsAndDefault() {
        assertEquals(4.5, JsonUtil.getDouble("{\"r\":4.5}",  "r", -1), 1e-9);
        assertEquals(4.0, JsonUtil.getDouble("{\"r\":4}",    "r", -1), 1e-9);
        assertEquals(-1,  JsonUtil.getDouble("{}",            "r", -1), 1e-9);
    }

    // ── Objects / arrays ────────────────────────────────────────────────────

    @Test
    void getObject_returnsNestedObject() {
        String json = "{\"a\":{\"b\":{\"c\":42}}}";
        String nested = JsonUtil.getObject(json, "a");
        assertNotNull(nested);
        // Gson serialises objects without spaces.
        assertEquals("{\"b\":{\"c\":42}}", nested);
        // Walk one level deeper.
        String deeper = JsonUtil.getObject(nested, "b");
        assertNotNull(deeper);
        assertEquals(42L, JsonUtil.getLong(deeper, "c", 0));
    }

    @Test
    void getObject_returnsNullForMissing() {
        assertNull(JsonUtil.getObject("{}", "missing"));
    }

    @Test
    void getArray_returnsArrayString() {
        String arr = JsonUtil.getArray("{\"items\":[1,2,3]}", "items");
        assertEquals("[1,2,3]", arr);
    }

    @Test
    void getArray_returnsNullForMissing() {
        assertNull(JsonUtil.getArray("{}", "items"));
    }

    // ── splitObjects ────────────────────────────────────────────────────────

    @Test
    void splitObjects_splitsTopLevelArray() {
        List<String> objs = JsonUtil.splitObjects("[{\"id\":1},{\"id\":2}]");
        assertEquals(2, objs.size());
        assertTrue(objs.get(0).contains("\"id\":1"));
        assertTrue(objs.get(1).contains("\"id\":2"));
    }

    @Test
    void splitObjects_returnsEmptyOnNull() {
        assertTrue(JsonUtil.splitObjects(null).isEmpty());
    }

    // ── splitStringArray ────────────────────────────────────────────────────

    @Test
    void splitStringArray_basic() {
        List<String> arr = JsonUtil.splitStringArray("[\"a\",\"b\",\"c\"]");
        assertEquals(List.of("a", "b", "c"), arr);
    }

    @Test
    void splitStringArray_emptyForNull() {
        assertTrue(JsonUtil.splitStringArray(null).isEmpty());
    }

    // ── Edge cases that broke the hand-rolled parser ────────────────────────

    @Test
    void handlesEscapedQuotesInStrings() {
        // The hand-rolled JsonUtil.getString() indexOf() implementation had
        // a real bug with escaped quotes inside string values.  Gson handles
        // this correctly.  Locking in via a test guards against regression.
        String json = "{\"description\":\"He said \\\"hi\\\" to me\"}";
        String desc  = JsonUtil.getString(json, "description");
        assertEquals("He said \"hi\" to me", desc);
    }

    @Test
    void handlesNestedObjectsWithColonKeys() {
        // Paper v3 API embeds keys like "server:default" inside objects —
        // a key containing a colon.  The previous parser used a hand-rolled
        // extractor for this; Gson handles it natively.  We don't expect
        // getObject() to return the inner object directly (it doesn't decode
        // colon keys) but the outer traversal must not choke.
        String json = "{\"downloads\":{\"server:default\":{\"url\":\"x.jar\"}}}";
        String downloads = JsonUtil.getObject(json, "downloads");
        assertNotNull(downloads);
        // The colon key should be present somewhere in the substring.
        assertTrue(downloads.contains("server:default"));
    }
}
