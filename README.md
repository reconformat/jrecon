jrecon
======

Web and network friendly simulation data formats, Java interface.

```xml
<dependency>
    <groupId>io.github.reconformat</groupId>
    <artifactId>jrecon</artifactId>
    <version>2.0.0</version>
</dependency>
```

Java package `io.github.reconformat.recon`. jrecon 2.0 replaces 1.x
(`com.github.harmanpa:jrecon`, package `com.github.harmanpa.jrecon`, on JitPack): see
[MIGRATING.md](MIGRATING.md) for the new coordinates, the import change and what behaves
differently.

See also:
* Specification: https://github.com/reconformat/recon-spec
* Python interface: https://github.com/reconformat/pyrecon
* C interface: https://github.com/reconformat/crecon

## Building

Requires Java 17 or later. The Maven Wrapper fetches Maven itself:

```
./mvnw verify                             # build and test
```

jrecon depends on `msgpack-core` and `commons-compress` (bzip2, for compressed melds written by
older tools; gzip uses `java.util.zip`). CSV conversion
(`io.github.reconformat.recon.csv.Csv`) also needs `org.apache.commons:commons-csv`, which is an
optional dependency: add it to your own build to use that class.

The tests include every conformance fixture from
[recon-spec](https://github.com/reconformat/recon-spec). `io.github.reconformat.recon.Dump FILE`
prints a file as the fixtures' canonical JSON, so recon-spec's checker can also run jrecon directly:

```
./mvnw -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt
python ../recon-spec/tools/check.py java -cp "target/classes:$(cat target/cp.txt)" io.github.reconformat.recon.Dump
```

(On Windows, separate the classpath with `;`.)

`io.github.reconformat.recon.Write SCENARIO OUT` writes a scenario of recon-spec's read/write matrix
(`matrix/README.md`) as a wall (`OUT` ending in `.wll`) or a meld, so the matrix can check that
every implementation reads what jrecon writes. It exits 3 for float 32 in a wall, or for float 32
in only some of a meld's columns: jrecon's `single` applies to a whole meld.

## Usage

```java
// Read a meld: a file, or a URL read with HTTP Range requests (one per variable)
try (MeldReader meld = new MeldReader(URI.create("https://example.com/results.mld"))) {
    ReconTable table = meld.getTables().get("T");
    double[] speed = table.getDoubles("speed");     // aliases come back transformed
    Object[] mode = table.getSignal("mode");        // any type
}

// Write a wall while a simulation runs, then convert it to a meld
try (WallWriter wall = new WallWriter(new File("run.wll"))) {
    ReconTable t = wall.addTable("T", "time", "x");
    t.addAlias("minus_x", "x", "inv");
    wall.finalizeDefinitions();
    t.addRow(0.0, 1.5);
    wall.flush();
}
Meld.wallToMeld(new File("run.wll"), new File("run.mld"));
```

`new MeldWriter(file, compressed, single, large)` writes a meld directly: `single` stores float 32
data, `large` allows files of 4 GiB or more.

### Compressed melds

A meld's blocks can be compressed (recon-spec CLARIFICATIONS.md section 7). Choose the codec with
`Codec`:

```java
new MeldWriter(file, Codec.GZIP)                     // comp "gzip": the default for compression
new MeldWriter(file, Codec.BZIP2, single, large)     // comp true: for readers that predate gzip
new MeldWriter(file, Codec.GZIP).setShuffle(false)   // gzip without the shuffle filter
```

`compressed = true` in the older constructors means gzip (jrecon used to write bzip2). With gzip,
every column whose values are all floats (anything written with `setDoubles`, or a `setSignal`
column of only `Double`/`Float`) is shuffled first: its records are stored as byte planes, which
compresses floating-point data better, and its `toff` entry (and its aliases') carries
`"f": "shuffle"`. Turn this off with `setShuffle(false)` before `finalizeDefinitions()`. Neither
bzip2 nor uncompressed files are ever shuffled.

Readers decompress gzip and bzip2 and undo the shuffle filter. A meld whose `comp` names any other
codec opens, and its names and metadata can be read, but reading its data throws a
`ReconException` naming the codec (`MeldReader.getCodec()` is null for it); so does a variable with
a filter other than `shuffle`.


# Recon File Format

The goal of the `recon` file format (or more precisely, suite of file
formats) is to provide a compact format for storing (typically
time-series oriented) simulation data in a network friendly way.
Along the way, we've added support for embedding metadata at the file,
table, object and signal level as well.

Obviously compactness is important to keep the size of files down.
Disk space is less an issue these days than it has been in the past.
Nevertheless, one our requirements was to be competitive in terms of
how much disk space is required to store signals.

In trying to develop a network friendly format, we quickly found
ourselves facing two conflicting goals.  On the one hand, we wanted
the ability to stream data from simulations to files.  This meant,
essentially, having a format that was "append friendly".  On the other
hand, we wanted a format where data for an individual signal could be
accomplished with a "single" read (i.e. single request over the
network).  Note, our definition of "single" has some caveats.

We recognized that we could not accomplish this goal with a single
format (at least not without making the implementation extremely
complicated and involving lots of extra writes).  So we opted to
specify to file formats that could easily be converted.

## The "Wall" Format

The wall format is the "append friendly" format.  You can think of the
wall format as a series of "bricks" being laid down.  Each "brick"
represents some data being added to the file.  One of the nice
advantages of this format is that it allows concurrent writing to
multiple tables of data.  So in a simulation where different results
are reported at different intervals, this file format can be used to
append different results to different tables.  In other words, it
supports appending to multiple tables, not just one.

## The "Meld" Format

The meld format is mainly an archival format.  It rearranges the data
so that individual signals can be easily extracted.  This is what
enables data to be extracted with a minimal number of "reads" from the
data source.  The key issue with reads is the case where the data is
being read over a network.

As simulation moves to cloud based systems, it will be come
increasingly cumbersome to move entire files back and forth between
the cloud and the desktop/browser.  Having a format that supports
"pulling" just the information that is required on demand facilitates
utilizing cloud/remote storage solutions which will lead to more
responsive interfaces and better data management practices and
capacity.  The meld format is designed for this use case.


# Licence

jrecon is released under the MIT licence ([LICENSE](LICENSE)):

- Copyright (c) 2014-2016 CyDesign Limited (the original implementation)
- Copyright (c) 2026 CAE Tech Limited (the 2.0 modernisation)

Third-party code and dependencies:

- `utils/ExpandableByteBuffer.java` is derived from `ExpandableByteBuffer` by Martin Tuskevicius
  (2010, [DudeMartin](https://github.com/DudeMartin)), adapted for jrecon in 2014 and kept with
  his `@author` tag. Where the original was published, and under what terms, was not recorded; the
  MIT notice covers the changes made for jrecon.
- `mvnw` and `mvnw.cmd`, the Maven Wrapper scripts, are from the Apache Maven project under the
  Apache License 2.0 and keep their own headers. They are build tools, not part of the jar.
- Runtime dependencies: `org.msgpack:msgpack-core` (Apache License 2.0) and
  `org.apache.commons:commons-compress` (Apache License 2.0; it brings commons-codec, commons-io
  and commons-lang3, all Apache License 2.0).
- Optional: `org.apache.commons:commons-csv` (Apache License 2.0), only for `csv.Csv`.

# Releasing

Releases go to Maven Central through the [Central Portal](https://central.sonatype.com).
Pushing a tag `v<version>` that matches the POM's `<version>` runs
`.github/workflows/release.yml`: it builds and tests on Java 17, signs the jar, sources jar,
javadoc jar and POM with GPG, publishes them (`./mvnw -P release deploy`, using
`central-publishing-maven-plugin`), and makes a GitHub release with the jars. The `release`
profile is the only place signing and publishing happen; ordinary builds and CI never need GPG or
credentials. To check the release artifacts locally without signing:

```
./mvnw -P release -Dgpg.skip verify     # target/jrecon-<version>{,-sources,-javadoc}.jar
```

One-time setup, by an owner of the reconformat GitHub organisation:

1. Sign in to https://central.sonatype.com (a GitHub login works) and add the namespace
   `io.github.reconformat`. Verify it as the portal instructs for a GitHub organisation: create a
   temporary public repository in the reconformat organisation named with the verification key
   it shows, press Verify, then delete the repository.
2. In the portal, under your account, generate a user token. It is a username and a password
   pair (not your login).
3. Create a GPG signing key (`gpg --full-generate-key`, RSA 4096 or ed25519, with a passphrase),
   and publish its public key to a keyserver Central checks, e.g.
   `gpg --keyserver keyserver.ubuntu.com --send-keys KEYID`.
4. Add four repository secrets to reconformat/jrecon (Settings, Secrets and variables, Actions):
   - `CENTRAL_USERNAME`: the token's username
   - `CENTRAL_TOKEN`: the token's password
   - `GPG_PRIVATE_KEY`: the output of `gpg --armor --export-secret-keys KEYID`
   - `GPG_PASSPHRASE`: the key's passphrase

Then, for each release: set `<version>` in `pom.xml` (and the version in this README and
MIGRATING.md), merge, and push the tag from master, e.g. `git tag v2.0.0 && git push origin v2.0.0`.
The workflow publishes automatically once the Central Portal has validated the deployment;
the artifacts appear on Maven Central within about half an hour.
