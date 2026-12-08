package org.openmetadata.it.util;

import java.util.function.Predicate;
import org.jdbi.v3.core.statement.StatementContext;
import org.openmetadata.service.monitoring.RequestLatencyContext;

/**
 * Keeps a {@link SqlQueryCounter} or {@link SqlFailureProbe} to the statements of the test's own
 * requests, so a concurrent test running the same SQL is neither counted nor failed.
 */
public final class StatementScopes {
  private StatementScopes() {}

  /**
   * Statements run while serving a request whose URI path contains {@code token}, such as the id
   * of an entity the test created.
   */
  public static Predicate<StatementContext> requestPathContains(final String token) {
    return ignored -> {
      final var request = RequestLatencyContext.getContext();
      return request != null
          && request.getUriPath() != null
          && request.getUriPath().contains(token);
    };
  }

  /** Statements with a bound value that contains {@code token}, such as an id the test created. */
  public static Predicate<StatementContext> boundTo(final String token) {
    return context -> context.getBinding().toString().contains(token);
  }
}
