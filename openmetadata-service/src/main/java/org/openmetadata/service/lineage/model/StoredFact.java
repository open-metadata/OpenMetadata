package org.openmetadata.service.lineage.model;

/** A fact as the tables hold it, with the key of its row. */
public record StoredFact(long edgeKey, EdgeFact fact) {}
