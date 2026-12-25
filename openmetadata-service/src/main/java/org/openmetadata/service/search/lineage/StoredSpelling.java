package org.openmetadata.service.search.lineage;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** How a document writes a value. Search counts names in lower case, which is not how to show them. */
public final class StoredSpelling {
  private static final String KEYWORD = ".keyword";

  private StoredSpelling() {}

  /** Where a document holds what search keeps in {@code field}. */
  public static String pathOf(final String field) {
    return field.endsWith(KEYWORD) ? field.substring(0, field.length() - KEYWORD.length()) : field;
  }

  /** {@code value} as this document writes it, or as it is when the document does not have it. */
  public static String of(
      final Map<String, Object> document, final String field, final String value) {
    return texts(document, List.of(pathOf(field).split("\\.")))
        .filter(value::equalsIgnoreCase)
        .findFirst()
        .orElse(value);
  }

  private static Stream<String> texts(final Object at, final List<String> path) {
    Stream<String> texts = Stream.empty();
    if (at instanceof Collection<?> several) {
      texts = several.stream().flatMap(one -> texts(one, path));
    } else if (path.isEmpty()) {
      texts = Stream.ofNullable(at).map(Object::toString);
    } else if (at instanceof Map<?, ?> fields) {
      texts = texts(fields.get(path.getFirst()), path.subList(1, path.size()));
    }
    return texts;
  }
}
