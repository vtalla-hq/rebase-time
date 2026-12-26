package io.github.vtallahq.rebase.rules;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Which zones a customer's region may be in, most populous first. */
public final class RegionZones {
  private final Map<String, List<String>> zones;

  public RegionZones(Map<String, List<String>> zones) {
    this.zones = new HashMap<>();
    zones.forEach((region, ids) -> this.zones.put(key(region), List.copyOf(ids)));
  }

  /** Canadian provinces and territories, from region-zones-ca.csv. */
  public static RegionZones canada() {
    Map<String, List<String>> zones = new HashMap<>();
    try (BufferedReader in =
        new BufferedReader(
            new InputStreamReader(
                RegionZones.class.getResourceAsStream("/region-zones-ca.csv"),
                StandardCharsets.UTF_8))) {
      in.lines()
          .filter(line -> !line.startsWith("#"))
          .map(line -> line.split(","))
          .forEach(f -> zones.put(f[0], List.of(f[1].split(" "))));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return new RegionZones(zones);
  }

  /** Empty when the region is null or not in the table. */
  public List<String> zonesOf(String region) {
    return region == null ? List.of() : zones.getOrDefault(key(region), List.of());
  }

  private static String key(String region) {
    return region.strip().toUpperCase(Locale.ROOT);
  }
}
