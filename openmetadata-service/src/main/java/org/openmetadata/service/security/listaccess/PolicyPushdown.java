package org.openmetadata.service.security.listaccess;

/**
 * Translates a compiled {@link RowPredicate} into a query condition for one storage backend (SQL,
 * Elasticsearch/OpenSearch, or Fuseki/Jena).
 *
 * <p>Backends choose a {@link Bound} matching their execution model: SQL listings post-filter
 * returned rows and use {@link Bound#UPPER_BOUND} (never drops a readable row), while engines that
 * aggregate, count, rank, or traverse inside the store use {@link Bound#LOWER_BOUND} (fail closed,
 * never leaks a denied entity).
 */
public interface PolicyPushdown<Q> {
  enum Bound {
    UPPER_BOUND,
    LOWER_BOUND
  }

  PushdownPlan<Q> render(RowPredicate predicate, Bound bound);
}
