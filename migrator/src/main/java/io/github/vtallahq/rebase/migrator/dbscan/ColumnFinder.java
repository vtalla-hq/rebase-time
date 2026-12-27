package io.github.vtallahq.rebase.migrator.dbscan;

import static io.github.vtallahq.rebase.scheduler.payment.PaymentRepository.utc;

import io.github.vtallahq.rebase.migrator.dbscan.Schema.Column;
import io.github.vtallahq.rebase.migrator.dbscan.Schema.Table;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Guesses which columns hold moments and which hold zones, from types, names and values. */
final class ColumnFinder {
  /** How to turn a column into an instant. */
  enum Kind {
    INSTANT("timestamp with time zone"),
    UTC_TIMESTAMP("timestamp without time zone, read as UTC"),
    EPOCH_SECONDS("whole number, read as seconds since 1970"),
    EPOCH_MILLIS("whole number, read as milliseconds since 1970"),
    LOCAL_TIMESTAMP("timestamp without time zone, read as a local time");

    final String description;

    Kind(String description) {
      this.description = description;
    }
  }

  /**
   * @param future rows later than now, or -1 if that could not be counted
   */
  record TimeColumn(Table table, Column column, Kind kind, long future) {
    String label() {
      return table.label() + "." + column.name();
    }
  }

  /**
   * @param usable false when the name says zone but the values are not IANA IDs
   */
  record ZoneColumn(Table table, Column column, int sampled, int valid, boolean usable) {
    String label() {
      return table.label() + "." + column.name();
    }
  }

  record Found(
      List<TimeColumn> times,
      List<ZoneColumn> zones,
      List<String> notExamined,
      List<String> problems) {}

  private static final Pattern ZONE_NAME =
      Pattern.compile("(?i).*(time_?zone|tz_?(id|name|info)?$|^tz|zone_?id|olson).*");
  private static final Pattern EPOCH_NAME =
      Pattern.compile("(?i).*(_at|_ts|_on|time|date|due|expir|start|end|until|after|before).*");
  private static final Pattern LOCAL_NAME = Pattern.compile("(?i).*(local|wall).*");
  private static final Set<String> TEXT =
      Set.of("text", "character varying", "character", "citext");
  private static final Set<String> OTHER_TIME =
      Set.of(
          "date",
          "time without time zone",
          "time with time zone",
          "interval",
          "tstzrange",
          "tsrange",
          "daterange",
          "json",
          "jsonb");
  private static final int SAMPLE = 500;

  private final ReadOnlyDatabase db;
  private final Set<String> zoneIds;
  private final Map<String, Options.Mapping> mappings;
  private final Instant now;

  ColumnFinder(
      ReadOnlyDatabase db,
      Set<String> zoneIds,
      Map<String, Options.Mapping> mappings,
      Instant now) {
    this.db = db;
    this.zoneIds = zoneIds;
    this.mappings = mappings;
    this.now = now;
  }

  Found find(Schema schema) {
    Found found =
        new Found(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    for (Table t : schema.tables()) {
      if (!t.readable()) {
        found.problems().add(t.label() + ": no permission to read it");
        continue;
      }
      t.columns().stream()
          .filter(
              c ->
                  OTHER_TIME.contains(c.type())
                      || c.type().startsWith("timestamp") && c.type().endsWith("[]"))
          .forEach(
              c -> found.notExamined().add(t.label() + "." + c.name() + " (" + c.type() + ")"));
      try {
        found.times().addAll(times(t));
        found.zones().addAll(zones(t));
      } catch (SQLException e) {
        found.problems().add(t.label() + ": " + ScanCommand.oneLine(e));
      }
    }
    return found;
  }

  private List<TimeColumn> times(Table t) throws SQLException {
    Map<Column, Kind> kinds = new java.util.LinkedHashMap<>();
    for (Column c : t.columns()) {
      Kind kind = kind(t, c);
      if (kind != null) {
        kinds.put(c, kind);
      }
    }
    if (kinds.isEmpty()) {
      return List.of();
    }
    List<Column> columns = List.copyOf(kinds.keySet());
    String counts =
        String.join(
            ", ",
            columns.stream()
                .map(c -> "count(*) FILTER (WHERE " + isFuture("t", c, kinds.get(c)) + ")")
                .toList());
    List<TimeColumn> result = new ArrayList<>();
    String sql = "SELECT " + counts + " FROM " + t.sql() + " t";
    try {
      db.read(
          connection -> {
            try (PreparedStatement s = connection.prepareStatement(sql)) {
              for (int i = 1; i <= columns.size(); i++) {
                s.setObject(i, utc(now));
              }
              try (ResultSet rs = s.executeQuery()) {
                rs.next();
                for (int i = 0; i < columns.size(); i++) {
                  Column c = columns.get(i);
                  result.add(new TimeColumn(t, c, kinds.get(c), rs.getLong(i + 1)));
                }
              }
            }
            return null;
          });
    } catch (SQLException e) {
      if (!"57014".equals(e.getSQLState())) { // the statement timeout
        throw e;
      }
      columns.forEach(c -> result.add(new TimeColumn(t, c, kinds.get(c), -1)));
    }
    return result;
  }

  private Kind kind(Table t, Column c) throws SQLException {
    String as = mappings.getOrDefault(t.label() + "." + c.name(), Options.Mapping.NONE).as();
    if ("ignore".equals(as)) {
      return null;
    }
    return switch (c.type()) {
      case "timestamp with time zone" -> Kind.INSTANT;
      case "timestamp without time zone" -> {
        boolean local = as == null ? LOCAL_NAME.matcher(c.name()).matches() : as.equals("local");
        yield local ? Kind.LOCAL_TIMESTAMP : Kind.UTC_TIMESTAMP;
      }
      case "bigint", "integer" ->
          as != null || EPOCH_NAME.matcher(c.name()).matches() ? epochUnit(t, c) : null;
      default -> null;
    };
  }

  /** Null unless the largest value lies between 2001 and 2100 in one of the two units. */
  private Kind epochUnit(Table t, Column c) throws SQLException {
    long max =
        db.read(
            connection -> {
              try (Statement s = connection.createStatement();
                  ResultSet rs = s.executeQuery("SELECT max(" + c.sql() + ") FROM " + t.sql())) {
                rs.next();
                return rs.getLong(1);
              }
            });
    if (max >= 1_000_000_000L && max < 4_102_444_800L) {
      return Kind.EPOCH_SECONDS;
    }
    return max >= 1_000_000_000_000L && max < 4_102_444_800_000L ? Kind.EPOCH_MILLIS : null;
  }

  /** The column as timestamptz, whatever it is stored as. */
  static String asInstant(String alias, Column c, Kind kind) {
    String column = alias + "." + c.sql();
    return switch (kind) {
      case INSTANT -> column;
      case UTC_TIMESTAMP, LOCAL_TIMESTAMP -> "(" + column + " AT TIME ZONE 'UTC')";
      case EPOCH_SECONDS -> "to_timestamp(" + column + "::double precision)";
      case EPOCH_MILLIS -> "to_timestamp(" + column + "::double precision / 1000)";
    };
  }

  /** Takes one parameter. "infinity" is how some applications write "never". */
  static String isFuture(String alias, Column c, Kind kind) {
    String instant = asInstant(alias, c, kind);
    return instant + " > ? AND isfinite(" + instant + ")";
  }

  /** Reads up to 500 rows of the text columns. The values are only counted, never shown. */
  private List<ZoneColumn> zones(Table t) throws SQLException {
    List<Column> texts = t.columns().stream().filter(c -> TEXT.contains(c.type())).toList();
    if (texts.isEmpty()) {
      return List.of();
    }
    String sql =
        "SELECT "
            + String.join(", ", texts.stream().map(c -> "left(" + c.sql() + "::text, 64)").toList())
            + " FROM "
            + t.sql()
            + " LIMIT "
            + SAMPLE;
    Map<Column, int[]> seen = new HashMap<>();
    texts.forEach(c -> seen.put(c, new int[2]));
    db.read(
        connection -> {
          try (Statement s = connection.createStatement();
              ResultSet rs = s.executeQuery(sql)) {
            while (rs.next()) {
              for (int i = 0; i < texts.size(); i++) {
                String value = rs.getString(i + 1);
                if (value != null && !value.isBlank()) {
                  int[] counts = seen.get(texts.get(i));
                  counts[0]++;
                  counts[1] += zoneIds.contains(value) ? 1 : 0;
                }
              }
            }
          }
          return null;
        });
    List<ZoneColumn> result = new ArrayList<>();
    for (Column c : texts) {
      int sampled = seen.get(c)[0];
      int valid = seen.get(c)[1];
      boolean named = ZONE_NAME.matcher(c.name()).matches();
      boolean mostlyZones = sampled > 0 && valid * 10 >= sampled * 9;
      if (mostlyZones || named) {
        result.add(new ZoneColumn(t, c, sampled, valid, valid * 2 > sampled || sampled == 0));
      }
    }
    return result;
  }
}
