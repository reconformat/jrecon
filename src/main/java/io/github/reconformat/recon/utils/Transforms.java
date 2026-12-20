/*
 * The MIT License
 *
 * Copyright 2014 CyDesign Limited
 * Copyright (c) 2026 CAE Tech Limited
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package io.github.reconformat.recon.utils;

import io.github.reconformat.recon.exceptions.ReconException;
import java.math.BigInteger;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Alias transforms, recon-spec CLARIFICATIONS section 8: {@code inv} and
 * {@code aff(s,o)} (= {@code x*s + o}).
 *
 * <p>
 * {@code inv} is a logical not on booleans and a negation on numbers;
 * {@code aff} leaves booleans unchanged and gives a {@code Double} for any
 * number, integers included. Other values (strings, nil, maps, ...) are
 * unchanged by both. Numbers are parsed with {@link Double#parseDouble}, so
 * the locale does not matter.
 *
 * <p>
 * Readers go through {@link #apply} and {@link #applyArray}: a transform that
 * does not follow the grammar is logged (once per string) and the values are
 * returned untransformed (8.3). Writers check with {@link #isValid}.
 *
 * @author pete
 */
public final class Transforms {

    private static final Logger LOG = Logger.getLogger(Transforms.class.getName());
    private static final String NUMBER = "[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?";
    private static final Pattern AFFINE = Pattern.compile("aff\\((" + NUMBER + "),(" + NUMBER + ")\\)");
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    private Transforms() {
    }

    /** A parsed transform. {@code null} from {@link #parse} means none. */
    public static final class Transform {

        private final boolean inverse;
        private final double scale;
        private final double offset;

        private Transform(boolean inverse, double scale, double offset) {
            this.inverse = inverse;
            this.scale = scale;
            this.offset = offset;
        }

        public Object apply(Object value) {
            return inverse ? inverse(value) : affine(value, scale, offset);
        }
    }

    /**
     * Parses a transform string. Spaces are ignored (8.1).
     *
     * @return the transform, or {@code null} for the empty string (or null)
     * @throws ReconException if the string does not follow the grammar of 8.1
     */
    public static Transform parse(String transform) throws ReconException {
        if (transform == null) {
            return null;
        }
        String t = transform.replace(" ", "");
        if (t.isEmpty()) {
            return null;
        }
        if ("inv".equals(t)) {
            return new Transform(true, -1, 0);
        }
        Matcher m = AFFINE.matcher(t);
        if (m.matches()) {
            double scale = Double.parseDouble(m.group(1));
            double offset = Double.parseDouble(m.group(2));
            if (Double.isFinite(scale) && Double.isFinite(offset)) {
                return new Transform(false, scale, offset);
            }
        }
        throw new ReconException("Invalid transform \"" + transform + "\": expected inv or aff(scale,offset)");
    }

    /** True if the string is empty or a transform following the grammar of 8.1. */
    public static boolean isValid(String transform) {
        try {
            parse(transform);
            return true;
        } catch (ReconException ex) {
            return false;
        }
    }

    /** The transform a reader should apply: none, with a warning, for an invalid string (8.3). */
    private static Transform forReading(String transform) {
        try {
            return parse(transform);
        } catch (ReconException ex) {
            if (WARNED.add(transform)) {
                LOG.log(Level.WARNING, "{0}; values are returned untransformed", ex.getMessage());
            }
            return null;
        }
    }

    /** Applies a transform to one value (see the class comment). */
    public static Object apply(Object value, String transform) {
        Transform t = forReading(transform);
        return t == null ? value : t.apply(value);
    }

    /** Applies a transform to each value, into a new array (the input is not changed). */
    public static Object[] applyArray(Object[] values, String transform) {
        Transform t = forReading(transform);
        if (t == null) {
            return values;
        }
        Object[] out = new Object[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = t.apply(values[i]);
        }
        return out;
    }

    /**
     * Applies a transform to doubles, in place (booleans and other types
     * can't be in a double[], so inv is a negation).
     */
    public static double[] applyDoubles(double[] values, String transform) {
        Transform t = forReading(transform);
        if (t != null) {
            for (int i = 0; i < values.length; i++) {
                values[i] = t.inverse ? -values[i] : values[i] * t.scale + t.offset;
            }
        }
        return values;
    }

    /**
     * Applies a transform and returns the values as {@code c}, converting
     * numbers where that loses nothing (see {@link Collections#castArray}).
     *
     * @throws ReconException if a value can't be represented as {@code c},
     * such as the doubles {@code aff} gives read as {@code Integer}
     */
    public static <T> T[] applyArray(Class<T> c, Object[] values, String transform) throws ReconException {
        return Collections.castArray(c, applyArray(values, transform));
    }

    private static Object inverse(Object value) {
        if (value instanceof Boolean) {
            return !((Boolean) value);
        }
        if (value instanceof Double) {
            return -((Double) value);
        }
        if (value instanceof Float) {
            return -((Float) value);
        }
        if (value instanceof Integer || value instanceof Short || value instanceof Byte) {
            int v = ((Number) value).intValue();
            return v == Integer.MIN_VALUE ? (Object) (-(long) v) : (Object) (-v);
        }
        if (value instanceof Long) {
            long v = (Long) value;
            return v == Long.MIN_VALUE ? BigInteger.valueOf(v).negate() : (Object) (-v);
        }
        if (value instanceof BigInteger) {
            return ((BigInteger) value).negate();
        }
        return value;
    }

    private static Object affine(Object value, double scale, double offset) {
        if (value instanceof Number) {
            return ((Number) value).doubleValue() * scale + offset;
        }
        return value; // booleans and everything else
    }
}
