/*
 * The MIT License
 *
 * Copyright 2014 CyDesign Limited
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
package com.github.harmanpa.jrecon.utils;

import com.github.harmanpa.jrecon.exceptions.ReconException;
import java.lang.reflect.Array;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Small collection helpers that replace Guava. Maps keep insertion order
 * (as Guava's ImmutableMap did) and, unlike it, accept null values.
 */
public final class Collections {

    private Collections() {
    }

    /** An unmodifiable copy that keeps the source's iteration order. */
    public static <K, V> Map<K, V> copyOf(Map<? extends K, ? extends V> map) {
        return java.util.Collections.unmodifiableMap(new LinkedHashMap<>(map));
    }

    /** An empty unmodifiable map. */
    public static <K, V> Map<K, V> emptyMap() {
        return java.util.Collections.emptyMap();
    }

    /** Wraps a map being built in place as unmodifiable. */
    public static <K, V> Map<K, V> unmodifiable(LinkedHashMap<K, V> map) {
        return java.util.Collections.unmodifiableMap(map);
    }

    /** A modifiable set with the iterable's elements, in order. */
    public static <T> Set<T> linkedSet(Iterable<? extends T> items) {
        Set<T> out = new LinkedHashSet<>();
        items.forEach(out::add);
        return out;
    }

    /** A new array of the given component type. */
    @SuppressWarnings("unchecked")
    public static <T> T[] newArray(Class<T> type, int length) {
        return (T[]) Array.newInstance(type, length);
    }

    /**
     * The values as an array of {@code c}. A value already of that class (or
     * nil) is kept; a number is converted only to {@code Double}, {@code Float}
     * or {@code Number}, or, if it is an integer in range, to {@code Long} or
     * {@code Integer}.
     *
     * @throws ReconException for a value that can't be represented as {@code c}
     */
    @SuppressWarnings("unchecked")
    public static <T> T[] castArray(Class<T> c, Object[] values) throws ReconException {
        if (c == Object.class || c.isInstance(values)) {
            return (T[]) values;
        }
        T[] out = newArray(c, values.length);
        for (int i = 0; i < values.length; i++) {
            out[i] = cast(c, values[i]);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static <T> T cast(Class<T> c, Object value) throws ReconException {
        if (value == null || c.isInstance(value)) {
            return (T) value;
        }
        if (value instanceof Number) {
            Number n = (Number) value;
            if (c == Double.class) {
                return (T) Double.valueOf(n.doubleValue());
            }
            if (c == Float.class) {
                return (T) Float.valueOf(n.floatValue());
            }
            boolean integral = value instanceof Integer || value instanceof Long
                    || value instanceof Short || value instanceof Byte || value instanceof java.math.BigInteger;
            if (integral && c == Long.class && (!(value instanceof java.math.BigInteger) || ((java.math.BigInteger) value).bitLength() < 64)) {
                return (T) Long.valueOf(n.longValue());
            }
            if (integral && c == Integer.class && (!(value instanceof java.math.BigInteger) || ((java.math.BigInteger) value).bitLength() < 32)
                    && n.longValue() >= Integer.MIN_VALUE && n.longValue() <= Integer.MAX_VALUE) {
                return (T) Integer.valueOf(n.intValue());
            }
        }
        throw new ReconException("Cannot read " + value + " (" + value.getClass().getSimpleName() + ") as " + c.getSimpleName());
    }

    /**
     * Numbers as doubles; nil is NaN.
     *
     * @throws ReconException for a value that is not a number (booleans
     * included)
     */
    public static double[] toDoubles(Object[] values, String what) throws ReconException {
        double[] out = new double[values.length];
        for (int i = 0; i < values.length; i++) {
            Object v = values[i];
            if (v == null) {
                out[i] = Double.NaN;
            } else if (v instanceof Number) {
                out[i] = ((Number) v).doubleValue();
            } else {
                throw new ReconException(what + " holds " + v + " (" + v.getClass().getSimpleName() + "), which is not a number");
            }
        }
        return out;
    }
}
