/*
 * Copyright (c) 2026 CAE Tech Limited
 * SPDX-License-Identifier: MIT
 */
package io.github.reconformat.recon;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * A small JSON parser and the fixture comparison of recon-spec's
 * tools/compare.py, so the conformance tests need no JSON library. Integers
 * are kept exact (Long or BigInteger); NaN and Infinity are accepted, as
 * Python writes them.
 */
final class Json {

    private final String s;
    private int i;

    private Json(String s) {
        this.s = s;
    }

    static Object parse(String text) {
        Json p = new Json(text);
        Object v = p.value();
        p.ws();
        if (p.i != p.s.length()) {
            throw p.error("trailing text");
        }
        return v;
    }

    private Object value() {
        ws();
        if (i >= s.length()) {
            throw error("unexpected end");
        }
        char c = s.charAt(i);
        switch (c) {
            case '{': {
                i++;
                Map<String, Object> m = new LinkedHashMap<>();
                ws();
                if (peek('}')) {
                    return m;
                }
                do {
                    ws();
                    String k = string();
                    ws();
                    expect(':');
                    m.put(k, value());
                    ws();
                } while (peek(','));
                expect('}');
                return m;
            }
            case '[': {
                i++;
                List<Object> l = new ArrayList<>();
                ws();
                if (peek(']')) {
                    return l;
                }
                do {
                    l.add(value());
                    ws();
                } while (peek(','));
                expect(']');
                return l;
            }
            case '"':
                return string();
            default:
                if (s.startsWith("true", i)) {
                    i += 4;
                    return true;
                }
                if (s.startsWith("false", i)) {
                    i += 5;
                    return false;
                }
                if (s.startsWith("null", i)) {
                    i += 4;
                    return null;
                }
                if (s.startsWith("NaN", i)) {
                    i += 3;
                    return Double.NaN;
                }
                if (s.startsWith("Infinity", i)) {
                    i += 8;
                    return Double.POSITIVE_INFINITY;
                }
                if (s.startsWith("-Infinity", i)) {
                    i += 9;
                    return Double.NEGATIVE_INFINITY;
                }
                return number();
        }
    }

    private Object number() {
        int start = i;
        boolean real = false;
        while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) {
            real |= "eE.".indexOf(s.charAt(i)) >= 0;
            i++;
        }
        String n = s.substring(start, i);
        if (n.isEmpty()) {
            throw error("unexpected character");
        }
        if (real) {
            return Double.parseDouble(n);
        }
        BigInteger b = new BigInteger(n);
        return b.bitLength() < 64 ? (Object) b.longValue() : b;
    }

    private String string() {
        expect('"');
        StringBuilder b = new StringBuilder();
        while (true) {
            char c = s.charAt(i++);
            if (c == '"') {
                return b.toString();
            }
            if (c != '\\') {
                b.append(c);
                continue;
            }
            char e = s.charAt(i++);
            switch (e) {
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'n': b.append('\n'); break;
                case 'r': b.append('\r'); break;
                case 't': b.append('\t'); break;
                case 'u':
                    b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                    i += 4;
                    break;
                default: b.append(e);
            }
        }
    }

    private void ws() {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
    }

    private boolean peek(char c) {
        if (i < s.length() && s.charAt(i) == c) {
            i++;
            return true;
        }
        return false;
    }

    private void expect(char c) {
        if (!peek(c)) {
            throw error("expected '" + c + "'");
        }
    }

    private IllegalArgumentException error(String what) {
        return new IllegalArgumentException(what + " at " + i);
    }

    // --- comparison, as recon-spec tools/compare.py ---

    private static boolean isNumber(Object o) {
        return o instanceof Number;
    }

    private static BigDecimal exact(Number n) {
        if (n instanceof BigInteger) {
            return new BigDecimal((BigInteger) n);
        }
        if (n instanceof Double || n instanceof Float) {
            return new BigDecimal(n.doubleValue());
        }
        return BigDecimal.valueOf(n.longValue());
    }

    private static boolean numbersEqual(Number a, Number b) {
        double da = a.doubleValue(), db = b.doubleValue();
        if (Double.isNaN(da) || Double.isNaN(db) || Double.isInfinite(da) || Double.isInfinite(db)) {
            if ((a instanceof Double || a instanceof Float) && (b instanceof Double || b instanceof Float)) {
                return Double.compare(da, db) == 0;
            }
            return false;
        }
        return exact(a).compareTo(exact(b)) == 0;
    }

    /** Differences between an expected and an actual canonical value (empty when they match). */
    static List<String> compare(Object expected, Object actual, String path) {
        List<String> out = new ArrayList<>();
        compare(expected, actual, path, out);
        return out;
    }

    private static void compare(Object e, Object a, String path, List<String> out) {
        if (out.size() > 20) {
            return;
        }
        if (isNumber(e) && isNumber(a)) {
            if (!numbersEqual((Number) e, (Number) a)) {
                out.add(path + ": expected " + e + ", got " + a);
            }
        } else if (e instanceof Map && a instanceof Map) {
            Map<?, ?> em = (Map<?, ?>) e, am = (Map<?, ?>) a;
            for (Object k : em.keySet()) {
                if (!am.containsKey(k)) {
                    out.add(path + ": missing key '" + k + "'");
                }
            }
            for (Object k : am.keySet()) {
                if (!em.containsKey(k)) {
                    out.add(path + ": unexpected key '" + k + "'");
                }
            }
            for (Object k : new TreeSet<Object>(em.keySet())) {
                if (am.containsKey(k)) {
                    compare(em.get(k), am.get(k), path + "." + k, out);
                }
            }
        } else if (e instanceof List && a instanceof List) {
            List<?> el = (List<?>) e, al = (List<?>) a;
            if (el.size() != al.size()) {
                out.add(path + ": expected " + el.size() + " items, got " + al.size());
                return;
            }
            for (int k = 0; k < el.size(); k++) {
                compare(el.get(k), al.get(k), path + "[" + k + "]", out);
            }
        } else if (e == null ? a != null : !e.equals(a) || isNumber(a) != isNumber(e)) {
            out.add(path + ": expected " + e + ", got " + a);
        }
    }

    /** Compares a full dump with a sampled checks.json, as compare_checks. */
    @SuppressWarnings("unchecked")
    static List<String> compareChecks(Map<String, Object> checks, Map<String, Object> actual) {
        List<String> out = new ArrayList<>();
        compare(checks.get("format"), actual.get("format"), "$.format", out);
        compare(checks.get("metadata"), actual.get("metadata"), "$.metadata", out);
        compare(checks.get("objects"), actual.get("objects"), "$.objects", out);
        Map<String, Object> tables = (Map<String, Object>) actual.getOrDefault("tables", Map.of());
        Map<String, Object> checkTables = (Map<String, Object>) checks.get("tables");
        compare(new ArrayList<>(new TreeSet<>(checkTables.keySet())), new ArrayList<>(new TreeSet<>(tables.keySet())),
                "$.tables", out);
        for (Map.Entry<String, Object> t : checkTables.entrySet()) {
            Map<String, Object> tc = (Map<String, Object>) t.getValue();
            Map<String, Object> table = (Map<String, Object>) tables.getOrDefault(t.getKey(), Map.of());
            Map<String, Object> variables = (Map<String, Object>) table.getOrDefault("variables", Map.of());
            String p = "$.tables." + t.getKey();
            compare(tc.get("variable_count"), (long) variables.size(), p + ".variable_count", out);
            for (Map.Entry<String, Object> v : ((Map<String, Object>) tc.get("samples")).entrySet()) {
                Map<String, Object> got = (Map<String, Object>) variables.get(v.getKey());
                if (got == null) {
                    out.add(p + ": missing variable '" + v.getKey() + "'");
                    continue;
                }
                Map<String, Object> sample = (Map<String, Object>) v.getValue();
                List<Object> vals = (List<Object>) got.get("values");
                if (tc.get("row_count") != null) {
                    compare(tc.get("row_count"), (long) vals.size(), p + "." + v.getKey() + ".row_count", out);
                }
                compare(sample.get("metadata"), got.get("metadata"), p + "." + v.getKey() + ".metadata", out);
                compare(sample.get("first"), vals.subList(0, Math.min(3, vals.size())),
                        p + "." + v.getKey() + ".first", out);
                compare(sample.get("last"), vals.subList(Math.max(0, vals.size() - 3), vals.size()),
                        p + "." + v.getKey() + ".last", out);
            }
        }
        return out;
    }
}
