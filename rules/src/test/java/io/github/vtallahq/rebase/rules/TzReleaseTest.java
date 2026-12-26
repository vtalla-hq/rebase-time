package io.github.vtallahq.rebase.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class TzReleaseTest {
  private static final Instant START = Instant.parse("1800-01-01T00:00:00Z");
  private static final Instant END = Instant.parse("2101-01-01T00:00:00Z");

  /** The fixture is IANA's own zic and zdump output; see tools/reference.sh. */
  @Test
  void everyTransitionOfEveryZoneMatchesIanaTools() throws IOException {
    Set<String> checked = new HashSet<>();
    try (BufferedReader in =
        new BufferedReader(
            new InputStreamReader(
                new GZIPInputStream(
                    getClass().getResourceAsStream("/reference-transitions.txt.gz")),
                StandardCharsets.UTF_8))) {
      for (String line = in.readLine(); line != null; line = in.readLine()) {
        String[] f = line.split("\t", -1);
        for (String version : f[1].split(",")) {
          ZoneRules rules = Releases.get(version).rules(f[0]).orElseThrow();
          assertEquals(f[2] + " " + f[3], describe(rules), () -> f[0] + " in " + version);
          checked.add(version + "/" + f[0]);
        }
      }
    }
    Set<String> loaded = new HashSet<>();
    for (TzRelease release : Releases.all()) {
      release.zoneIds().forEach(zone -> loaded.add(release.version() + "/" + zone));
    }
    assertEquals(loaded, checked);
    assertEquals(7 * 598, checked.size());
  }

  private static String describe(ZoneRules rules) {
    StringBuilder text = new StringBuilder();
    text.append(rules.getOffset(START).getTotalSeconds()).append(' ');
    String separator = "";
    for (ZoneOffsetTransition t = rules.nextTransition(START);
        t != null && t.getInstant().isBefore(END);
        t = rules.nextTransition(t.getInstant())) {
      text.append(separator).append(t.toEpochSecond()).append(':');
      text.append(t.getOffsetAfter().getTotalSeconds());
      separator = " ";
    }
    return text.toString();
  }

  @ParameterizedTest
  @CsvSource({
    "America/Vancouver, 2026a, -8, 2026b, -7",
    "America/Edmonton, 2026b, -7, 2026c, -6",
    "America/Yellowknife, 2026b, -7, 2026c, -6",
    "America/Inuvik, 2026c, -7, 2026d, -6",
    "America/Winnipeg, 2026d, -6, 2026e, -5",
    "America/Rainy_River, 2026d, -6, 2026e, -5",
    "America/Havana, 2026e, -5, 2026f, -4",
    "Africa/Casablanca, 2026b, 1, 2026c, 0",
  })
  void winterOffsetChangesInTheExpectedRelease(
      String zone, String before, int oldHours, String after, int newHours) {
    Instant january = Instant.parse("2027-01-15T18:00:00Z");
    assertEquals(
        ZoneOffset.ofHours(oldHours),
        Releases.get(before).rules(zone).orElseThrow().getOffset(january));
    assertEquals(
        ZoneOffset.ofHours(newHours),
        Releases.get(after).rules(zone).orElseThrow().getOffset(january));
  }

  @Test
  void yellowknifeIsEdmontonButInuvikIsNot() {
    for (TzRelease release : Releases.all()) {
      ZoneRules edmonton = release.rules("America/Edmonton").orElseThrow();
      assertEquals(edmonton, release.rules("America/Yellowknife").orElseThrow());
      assertTrue(!edmonton.equals(release.rules("America/Inuvik").orElseThrow()));
    }
  }

  @Test
  void readsVersionAndReleaseTimeFromTheArchive() {
    assertEquals(
        List.of("2025c", "2026a", "2026b", "2026c", "2026d", "2026e", "2026f"),
        TzRelease.bundledVersions());
    TzRelease release = Releases.get("2026b");
    assertEquals("tzdata 2026b", release.toString());
    assertEquals(Instant.parse("2026-04-23T06:06:43Z"), release.publishedAt());
    assertTrue(release.rules("America/Atlantis").isEmpty());
    assertTrue(release.rules(null).isEmpty());
  }

  @Test
  void refusesUnknownVersionsAndTamperedArchives(@TempDir Path dir) throws IOException {
    assertThrows(IllegalArgumentException.class, () -> TzRelease.bundled("2099z"));
    Path archive = dir.resolve("tzdata.tar.gz");
    Files.write(archive, tarGz(files("")));
    var error = assertThrows(IllegalArgumentException.class, () -> TzRelease.load(archive, "00ff"));
    assertTrue(error.getMessage().startsWith("Checksum mismatch"), error.getMessage());
  }

  @Test
  void loadsAnArchiveFromDisk(@TempDir Path dir) throws Exception {
    Path archive = dir.resolve("tzdata.tar.gz");
    byte[] bytes = tarGz(files("Zone Test/One 1:00 - X"));
    Files.write(archive, bytes);
    String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    TzRelease release = TzRelease.load(archive, sha);
    assertEquals("2030a", release.version());
    assertEquals(Set.of("Test/One"), release.zoneIds());
    assertThrows(IllegalArgumentException.class, () -> TzRelease.parse(bytes, sha + "0"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"version", "NEWS", "africa", "backward"})
  void refusesIncompleteArchives(String missing) {
    Map<String, String> files = files("");
    files.remove(missing);
    assertThrows(IllegalArgumentException.class, () -> TzRelease.fromFiles(files));
  }

  @Test
  void refusesAReleaseWithoutADate() {
    Map<String, String> files = files("");
    files.put("NEWS", "News\n\nUnreleased\n\nRelease 2029z - 2029-12-31 00:00:00 +0000\n");
    assertThrows(IllegalArgumentException.class, () -> TzRelease.fromFiles(files));
  }

  @Test
  void refusesGarbageBytes() throws Exception {
    byte[] junk = {1, 2, 3};
    String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(junk));
    assertThrows(java.io.UncheckedIOException.class, () -> TzRelease.parse(junk, sha));
  }

  /** Forms the bundled releases do not use yet, but the format allows. */
  @Test
  void compilesPerpetualRulesOutsideTheUsualForms() {
    ZoneRules rules =
        zone(
            """
            Rule T 2000 max - Mar Sun>=8 25:00 1:00 D
            Rule T 2000 max - Oct Sun<=20 -1:00w 0 S
            Rule Same 2000 max - May 3 0:00z 0:30 D
            Zone Test/One 1:00 T X
            """,
            "Test/One");
    // Sunday 2060-03-14 25:00 is Monday 01:00; Sunday 2060-10-17 -1:00 is Saturday 23:00.
    List<ZoneOffsetTransition> year = yearOf(rules, 2060);
    assertEquals(LocalDateTime.parse("2060-03-15T01:00"), year.get(0).getDateTimeBefore());
    assertEquals(LocalDateTime.parse("2060-10-16T23:00"), year.get(1).getDateTimeBefore());
    assertEquals(2, year.size());
  }

  @Test
  void aSinglePerpetualRuleSettlesForGood() {
    ZoneRules rules =
        zone("Rule S 2000 max - May 3 0:00g 0:30 D\nZone Test/One 1:00 S X\n", "Test/One");
    assertEquals(
        ZoneOffset.ofHoursMinutes(1, 30), rules.getOffset(Instant.parse("2090-01-01T00:00:00Z")));
    assertEquals(List.of(), yearOf(rules, 2090));
  }

  private static List<ZoneOffsetTransition> yearOf(ZoneRules rules, int year) {
    List<ZoneOffsetTransition> found = new java.util.ArrayList<>();
    Instant from = LocalDate.of(year, 1, 1).atStartOfDay().toInstant(ZoneOffset.UTC);
    for (ZoneOffsetTransition t = rules.nextTransition(from);
        t != null && t.getDateTimeBefore().getYear() == year;
        t = rules.nextTransition(t.getInstant())) {
      found.add(t);
    }
    return found;
  }

  @Test
  void followsLinksToLinks() {
    TzRelease release =
        TzRelease.fromFiles(files("Zone A 1:00 - X\nLink A B\nLink B C # comment\n\n"));
    assertEquals(release.rules("A"), release.rules("C"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Nonsense 1 2 3",
        "Zone A 1:00 Missing X",
        "Zone A 99:00 - X",
        "Zone A 1:2:3:4 - X",
        "Zone A 1:00.5 - X",
        "Zone A 1:00 - X 2000 Smarch",
        "Zone A 1:00 - X 2000 Ma",
        "Rule R 2000 max - Jan lastFoo 0:00 0 S",
        "Link A B\nLink B A",
        "Rule R 2000 max - Mar 30 0:00 1:00 D\nZone A 1:00 R X",
        "Rule R 2000 max - Mar lastSun 25:00 1:00 D\nRule R 2000 max - May 1 0:00 0 S\n"
            + "Zone A 1:00 R X",
        "Rule R 2000 max - Mar Sun<=3 0:00 1:00 D\nRule R 2000 max - May 1 0:00 0 S\n"
            + "Zone A 1:00 R X",
      })
  void refusesWhatItDoesNotUnderstand(String source) {
    // A lone "Mar 30" rule never repeats, so pair it to force a yearly pattern.
    String text =
        source.replace("30 0:00 1:00 D\n", "30 0:00 1:00 D\nRule R 2000 max - May 1 0 0 S\n");
    assertThrows(IllegalArgumentException.class, () -> TzRelease.fromFiles(files(text)));
  }

  private static ZoneRules zone(String source, String name) {
    return TzRelease.fromFiles(files(source)).rules(name).orElseThrow();
  }

  private static Map<String, String> files(String zones) {
    return TzReleaseFixtures.files("2030a", "2030-01-02 03:04:05 -0800", zones);
  }

  private static byte[] tarGz(Map<String, String> files) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
      for (var file : files.entrySet()) {
        byte[] body = file.getValue().getBytes(StandardCharsets.UTF_8);
        byte[] header = new byte[512];
        byte[] name = file.getKey().getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(name, 0, header, 0, name.length);
        byte[] size = String.format("%011o", body.length).getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(size, 0, header, 124, size.length);
        gz.write(header);
        gz.write(body);
        gz.write(new byte[Math.floorMod(-body.length, 512)]);
      }
      gz.write(new byte[1024]);
    }
    return out.toByteArray();
  }
}
