/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.csv;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;

/**
 * An in-memory DuckDB for one CSV import. DuckDB's reader sniffs the delimiter, so a semicolon- or
 * tab-separated file saved by a spreadsheet reads the same as the comma-separated one OpenMetadata
 * writes, and it keeps quoted line breaks, a byte-order mark and ragged rows intact. Every value is
 * read as text, and {@code rowid} keeps file order.
 *
 * <p>Each instance owns a private temporary directory for its CSV files and DuckDB's spill files,
 * deleted on {@link #close()}.
 */
@Slf4j
public final class DuckDbCsv implements AutoCloseable {
  private static final String JDBC_URL = "jdbc:duckdb:";
  private static final String MAX_LINE_BYTES = "67108864";
  // parallel=false: the parallel scanner rejects null_padding (ragged rows) together with the
  // quoted line breaks descriptions are full of.
  private static final String READ_OPTIONS =
      "header=false, all_varchar=true, null_padding=true, strict_mode=false, parallel=false, "
          + "quote='\"', escape='\"', max_line_size="
          + MAX_LINE_BYTES;

  private static final int HEAD_CHARS = 64 * 1024;

  private static volatile Limits limits = new Limits("2GB", 2);

  private final Connection connection;
  private final Path workDirectory;

  /** Caps on one DuckDB: uncapped, it claims 80% of memory and every core. */
  public record Limits(String memoryLimit, int threads) {}

  private DuckDbCsv(Connection connection, Path workDirectory) {
    this.connection = connection;
    this.workDirectory = workDirectory;
  }

  public static void configure(Limits configured) {
    limits = configured;
  }

  public static DuckDbCsv open() throws IOException {
    Path workDirectory = Files.createTempDirectory("om-csv-duckdb-");
    Connection connection;
    try {
      connection = connect(workDirectory);
    } catch (SQLException | LinkageError e) {
      deleteRecursively(workDirectory);
      throw new UnavailableException(e);
    }
    return new DuckDbCsv(connection, workDirectory);
  }

  /**
   * DuckDB could not start here: its native library does not load on this platform, or the
   * configured limits are invalid. Callers fall back to reading the CSV without it.
   */
  public static final class UnavailableException extends IOException {
    UnavailableException(Throwable cause) {
      super("Could not start DuckDB for CSV processing: " + cause.getMessage(), cause);
    }
  }

  /**
   * The upload has a record with more values than any import's layout could use. It is refused
   * before any SQL is built: DuckDB, and the column list given to it, would hold one entry per
   * value, so a file of separators alone could exhaust the heap.
   */
  public static final class TooWideException extends IOException {
    TooWideException(long record) {
      super(
          String.format(
              "Record %d has more than %d values, more than any CSV import reads; check the"
                  + " file's separator.",
              record, MAX_COLUMNS));
    }
  }

  /** The most values a record of an upload may have. */
  public static final int MAX_COLUMNS = 4096;

  private static Connection connect(Path workDirectory) throws SQLException {
    Properties config = new Properties();
    config.setProperty("memory_limit", limits.memoryLimit());
    config.setProperty("threads", String.valueOf(limits.threads()));
    config.setProperty("temp_directory", workDirectory.resolve("spill").toString());
    config.setProperty("autoinstall_known_extensions", "false");
    config.setProperty("autoload_known_extensions", "false");
    return DriverManager.getConnection(JDBC_URL, config);
  }

  /** A new CSV file in this instance's directory, for a caller to stream content into. */
  public Path newFile(String name) {
    return workDirectory.resolve(name + ".csv");
  }

  public void writeFile(Path file, String csv) throws IOException {
    try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      writer.write(csv);
    }
  }

  /**
   * Reads {@code file} into table {@code table}, one VARCHAR per column named {@code column0..N},
   * and returns its width.
   */
  public int loadCsv(String table, Path file) throws SQLException, IOException {
    char delimiter = CsvDelimiter.detect(readHead(file));
    Width width = measureWidth(file, delimiter);
    execute(
        String.format(
            "CREATE TABLE %s AS SELECT * FROM read_csv('%s', %s, delim='%s'%s)",
            table,
            quoteLiteral(file.toString()),
            READ_OPTIONS,
            quoteLiteral(String.valueOf(delimiter)),
            columnsOption(width.malformed() ? 0 : width.widest())));
    return renameColumnsByPosition(table);
  }

  /**
   * The number of values in the file's widest record, or 0 when the file cannot be parsed strictly.
   * DuckDB sizes a table from the records it samples and, when lenient, drops what a wider record
   * holds past that width; a value with an unquoted separator in it would be cut short unseen.
   */
  /**
   * The widest record's number of values, and whether the file breaks the quoting rules (text after
   * a closing quote, or no closing quote) that make a strict parser refuse it.
   */
  record Width(int widest, boolean malformed) {}

  /**
   * Measures the file in one pass over its bytes, holding no record, the way RFC 4180 and Commons
   * CSV read it: a quote opens a quoted value only as the value's first character, and inside one a
   * doubled quote is a quote. It stops at the first record past {@link #MAX_COLUMNS}, so a file of
   * separators cannot exhaust the heap. The separator, quote and line breaks are ASCII, so the count
   * needs no decoding. A malformed file still has its records counted against the cap; DuckDB then
   * sizes it, as for any file a strict parser would refuse.
   */
  static Width measureWidth(Path file, char delimiter) throws IOException {
    try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
      WidthScan scan = new WidthScan(delimiter);
      int next;
      while ((next = in.read()) != -1) {
        scan.accept((char) next);
      }
      return scan.finish();
    }
  }

  private static final class WidthScan {
    private final char delimiter;
    private int widest;
    private int values = 1;
    private long record = 1;
    private boolean anyCharacter;
    private boolean atValueStart = true;
    private boolean quoted;
    private boolean quoteInQuoted;
    private boolean afterClosingQuote;
    private boolean afterCarriageReturn;
    private boolean malformed;

    WidthScan(char delimiter) {
      this.delimiter = delimiter;
    }

    void accept(char character) throws TooWideException {
      anyCharacter = true;
      // A quote seen inside a quoted value either doubles (a quote in the value) or closes it.
      boolean doubledQuote = quoteInQuoted && character == '"';
      if (quoteInQuoted && !doubledQuote) {
        quoted = false;
        afterClosingQuote = true;
      }
      quoteInQuoted = false;
      if (doubledQuote) {
        afterClosingQuote = false;
      } else if (quoted) {
        quoteInQuoted = character == '"';
      } else if (character == '"' && atValueStart) {
        quoted = true;
        atValueStart = false;
      } else if (character == delimiter) {
        if (++values > MAX_COLUMNS) {
          throw new TooWideException(record);
        }
        atValueStart = true;
        afterClosingQuote = false;
      } else if (character == '\n' || character == '\r') {
        widest = Math.max(widest, values);
        values = 1;
        record += character == '\n' && afterCarriageReturn ? 0 : 1;
        atValueStart = true;
        afterClosingQuote = false;
      } else {
        malformed |= afterClosingQuote;
        atValueStart = false;
      }
      afterCarriageReturn = character == '\r';
    }

    Width finish() {
      malformed |= quoted && !quoteInQuoted;
      if (!atValueStart || values > 1) {
        widest = Math.max(widest, values);
      }
      return new Width(anyCharacter ? widest : 0, malformed);
    }
  }

  private static String columnsOption(int width) {
    String columns =
        IntStream.range(0, width)
            .mapToObj(i -> "'column" + i + "': 'VARCHAR'")
            .collect(Collectors.joining(", "));
    // With the delimiter, quote and width given, nothing is left for the sniffer to detect, and
    // it would refuse a width that only a few records have.
    return width > 0 ? ", auto_detect=false, columns={" + columns + "}" : "";
  }

  private static String readHead(Path file) throws IOException {
    char[] head = new char[HEAD_CHARS];
    int read;
    try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      read = reader.read(head);
    }
    return read > 0 ? new String(head, 0, read) : "";
  }

  // DuckDB zero-pads the names it generates once a file has ten or more columns (column00).
  private int renameColumnsByPosition(String table) throws SQLException, IOException {
    List<List<String>> names =
        queryRows(
            String.format(
                "SELECT column_name FROM information_schema.columns WHERE table_name = '%s' "
                    + "ORDER BY ordinal_position",
                table));
    for (int position = 0; position < names.size(); position++) {
      String name = names.get(position).getFirst();
      if (!name.equals("column" + position)) {
        execute(
            String.format(
                "ALTER TABLE %s RENAME COLUMN \"%s\" TO column%d",
                table, name.replace("\"", "\"\""), position));
      }
    }
    return names.size();
  }

  /** The first {@code limit} rows of {@code table} in file order, empty cells as "". */
  public List<List<String>> head(String table, int limit) throws SQLException, IOException {
    return queryRows(String.format("SELECT * FROM %s ORDER BY rowid LIMIT %d", table, limit));
  }

  public List<List<String>> queryRows(String sql) throws SQLException, IOException {
    List<List<String>> rows = new ArrayList<>();
    forEachRow(sql, rows::add);
    return rows;
  }

  public void forEachRow(String sql, RowConsumer consumer) throws SQLException, IOException {
    try (Statement statement = connection.createStatement();
        ResultSet resultSet = statement.executeQuery(sql)) {
      int width = resultSet.getMetaData().getColumnCount();
      while (resultSet.next()) {
        consumer.accept(readRow(resultSet, width));
      }
    }
  }

  public int queryInt(String sql) throws SQLException {
    int value;
    try (Statement statement = connection.createStatement();
        ResultSet resultSet = statement.executeQuery(sql)) {
      value = resultSet.next() ? resultSet.getInt(1) : 0;
    }
    return value;
  }

  public void execute(String sql) throws SQLException {
    try (Statement statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }

  private static List<String> readRow(ResultSet resultSet, int width) throws SQLException {
    List<String> row = new ArrayList<>(width);
    for (int column = 1; column <= width; column++) {
      String value = resultSet.getString(column);
      row.add(value == null ? "" : value);
    }
    return row;
  }

  static String quoteLiteral(String value) {
    return value.replace("'", "''");
  }

  @Override
  public void close() {
    try {
      connection.close();
    } catch (SQLException e) {
      LOG.warn("Failed to close the CSV DuckDB connection", e);
    } finally {
      deleteRecursively(workDirectory);
    }
  }

  private static void deleteRecursively(Path directory) {
    try (Stream<Path> paths = Files.walk(directory)) {
      paths.sorted(Comparator.reverseOrder()).forEach(DuckDbCsv::deleteQuietly);
    } catch (IOException | UncheckedIOException e) {
      LOG.warn("Failed to delete CSV DuckDB directory {}", directory, e);
    }
  }

  private static void deleteQuietly(Path path) {
    try {
      Files.deleteIfExists(path);
    } catch (IOException e) {
      LOG.warn("Failed to delete {}", path, e);
    }
  }

  @FunctionalInterface
  public interface RowConsumer {
    void accept(List<String> row) throws IOException;
  }
}
