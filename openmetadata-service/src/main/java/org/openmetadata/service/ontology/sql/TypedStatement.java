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

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.openmetadata.service.exception.BadRequestException;

/**
 * A SQL statement whose values stay apart from its text. It is an ordered list of parts of four
 * kinds: text the code wrote, names the catalog holds, typed values, and text to search for. A
 * statement never holds a value as text. An {@link SqlEngineFamily} turns it into finished text or
 * into the form a driver binds (ADR:2026-11-22-generated-sql-keeps-typed-values-apart-from-its-text).
 */
public final class TypedStatement {
  sealed interface Part {
    record Sql(String text) implements Part {}

    record Name(String name) implements Part {}

    record Value(TypedValue value) implements Part {}

    record Contains(TypedValue text) implements Part {}
  }

  private final List<Part> parts;

  private TypedStatement(final List<Part> parts) {
    this.parts = List.copyOf(parts);
  }

  public static Builder builder() {
    return new Builder();
  }

  List<Part> parts() {
    return parts;
  }

  public static final class Builder {
    /**
     * What statement text may hold. It has no quote, backslash, colon, semicolon, minus or slash,
     * so text can open no string, quoted name, bind parameter or comment and can end no statement.
     * A string or a quoted name reaches a statement only through {@link #value} and {@link #name}.
     * The tilde is the match operator of a regular expression.
     */
    private static final Pattern WRITTEN_TEXT = Pattern.compile("[A-Za-z0-9_ ,.()*=<>~\n]*");

    private final List<Part> parts = new ArrayList<>();

    private Builder() {}

    /** Text the code wrote: keywords, operators, aliases and numbers the code chose. */
    public Builder sql(final String text) {
      if (!WRITTEN_TEXT.matcher(text).matches()) {
        throw new IllegalArgumentException(
            "Statement text takes letters, digits, spaces, line breaks and _ , . ( ) * = < > ~."
                + " Pass a name to name() and a value to value()");
      }
      parts.add(new Part.Sql(text));
      return this;
    }

    /** A name the catalog holds, which the engine family quotes. */
    public Builder name(final String name) {
      if (TypedValues.holdsControlCharacter(name)) {
        throw new BadRequestException(
            "SQL generation does not support a name that holds a control character");
      }
      parts.add(new Part.Name(name));
      return this;
    }

    /** A column: the alias when one is given, then each segment of the path as a name. */
    public Builder column(final String alias, final List<String> path) {
      if (alias != null) {
        sql(alias + ".");
      }
      name(path.getFirst());
      path.subList(1, path.size()).forEach(segment -> sql(".").name(segment));
      return this;
    }

    public Builder value(final TypedValue value) {
      parts.add(new Part.Value(value));
      return this;
    }

    /** The values in parentheses, separated by commas, as {@code IN} takes them. */
    public Builder values(final List<TypedValue> values) {
      sql("(").value(values.getFirst());
      values.subList(1, values.size()).forEach(value -> sql(", ").value(value));
      return sql(")");
    }

    /**
     * The operand of {@code LIKE} that matches text containing {@code text}. The engine family
     * escapes the wildcards and adds the escape clause its engines need.
     */
    public Builder contains(final TypedValue text) {
      if (!(text.parsed() instanceof ParsedValue.Text)) {
        throw new IllegalArgumentException("LIKE searches character data only");
      }
      parts.add(new Part.Contains(text));
      return this;
    }

    /**
     * Every part of {@code inner}, as a statement inside this one. Each line of the inner
     * statement starts where {@code lineBreak} ends, so a nested statement reads as nested.
     */
    public Builder nested(final TypedStatement inner, final String lineBreak) {
      for (final Part part : inner.parts) {
        if (part instanceof Part.Sql written) {
          sql(written.text().replace("\n", lineBreak));
        } else {
          parts.add(part);
        }
      }
      return this;
    }

    public TypedStatement build() {
      return new TypedStatement(parts);
    }
  }
}
