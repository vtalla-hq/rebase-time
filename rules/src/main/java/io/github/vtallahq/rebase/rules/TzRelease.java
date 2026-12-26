package io.github.vtallahq.rebase.rules;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.zone.ZoneRules;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * One IANA tzdata release, compiled from its official source archive. Never consults the JVM's own
 * timezone data, so any number of releases can be held side by side.
 */
public final class TzRelease {
  /** Every data file IANA's default build uses. "backzone" is deliberately left out, as there. */
  private static final List<String> SOURCES =
      List.of(
          "africa",
          "antarctica",
          "asia",
          "australasia",
          "europe",
          "northamerica",
          "southamerica",
          "etcetera",
          "factory",
          "backward");

  private static final int TAR_BLOCK = 512;

  private final String version;
  private final Instant publishedAt;
  private final Map<String, ZoneRules> zones;

  private TzRelease(String version, Instant publishedAt, Map<String, ZoneRules> zones) {
    this.version = version;
    this.publishedAt = publishedAt;
    this.zones = zones;
  }

  /** Versions shipped inside this jar, oldest first. */
  public static List<String> bundledVersions() {
    return List.copyOf(bundledChecksums().keySet());
  }

  /** Loads a release shipped inside this jar. */
  public static TzRelease bundled(String version) {
    String sha256 = bundledChecksums().get(version);
    if (sha256 == null) {
      throw new IllegalArgumentException("tzdata " + version + " is not bundled");
    }
    return parse(resource("tzdata" + version + ".tar.gz"), sha256);
  }

  /** Loads an official tzdataXXXX.tar.gz, refusing it unless its SHA-256 matches. */
  public static TzRelease load(Path archive, String sha256) throws IOException {
    return parse(Files.readAllBytes(archive), sha256);
  }

  static TzRelease parse(byte[] archive, String sha256) {
    String actual = sha256(archive);
    if (!actual.equalsIgnoreCase(sha256)) {
      throw new IllegalArgumentException(
          "Checksum mismatch: expected " + sha256 + " but archive is " + actual);
    }
    return fromFiles(untar(archive));
  }

  static TzRelease fromFiles(Map<String, String> files) {
    for (String required : List.of("version", "NEWS")) {
      if (!files.containsKey(required)) {
        throw new IllegalArgumentException("Not a tzdata archive: no " + required + " file");
      }
    }
    String version = files.get("version").strip();
    TzSource source = new TzSource();
    for (String name : SOURCES) {
      if (!files.containsKey(name)) {
        throw new IllegalArgumentException("Not a tzdata archive: no " + name + " file");
      }
      source.parse(files.get(name));
    }
    return new TzRelease(version, publishedAt(version, files.get("NEWS")), source.compile());
  }

  public String version() {
    return version;
  }

  /** Release time from the archive's own NEWS file. */
  public Instant publishedAt() {
    return publishedAt;
  }

  public Set<String> zoneIds() {
    return Collections.unmodifiableSet(zones.keySet());
  }

  /** Rules for a zone or link name, or empty if this release does not know it. */
  public Optional<ZoneRules> rules(String zoneId) {
    return zoneId == null ? Optional.empty() : Optional.ofNullable(zones.get(zoneId));
  }

  @Override
  public String toString() {
    return "tzdata " + version;
  }

  /**
   * The date in the topmost NEWS heading. Its version is not compared, because the official 2026b
   * archive heads its own entry "Release 2026a".
   */
  private static Instant publishedAt(String version, String news) {
    Matcher m =
        Pattern.compile("\\A[^\n]*\\n+Release \\S+ - (\\S+ \\S+ \\S+)\\s*\\n").matcher(news);
    if (!m.find()) {
      throw new IllegalArgumentException("NEWS does not open with a release date for " + version);
    }
    return OffsetDateTime.parse(m.group(1), DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss xx"))
        .toInstant();
  }

  private static Map<String, String> bundledChecksums() {
    Map<String, String> byVersion = new TreeMap<>();
    new String(resource("SHA256SUMS"), StandardCharsets.US_ASCII)
        .lines()
        .map(line -> line.split("\\s+"))
        .forEach(f -> byVersion.put(f[1].replaceAll("^tzdata|\\.tar\\.gz$", ""), f[0]));
    return byVersion;
  }

  private static byte[] resource(String name) {
    try (InputStream in = TzRelease.class.getResourceAsStream("/tzdata/" + name)) {
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * Reads regular files from a tar.gz. tzdata archives use short names, so plain ustar is enough.
   */
  private static Map<String, String> untar(byte[] archive) {
    Map<String, String> files = new HashMap<>();
    try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(archive))) {
      for (byte[] h = in.readNBytes(TAR_BLOCK);
          h.length == TAR_BLOCK && h[0] != 0;
          h = in.readNBytes(TAR_BLOCK)) {
        String name = new String(h, 0, 100, StandardCharsets.US_ASCII).replaceFirst("\0.*", "");
        int size =
            Integer.parseInt(
                new String(h, 124, 12, StandardCharsets.US_ASCII).replace("\0", "").strip(), 8);
        files.put(name, new String(in.readNBytes(size), StandardCharsets.UTF_8));
        in.skipNBytes(Math.floorMod(-size, TAR_BLOCK));
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot read tzdata archive", e);
    }
    return files;
  }

  private static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
