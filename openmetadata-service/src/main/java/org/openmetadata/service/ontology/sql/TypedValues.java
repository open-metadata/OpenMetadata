/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.ontology.sql;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.service.exception.BadRequestException;

/**
 * Parses every value that generated SQL compares a column with. A value parses as the data type of
 * its column or is refused with a 400 that names the column, the type and what the type expects.
 * Nothing else makes a {@link TypedValue}
 * (ADR:2026-11-22-generated-sql-keeps-typed-values-apart-from-its-text).
 */
public final class TypedValues {
  public static final int MAX_TEXT_LENGTH = 1024;
  public static final int MAX_LIST_VALUES = 100;
  public static final int MAX_SEARCH_TEXT_LENGTH = 256;

  static final DateTimeFormatter DATE =
      DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT)
          .withResolverStyle(ResolverStyle.STRICT);
  static final DateTimeFormatter TIME =
      new DateTimeFormatterBuilder()
          .appendPattern("HH:mm:ss")
          .appendFraction(ChronoField.NANO_OF_SECOND, 0, 6, true)
          .toFormatter(Locale.ROOT)
          .withResolverStyle(ResolverStyle.STRICT);

  private static final Pattern WHOLE_FORM = Pattern.compile("-?(0|[1-9][0-9]*)");
  private static final Pattern DECIMAL_FORM = Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?");
  private static final Pattern DATE_FORM = Pattern.compile("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}");
  private static final Pattern TIME_FORM =
      Pattern.compile("[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,6})?");
  private static final Pattern TIMESTAMP_FORM =
      Pattern.compile(DATE_FORM.pattern() + "[T ]" + TIME_FORM.pattern());
  private static final Pattern UUID_FORM =
      Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
  private static final int DATE_LENGTH = 10;

  private static final String WHOLE_EXPECTED =
      "a whole number is written in ASCII digits, with a leading minus sign when negative and no"
          + " leading zeros";
  private static final String DECIMAL_EXPECTED =
      "a decimal number is written in ASCII digits with at most one decimal point, a leading"
          + " minus sign when negative, and no exponent or leading zeros";
  private static final String TEXT_EXPECTED = "a string or a number is expected";
  private static final String BOOLEAN_EXPECTED = "a boolean is the JSON value true or false";
  private static final String DATE_EXPECTED =
      "a date is written YYYY-MM-DD and names a real calendar day";
  private static final String TIME_EXPECTED =
      "a time is written hh:mm:ss with at most six fraction digits";
  private static final String TIMESTAMP_EXPECTED =
      "a timestamp is written YYYY-MM-DD hh:mm:ss with at most six fraction digits and no offset";
  private static final String UUID_EXPECTED =
      "a UUID is written as 32 hexadecimal digits in groups of 8, 4, 4, 4 and 12";

  /** How the values of a data type are written. A data type with no kind takes no value. */
  public enum Kind {
    WHOLE,
    DECIMAL,
    TEXT,
    BOOL,
    DATE,
    TIME,
    TIMESTAMP,
    UUID
  }

  private record Range(BigInteger min, BigInteger max) {
    static Range of(final long min, final long max) {
      return new Range(BigInteger.valueOf(min), BigInteger.valueOf(max));
    }

    boolean holds(final BigInteger value) {
      return value.compareTo(min) >= 0 && value.compareTo(max) <= 0;
    }
  }

  /**
   * The values each whole-number type holds. TINYINT is signed on some engines and unsigned on
   * others, so it takes both ranges.
   */
  private static final Map<ColumnDataType, Range> WHOLE_RANGES =
      Map.of(
          ColumnDataType.TINYINT,
          Range.of(Byte.MIN_VALUE, 255),
          ColumnDataType.BYTEINT,
          Range.of(Byte.MIN_VALUE, Byte.MAX_VALUE),
          ColumnDataType.SMALLINT,
          Range.of(Short.MIN_VALUE, Short.MAX_VALUE),
          ColumnDataType.INT,
          Range.of(Integer.MIN_VALUE, Integer.MAX_VALUE),
          ColumnDataType.BIGINT,
          Range.of(Long.MIN_VALUE, Long.MAX_VALUE),
          ColumnDataType.LARGEINT,
          new Range(
              BigInteger.TWO.pow(127).negate(), BigInteger.TWO.pow(127).subtract(BigInteger.ONE)));

  private TypedValues() {}

  /** One value for one column, such as a part of a record key or the operand of a comparison. */
  public static TypedValue value(final Column column, final Object raw) {
    final Kind kind = kindOf(column);
    if (raw == null) {
      throw new BadRequestException(
          String.format("The value for column %s is null", column.getName()));
    }
    final String text = textOf(column, raw);
    final ParsedValue parsed = parse(kind, column, raw, text);
    // Only a boolean parses without a text form.
    return new TypedValue(column.getDataType(), parsed, text == null ? raw.toString() : text);
  }

  /** A record key: one value for each key column, in the order of the key. */
  public static List<TypedValue> key(final List<Column> columns, final List<?> values) {
    return key(columns, values, "key");
  }

  /** A key that the request calls {@code name}, such as the key of the record to start after. */
  public static List<TypedValue> key(
      final List<Column> columns, final List<?> values, final String name) {
    if (columns.size() != values.size()) {
      throw new BadRequestException(
          String.format(
              "The %s has %s but the request gives %s",
              name, counted(columns.size(), "column"), counted(values.size(), "value")));
    }
    return IntStream.range(0, columns.size())
        .mapToObj(index -> value(columns.get(index), values.get(index)))
        .toList();
  }

  /** Text to search a character column for. {@link TypedStatement.Builder#contains} takes it. */
  public static TypedValue searchText(final Column column, final String text) {
    if (kindOf(column) != Kind.TEXT) {
      throw new BadRequestException(
          String.format(
              "A search reads character data, and column %s has data type %s",
              column.getName(), column.getDataType().value()));
    }
    if (text == null) {
      throw new BadRequestException("Search text is null");
    }
    if (text.length() > MAX_SEARCH_TEXT_LENGTH) {
      throw new BadRequestException(
          String.format("Search text must have at most %d characters", MAX_SEARCH_TEXT_LENGTH));
    }
    if (holdsControlCharacter(text)) {
      throw new BadRequestException("Search text must not hold a control character");
    }
    return new TypedValue(column.getDataType(), new ParsedValue.Text(text), text);
  }

  /**
   * A row filter with each value parsed as the type of {@code column}, the column its path names.
   * A null test takes no value, so it applies to a column of any type.
   */
  public static TypedRowFilter rowFilter(final Column column, final OntologyRowFilter filter) {
    final List<TypedValue> values =
        switch (filter.getOperator()) {
          case IS_NULL, IS_NOT_NULL -> List.of();
          case IN -> members(column, filter.getValue());
          case EQUALS,
              NOT_EQUALS,
              LESS_THAN,
              LESS_THAN_OR_EQUALS,
              GREATER_THAN,
              GREATER_THAN_OR_EQUALS -> List.of(value(column, filter.getValue()));
        };
    return new TypedRowFilter(filter.getColumn(), filter.getOperator(), values);
  }

  /** The search text of {@code searched} as the pattern a driver binds, its wildcards escaped. */
  static TypedValue pattern(final TypedValue searched, final String escaped) {
    return new TypedValue(searched.type(), new ParsedValue.Text(escaped), searched.source());
  }

  static boolean holdsControlCharacter(final String text) {
    return text.codePoints().anyMatch(Character::isISOControl);
  }

  private static List<TypedValue> members(final Column column, final Object raw) {
    if (!(raw instanceof List<?> list) || list.isEmpty() || list.size() > MAX_LIST_VALUES) {
      throw new BadRequestException(
          String.format(
              "A row filter on column %s with `in` takes a list of 1 to %d values",
              column.getName(), MAX_LIST_VALUES));
    }
    return list.stream().map(member -> value(column, member)).toList();
  }

  /**
   * Whether every column of {@code columns} has a data type whose values the generator writes.
   * {@link #value} refuses a column for which this is false, so a statement can ask it before it
   * orders by a key whose values it could never write.
   */
  public static boolean takeValues(final List<Column> columns) {
    return columns.stream().allMatch(column -> kind(column).isPresent());
  }

  /** How the values of the column's data type are written, or empty when it takes no value. */
  public static Optional<Kind> kind(final Column column) {
    return Optional.ofNullable(
        switch (column.getDataType()) {
          case TINYINT, BYTEINT, SMALLINT, INT, BIGINT, LARGEINT -> Kind.WHOLE;
          case DECIMAL, NUMERIC, NUMBER, FLOAT, DOUBLE -> Kind.DECIMAL;
          case VARCHAR, CHAR, STRING, TEXT, MEDIUMTEXT, ENUM -> Kind.TEXT;
          case BOOLEAN, BIT -> Kind.BOOL;
          case DATE -> Kind.DATE;
          case TIME -> Kind.TIME;
          case TIMESTAMP, TIMESTAMPZ, DATETIME -> Kind.TIMESTAMP;
          case UUID -> Kind.UUID;
          default -> null;
        });
  }

  private static Kind kindOf(final Column column) {
    return kind(column).orElseThrow(() -> unsupported(column));
  }

  /**
   * The text a value arrives as: a string as written, a JSON number in plain decimal form, and
   * null for anything else. A number takes the length cap of a string.
   */
  private static String textOf(final Column column, final Object raw) {
    final String text =
        switch (raw) {
          case String string -> string;
          case BigDecimal number -> plain(column, number);
          case Double number -> floating(column, number, number.toString());
          case Float number -> floating(column, number, number.toString());
          case Number number -> number.toString();
          default -> null;
        };
    return text == null ? null : bounded(column, text);
  }

  private static String floating(final Column column, final double number, final String written) {
    return Double.isFinite(number) ? plain(column, new BigDecimal(written)) : written;
  }

  /**
   * Plain decimal form. An exponent writes one digit for each power of ten, so a number whose
   * exponent passes the length cap is refused before its digits are written out.
   */
  private static String plain(final Column column, final BigDecimal number) {
    if (Math.abs((long) number.scale()) > MAX_TEXT_LENGTH) {
      throw tooLong(column);
    }
    return number.toPlainString();
  }

  private static String bounded(final Column column, final String text) {
    if (text.length() > MAX_TEXT_LENGTH) {
      throw tooLong(column);
    }
    if (holdsControlCharacter(text)) {
      throw new BadRequestException(
          String.format(
              "The value for column %s must not hold a control character", column.getName()));
    }
    return text;
  }

  /**
   * @param text the value as text, or null when it arrived as neither a string nor a number
   */
  private static ParsedValue parse(
      final Kind kind, final Column column, final Object raw, final String text) {
    final String written = raw instanceof String ? text : null;
    return switch (kind) {
      case WHOLE -> new ParsedValue.WholeNumber(whole(column, text));
      case DECIMAL -> new ParsedValue.DecimalNumber(
          new BigDecimal(matching(column, text, DECIMAL_FORM, DECIMAL_EXPECTED)));
      case TEXT -> new ParsedValue.Text(present(column, text, TEXT_EXPECTED));
      case BOOL -> new ParsedValue.Bool(bool(column, raw));
      case DATE -> new ParsedValue.CalendarDate(date(column, written, DATE_EXPECTED));
      case TIME -> new ParsedValue.TimeOfDay(time(column, written, TIME_EXPECTED));
      case TIMESTAMP -> new ParsedValue.Timestamp(timestamp(column, written));
      case UUID -> new ParsedValue.Uuid(
          UUID.fromString(matching(column, written, UUID_FORM, UUID_EXPECTED)));
    };
  }

  private static String present(final Column column, final String text, final String expected) {
    if (text == null) {
      throw unparsed(column, expected);
    }
    return text;
  }

  private static String matching(
      final Column column, final String text, final Pattern form, final String expected) {
    if (!form.matcher(present(column, text, expected)).matches()) {
      throw unparsed(column, expected);
    }
    return text;
  }

  private static BigInteger whole(final Column column, final String text) {
    final BigInteger value = new BigInteger(matching(column, text, WHOLE_FORM, WHOLE_EXPECTED));
    final Range range = WHOLE_RANGES.get(column.getDataType());
    if (!range.holds(value)) {
      throw unparsed(
          column,
          String.format("the type holds whole numbers from %s to %s", range.min(), range.max()));
    }
    return value;
  }

  private static boolean bool(final Column column, final Object raw) {
    if (!(raw instanceof Boolean value)) {
      throw unparsed(column, BOOLEAN_EXPECTED);
    }
    return value;
  }

  private static LocalDate date(final Column column, final String text, final String expected) {
    try {
      return LocalDate.parse(matching(column, text, DATE_FORM, expected), DATE);
    } catch (final DateTimeException invalid) {
      throw unparsed(column, expected);
    }
  }

  private static LocalTime time(final Column column, final String text, final String expected) {
    try {
      return LocalTime.parse(matching(column, text, TIME_FORM, expected), TIME);
    } catch (final DateTimeException invalid) {
      throw unparsed(column, expected);
    }
  }

  private static LocalDateTime timestamp(final Column column, final String text) {
    matching(column, text, TIMESTAMP_FORM, TIMESTAMP_EXPECTED);
    return LocalDateTime.of(
        date(column, text.substring(0, DATE_LENGTH), TIMESTAMP_EXPECTED),
        time(column, text.substring(DATE_LENGTH + 1), TIMESTAMP_EXPECTED));
  }

  private static String counted(final int count, final String noun) {
    return count + " " + noun + (count == 1 ? "" : "s");
  }

  private static BadRequestException tooLong(final Column column) {
    return new BadRequestException(
        String.format(
            "The value for column %s must have at most %d characters",
            column.getName(), MAX_TEXT_LENGTH));
  }

  private static BadRequestException unparsed(final Column column, final String expected) {
    return new BadRequestException(
        String.format(
            "The value for column %s does not parse as %s: %s",
            column.getName(), column.getDataType().value(), expected));
  }

  private static BadRequestException unsupported(final Column column) {
    return new BadRequestException(
        String.format(
            "SQL generation does not support column type %s of column %s",
            column.getDataType().value(), column.getName()));
  }
}
