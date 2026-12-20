/*
 * Copyright (c) 2026 CAE Tech Limited
 * SPDX-License-Identifier: MIT
 */
package io.github.reconformat.recon;

/**
 * How a meld's data blocks are stored: its header's {@code comp}
 * (CLARIFICATIONS.md section 7).
 */
public enum Codec {
    /** Uncompressed msgpack: {@code comp} false. */
    NONE,
    /**
     * Each block an independent gzip member (RFC 1952): {@code comp "gzip"}.
     * Every current reader supports it, and floating-point columns can be
     * shuffled (7.7) first.
     */
    GZIP,
    /**
     * Each block an independent bzip2 stream: {@code comp true}. What older
     * writers (pyrecon, earlier jrecon) used; for readers that predate gzip.
     */
    BZIP2
}
