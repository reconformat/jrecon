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
  (reads `fullRobot.mld` from raw.githubusercontent.com). `ConformanceTest` checks the raw header
  msgpack jrecon writes against CLARIFICATIONS.md and reads a hand-built header full of nils and
  unknown keys.
- Dependencies: `msgpack-core` and `commons-compress` (bz2; it brings commons-codec, -io and
  -lang3). `commons-csv` is `optional`, used only by `csv/Csv`; a second Surefire execution
  (`without-commons-csv`) runs the other tests with it off the classpath, so nothing else may
  reference it. No Guava (helpers in `utils/Collections`: insertion-ordered, null-tolerant
  unmodifiable maps) and no Apache HttpClient.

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
  5 bytes reserved per offset (`writeOffset`) and rewrites it in place via
  `RandomAccessFile` as columns are written. `MeldReader` reads through a `RandomAccessResource`
  (`io/FileRandomAccessResource`, `io/HttpRandomAccessResource`: JDK `java.net.http`, one shared
  client or one passed in, Range requests, redirects followed, a 200 (Range ignored) handled).
  `io/HttpRandomAccessResourceTest` uses an in-process `com.sun.net.httpserver` server.
- `Meld` - `wall2meld` (+ `main` for wall->meld). `csv/Csv` - `csv2wall`, `csv2meld` (needs commons-csv).
- `utils/Transforms` (`inv`, `aff(s,o)`), `utils/Compression` (bz2 via commons-compress).
- Tables are created with their signal list up front (`addTable(name, signals...)`). Aliases
  (`addAlias`) live in `ReconTableWriter` for both formats and have no data of their own: a meld
  alias's `toff` entry repeats its signal's `i`/`l` and adds `t`, and `setSignal` on an alias is
  refused. `getVariables()` is signals then aliases. `Meld.wall2meld` writes each signal's column
  once and declares the aliases.

## Format behaviour (follows ../recon-spec/CLARIFICATIONS.md)

- Writers omit empty optional maps (`fmeta`, `tmeta`, `vmeta`, `als`, `ometa`), `vmeta` entries
  with no metadata and an empty transform; meld headers always carry `comp`. Metadata of aliases is
  written in both formats. Metadata values may be nil, booleans, any `Map`/`Collection`, and
  arrays of mixed or nested values.
- Unwritten meld offsets are the placeholder string `"\0\0\0\0"` (5 bytes, as large as any
  offset below 4 GiB), so a column or object never written reads as missing data (6.4) rather than
  pointing at offset 0.
- Readers (`ReconReader.readKey`/`readMapHeader`/`readOffset`/...) treat absent, nil and `{}`
  alike, skip unknown keys and non-string keys, and read `comp` as false unless it is `true`.
- Cross-check: files written by jrecon read identically with `recon dump` (pyrecon) and
  `../recon-spec/tools/reference_reader.py`.

## Known spec deviations (J4 and later; verify against SPEC.md before relying on behaviour)

- `MeldObjectWriter.writeData` and `MeldTableWriter.setSignal` have inverted "already written"
  checks, and `flush()` only writes objects that already have an offset: **meld objects are never
  written** (they read as missing data). J4.
- Offsets/lengths are `int` (2 GiB limit; larger offsets are refused on read); `valueToObject`
  truncates integers with `asInt()`; `arrayToObject` switches on the array's own type, so
  non-nested arrays inside maps fail. J4.
- `Transforms` parses numbers with a locale-dependent `NumberFormat` and throws on unknown
  transforms (spec: ignore and warn). J4.

## Fixtures

`src/test/resources/samples/`: `fullRobot.mld` (written by pyrecon), `test.wll` (written by crecon,
100 000 rows), `broken_test.wll` (corrupt entry length after the first entry). These are
cross-implementation fixtures.

The work plan for modernising all implementations is in `../PLAN.md`.
