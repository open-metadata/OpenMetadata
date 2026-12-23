package org.openmetadata.service.apps.bundles.dataContracts;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.datacontract.DataContractResult;
import org.openmetadata.schema.entity.datacontract.FailedRule;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.SemanticsRule;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.DataContractRepository;
import org.openmetadata.service.rules.RuleEngine;

/**
 * Decides whether the validation app re-checks a contract that only holds an asset's results. Its
 * result depends on the asset, on what the asset inherits from its schema (owners, tags), and on
 * the parent contract's rules, so it is re-checked when any of them changed after the latest
 * result. A parent with an SLA is re-checked every run, since freshness depends on time; every
 * result is re-checked once it is older than {@link #MAX_RESULT_AGE}.
 *
 * <p>Timestamps can lag the entity: edits one user makes within a session are merged into one
 * version, and when they cancel out the entity keeps its old {@code updatedAt} although a result
 * was recorded in between. So a result the timestamps call current is also checked against the
 * parent's rules as they evaluate now, in memory; it is re-run only when the failing rules differ.
 */
@Slf4j
final class ResultsContractFreshness {
  static final Duration MAX_RESULT_AGE = Duration.ofDays(7);
  private static final int SCHEMA_CACHE_SIZE = 1000;

  // One run reads the same schemas for many tables; bounded so a large catalog cannot grow it.
  private final Map<UUID, Long> schemaUpdatedAt =
      new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, Long> eldest) {
          return size() > SCHEMA_CACHE_SIZE;
        }
      };

  boolean needsValidation(
      DataContract resultsContract, EntityInterface<?> asset, DataContract parent, long now) {
    Long latestResultAt =
        resultsContract.getLatestResult() == null
            ? null
            : resultsContract.getLatestResult().getTimestamp();
    // Without rules the outcome cannot change unless the parent does, which the timestamps see.
    return isStale(latestResultAt, changedAt(asset, parent), parent.getSla() != null, now)
        || (!listOrEmpty(parent.getSemantics()).isEmpty()
            && rulesOutcomeChanged(resultsContract, asset, parent));
  }

  // Loads the asset with every field, as validation does, so the rules see what validation sees.
  // The
  // contract only keeps a summary of its latest result, so the full result is read for its rules.
  private static boolean rulesOutcomeChanged(
      DataContract resultsContract, EntityInterface<?> asset, DataContract parent) {
    boolean changed;
    try {
      DataContractResult latest = contractRepository().getLatestResult(resultsContract);
      EntityInterface<?> current =
          Entity.getEntity(
              asset.getEntityReference().getType(), asset.getId(), "*", Include.NON_DELETED);
      List<SemanticsRule> failingNow =
          RuleEngine.getInstance()
              .evaluateAndReturn(current, listOrEmpty(parent.getSemantics()), false, false);
      changed = !namesOf(failingNow).equals(failedRuleNames(latest));
    } catch (RuntimeException e) {
      LOG.warn(
          "Re-checking {}: its rules could not be evaluated in memory",
          asset.getFullyQualifiedName(),
          e);
      changed = true;
    }
    return changed;
  }

  static Set<String> failedRuleNames(DataContractResult latest) {
    List<FailedRule> failed =
        latest == null || latest.getSemanticsValidation() == null
            ? List.of()
            : listOrEmpty(latest.getSemanticsValidation().getFailedRules());
    return failed.stream().map(FailedRule::getRuleName).collect(Collectors.toSet());
  }

  private static DataContractRepository contractRepository() {
    return (DataContractRepository) Entity.getEntityRepository(Entity.DATA_CONTRACT);
  }

  private static Set<String> namesOf(List<SemanticsRule> rules) {
    return rules.stream().map(SemanticsRule::getName).collect(Collectors.toSet());
  }

  static boolean isStale(
      Long latestResultAt, long dependenciesChangedAt, boolean parentHasSla, long now) {
    return latestResultAt == null
        || parentHasSla
        || latestResultAt < dependenciesChangedAt
        || now - latestResultAt > MAX_RESULT_AGE.toMillis();
  }

  private long changedAt(EntityInterface<?> asset, DataContract parent) {
    long assetOrParent = Math.max(asset.getUpdatedAt(), parent.getUpdatedAt());
    // Instanceof on the loaded asset: only a table inherits owners and tags from a schema here.
    return asset instanceof Table table
        ? Math.max(assetOrParent, updatedAtOf(table.getDatabaseSchema().getId()))
        : assetOrParent;
  }

  private long updatedAtOf(UUID schemaId) {
    return schemaUpdatedAt.computeIfAbsent(
        schemaId,
        id ->
            Entity.<DatabaseSchema>getEntity(Entity.DATABASE_SCHEMA, id, "", Include.ALL)
                .getUpdatedAt());
  }
}
