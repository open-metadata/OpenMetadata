package org.openmetadata.service.lineage.model;

import java.util.Set;

/** {@code function(from) -> to}. {@code function} is null when the columns are only copied. */
public record ColumnMapping(ColumnName to, String function, Set<ColumnName> from) {}
