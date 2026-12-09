package org.openmetadata.service.security.listaccess;

/**
 * One backend's rendered pushdown query alongside whether every leaf of the {@link RowPredicate}
 * was represented without approximation.
 */
public record PushdownPlan<Q>(Q query, boolean exact) {}
