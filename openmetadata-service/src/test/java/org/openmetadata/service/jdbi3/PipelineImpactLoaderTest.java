package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmetadata.schema.type.Include.NON_DELETED;

import java.sql.SQLException;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.ConnectionException;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.PipelineSummary;

class PipelineImpactLoaderTest {
  private static final String HEALTHY = "svc.healthy";
  private static final String BROKEN = "svc.broken";
  private static final UUID TABLE_ID = UUID.randomUUID();
  private static final String TABLE_FQN = "db.schema.orders";
  private final CollectionDAO.EntityExtensionDAO extensions =
      mock(CollectionDAO.EntityExtensionDAO.class);
  private final CollectionDAO.TableDAO tables = mock(CollectionDAO.TableDAO.class);
  private final PipelineImpactLoader loader = new PipelineImpactLoader(extensions, tables);

  @Test
  void discardsPartialPagesAndRecoversHealthyPipelines() {
    final PipelineSummary healthy = new PipelineSummary().withPipelineFqn(HEALTHY);
    final PipelineSummary broken = new PipelineSummary().withPipelineFqn(BROKEN);
    final var key =
        new CollectionDAO.ExtensionKey(TABLE_ID, PipelineImpactLoader.observabilityKey(HEALTHY));
    when(extensions.listExtensionKeys(anyList(), anyString(), anyString(), anyInt()))
        .thenAnswer(
            call -> {
              final List<String> keys = call.getArgument(0);
              final String after = call.getArgument(1);
              if (keys.size() > 1 && after.isEmpty()) {
                return Collections.nCopies(call.getArgument(3, Integer.class), key);
              }
              if (keys.contains(PipelineImpactLoader.observabilityKey(BROKEN))) {
                throw new IllegalArgumentException("Malformed extension id");
              }
              return List.of(key);
            });
    when(tables.findReferencesByIds(anyList(), eq(NON_DELETED)))
        .thenReturn(
            List.of(new EntityReference().withId(TABLE_ID).withFullyQualifiedName(TABLE_FQN)));

    loader.populate(List.of(healthy, broken));

    assertEquals(List.of(TABLE_FQN), healthy.getImpactedAssets());
    assertEquals(1, healthy.getImpactedAssetsCount());
    assertEquals(List.of(), broken.getImpactedAssets());
    assertEquals(0, broken.getImpactedAssetsCount());
  }

  @Test
  void ignoresMissingPipelineNamesAndInitializesEmptyResults() {
    final var missing = new PipelineSummary().withImpactedAssets(null).withImpactedAssetsCount(5);
    final var empty = new PipelineSummary().withPipelineFqn("");
    when(extensions.listExtensionKeys(anyList(), anyString(), anyString(), anyInt()))
        .thenThrow(new AssertionError("Empty keys must not reach the database"));
    loader.populate(List.of(missing, empty));
    assertEquals(List.of(), missing.getImpactedAssets());
    assertEquals(0, missing.getImpactedAssetsCount());
    assertEquals(0, empty.getImpactedAssetsCount());
  }

  @Test
  void isolatesTableResolutionFailuresFromOtherPipelines() {
    final var first = new PipelineSummary().withPipelineFqn(BROKEN);
    final var second = new PipelineSummary().withPipelineFqn(HEALTHY);
    final UUID badTable = UUID.randomUUID();
    final String brokenKey = PipelineImpactLoader.observabilityKey(BROKEN);
    when(extensions.listExtensionKeys(anyList(), anyString(), anyString(), anyInt()))
        .thenAnswer(
            call -> {
              final List<String> keys = call.getArgument(0);
              return keys.stream()
                  .map(
                      key ->
                          new CollectionDAO.ExtensionKey(
                              key.equals(brokenKey) ? badTable : TABLE_ID, key))
                  .toList();
            });
    when(tables.findReferencesByIds(anyList(), eq(NON_DELETED)))
        .thenAnswer(
            call -> {
              final List<UUID> ids = call.getArgument(0);
              if (ids.contains(badTable)) {
                throw new IllegalArgumentException("Malformed table row");
              }
              return List.of(
                  new EntityReference().withId(TABLE_ID).withFullyQualifiedName(TABLE_FQN));
            });

    loader.populate(List.of(first, second));

    assertEquals(List.of(), first.getImpactedAssets());
    assertEquals(0, first.getImpactedAssetsCount());
    assertEquals(List.of(TABLE_FQN), second.getImpactedAssets());
    assertEquals(1, second.getImpactedAssetsCount());
  }

  @Test
  void connectionFailureDoesNotFanOutIntoIndividualQueries() {
    final var first = new PipelineSummary().withPipelineFqn(HEALTHY);
    final var second = new PipelineSummary().withPipelineFqn(BROKEN);
    when(extensions.listExtensionKeys(anyList(), anyString(), anyString(), anyInt()))
        .thenThrow(new ConnectionException(new SQLException("offline")))
        .thenThrow(new AssertionError("Connection failure must not be retried"));
    loader.populate(List.of(first, second));
    assertEquals(List.of(), first.getImpactedAssets());
    assertEquals(0, second.getImpactedAssetsCount());
  }
}
