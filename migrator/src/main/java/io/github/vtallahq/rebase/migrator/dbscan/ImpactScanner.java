package io.github.vtallahq.rebase.migrator.dbscan;

import static io.github.vtallahq.rebase.scheduler.payment.PaymentRepository.utc;

import io.github.vtallahq.rebase.migrator.dbscan.ColumnFinder.Kind;
import io.github.vtallahq.rebase.migrator.dbscan.ColumnFinder.TimeColumn;
import io.github.vtallahq.rebase.migrator.dbscan.ColumnFinder.ZoneColumn;
import io.github.vtallahq.rebase.migrator.dbscan.Options.Mapping;
import io.github.vtallahq.rebase.migrator.dbscan.Schema.Column;
import io.github.vtallahq.rebase.migrator.dbscan.Schema.ForeignKey;
import io.github.vtallahq.rebase.migrator.dbscan.Schema.Table;
import io.github.vtallahq.rebase.rules.Classification;
import io.github.vtallahq.rebase.rules.Classifier;
import io.github.vtallahq.rebase.rules.CustomerPatterns;
import io.github.vtallahq.rebase.rules.Outcome;
import io.github.vtallahq.rebase.rules.Reason;
import io.github.vtallahq.rebase.rules.RegionZones;
import io.github.vtallahq.rebase.rules.ScoringRules;
import io.github.vtallahq.rebase.rules.StoredPayment;
import io.github.vtallahq.rebase.rules.TzHistory;
import io.github.vtallahq.rebase.rules.WriterHistory;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Works out the zone of each future row and asks the rules library what the stored time means. */
final class ImpactScanner {
  /** Where a value that belongs to a row lives: in its own table, or one link away. */
  record Place(Table table, String link, String key, Column column) {
    String label() {
      return link == null
          ? table.label() + "." + column.name()
          : table.label() + "." + column.name() + " through " + link;
    }

    String mapping() {
      return link == null ? column.name() : link + "/" + column.name();
    }
  }

  /** Exactly one of {@code zone}, {@code zoneName} and {@code region} is set. */
  record Source(Place zone, String zoneName, Place region, Column written, Column local) {
    String label() {
      if (zoneName != null) {
        return zoneName + " for every row (your mapping)";
      }
      return zone != null ? zone.label() : region.label() + ", a province code";
    }
  }

  /** Either a source, or several guesses to choose from. Both empty means no zone anywhere. */
  record Link(Source source, List<Place> guesses) {}

  record Impact(
      long checked,
      Map<Outcome, Long> outcomes,
      Map<Reason, Long> reasons,
      Map<String, Long> affectedByZone,
      List<Classification> examples,
      boolean truncated) {
    long affected() {
      return checked - outcomes.getOrDefault(Outcome.UNAFFECTED, 0L);
    }
  }

  private final ReadOnlyDatabase db;
  private final Schema schema;
  private final List<ZoneColumn> zones;
  private final Classifier classifier;
  private final Options options;
  private final Instant now;

  ImpactScanner(
      ReadOnlyDatabase db,
      Schema schema,
      List<ZoneColumn> zones,
      TzHistory history,
      Options options,
      Instant now) {
    this.db = db;
    this.schema = schema;
    this.zones = zones;
    this.classifier =
        new Classifier(
            history,
            RegionZones.canada(),
            WriterHistory.unknown(),
            CustomerPatterns.none(),
            ScoringRules.DEFAULT);
    this.options = options;
    this.now = now;
  }

  Link link(TimeColumn time) {
    Table t = time.table();
    Mapping m = options.mappings().getOrDefault(time.label(), Mapping.NONE);
    Column written = m.written() == null ? null : column(t, m.written());
    Column local = m.local() == null ? null : column(t, m.local());
    if (m.zone() != null || m.zoneName() != null || m.region() != null) {
      Place zone = m.zone() == null ? null : place(t, m.zone());
      Place region = m.region() == null ? null : place(t, m.region());
      return new Link(new Source(zone, m.zoneName(), region, written, local), List.of());
    }
    List<Place> guesses = new ArrayList<>();
    for (ZoneColumn z : zones) {
      if (z.usable() && z.table().equals(t)) {
        guesses.add(new Place(t, null, null, z.column()));
      }
    }
    if (guesses.isEmpty()) {
      for (ForeignKey fk : schema.foreignKeys()) {
        for (ZoneColumn z : zones) {
          if (fk.from(t)
              && z.usable()
              && z.table().schema().equals(fk.targetSchema())
              && z.table().name().equals(fk.targetTable())) {
            guesses.add(new Place(z.table(), fk.column(), fk.targetColumn(), z.column()));
          }
        }
      }
    }
    return guesses.size() == 1
        ? new Link(new Source(guesses.getFirst(), null, null, written, local), guesses)
        : new Link(null, guesses);
  }

  private Place place(Table t, String text) {
    String[] parts = text.split("/");
    if (parts.length == 1) {
      return new Place(t, null, null, column(t, text));
    }
    column(t, parts[0]);
    if (parts.length == 2) {
      ForeignKey fk =
          schema.foreignKeys().stream()
              .filter(k -> k.from(t) && k.column().equals(parts[0]))
              .findFirst()
              .orElseThrow(
                  () ->
                      new IllegalArgumentException(
                          t.label() + "." + parts[0] + " has no foreign key; name the target too"));
      Table target =
          schema
              .table(fk.targetSchema(), fk.targetTable())
              .orElseThrow(
                  () -> new IllegalArgumentException("Table " + fk.targetTable() + " not scanned"));
      return new Place(target, parts[0], fk.targetColumn(), column(target, parts[1]));
    }
    String[] target = parts[1].split("\\.");
    if (parts.length != 3 || target.length != 3) {
      throw new IllegalArgumentException("Cannot read place '" + text + "'");
    }
    Table table =
        schema
            .table(target[0], target[1])
            .orElseThrow(() -> new IllegalArgumentException("No table " + parts[1]));
    return new Place(table, parts[0], column(table, target[2]).name(), column(table, parts[2]));
  }

  private static Column column(Table t, String name) {
    return t.column(name)
        .orElseThrow(() -> new IllegalArgumentException("No column " + name + " in " + t.label()));
  }

  Impact measure(TimeColumn time, Source source) throws SQLException {
    Table t = time.table();
    Place other = source.zone() != null ? source.zone() : source.region();
    String joined = other != null && other.link() != null ? "z" : "t";
    String key =
        t.key().isEmpty()
            ? "'(no primary key)'"
            : "concat_ws(',', "
                + String.join(", ", t.key().stream().map(k -> "t." + Schema.quote(k)).toList())
                + ")";
    String sql =
        "SELECT "
            + key
            + ", "
            + ColumnFinder.asInstant("t", time.column(), time.kind())
            + ", "
            + (other == null ? "NULL" : joined + "." + other.column().sql() + "::text")
            + ", "
            + (source.written() == null ? "NULL::timestamptz" : writtenSql(source.written()))
            + ", "
            + (source.local() == null ? "NULL::timestamp" : "t." + source.local().sql())
            + " FROM "
            + t.sql()
            + " t"
            + (joined.equals("t")
                ? ""
                : " LEFT JOIN "
                    + other.table().sql()
                    + " z ON z."
                    + Schema.quote(other.key())
                    + " = t."
                    + Schema.quote(other.link()))
            + " WHERE "
            + ColumnFinder.isFuture("t", time.column(), time.kind())
            + " LIMIT "
            + (options.maxRows() + 1L);
    Map<Outcome, Long> outcomes = new EnumMap<>(Outcome.class);
    Map<Reason, Long> reasons = new EnumMap<>(Reason.class);
    Map<String, Long> byZone = new TreeMap<>();
    List<Classification> examples = new ArrayList<>();
    long checked =
        db.read(
            connection -> {
              long rows = 0;
              try (PreparedStatement s = connection.prepareStatement(sql)) {
                s.setFetchSize(1000); // a cursor, so memory stays flat
                s.setObject(1, utc(now));
                try (ResultSet rs = s.executeQuery()) {
                  while (rs.next()) {
                    if (++rows > options.maxRows()) {
                      break;
                    }
                    String place = source.zoneName() != null ? source.zoneName() : rs.getString(3);
                    Classification c = classifier.classify(stored(rs, source, place), now);
                    outcomes.merge(c.outcome(), 1L, Long::sum);
                    reasons.merge(c.reason(), 1L, Long::sum);
                    if (c.outcome() != Outcome.UNAFFECTED) {
                      byZone.merge(place == null ? "(empty)" : place, 1L, Long::sum);
                      if (examples.size() < options.examples()) {
                        examples.add(c);
                      }
                    }
                  }
                }
              }
              return rows;
            });
    boolean truncated = checked > options.maxRows();
    return new Impact(
        truncated ? options.maxRows() : checked, outcomes, reasons, byZone, examples, truncated);
  }

  private static String writtenSql(Column written) {
    return switch (written.type()) {
      case "timestamp with time zone" -> ColumnFinder.asInstant("t", written, Kind.INSTANT);
      case "timestamp without time zone" ->
          ColumnFinder.asInstant("t", written, Kind.UTC_TIMESTAMP);
      default ->
          throw new IllegalArgumentException("written: needs a timestamp, not " + written.type());
    };
  }

  private static StoredPayment stored(ResultSet rs, Source source, String place)
      throws SQLException {
    String id = rs.getString(1);
    Instant due = rs.getObject(2, OffsetDateTime.class).toInstant();
    OffsetDateTime written = rs.getObject(4, OffsetDateTime.class);
    Instant writtenAt = written == null ? null : written.toInstant();
    if (source.region() != null) {
      return new StoredPayment.UtcWithRegion(id, null, writtenAt, null, due, place);
    }
    LocalDateTime local = rs.getObject(5, LocalDateTime.class);
    return local == null
        ? new StoredPayment.UtcWithZone(id, null, writtenAt, null, due, place)
        : new StoredPayment.LocalWithZone(id, null, writtenAt, null, local, place, due);
  }
}
