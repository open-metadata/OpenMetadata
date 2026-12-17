package org.openmetadata.service.jdbi3;

import org.openmetadata.schema.type.Include;

/** One search request against an entity's child fields; a null sortBy keeps stored order. */
public record ChildFieldSearch(
    String query,
    int limit,
    int offset,
    String fieldsParam,
    Include include,
    String sortBy,
    String sortOrder,
    ChildFieldFilter filter) {

  public ChildFieldSearch {
    filter = filter == null ? ChildFieldFilter.NONE : filter;
  }
}
