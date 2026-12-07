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

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.openmetadata.schema.api.data.OntologyConceptQueryDialect;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.ontology.sql.TypedStatement.Part;

/**
 * The engines that read a name, a string and a search pattern the same way. Two engines of one
 * dialect can still read a backslash differently, so the family writes them, not the dialect.
 *
 * <p>{@link #finish} is the one place where a value becomes statement text. A service type is
 * listed only when its engine reads what its family writes; any other type is a named 400
 * (ADR:2026-11-22-generated-sql-keeps-typed-values-apart-from-its-text).
 */
public enum SqlEngineFamily {
  POSTGRES(
      OntologyConceptQueryDialect.ANSI,
      Names.QUOTED_WHEN_NEEDED,
      Strings.E_WHEN_BACKSLASHED,
      Wildcards.BANG,
      "Postgres",
      "Timescale"),
  REDSHIFT(
      OntologyConceptQueryDialect.ANSI,
      Names.QUOTED_WHEN_NEEDED,
      Strings.DOUBLED_BACKSLASH,
      Wildcards.BANG,
      "Redshift"),
  TRINO(
      OntologyConceptQueryDialect.ANSI,
      Names.QUOTED_WHEN_NEEDED,
      Strings.STANDARD,
      Wildcards.BANG,
      "Trino",
      "Presto",
      "Athena"),
  MYSQL(
      OntologyConceptQueryDialect.MYSQL,
      Names.BACKTICKS,
      Strings.DOUBLED_BACKSLASH,
      Wildcards.BACKSLASH,
      "Mysql",
      "MariaDB",
      "SingleStore",
      "Doris",
      "StarRocks"),
  CLICKHOUSE(
      OntologyConceptQueryDialect.MYSQL,
      Names.ESCAPED_BACKTICKS,
      Strings.DOUBLED_BACKSLASH,
      Wildcards.BACKSLASH,
      "Clickhouse"),
  BIGQUERY(
      OntologyConceptQueryDialect.BIGQUERY,
      Names.ESCAPED_BACKTICKS,
      Strings.BACKSLASHED_QUOTE,
      Wildcards.BACKSLASH,
      "BigQuery"),
  SNOWFLAKE(
      OntologyConceptQueryDialect.SNOWFLAKE,
      Names.DOUBLE_QUOTED,
      Strings.DOUBLED_BACKSLASH,
      Wildcards.BANG,
      "Snowflake"),
  SPARK(
      OntologyConceptQueryDialect.SPARK,
      Names.BACKTICKS,
      Strings.BACKSLASHED_QUOTE,
      Wildcards.BACKSLASH,
      "Databricks",
      "UnityCatalog",
      "Hive",
      "Impala",
      "Iomete"),
  TSQL(
      OntologyConceptQueryDialect.TSQL,
      Names.BRACKETS,
      Strings.NATIONAL,
      Wildcards.BANG_AND_BRACKET,
      "Mssql",
      "AzureSQL",
      "Synapse",
      "MicrosoftFabric");

  private static final Map<String, SqlEngineFamily> BY_SERVICE_TYPE =
      Arrays.stream(values())
          .flatMap(family -> family.serviceTypes.stream().map(type -> Map.entry(type, family)))
          .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));

  private final OntologyConceptQueryDialect dialect;
  private final Names names;
  private final Strings strings;
  private final Wildcards wildcards;
  private final Set<String> serviceTypes;

  SqlEngineFamily(
      final OntologyConceptQueryDialect dialect,
      final Names names,
      final Strings strings,
      final Wildcards wildcards,
      final String... serviceTypes) {
    this.dialect = dialect;
    this.names = names;
    this.strings = strings;
    this.wildcards = wildcards;
    this.serviceTypes = Set.of(serviceTypes);
  }

  public static SqlEngineFamily ofServiceType(final String serviceType) {
    return forServiceType(serviceType)
        .orElseThrow(
            () ->
                new BadRequestException(
                    String.format("SQL generation does not support %s", serviceType)));
  }

  /** The family that writes for the service type, or empty when no statement is written for it. */
  public static Optional<SqlEngineFamily> forServiceType(final String serviceType) {
    return Optional.ofNullable(serviceType).map(BY_SERVICE_TYPE::get);
  }

  public OntologyConceptQueryDialect dialect() {
    return dialect;
  }

  /**
   * The finished text of {@code statement}, for a consumer that takes one SQL string and no
   * parameters. Every colon is written {@code \:}, in a name and in a string too, so a consumer
   * that looks for {@code :name} parameters in the text finds none and reads back the colon.
   */
  public String inline(final TypedStatement statement) {
    return finish(statement).escapedSql();
  }

  /**
   * Both finished forms of {@code statement}, written once: the text a person reads, and that text
   * with every colon written {@code \:}. The second form is the one to run through a reader of
   * {@code :name} parameters. The first would start a parameter at each colon there.
   */
  public FinishedStatement finish(final TypedStatement statement) {
    final StringBuilder text = new StringBuilder();
    for (final Part part : statement.parts()) {
      text.append(
          switch (part) {
            case Part.Sql sql -> sql.text();
            case Part.Name name -> names.quote(name.name());
            case Part.Value value -> literal(value.value());
            case Part.Contains contains -> strings.literal(pattern(contains.text()))
                + wildcards.clause();
          });
    }
    return new FinishedStatement(text.toString(), escapeColons(text.toString()));
  }

  /** The form of {@code statement} that a driver binds, with each value as a parameter. */
  public BoundStatement bind(final TypedStatement statement) {
    final StringBuilder text = new StringBuilder();
    final List<TypedValue> parameters = new ArrayList<>();
    for (final Part part : statement.parts()) {
      text.append(
          switch (part) {
            case Part.Sql sql -> sql.text();
            case Part.Name name -> escapeColons(names.quote(name.name()));
            case Part.Value value -> parameter(parameters, value.value());
            case Part.Contains contains -> parameter(parameters, bindable(contains.text()))
                + wildcards.clause();
          });
    }
    return new BoundStatement(text.toString(), List.copyOf(parameters));
  }

  private static String parameter(final List<TypedValue> parameters, final TypedValue value) {
    parameters.add(value);
    return ":p" + (parameters.size() - 1);
  }

  /** The pattern a driver binds for a search. Its wildcards are escaped and the driver quotes it. */
  private TypedValue bindable(final TypedValue searched) {
    return TypedValues.pattern(searched, pattern(searched));
  }

  private String pattern(final TypedValue searched) {
    return wildcards.containing(((ParsedValue.Text) searched.parsed()).value());
  }

  private static String escapeColons(final String text) {
    return text.replace(":", "\\:");
  }

  private String literal(final TypedValue value) {
    return switch (value.parsed()) {
      case ParsedValue.WholeNumber number -> number.value().toString();
      case ParsedValue.DecimalNumber number -> number.value().toPlainString();
      case ParsedValue.Text text -> strings.literal(text.value());
      case ParsedValue.Bool bool -> bool(bool.value());
      case ParsedValue.CalendarDate date -> typed(
          "DATE", "date", TypedValues.DATE.format(date.value()));
      case ParsedValue.TimeOfDay time -> typed(
          "TIME", "time", TypedValues.TIME.format(time.value()));
      case ParsedValue.Timestamp timestamp -> timestamp(value.type(), timestamp.value());
      case ParsedValue.Uuid uuid -> uuid(uuid.value().toString());
    };
  }

  private String bool(final boolean value) {
    if (this == TSQL) {
      return value ? "1" : "0";
    }
    return value ? "TRUE" : "FALSE";
  }

  /** A typed literal, or on T-SQL, which has none, a cast of a Unicode string. */
  private String typed(final String keyword, final String castType, final String text) {
    return this == TSQL
        ? "CAST(" + strings.literal(text) + " AS " + castType + ")"
        : keyword + " " + strings.literal(text);
  }

  /**
   * BigQuery compares a DATETIME column with a DATETIME literal only. T-SQL reads the form with a
   * {@code T} the same way under every session date format.
   */
  private String timestamp(final ColumnDataType type, final LocalDateTime value) {
    final String date = TypedValues.DATE.format(value);
    final String time = TypedValues.TIME.format(value);
    final boolean datetime = this == BIGQUERY && type == ColumnDataType.DATETIME;
    return typed(
        datetime ? "DATETIME" : "TIMESTAMP", "datetime2", date + (this == TSQL ? "T" : " ") + time);
  }

  /** Trino compares a UUID column with a UUID literal only. The others read a string. */
  private String uuid(final String text) {
    return this == TRINO ? "UUID " + strings.literal(text) : strings.literal(text);
  }

  /**
   * How a family writes a name the catalog holds. Quoting never changes how the backtick and
   * bracket engines resolve a name, so they quote every name.
   */
  private enum Names {
    /**
     * These engines store and fold names in lowercase, so only a name that folding or a reserved
     * word would misread is quoted.
     */
    QUOTED_WHEN_NEEDED,
    /**
     * The catalog holds each name in the case the engine reports, so the quoted name always
     * resolves to the stored object, while an unquoted lowercase name would fold to upper case.
     */
    DOUBLE_QUOTED,
    BACKTICKS,
    /** These engines read backslash escapes inside a backtick name. */
    ESCAPED_BACKTICKS,
    BRACKETS;

    private static final Pattern PLAIN = Pattern.compile("[a-z_][a-z0-9_]*");

    String quote(final String name) {
      return switch (this) {
        case QUOTED_WHEN_NEEDED -> readsPlain(name) ? name : doubleQuoted(name);
        case DOUBLE_QUOTED -> doubleQuoted(name);
        case BACKTICKS -> "`" + name.replace("`", "``") + "`";
        case ESCAPED_BACKTICKS -> "`" + name.replace("\\", "\\\\").replace("`", "\\`") + "`";
        case BRACKETS -> "[" + name.replace("]", "]]") + "]";
      };
    }

    private static boolean readsPlain(final String name) {
      return PLAIN.matcher(name).matches() && !OntologySqlReservedWords.ANSI.contains(name);
    }

    private static String doubleQuoted(final String name) {
      return "\"" + name.replace("\"", "\"\"") + "\"";
    }
  }

  /** How a family writes character data as a string literal. */
  private enum Strings {
    /** The quote doubled and a backslash as it is. */
    STANDARD,
    /** A Unicode string, {@code N'…'}, with the quote doubled. */
    NATIONAL,
    /** The backslash and the quote doubled. These engines read a backslash as an escape. */
    DOUBLED_BACKSLASH,
    /** The backslash doubled and the quote written {@code \'}. These engines read no doubled quote. */
    BACKSLASHED_QUOTE,
    /**
     * {@code E'…'} with the backslash doubled when the text holds a backslash, the standard form
     * otherwise. Both read the same whether or not the server reads backslash escapes in an
     * ordinary string.
     */
    E_WHEN_BACKSLASHED;

    String literal(final String text) {
      return switch (this) {
        case STANDARD -> "'" + text.replace("'", "''") + "'";
        case NATIONAL -> "N" + STANDARD.literal(text);
        case DOUBLED_BACKSLASH -> STANDARD.literal(text.replace("\\", "\\\\"));
        case BACKSLASHED_QUOTE -> "'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'";
        case E_WHEN_BACKSLASHED -> text.contains("\\")
            ? "E" + DOUBLED_BACKSLASH.literal(text)
            : STANDARD.literal(text);
      };
    }
  }

  /** How a family makes {@code %} and {@code _} plain in the operand of {@code LIKE}. */
  private enum Wildcards {
    BANG("!%_", '!', " ESCAPE '!'"),
    /** T-SQL also reads {@code [} as the start of a character class. */
    BANG_AND_BRACKET("!%_[", '!', " ESCAPE '!'"),
    /** These engines escape with a backslash and take no other escape character. */
    BACKSLASH("\\%_", '\\', "");

    private final String special;
    private final char escape;
    private final String clause;

    Wildcards(final String special, final char escape, final String clause) {
      this.special = special;
      this.escape = escape;
      this.clause = clause;
    }

    String clause() {
      return clause;
    }

    /** The pattern that matches any text containing {@code text} as it is written. */
    String containing(final String text) {
      final StringBuilder pattern = new StringBuilder("%");
      for (final char character : text.toCharArray()) {
        if (special.indexOf(character) >= 0) {
          pattern.append(escape);
        }
        pattern.append(character);
      }
      return pattern.append('%').toString();
    }
  }
}
