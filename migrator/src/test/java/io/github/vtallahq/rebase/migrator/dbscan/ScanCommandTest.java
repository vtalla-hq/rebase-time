package io.github.vtallahq.rebase.migrator.dbscan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vtallahq.rebase.scheduler.support.RebaseContainers;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ScanCommandTest {
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-26T12:00:00Z"), ZoneOffset.UTC);
  private static String url;

  private record Result(int exit, String out, String err) {}

  /** A schema this project did not design, in the ways real ones are awkward. */
  @BeforeAll
  static void someoneElsesDatabase() throws SQLException {
    url = RebaseContainers.newDatabaseUrl();
    execute(
        url,
        """
        CREATE SCHEMA app;
        CREATE TABLE app."User" (id int PRIMARY KEY, email text, "timeZone" text, province text);
        INSERT INTO app."User" VALUES (1, 'a@example.test', 'America/Vancouver', 'MB'),
            (2, 'b@example.test', 'America/Toronto', 'ON');
        CREATE TABLE app.booking (id int PRIMARY KEY, "userId" int REFERENCES app."User",
            starts timestamp, created_at timestamptz DEFAULT '2026-01-15Z', starts_local timestamp,
            days daterange);
        INSERT INTO app.booking VALUES
            (1, 1, '2027-01-04 17:00', '2026-01-15Z', '2027-01-04 09:00'),
            (2, 1, '2027-07-04 16:00', '2026-01-15Z', '2027-07-04 09:00'),
            (3, 2, '2027-01-04 14:00', '2026-01-15Z', '2027-01-04 09:00'),
            (4, 1, '2020-01-04 17:00', '2020-01-01Z', NULL), (5, 1, 'infinity', NULL, NULL);
        CREATE TABLE app.reminder (at timestamptz, tz varchar(40), seen_at_ms bigint, hits bigint);
        INSERT INTO app.reminder VALUES ('2027-01-04 17:00Z', 'America/Vancouver', 1799082000000, 7),
            ('2027-01-05 17:00Z', NULL, NULL, 7);
        CREATE TABLE app.job (id int PRIMARY KEY, run_at integer, time_zone text, owner int);
        INSERT INTO app.job VALUES (1, 1799082000, 'Pacific Time (US & Canada)', 1);
        CREATE TABLE app.shift (id int, a int REFERENCES app."User", b int REFERENCES app."User",
            starts timestamptz);
        INSERT INTO app.shift VALUES (1, 1, 2, '2027-01-04 17:00Z');
        CREATE VIEW app.trap AS SELECT id, now() AS starts FROM app.booking;
        """);
  }

  @Test
  void itFindsTimesAndZonesFollowsForeignKeysAndCountsWhatIsWrong() {
    Result r = scan();

    assertThat(r.err()).isEmpty();
    assertThat(r.exit()).isZero();
    assertThat(section(r, "app.booking.starts\n"))
        .contains("read as UTC", "3 in the future", "app.User.timeZone through userId")
        // Without a write time a stored value has two meanings. July and Toronto have one.
        .contains("Checked 3: 2 unaffected, 0 wrong and repairable, 1 unclear")
        .contains("e.g. 1 stored 2027-01-04T17:00:00Z", "T09:00", "T10:00");
    assertThat(section(r, "app.booking.starts_local")).contains("Nothing to go stale");
    assertThat(section(r, "app.reminder.at"))
        .contains("app.reminder.tz", "2 in the future", "ZONE_UNKNOWN: 1", "(empty) 1")
        .contains("(no primary key)");
    assertThat(section(r, "app.reminder.seen_at_ms")).contains("milliseconds since 1970");
    assertThat(section(r, "app.job.run_at")).contains("seconds since 1970", "none found");
    assertThat(section(r, "app.shift.starts"))
        .contains("--map app.shift.starts=zone:a/timeZone", "zone:b/timeZone");
    assertThat(r.out())
        // A skipped column must not read as a clean one.
        .contains("NOT CHECKED: 2 future times in 2 columns")
        .contains("app.job.time_zone: 0 of 1 sampled values are IANA zone IDs. Not used")
        .contains("app.booking.days (daterange)")
        .doesNotContain("trap", "example.test", "hits", "created_at");
  }

  @Test
  void mappingsSettleWhatTheGuessesCannot() {
    Result r =
        scan(
            "--map",
            "app.booking.starts=as:utc,zone:userId/timeZone,written:created_at",
            "--map",
            "app.job.run_at=zone:owner/app.User.id/timeZone",
            "--map",
            "app.shift.starts=region:a/province",
            "--map",
            "app.reminder.at=zone-name:America/Vancouver",
            "--map",
            "app.reminder.seen_at_ms=as:ignore",
            "--examples",
            "1",
            "--schema",
            "app");

    assertThat(r.err()).isEmpty();
    assertThat(section(r, "app.booking.starts\n"))
        .contains("2 unaffected, 1 wrong and repairable, 0 unclear")
        .contains("WRITTEN_BEFORE_CHANGE: 1", "should be 2027-01-04T16:00:00Z");
    assertThat(section(r, "app.job.run_at")).contains("Checked 1");
    assertThat(section(r, "app.shift.starts")).contains("app.User.province", "province code");
    assertThat(section(r, "app.reminder.at")).contains("Checked 2", "your mapping");
    assertThat(r.out()).doesNotContain("seen_at_ms\n");
  }

  @Test
  void aSavedLocalTimeMakesTheAnswerCertain() {
    Result r =
        scan(
            "--map",
            "app.booking.starts=local:starts_local",
            "--map",
            "app.booking.starts_local=as:ignore",
            "--max-rows",
            "2");

    assertThat(section(r, "app.booking.starts\n"))
        .contains("LOCAL_TIME_KNOWN: 1", "stopped at --max-rows");
  }

  /** The proof has three parts: nothing changed, PostgreSQL refuses writes, and no xid was used. */
  @Test
  void nothingIsEverWritten() throws SQLException {
    List<String> before = contents();
    scan();
    scan("--map", "app.booking.starts=written:created_at");
    assertThat(contents()).isEqualTo(before);

    try (ReadOnlyDatabase db = open(Duration.ofSeconds(5))) {
      for (String write :
          List.of(
              "INSERT INTO app.\"User\" VALUES (9)",
              "UPDATE app.booking SET starts = now()",
              "DELETE FROM app.booking",
              "CREATE TABLE app.x (id int)",
              "DROP TABLE app.booking",
              "TRUNCATE app.reminder")) {
        assertThatThrownBy(() -> run(db, write))
            .as(write)
            .isInstanceOfSatisfying(
                SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("25006"));
      }
      String xid = db.read(c -> single(c, "SELECT pg_current_xact_id_if_assigned()::text"));
      assertThat(xid).as("only a transaction that writes gets an ID").isNull();
    }
    assertThat(contents()).isEqualTo(before);
  }

  @Test
  void aSlowQueryIsCutOffAndReported() throws SQLException {
    try (ReadOnlyDatabase db = open(Duration.ofMillis(100))) {
      assertThatThrownBy(() -> db.read(c -> single(c, "SELECT pg_sleep(5)")))
          .isInstanceOfSatisfying(
              SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("57014"));
      assertThat(db.<String>read(c -> single(c, "SELECT 'still usable'")))
          .isEqualTo("still usable");
    }
  }

  /** A table under an exclusive lock, and one the role may not read, must not end the scan. */
  @Test
  void whatCannotBeReadIsListedAsAProblem() throws SQLException {
    String own = RebaseContainers.newDatabaseUrl();
    execute(
        own,
        """
        CREATE TABLE locked (at timestamptz);
        CREATE TABLE secret (at timestamptz);
        CREATE TABLE fine (at timestamptz);
        INSERT INTO fine VALUES ('2027-01-04Z');
        DROP ROLE IF EXISTS reader;
        CREATE ROLE reader LOGIN PASSWORD 'reader';
        GRANT SELECT ON locked, fine TO reader;
        """);
    try (Connection holder = connect(own);
        Statement s = holder.createStatement()) {
      holder.setAutoCommit(false);
      s.execute("LOCK TABLE locked IN ACCESS EXCLUSIVE MODE");
      Result r =
          command(
              Map.of("SCAN_PW", "reader"),
              "--url",
              own,
              "--user",
              "reader",
              "--password-env",
              "SCAN_PW");
      assertThat(r.exit()).isZero();
      assertThat(r.out())
          .contains("public.secret: no permission", "Problem: public.locked:", "public.fine.at");
      holder.rollback();
    } finally {
      execute(own, "DROP OWNED BY reader; DROP ROLE reader");
    }
  }

  @Test
  void anEmptyDatabaseGivesAnEmptyReport() {
    Result r = scanUrl(RebaseContainers.newDatabaseUrl());
    assertThat(r.exit()).isZero();
    assertThat(r.out()).contains("0 tables", "None found", "0 future times in 0 checked columns");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "--url|needs a value",
        "--url mysql://x|must start with",
        "--nonsense 1|Unknown option",
        "--url jdbc:postgresql:x --timeout 0|positive",
        "--url jdbc:postgresql:x --timeout soon|positive",
        "--url jdbc:postgresql:x --from 2026f --to 2025c|must be older",
        "--url jdbc:postgresql:x --map a.b.c|needs schema.table.column=settings",
        "--url jdbc:postgresql:x --map a.b.c=zone|Cannot read",
        "--url jdbc:postgresql:x --map a.b.c=colour:red|Cannot read",
        "--url jdbc:postgresql:x --map a.b.c=as:whatever|must be utc"
      })
  void wrongCommandsAreExplained(String line, String message) {
    Result r = command(Map.of(), line.split(" "));
    assertThat(r.exit()).isEqualTo(2);
    assertThat(r.err()).contains(message);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "app.booking.typo=as:utc",
        "app.booking.starts=zone:typo",
        "app.booking.starts=zone:typo/timeZone",
        "app.booking.starts=zone:id/timeZone",
        "app.booking.starts=zone:userId/typo",
        "app.booking.starts=zone:userId/User.id/timeZone",
        "app.booking.starts=zone:userId/app.typo.id/timeZone",
        "app.booking.starts=written:id",
        "app.booking.starts=local:typo"
      })
  void aMappingThatFitsNothingIsAnErrorNotACleanReport(String mapping) {
    assertThat(scan("--map", mapping).exit()).isEqualTo(2);
  }

  @Test
  void helpAndConnectionErrors() {
    assertThat(command(Map.of(), "--help")).extracting(Result::exit).isEqualTo(0);
    assertThat(command(Map.of())).extracting(Result::exit).isEqualTo(2);
    Result r = command(Map.of(), "--url", "jdbc:postgresql://localhost:1/x");
    assertThat(r.exit()).isEqualTo(1);
    assertThat(r.err()).startsWith("Database error").hasLineCount(1);
  }

  private static Result scan(String... more) {
    return scanUrl(url, more);
  }

  private static Result scanUrl(String target, String... more) {
    String[] base = {"--url", target, "--user", RebaseContainers.postgres().getUsername()};
    return command(
        Map.of("PGPASSWORD", RebaseContainers.postgres().getPassword()),
        Stream.concat(Stream.of(base), Stream.of(more)).toArray(String[]::new));
  }

  private static Result command(Map<String, String> env, String... args) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    int exit = ScanCommand.run(args, env, new PrintStream(out), new PrintStream(err), CLOCK);
    return new Result(exit, out.toString().replace("\r", ""), err.toString());
  }

  /** The report's lines about one column. */
  private static String section(Result r, String column) {
    int start = r.out().indexOf("\n  " + column);
    assertThat(start).as(column + " in:\n" + r.out()).isNotNegative();
    int end = r.out().indexOf("\n\n", start + 1);
    return r.out().substring(start, end);
  }

  private static ReadOnlyDatabase open(Duration timeout) throws SQLException {
    var pg = RebaseContainers.postgres();
    return new ReadOnlyDatabase(url, pg.getUsername(), pg.getPassword(), timeout);
  }

  private static void run(ReadOnlyDatabase db, String sql) throws SQLException {
    db.read(
        c -> {
          try (Statement s = c.createStatement()) {
            return s.execute(sql);
          }
        });
  }

  private static String single(Connection c, String sql) throws SQLException {
    try (Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getString(1);
    }
  }

  /** Every row of every table, with the transaction that wrote it, and the catalog itself. */
  private static List<String> contents() throws SQLException {
    List<String> all = new ArrayList<>();
    try (Connection c = connect(url);
        Statement s = c.createStatement()) {
      for (String table : List.of("\"User\"", "booking", "reminder", "job", "shift")) {
        try (ResultSet rs =
            s.executeQuery("SELECT xmin, xmax, ctid, t::text FROM app." + table + " t")) {
          while (rs.next()) {
            all.add(table + rs.getString(1) + rs.getString(2) + rs.getString(3) + rs.getString(4));
          }
        }
      }
      try (ResultSet rs = s.executeQuery("SELECT xmin, oid, relname FROM pg_class ORDER BY oid")) {
        while (rs.next()) {
          all.add(rs.getString(1) + rs.getString(2) + rs.getString(3));
        }
      }
    }
    return all;
  }

  private static Connection connect(String target) throws SQLException {
    var pg = RebaseContainers.postgres();
    return DriverManager.getConnection(target, pg.getUsername(), pg.getPassword());
  }

  private static void execute(String target, String sql) throws SQLException {
    try (Connection c = connect(target);
        Statement s = c.createStatement()) {
      s.execute(sql);
    }
  }
}
