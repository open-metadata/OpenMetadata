package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.Include.NON_DELETED;

import com.google.common.collect.Lists;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.ConnectionException;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.PipelineSummary;

@Slf4j
final class PipelineImpactLoader {
  private static final int PIPELINE_BATCH_SIZE = 100;
  private static final int EXTENSION_PAGE_SIZE = 1000;

  private final CollectionDAO.EntityExtensionDAO extensions;
  private final CollectionDAO.TableDAO tables;

  PipelineImpactLoader(
      final CollectionDAO.EntityExtensionDAO extensions, final CollectionDAO.TableDAO tables) {
    this.extensions = extensions;
    this.tables = tables;
  }

  void populate(final List<PipelineSummary> summaries) {
    final List<PipelineSummary> named = new ArrayList<>();
    for (final PipelineSummary summary : summaries) {
      summary.setImpactedAssets(new ArrayList<>());
      summary.setImpactedAssetsCount(0);
      if (!nullOrEmpty(summary.getPipelineFqn())) {
        named.add(summary);
      }
    }
    Lists.partition(named, PIPELINE_BATCH_SIZE).forEach(this::populateBatch);
  }

  static String observabilityKey(final String pipelineFqn) {
    return TableRepository.TABLE_PIPELINE_OBSERVABILITY_EXTENSION + "." + pipelineFqn;
  }

  private void populateBatch(final List<PipelineSummary> batch) {
    final Map<String, PipelineSummary> byExtension = new HashMap<>();
    for (final PipelineSummary summary : batch) {
      byExtension.put(observabilityKey(summary.getPipelineFqn()), summary);
    }
    try {
      loadImpactedAssets(byExtension);
      batch.forEach(summary -> summary.setImpactedAssetsCount(summary.getImpactedAssets().size()));
    } catch (RuntimeException failure) {
      recoverBatch(batch, failure);
    }
  }

  private void recoverBatch(final List<PipelineSummary> batch, final RuntimeException failure) {
    // A later page can fail after earlier pages have already appended assets.
    batch.forEach(summary -> summary.getImpactedAssets().clear());
    if (failure instanceof ConnectionException
        || failure instanceof UnableToExecuteStatementException) {
      LOG.error("Database failed to load impacted assets for {} pipelines", batch.size(), failure);
    } else if (batch.size() == 1) {
      LOG.warn(
          "Skipping impacted assets for pipeline {}", batch.getFirst().getPipelineFqn(), failure);
    } else {
      final int middle = batch.size() / 2;
      populateBatch(batch.subList(0, middle));
      populateBatch(batch.subList(middle, batch.size()));
    }
  }

  private void loadImpactedAssets(final Map<String, PipelineSummary> byExtension) {
    final List<String> keys = List.copyOf(byExtension.keySet());
    String afterExtension = "";
    String afterId = "";
    List<CollectionDAO.ExtensionKey> page;
    // A single pipeline can observe more tables than fit in one page.
    do {
      page = extensions.listExtensionKeys(keys, afterExtension, afterId, EXTENSION_PAGE_SIZE);
      if (!nullOrEmpty(page)) {
        appendImpactedAssets(page, byExtension);
        afterExtension = page.getLast().extension();
        afterId = page.getLast().id().toString();
      }
    } while (page.size() == EXTENSION_PAGE_SIZE);
  }

  private void appendImpactedAssets(
      final List<CollectionDAO.ExtensionKey> page, final Map<String, PipelineSummary> byExtension) {
    final List<UUID> ids = page.stream().map(CollectionDAO.ExtensionKey::id).distinct().toList();
    final Map<UUID, String> tableFqns = new HashMap<>();
    for (final EntityReference table : tables.findReferencesByIds(ids, NON_DELETED)) {
      tableFqns.put(table.getId(), table.getFullyQualifiedName());
    }
    for (final CollectionDAO.ExtensionKey key : page) {
      // MySQL can return case variants for an IN predicate. Match the stored key exactly.
      final PipelineSummary summary = byExtension.get(key.extension());
      final String fqn = tableFqns.get(key.id());
      if (summary != null && fqn != null) {
        summary.getImpactedAssets().add(fqn);
      }
    }
  }
}
