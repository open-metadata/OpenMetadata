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

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Objects;
import org.openmetadata.schema.type.ColumnDataType;

/**
 * One value for one column, parsed as that column's data type. Only {@link TypedValues} makes one,
 * so holding a typed value means the value parsed: a string is within the length cap and holds no
 * control character, a number is in its canonical form and inside its column's range.
 */
public final class TypedValue {
  private final ColumnDataType type;
  private final ParsedValue parsed;
  private final String source;

  TypedValue(final ColumnDataType type, final ParsedValue parsed, final String source) {
    this.type = type;
    this.parsed = parsed;
    this.source = source;
  }

  /** The column's data type as the catalog records it. */
  @JsonProperty("type")
  public ColumnDataType type() {
    return type;
  }

  /** The value as its data type holds it. An engine family writes SQL from this and nothing else. */
  @JsonIgnore
  public ParsedValue parsed() {
    return parsed;
  }

  /**
   * The text the value arrived as: a string as it was written, a number in plain decimal form, and
   * a boolean as {@code true} or {@code false}. It can differ from the parsed value, as {@code -0}
   * differs from zero.
   */
  @JsonProperty("source")
  public String source() {
    return source;
  }

  @Override
  public boolean equals(final Object other) {
    return other instanceof TypedValue value
        && type == value.type
        && parsed.equals(value.parsed)
        && source.equals(value.source);
  }

  @Override
  public int hashCode() {
    return Objects.hash(type, parsed, source);
  }

  /** Names the type only, so a log line never shows a filter value. */
  @Override
  public String toString() {
    return "TypedValue[" + type + "]";
  }
}
