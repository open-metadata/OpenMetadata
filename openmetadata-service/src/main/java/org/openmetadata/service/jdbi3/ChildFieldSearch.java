package org.openmetadata.service.jdbi3;

import org.openmetadata.schema.type.Include;

/** One search request against an entity's child fields; a null sortBy keeps stored order. */
public record ChildFieldSearch(
    String query,
    int limit,
    int offset,
    String fieldsParam,
    Include include,
    ChildFieldPageReader.ChildSort sort,
    ChildFieldFilter filter) {

  public ChildFieldSearch {
    sort = sort == null ? ChildFieldPageReader.ChildSort.STORED_ORDER : sort;
    filter = filter == null ? ChildFieldFilter.NONE : filter;
  }
}
