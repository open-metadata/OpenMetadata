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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads an uploaded CSV one record at a time, every value as text, in file order, holding only the
 * record in progress. The delimiter is detected ({@link CsvDelimiter}), so a semicolon- or
 * tab-separated file saved by a spreadsheet reads the same as the comma-separated one OpenMetadata
 * writes.
 *
 * <p>Values are read as RFC 4180 and Commons CSV read them: a quote opens a quoted value only as its
 * first character, and inside one a doubled quote is a quote and a line break is part of the value.
 * Text after a closing quote stays in its value, as a lenient reader keeps it. A quote that is never
 * closed refuses the file ({@link UnclosedQuoteException}): read on, it would turn every later row
 * into one value. A byte-order mark is dropped and empty lines are skipped. Each record keeps its
 * own length; {@link #valueOf} reads past a record's end as empty, so one wide record costs only its
 * own values.
 */
public final class CsvRows {
  /** The most values a record of an upload may have. */
  public static final int MAX_COLUMNS = 4096;

  private static final int HEAD_CHARS = 64 * 1024;
  private static final char QUOTE = '"';
  private static final char BYTE_ORDER_MARK = '\uFEFF';

  private CsvRows() {}

  /** Takes each record as it is read. */
  @FunctionalInterface
  public interface RecordSink {
    /** Takes the next record, which it may keep; false stops the reading. */
    boolean accept(List<String> record) throws IOException;
  }

  /**
   * A record has more values than any import's layout could use. It is refused as soon as it is
   * read, so a file of separators alone cannot exhaust the heap.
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

  /** A quoted value is never closed, so the file's records cannot be told apart. */
  public static final class UnclosedQuoteException extends IOException {
    UnclosedQuoteException(long record) {
      super(
          String.format(
              "Record %d opens a quoted value that is never closed; check the file's quotes.",
              record));
    }
  }

  /** Reads every record of {@code file}, in file order, unless {@code sink} stops it. */
  public static void forEach(Path file, RecordSink sink) throws IOException {
    char delimiter = CsvDelimiter.detect(readHead(file));
    try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      parse(reader, delimiter, sink);
    }
  }

  /** Reads every record of {@code csv}, in order, unless {@code sink} stops it. */
  public static void forEach(String csv, RecordSink sink) throws IOException {
    String text = csv == null ? "" : csv;
    char delimiter = CsvDelimiter.detect(text.substring(0, Math.min(text.length(), HEAD_CHARS)));
    parse(new StringReader(text), delimiter, sink);
  }

  /**
   * The first {@code limit} records of {@code file}. A malformed record further on is found only
   * when the whole file is read.
   */
  public static List<List<String>> head(Path file, int limit) throws IOException {
    List<List<String>> head = new ArrayList<>();
    if (limit > 0) {
      forEach(
          file,
          record -> {
            head.add(record);
            return head.size() < limit;
          });
    }
    return head;
  }

  /** The value at {@code column} of {@code record}, or empty past its end. */
  public static String valueOf(List<String> record, int column) {
    return column < record.size() ? record.get(column) : "";
  }

  private static String readHead(Path file) throws IOException {
    char[] head = new char[HEAD_CHARS];
    int read;
    try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      read = reader.read(head);
    }
    return read > 0 ? new String(head, 0, read) : "";
  }

  private static void parse(Reader input, char delimiter, RecordSink sink) throws IOException {
    Parser parser = new Parser(delimiter, sink);
    try (BufferedReader reader = new BufferedReader(input)) {
      int next = reader.read();
      if (next == BYTE_ORDER_MARK) {
        next = reader.read();
      }
      while (next != -1 && !parser.stopped) {
        parser.accept((char) next);
        next = reader.read();
      }
    }
    parser.finish();
  }

  /** Reads one character at a time, holding only the record in progress. */
  private static final class Parser {
    private final char delimiter;
    private final RecordSink sink;
    private List<String> record = new ArrayList<>();
    private final StringBuilder value = new StringBuilder();
    private long recordNumber = 1;
    private boolean stopped;
    private boolean lineHasContent;
    private boolean atValueStart = true;
    private boolean quoted;
    private boolean quoteInQuoted;
    private boolean afterCarriageReturn;

    Parser(char delimiter, RecordSink sink) {
      this.delimiter = delimiter;
      this.sink = sink;
    }

    void accept(char character) throws IOException {
      boolean consumed = false;
      if (quoted) {
        consumed = acceptQuoted(character);
      }
      if (!consumed) {
        acceptUnquoted(character);
      }
    }

    // Inside a quoted value: a quote either doubles (a quote in the value) or closes the value.
    private boolean acceptQuoted(char character) {
      boolean consumed = true;
      if (quoteInQuoted) {
        quoteInQuoted = false;
        if (character == QUOTE) {
          value.append(QUOTE);
        } else {
          quoted = false;
          consumed = false;
        }
      } else if (character == QUOTE) {
        quoteInQuoted = true;
      } else {
        value.append(character);
      }
      afterCarriageReturn = false;
      return consumed;
    }

    private void acceptUnquoted(char character) throws IOException {
      // A line feed right after a carriage return ends nothing more: the pair is one line break.
      boolean secondHalfOfCrLf = character == '\n' && afterCarriageReturn;
      afterCarriageReturn = character == '\r';
      if (secondHalfOfCrLf) {
        afterCarriageReturn = false;
      } else if (character == '\n' || character == '\r') {
        endRecord();
      } else if (character == delimiter) {
        endValue();
        lineHasContent = true;
      } else if (character == QUOTE && atValueStart) {
        quoted = true;
        atValueStart = false;
        lineHasContent = true;
      } else {
        value.append(character);
        atValueStart = false;
        lineHasContent = true;
      }
    }

    private void endValue() throws TooWideException {
      record.add(value.toString());
      value.setLength(0);
      atValueStart = true;
      if (record.size() >= MAX_COLUMNS) {
        throw new TooWideException(recordNumber);
      }
    }

    private void endRecord() throws IOException {
      if (lineHasContent) {
        record.add(value.toString());
        stopped = !sink.accept(record);
        record = new ArrayList<>();
      }
      value.setLength(0);
      atValueStart = true;
      lineHasContent = false;
      recordNumber++;
    }

    void finish() throws IOException {
      // A quote as the file's last character closes its value; any other open quote never closed.
      if (quoted && !quoteInQuoted && !stopped) {
        throw new UnclosedQuoteException(recordNumber);
      }
      if (!stopped) {
        endRecord();
      }
    }
  }
}
