# Migrating from jrecon 1.x to 2.0

jrecon 2.0 is a clean break: new Maven coordinates, a new Java package, Java 17, and file
handling that follows the recon specification's clarifications (recon-spec
`CLARIFICATIONS.md`). 2.0 reads every file 1.x wrote. Files 2.0 writes follow the
clarified format, which older readers may not all accept: in particular 1.x cannot read
gzip-compressed melds (see "Compression" below).

## Coordinates and package

| | 1.x | 2.0 |
|---|---|---|
| Maven | `com.github.harmanpa:jrecon:v1.5.0` (JitPack) | `io.github.reconformat:jrecon:2.0.0` (Maven Central) |
| Repository | `https://jitpack.io` must be added | none: Maven Central is the default |
| Java package | `com.github.harmanpa.jrecon` | `io.github.reconformat.recon` |
| Module name | none | `io.github.reconformat.recon` (`Automatic-Module-Name`) |
| Java | 8 | 17 or later |

```xml
<dependency>
    <groupId>io.github.reconformat</groupId>
    <artifactId>jrecon</artifactId>
    <version>2.0.0</version>
</dependency>
```

Remove the `jitpack.io` repository if nothing else needs it. Then change the imports; the
subpackages (`csv`, `exceptions`, `io`, `utils`) keep their names:

```sh
grep -rl 'com\.github\.harmanpa\.jrecon' src | xargs sed -i 's/com\.github\.harmanpa\.jrecon/io.github.reconformat.recon/g'
```

(On macOS use `sed -i ''`.) Command lines change the same way, e.g.
`java -cp CP io.github.reconformat.recon.Dump FILE`.

jrecon 1.x stays available, unchanged, under its old coordinates: JitPack still serves
`com.github.harmanpa:jrecon:v1.5.0`. It will not receive fixes.

## API changes

- **CSV conversion moved.** `Meld.csv2wall`, `Meld.csv2meld` and the `default*Extractor` helpers
  are now in `csv.Csv` and take `java.util.function.Function` instead of Guava's. `commons-csv` is
  an optional dependency: add `org.apache.commons:commons-csv` to your build to use `Csv`.
- **No Guava, no Apache HttpClient.** Maps returned by jrecon are unmodifiable, keep insertion
  order and may hold `null` values (Guava's `ImmutableMap` could not, so metadata containing nil
  used to fail to read). `HttpRandomAccessResource` uses `java.net.http` (one shared client, or a
  `HttpClient` you pass in).
- **`utils.ExpandableByteBuffer` is gone.** The writers' buffer is now `utils.ByteAccumulator`
  (`ReconWriter.buffer`, for subclasses), a new class that grows by doubling. 1.x's class grew
  1 KiB at a time, and its origin and licence could not be established.
- **Codec.** `new MeldWriter(file, Codec.GZIP)`, `Codec.BZIP2` or `Codec.NONE`; the
  `boolean compressed` constructors remain (see below). `MeldReader.getCodec()` reports a file's.
- **Offsets and lengths are `long`.** `new MeldWriter(file, codec, single, large)`: `large`
  allows files of 4 GiB or more (without it, a block that would start at 4 GiB is refused before
  it is written); `single` stores floating-point data as float 32.
- **Values decode exactly.** Integers come back as `Integer`, `Long` or `BigInteger`, whichever
  fits (1.x truncated with `asInt`). `getSignal(name, c)` converts numbers to `c` only where
  nothing is lost, and throws otherwise. nil reads as `null`, binary as `byte[]`, and arrays in
  metadata as typed arrays (`Double[]`, `String[]`, ...) or `Object[]` when mixed.
- **New, additive:** `ReconTable.getDoubles`/`setDoubles` (no boxing); readers open a `File`,
  `Path`, `URI` (http(s) or file), `InputStream` (walls) or any `RandomAccessResource`;
  `ChannelRandomAccessResource` and `ByteArrayRandomAccessResource`; `size()` on resources;
  `WallReader.release(table)`; `Dump` (canonical JSON of a file); `Write` (recon-spec matrix
  scenarios).

## Behaviour changes

### Compression

- `compressed = true` in the older `MeldWriter` constructors now writes **gzip** (`comp "gzip"`);
  1.x wrote bzip2 (`comp true`). Readers that predate gzip, jrecon 1.x included, cannot read
  these files: write `Codec.BZIP2` for them.
- With gzip, columns of only floating-point values are **shuffled** (byte planes, `"f":
  "shuffle"` in their `toff` entry), which compresses better. `setShuffle(false)` before
  `finalizeDefinitions()` turns it off. bzip2 and uncompressed files are never shuffled.
- A meld whose `comp` names an **unknown codec**, or a variable with an unknown filter, still
  opens and its names and metadata read, but reading its data throws `ReconException` (1.x
  read `comp` as a boolean, so it could not open such a file at all).

### Aliases and transforms

- Aliases have no data of their own: a meld alias's `toff` entry shares its signal's offset and
  adds the transform, and `setSignal` on an alias is refused. `wall2meld` writes each column once
  (melds of walls with aliases are smaller).
- `WallReader` applies an alias's transform; 1.x looked it up under the wrong name and returned
  the signal's values untransformed.
- Transforms follow a strict grammar (`inv`, `aff(scale,offset)`, parsed independently of the
  locale). `aff` gives a `Double` for integer data and leaves booleans unchanged. `addAlias`
  refuses an invalid transform; readers log one once and return the values untransformed.

### Writing

- Meld objects are written: in 1.x an inverted check meant they never were. Objects are written
  at the first `flush()` after `finalizeDefinitions()`, and `wall2meld` carries them over.
- Headers omit empty optional maps and empty transforms, always carry `comp`, and mark offsets not
  yet written with a placeholder, so an unwritten column reads as missing rather than as offset 0.
- Tables, objects and metadata keep declaration order (1.x used hash order).
- `byte[]` is written as msgpack binary; `null`, booleans, any `Map`/`Collection` and mixed or
  nested arrays are accepted as metadata values.

### Reading

- Absent, nil and empty maps read alike; unknown and non-string keys are skipped.
- A wall that ends in an incomplete or damaged entry reads up to the last complete one, logs a
  warning and reports `isTruncated()`.
- `WallReader` indexes the file once and decodes a table's columns together on first use: reading
  every variable of a 100 000-row wall went from about 10 s to about 1 s.
- Over HTTP, the first 64 KiB are fetched once and kept (a meld header is usually one request), a
  server that ignores `Range` is handled, and reads beyond 2 GiB request the right bytes.

### Dependencies

`msgpack-core` 0.9.12 and `commons-compress` 1.28.0 (1.x had 0.8.16 and 1.18, which has known
denial-of-service vulnerabilities). Guava, Apache HttpClient and jdsres are gone; `commons-csv`
1.14.1 is optional.
