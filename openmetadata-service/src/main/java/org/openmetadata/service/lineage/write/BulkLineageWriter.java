package org.openmetadata.service.lineage.write;

import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.lineage.BulkLineageRequest;
import org.openmetadata.schema.api.lineage.LineageReplaceScope;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.api.BulkResponse;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.LineageRepository;
import org.openmetadata.service.lineage.metrics.LineageMetrics;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.util.LineageUtil;

/**
 * Stores a batch of edges, each in its own transaction, then removes what its source no longer
 * reports. A failure on the way leaves edges that are gone in place, never the other way round, and
 * two batches never hold locks the other waits for
 * (ADR:2026-12-24-a-lineage-batch-states-what-it-replaces).
 */
public final class BulkLineageWriter {

  /** The caller, and what they may do. Each check throws when the caller is refused. */
  public record Caller(
      String name,
      Consumer<EntitiesEdge> authorizeEdge,
      Consumer<EntityReference> authorizePipeline,
      Consumer<EntityReference> authorizeTarget) {}

  private record Rejected(EntitiesEdge edge, Response.Status status, String reason) {}

  private final LineageRepository lineage;

  public BulkLineageWriter(final LineageRepository lineage) {
    this.lineage = lineage;
  }

  /** Search is told once for each asset, after its last edge is stored. */
  public BulkOperationResult write(final BulkLineageRequest batch, final Caller caller) {
    final boolean joins = LineageUtil.beginLineageDeferral();
    try {
      return store(batch, caller);
    } finally {
      if (joins) {
        LineageUtil.runJoined(LineageUtil.drainLineageDeferred());
      }
    }
  }

  private BulkOperationResult store(final BulkLineageRequest batch, final Caller caller) {
    final Optional<LineageReplaceScope> scope = Optional.ofNullable(batch.getReplaceScope());
    if (scope.isPresent() && Boolean.TRUE.equals(batch.getExtend())) {
      throw new IllegalArgumentException(
          "A batch either extends what is stored or replaces what is in its scope, not both");
    }
    scope.ifPresent(replaced -> requireValid(replaced, caller));
    final List<EntitiesEdge> stored = new ArrayList<>();
    final List<Rejected> rejected = new ArrayList<>();
    for (final EntitiesEdge edge : batch.getEdges()) {
      store(edge, batch, caller).ifPresentOrElse(rejected::add, () -> stored.add(edge));
    }
    scope.ifPresent(
        replaced ->
            lineage.replaceLineageBySource(
                replaced.getTarget(),
                replaced.getSource().value(),
                new ReportedBatch(stored, rejected.stream().map(Rejected::edge).toList()),
                caller.name()));
    rejected.forEach(BulkLineageWriter::count);
    return result(stored, rejected);
  }

  private static void count(final Rejected rejected) {
    final LineageDetails details = rejected.edge().getLineageDetails();
    LineageMetrics.countRejected(
        details == null ? null : details.getSource(), rejected.status().getStatusCode());
  }

  private static void requireValid(final LineageReplaceScope scope, final Caller caller) {
    if (scope.getSource() == LineageDetails.Source.CHILD_ASSETS) {
      throw new IllegalArgumentException("Lineage source 'ChildAssets' is counted by the server");
    }
    caller.authorizeTarget().accept(scope.getTarget());
  }

  private Optional<Rejected> store(
      final EntitiesEdge edge, final BulkLineageRequest batch, final Caller caller) {
    Optional<Rejected> rejected =
        Optional.ofNullable(batch.getReplaceScope())
            .filter(replaced -> !isWithin(edge, replaced))
            .map(replaced -> reject(edge, "The edge is outside the replace scope of its batch"));
    if (rejected.isEmpty()) {
      try {
        caller.authorizeEdge().accept(edge);
        final AddLineage added = new AddLineage().withEdge(edge);
        if (Boolean.TRUE.equals(batch.getExtend())) {
          lineage.extendLineageInBatch(added, caller.name(), caller.authorizePipeline());
        } else {
          lineage.addLineageInBatch(added, caller.name(), caller.authorizePipeline());
        }
      } catch (EntityNotFoundException e) {
        rejected = Optional.of(new Rejected(edge, Response.Status.NOT_FOUND, e.getMessage()));
      } catch (AuthorizationException e) {
        rejected = Optional.of(new Rejected(edge, Response.Status.FORBIDDEN, e.getMessage()));
      } catch (IllegalArgumentException e) {
        rejected = Optional.of(reject(edge, e.getMessage()));
      }
    }
    return rejected;
  }

  private static boolean isWithin(final EntitiesEdge edge, final LineageReplaceScope scope) {
    final UUID target = scope.getTarget().getId();
    final LineageDetails details = edge.getLineageDetails();
    return details != null
        && details.getSource() == scope.getSource()
        && (target.equals(edge.getToEntity().getId())
            || target.equals(ReportedBatch.pipelineId(edge)));
  }

  private static Rejected reject(final EntitiesEdge edge, final String reason) {
    return new Rejected(edge, Response.Status.BAD_REQUEST, reason);
  }

  private static BulkOperationResult result(
      final List<EntitiesEdge> stored, final List<Rejected> rejected) {
    final ApiStatus partly = stored.isEmpty() ? ApiStatus.FAILURE : ApiStatus.PARTIAL_SUCCESS;
    return new BulkOperationResult()
        .withStatus(rejected.isEmpty() ? ApiStatus.SUCCESS : partly)
        .withNumberOfRowsProcessed(stored.size() + rejected.size())
        .withNumberOfRowsPassed(stored.size())
        .withNumberOfRowsFailed(rejected.size())
        .withFailedRequest(
            rejected.stream()
                .map(
                    edge ->
                        new BulkResponse()
                            .withRequest(edge.edge())
                            .withStatus(edge.status().getStatusCode())
                            .withMessage(edge.reason()))
                .toList());
  }
}
