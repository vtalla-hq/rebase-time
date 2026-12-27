package io.github.vtallahq.rebase.migrator.dbscan;

import io.github.vtallahq.rebase.migrator.migration.TzReleases;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The command line. The password is never an argument, because other users can list those. */
record Options(
    String url,
    String user,
    String password,
    List<String> schemas,
    String from,
    String to,
    Duration timeout,
    int maxRows,
    int examples,
    Map<String, Mapping> mappings) {

  static final String USAGE =
      """
      Usage: java -jar migrator-exec.jar scan --url jdbc:postgresql://HOST/DB [options]

      Reads a PostgreSQL database, finds stored times and time zones, and reports future times that
      a timezone rule change leaves wrong. Every query runs in a READ ONLY transaction.

        --url URL              JDBC URL
        --user NAME            Database user. A role with only SELECT is best
        --password-env NAME    Environment variable with the password (default PGPASSWORD)
        --schema NAME          Look only here. May be repeated
        --from, --to VERSION   Timezone releases to compare (default: oldest and newest known)
        --timeout SECONDS      Limit for one query (default 30)
        --max-rows N           Future rows to check per column (default 1000000)
        --examples N           Rows to show per column, by primary key (default 3)
        --map COLUMN=SETTINGS  Correct a guess. May be repeated. See below

      COLUMN is schema.table.column. SETTINGS are separated by commas:
        as:utc | as:local | as:ignore   What the column holds
        zone:PLACE                      Column with the IANA zone ID
        zone-name:America/Vancouver     One zone for every row
        region:PLACE                    Column with a Canadian province code, if there is no zone
        written:COLUMN                  When this time was last computed. Settles many unclear rows
        local:COLUMN                    The same moment as a local time, without an offset

      PLACE is a column of the same table, or FK/COLUMN to follow a foreign key, or
      LINK/schema.table.key/COLUMN where the database declares none.
      """;

  /** What the user said about one time column. Every part may be null. */
  record Mapping(
      String as, String zone, String zoneName, String region, String written, String local) {
    static final Mapping NONE = new Mapping(null, null, null, null, null, null);

    private static final Set<String> KEYS =
        Set.of("as", "zone", "zone-name", "region", "written", "local");

    static Mapping parse(String text) {
      Map<String, String> parts = new HashMap<>();
      for (String part : text.split(",")) {
        String[] pair = part.split(":", 2);
        if (pair.length != 2 || pair[1].isBlank() || !KEYS.contains(pair[0])) {
          throw new IllegalArgumentException("Cannot read --map setting '" + part + "'");
        }
        parts.put(pair[0], pair[1]);
      }
      String as = parts.get("as");
      if (as != null && !Set.of("utc", "local", "ignore").contains(as)) {
        throw new IllegalArgumentException("as: must be utc, local or ignore, not " + as);
      }
      return new Mapping(
          as,
          parts.get("zone"),
          parts.get("zone-name"),
          parts.get("region"),
          parts.get("written"),
          parts.get("local"));
    }
  }

  static Options parse(String[] args, Map<String, String> env) {
    List<String> releases = TzReleases.versions();
    String url = null;
    String user = null;
    String passwordEnv = "PGPASSWORD";
    List<String> schemas = new ArrayList<>();
    String from = releases.getFirst();
    String to = releases.getLast();
    int timeout = 30;
    int maxRows = 1_000_000;
    int examples = 3;
    Map<String, Mapping> mappings = new HashMap<>();
    for (int i = 0; i < args.length; i += 2) {
      String name = args[i];
      if (i + 1 == args.length) {
        throw new IllegalArgumentException(name + " needs a value");
      }
      String value = args[i + 1];
      switch (name) {
        case "--url" -> url = value;
        case "--user" -> user = value;
        case "--password-env" -> passwordEnv = value;
        case "--schema" -> schemas.add(value);
        case "--from" -> from = value;
        case "--to" -> to = value;
        case "--timeout" -> timeout = positive(name, value);
        case "--max-rows" -> maxRows = positive(name, value);
        case "--examples" -> examples = positive(name, value);
        case "--map" -> {
          int split = value.indexOf('=');
          if (split < 0) {
            throw new IllegalArgumentException("--map needs schema.table.column=settings");
          }
          mappings.put(value.substring(0, split), Mapping.parse(value.substring(split + 1)));
        }
        default -> throw new IllegalArgumentException("Unknown option " + name);
      }
    }
    if (url == null || !url.startsWith("jdbc:postgresql:")) {
      throw new IllegalArgumentException("--url must start with jdbc:postgresql:");
    }
    TzReleases.history(from, to); // refuses unknown or reversed versions before connecting
    return new Options(
        url,
        user,
        env.get(passwordEnv),
        schemas,
        from,
        to,
        Duration.ofSeconds(timeout),
        maxRows,
        examples,
        mappings);
  }

  private static int positive(String name, String value) {
    try {
      int n = Integer.parseInt(value);
      if (n > 0) {
        return n;
      }
    } catch (NumberFormatException e) {
      // reported below
    }
    throw new IllegalArgumentException(name + " must be a positive whole number");
  }
}
