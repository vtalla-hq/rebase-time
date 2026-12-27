package io.github.vtallahq.rebase.migrator.dbscan;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Properties;

/**
 * Somebody else's database. Every query runs in its own short transaction that PostgreSQL itself
 * holds to READ ONLY and to the timeouts, and that ends in a rollback.
 */
final class ReadOnlyDatabase implements AutoCloseable {
  @FunctionalInterface
  interface Query<T> {
    T run(Connection connection) throws SQLException;
  }

  private final Connection connection;
  private final Duration statementTimeout;

  ReadOnlyDatabase(String url, String user, String password, Duration statementTimeout)
      throws SQLException {
    Properties p = new Properties();
    if (user != null) {
      p.setProperty("user", user);
    }
    if (password != null) {
      p.setProperty("password", password);
    }
    p.setProperty("ApplicationName", "rebase-scan");
    p.setProperty("connectTimeout", "10");
    this.connection = DriverManager.getConnection(url, p);
    this.statementTimeout = statementTimeout;
    connection.setReadOnly(true);
    connection.setAutoCommit(false);
  }

  <T> T read(Query<T> query) throws SQLException {
    try {
      try (Statement s = connection.createStatement()) {
        s.execute("SET TRANSACTION READ ONLY");
        s.execute("SET LOCAL statement_timeout = " + statementTimeout.toMillis());
        s.execute("SET LOCAL lock_timeout = 2000");
        s.execute("SET LOCAL idle_in_transaction_session_timeout = 60000");
        // A schema could define its own count() or =, so use the built-in ones only.
        s.execute("SET LOCAL search_path = pg_catalog");
        try (ResultSet rs = s.executeQuery("SHOW transaction_read_only")) {
          rs.next();
          if (!"on".equals(rs.getString(1))) {
            throw new SQLException("The server did not accept a read-only transaction");
          }
        }
      }
      return query.run(connection);
    } finally {
      connection.rollback();
    }
  }

  @Override
  public void close() throws SQLException {
    connection.close();
  }
}
