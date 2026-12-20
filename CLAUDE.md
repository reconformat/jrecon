# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

`jrecon` is the Java implementation of the recon `wall` and `meld` simulation-results formats.
The format specification lives in `../recon-spec/SPEC.md` plus the normative `../recon-spec/CLARIFICATIONS.md` (github.com/reconformat/recon-spec).
Sibling implementations: `../pyrecon` (reference), `../crecon` (C).

## Commands

```
./mvnw -B verify                              # build + tests (Maven 3.9.16 via the wrapper)
./mvnw -B test -Dtest=WallTest                # one test class
./mvnw -B test -Dtest=WallTest#readsCreconWall  # one test
```

Tests need no network: HTTP is tested against an in-process server.

`verify` also builds the sources and javadoc jars (Maven Central needs both), so a javadoc error
(doclint, minus missing comments) fails the build.

- Java 17+ (`maven.compiler.release` 17); CI (`.github/workflows/ci.yml`) builds on JDK 17, 21
  and 25 (Linux) and 21 (Windows).
- Tests are JUnit Jupiter (JUnit 6 BOM). The enforcer bans `junit:junit` and the vintage engine:
  a JUnit 4 test would compile and then silently not run. It also requires pinned plugin versions
  (`pluginManagement`), Java 17 and Maven 3.9.
- Tests assert values (the original ones only printed). `FixturesTest` runs every recon-spec
  conformance fixture (below) through `Dump` and compares as `tools/compare.py` does (`Json` is a
  small test-only parser and that comparison, so no JSON library). `ConformanceTest` checks the raw header
  msgpack jrecon writes against CLARIFICATIONS.md and reads a hand-built header full of nils and
  unknown keys. `CorrectnessTest` covers value decoding, transforms, meld objects, float 32, large
  melds (offsets beyond 4 GiB via a virtual `RandomAccessResource`) and truncated walls.
  `CodecTest` covers gzip, bzip2, the shuffle filter and refusing unknown codecs and filters.
- Dependencies: `msgpack-core` and `commons-compress` (bzip2; it brings commons-codec, -io and
  -lang3; gzip is `java.util.zip`). It stays a required dependency: every compressed meld jrecon
  wrote before gzip is bzip2. `commons-csv` is `optional`, used only by `csv/Csv`; a second Surefire execution
  (`without-commons-csv`) runs the other tests with it off the classpath, so nothing else may
  reference it. No Guava (helpers in `utils/Collections`: insertion-ordered, null-tolerant
  unmodifiable maps) and no Apache HttpClient.

## Architecture

Package `io.github.reconformat.recon`, Maven `io.github.reconformat:jrecon` 2.x on Maven Central.
1.x was `com.github.harmanpa.jrecon` / `com.github.harmanpa:jrecon` on JitPack; `MIGRATING.md`
lists everything that changed since 1.5 (keep it current when behaviour changes before a release).

- `ReconFile` - common abstract API: tables, objects, file metadata, `finalizeDefinitions()`, `flush()`.
- `ReconWriter` / `ReconReader` - shared writer/reader bases. Writers build everything in an
  8 MB-initial `utils/ByteAccumulator` (grows by doubling; it replaced
  1.x's `ExpandableByteBuffer`, whose origin and licence were unknown) and pack msgpack by hand with `MessageBufferPacker`;
  `objectToValue` maps Java types (numbers incl. `BigInteger`, booleans, String, `byte[]` as
  binary, any `Map`/`Collection`, arrays, nil) to msgpack values.
  Readers parse the header lazily on first access (`readHeader`).
- `WallWriter` / `WallReader` - wall format. `WallReader` keeps no entries: on first data access it
  scans the file once (1 MiB `Window`s over the resource) and indexes each table's and object's
  entry offsets (`Entries`); the first read of one of a table's variables decodes all of that
  table's columns in one pass into `Column`s (`double[]`/`long[]` while the values allow, else
  `Object[]`). `release(table)` frees them; `wall2meld` releases each table after writing it.
  Sources: `File`, `Path`, `URI` (http(s) or file), `InputStream` (read whole into memory) or any
  `RandomAccessResource`.
- `MeldWriter` / `MeldReader` - meld format. `MeldWriter(file, codec, single, large)` (`Codec`
  NONE/GZIP/BZIP2; the old `boolean compressed` constructors map true to GZIP) writes
  the header once with 5 bytes reserved per offset (9 with `large`; `writeOffset`) and rewrites it
  in place via `RandomAccessFile` as columns are written. Without `large`, a block that would start
  at or be 4 GiB or more is refused before it is written (`checkSize`). `single` stores
  floating-point column data as float 32; the header keeps float 64. Each column is written once;
  objects are written at the first `flush()` after `finalizeDefinitions()`. `MeldReader` reads
  through a `RandomAccessResource` (`File`/`Path`/`URI` constructors).
- `io/` resources: `ChannelRandomAccessResource` (a `Path` opened read-only, or any
  `SeekableByteChannel`; positional reads on a `FileChannel`), `ByteArrayRandomAccessResource`,
  `FileRandomAccessResource` (legacy `RandomAccessFile`, opens read-write when it can: readers no
  longer use it), `HttpRandomAccessResource` (JDK `java.net.http`, one shared client or one passed
  in; the first read near the start prefetches 64 KiB and keeps them, so a meld header is usually
  one request; a 200 (Range ignored) keeps the whole body; 416 reads as end of file).
  `size()` is -1 where unknown. `io/HttpRandomAccessResourceTest` uses an in-process
  `com.sun.net.httpserver` server and counts requests.
- Primitive paths: `ReconTable.getDoubles(variable)` (integers converted, nil → NaN, other
  values refused; the meld and wall readers decode without boxing) and `setDoubles` (meld writer
  packs directly, float 32 with `single`). Both are default methods on `ReconTable`.
- No `module-info.java`: msgpack-core 0.9.12 declares no module name, so the jar carries
  `Automatic-Module-Name: io.github.reconformat.recon` instead.
- `Dump` - canonical JSON of a wall or meld (recon-spec fixtures/README.md); `Dump.open(path)`
  picks the reader from the identifier. `main` makes jrecon a `tools/check.py` reader:
  `python ../recon-spec/tools/check.py java -cp CLASSPATH io.github.reconformat.recon.Dump`.
- `Meld` - `wall2meld` (+ `main` for wall->meld). `csv/Csv` - `csv2wall`, `csv2meld` (needs commons-csv).
- `utils/Transforms` (`inv`, `aff(s,o)`), `utils/Compression` (bzip2 via commons-compress, gzip,
  and the 7.7 `shuffle`/`unshuffle` filter).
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
  alike, skip unknown keys and non-string keys. `comp` (section 7): nil/false/absent uncompressed,
  `true` bzip2, `"gzip"` gzip; any other value is an unknown codec (`getCodec()` null): the header
  reads, data reads throw (`ReconReader.dataCodec`). A toff entry's `f` is read per variable:
  `shuffle` is undone after decompression, any other filter (or a filter without a string `comp`)
  makes that variable's data unreadable.
- With gzip, `MeldWriter` shuffles columns of only floats (`setDoubles`, or `setSignal` of only
  `Double`/`Float`) unless `setShuffle(false)`; never with bzip2. The header reserves 10 bytes
  (`"f": "shuffle"`) in every toff entry while a column may still be shuffled, so the header size
  never changes when it is rewritten; an alias carries its signal's `f`.
- Cross-check: files written by jrecon read identically with `recon dump` (pyrecon) and
  `../recon-spec/tools/reference_reader.py`.

- Values read: nil → null, integers → `Integer`, `Long` or `BigInteger` (smallest that fits),
  floats → `Double`, binary → `byte[]`. Arrays become `Boolean[]`/`Double[]`/`Integer[]`/
  `Long[]`/`String[]` when uniform, else `Object[]`. `getSignal(name, c)` converts numbers to `c`
  only where nothing is lost (`Collections.castArray`), else throws.
- Offsets and lengths are `long`; a single block must be under 2 GiB to be read into an array.
- `utils/Transforms` follows section 8: strict 8.1 grammar (spaces ignored, `Double.parseDouble`),
  `aff` gives a `Double` for any number and leaves booleans unchanged, `inv` is logical not on
  booleans. Readers log an invalid transform once (java.util.logging) and return the values
  untransformed; `addAlias` refuses one.
- `WallReader` stops after the last complete entry when the file ends in an incomplete or
  undecodable one, logs a warning and sets `isTruncated()` (section 9). Short reads are looped
  (resources return short counts only at end of file).

## Fixtures

`src/test/resources/fixtures/` is a verbatim copy of recon-spec's `fixtures/` (from recon-spec 7e7793b, 23 fixtures;
refresh it with `cp -r ../recon-spec/fixtures/. src/test/resources/fixtures/` when recon-spec
changes). Its `legacy-pyrecon-py2-meld/fullRobot.mld` (written by pyrecon) is also the meld the
other tests read.

`src/test/resources/samples/`: `test.wll` (written by crecon, 100 000 rows) and `broken_test.wll`
(its first entry's length is 0, so no rows can be read and it reads as truncated).

## Licence

MIT, two holders in `LICENSE`: CyDesign Limited (2014-2016) and CAE Tech Limited (2026). Source
files with the CyDesign header keep it and carry a `Copyright (c) 2026 CAE Tech Limited` line
once changed in the modernisation; files new since then have the short CAE Tech header with
`SPDX-License-Identifier: MIT` (copy it from `Codec.java`). `mvnw`/`mvnw.cmd` are Apache-2.0 and
keep their headers. The POM's `<licenses>`, `<organization>` and `<developers>` say the same.

## Releasing

`.github/workflows/release.yml` runs on a `v*` tag that must equal the POM `<version>`:
`./mvnw -P release deploy` on Java 17 signs with GPG (`maven-gpg-plugin`, passphrase in
`MAVEN_GPG_PASSPHRASE`) and publishes through the Central Portal (`central-publishing-maven-plugin`,
server id `central`, `autoPublish`), then `gh release create` attaches the jars. Signing and
publishing exist only in the `release` profile. Secrets: `CENTRAL_USERNAME`, `CENTRAL_TOKEN`
(a Central Portal user token), `GPG_PRIVATE_KEY`, `GPG_PASSPHRASE`; the one-time setup is in
the README. Dry run: `./mvnw -P release -Dgpg.skip verify`. Never run `deploy` locally.

recon-spec's matrix workflow (`../recon-spec/.github/workflows/matrix.yml`) runs
`io.github.reconformat.recon.Write` and `.Dump` from jrecon master.

The work plan for modernising all implementations is in `../PLAN.md`.
