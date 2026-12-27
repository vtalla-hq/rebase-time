package io.github.vtallahq.rebase.migrator.dbscan;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Tables, columns and single-column foreign keys, from pg_catalog. */
record Schema(List<Table> tables, List<ForeignKey> foreignKeys) {
  record Table(
      String schema, String name, List<Column> columns, List<String> key, boolean readable) {
    String sql() {
      return quote(schema) + "." + quote(name);
    }

    String label() {
      return schema + "." + name;
    }

    Optional<Column> column(String columnName) {
      return columns.stream().filter(c -> c.name().equals(columnName)).findFirst();
    }
  }

  record Column(String name, String type) {
    String sql() {
      return quote(name);
    }
  }

  record ForeignKey(
      String schema,
      String table,
      String column,
      String targetSchema,
      String targetTable,
      String targetColumn) {
    boolean from(Table t) {
      return schema.equals(t.schema()) && table.equals(t.name());
    }
  }

  Optional<Table> table(String schema, String name) {
    return tables.stream()
        .filter(t -> t.schema().equals(schema) && t.name().equals(name))
        .findFirst();
  }

  static String quote(String identifier) {
    return '"' + identifier.replace("\"", "\"\"") + '"';
  }

  /** Views are left out: reading one can run any function its author put in it. */
  static Schema load(Connection c, List<String> only) throws SQLException {
    record Name(String schema, String table) {}
    Map<Name, Table> tables = new LinkedHashMap<>();
    try (PreparedStatement s =
        c.prepareStatement(
            """
            SELECT n.nspname, c.relname, a.attname, format_type(a.atttypid, NULL) AS type,
                has_schema_privilege(n.oid, 'USAGE')
                    AND has_table_privilege(c.oid, 'SELECT') AS readable,
                ARRAY(SELECT k.attname::text
                      FROM pg_index i
                      CROSS JOIN LATERAL unnest(i.indkey) WITH ORDINALITY AS o (attnum, n)
                      JOIN pg_attribute k ON k.attrelid = c.oid AND k.attnum = o.attnum
                      WHERE i.indrelid = c.oid AND i.indisprimary ORDER BY o.n) AS key
            FROM pg_class c
            JOIN pg_namespace n ON n.oid = c.relnamespace
            JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped
            WHERE c.relkind IN ('r', 'p') AND NOT c.relispartition
              AND n.nspname !~ '^pg_' AND n.nspname <> 'information_schema'
              AND (cardinality(?::text[]) = 0 OR n.nspname = ANY (?::text[]))
            ORDER BY n.nspname, c.relname, a.attnum
            """)) {
      var schemas = c.createArrayOf("text", only.toArray());
      s.setArray(1, schemas);
      s.setArray(2, schemas);
      try (ResultSet rs = s.executeQuery()) {
        while (rs.next()) {
          Name name = new Name(rs.getString(1), rs.getString(2));
          Table table = tables.get(name);
          if (table == null) {
            table =
                new Table(
                    name.schema(),
                    name.table(),
                    new ArrayList<>(),
                    List.of((String[]) rs.getArray("key").getArray()),
                    rs.getBoolean("readable"));
            tables.put(name, table);
          }
          table.columns().add(new Column(rs.getString("attname"), rs.getString("type")));
        }
      }
    }
    List<ForeignKey> keys = new ArrayList<>();
    try (PreparedStatement s =
            c.prepareStatement(
                """
                SELECT fn.nspname, f.relname, fa.attname, tn.nspname, t.relname, ta.attname
                FROM pg_constraint k
                JOIN pg_class f ON f.oid = k.conrelid
                JOIN pg_namespace fn ON fn.oid = f.relnamespace
                JOIN pg_attribute fa ON fa.attrelid = f.oid AND fa.attnum = k.conkey[1]
                JOIN pg_class t ON t.oid = k.confrelid
                JOIN pg_namespace tn ON tn.oid = t.relnamespace
                JOIN pg_attribute ta ON ta.attrelid = t.oid AND ta.attnum = k.confkey[1]
                WHERE k.contype = 'f' AND cardinality(k.conkey) = 1 AND k.conparentid = 0
                ORDER BY 1, 2, 3
                """);
        ResultSet rs = s.executeQuery()) {
      while (rs.next()) {
        keys.add(
            new ForeignKey(
                rs.getString(1),
                rs.getString(2),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                rs.getString(6)));
      }
    }
    return new Schema(List.copyOf(tables.values()), keys);
  }
}
