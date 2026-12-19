# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

`jrecon` is the Java implementation of the recon `wall` and `meld` simulation-results formats.
The format specification lives in `../recon-spec/SPEC.md` plus the normative `../recon-spec/CLARIFICATIONS.md` (github.com/reconformat/recon-spec).
Sibling implementations: `../pyrecon` (reference), `../crecon` (C).

## Commands

```
./mvnw -B verify                              # build + tests (Maven 3.9.16 via the wrapper)
./mvnw -B verify -DexcludedGroups=network     # without the test that reads from GitHub
./mvnw -B test -Dtest=WallTest                # one test class
./mvnw -B test -Dtest=WallTest#readsCreconWall  # one test
```

- Java 17+ (`maven.compiler.release` 17); CI (`.github/workflows/ci.yml`) builds on JDK 17, 21
  and 25 (Linux) and 21 (Windows).
- Tests are JUnit Jupiter (JUnit 6 BOM). The enforcer bans `junit:junit` and the vintage engine:
  a JUnit 4 test would compile and then silently not run. It also requires pinned plugin versions
  (`pluginManagement`), Java 17 and Maven 3.9.
- Tests assert values (the original ones only printed). `MeldRemoteReadTest` is tagged `network`
  (reads `fullRobot.mld` from raw.githubusercontent.com). `WallTest.appliesAliasTransforms` is
  `@Disabled`: `WallReader` looks an alias's transform up under its base signal's name and so never
  applies it; it is fixed with the `wall2meld` rework in J3, which must then enable the test.
- The `jdsres` test dependency comes from jitpack.io (J2 replaces it).

## Architecture

Package `com.github.harmanpa.jrecon` (published via jitpack as `com.github.harmanpa:jrecon`).

- `ReconFile` - common abstract API: tables, objects, file metadata, `finalizeDefinitions()`, `flush()`.
- `ReconWriter` / `ReconReader` - shared writer/reader bases. Writers build everything in an
  8 MB-initial `ExpandableByteBuffer` and pack msgpack by hand with `MessageBufferPacker`;
  `objectToValue` maps Java types (boxed/primitive numbers, String, Map, arrays) to msgpack values.
  Readers parse the header lazily on first access (`readHeader`).
- `WallWriter` / `WallReader` - wall format. `WallReader` reads the whole entry stream into memory
  (`List<Row>`) on first data access.
- `MeldWriter` / `MeldReader` - meld format. `MeldWriter` writes the header once with
  5-byte-per-integer worst-case padding (`writeIntegerByteDifference`) and rewrites it in place via
  `RandomAccessFile` as columns are written. `MeldReader` reads through a `RandomAccessResource`
  (`io/FileRandomAccessResource`, `io/HttpRandomAccessResource` using HTTP Range requests).
- `Meld` - converters: `wall2meld`, `csv2wall`, `csv2meld` (+ `main` for wall->meld).
- `utils/Transforms` (`inv`, `aff(s,o)`), `utils/Compression` (bz2 via commons-compress).
- Tables are created with their signal list up front (`addTable(name, signals...)`); in the meld
  writer an alias is stored as an extra signal with a transform.

## Known spec deviations (verify against SPEC.md before relying on behaviour)

- Meld header is written **without the `comp` key**; Python's reader requires it.
- `"t": ""` is written for untransformed variables and `vmeta` holds an (often empty) entry for
  every signal; the spec says optional keys are omitted.
- Wall `vmeta` is only written for signals, so alias metadata is lost.
- `Meld.wall2meld` reads alias data with the transform already applied, then stores it again with
  the transform string, so aliases are transformed twice on read (and their data duplicated).
- Offsets/lengths are `int` (2 GiB limit); `valueToObject` truncates integers with `asInt()`;
  `arrayToObject` switches on the array's own type, so non-nested arrays inside maps fail.
- `Transforms` parses numbers with a locale-dependent `NumberFormat` and throws on unknown
  transforms (spec: ignore and warn).

## Fixtures

`src/test/resources/samples/`: `fullRobot.mld` (written by pyrecon), `test.wll` (written by crecon,
100 000 rows), `broken_test.wll` (corrupt entry length after the first entry). These are
cross-implementation fixtures.

The work plan for modernising all implementations is in `../PLAN.md`.
