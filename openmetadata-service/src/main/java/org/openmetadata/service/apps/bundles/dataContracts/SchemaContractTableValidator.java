package org.openmetadata.service.apps.bundles.dataContracts;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.system.EntityError;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.DataContractRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.AsyncService.DatabaseOperation;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * Validates the tables an approved database schema contract governs: each table in the schema that
 * inherits it, as on-demand validation of that table would. A table with no contract of its own
 * gets one to hold its results. Tables are read a page at a time; a contract lookup by entity id is
 * indexed, so the work grows with the number of tables, not their square.
 */
@Slf4j
public final class SchemaContractTableValidator {
  private static final int PAGE_SIZE = 100;
  private static final String DATABASE_SCHEMA_PARAM = "databaseSchema";
  private static final String TABLE_FIELDS = "dataProducts";

  // Schema contracts whose tables a Run now job is validating on this server. An entry lives only
  // while its job is queued or running, so the set never holds more than the jobs in flight.
  private static final Set<UUID> SCHEMA_CONTRACTS_IN_FLIGHT = ConcurrentHashMap.newKeySet();

  private final DataContractRepository contractRepository;
  private final TableRepository tableRepository;
  private final CollectionDAO.EntityRelationshipDAO relationshipDAO;
  private final ResultsContractFreshness freshness = new ResultsContractFreshness();

  /** What one page, or a whole run, validated. */
  public record Outcome(int processed, List<EntityError> failures) {
    public Outcome {
      failures = List.copyOf(failures);
    }
  }

  /**
   * Which tables to validate. The validation app has already checked every stored contract, so it
   * takes only the tables without one. Run now on the schema contract takes the tables without one,
   * and those whose results-only contract is stale by {@link ResultsContractFreshness}.
   */
  public enum Scope {
    TABLES_WITHOUT_CONTRACT,
    CHANGED_TABLES
  }

  public SchemaContractTableValidator(
      DataContractRepository contractRepository,
      TableRepository tableRepository,
      CollectionDAO.EntityRelationshipDAO relationshipDAO) {
    this.contractRepository = contractRepository;
    this.tableRepository = tableRepository;
    this.relationshipDAO = relationshipDAO;
  }

  /** Only an approved schema contract is inherited by the tables of its schema. */
  public static boolean isApprovedSchemaContract(DataContract contract) {
    return contract.getEntityStatus() == EntityStatus.APPROVED
        && Entity.DATABASE_SCHEMA.equals(contract.getEntity().getType());
  }

  /**
   * Run now on a schema contract: validates the tables it governs off the request thread, since a
   * schema can hold thousands of tables. Each table's result lands on its own contract tab. While a
   * job for this contract is queued or running, another click does not queue a second one.
   *
   * @return whether a job was queued
   */
  public static boolean validateTablesInBackground(DataContract schemaContract, String user) {
    UUID contractId = schemaContract.getId();
    boolean isQueued = SCHEMA_CONTRACTS_IN_FLIGHT.add(contractId);
    if (isQueued) {
      submitValidation(schemaContract, user)
          .whenComplete((outcome, error) -> SCHEMA_CONTRACTS_IN_FLIGHT.remove(contractId));
    } else {
      LOG.info(
          "Tables of schema contract {} are already being validated; not queuing another run",
          schemaContract.getFullyQualifiedName());
    }
    return isQueued;
  }

  // A rejected task completes the future as cancelled, so the in-flight entry is always released.
  private static CompletableFuture<Outcome> submitValidation(
      DataContract schemaContract, String user) {
    SchemaContractTableValidator validator =
        new SchemaContractTableValidator(
            (DataContractRepository) Entity.getEntityRepository(Entity.DATA_CONTRACT),
            (TableRepository) Entity.getEntityRepository(Entity.TABLE),
            Entity.getCollectionDAO().relationshipDAO());
    try {
      return AsyncService.getInstance()
          .submitDatabaseTask(
              DatabaseOperation.DATA_CONTRACT_VALIDATION,
              schemaContract.getFullyQualifiedName(),
              () ->
                  logOutcome(
                      schemaContract,
                      validator.validateTablesOf(
                          schemaContract, Scope.CHANGED_TABLES, user, page -> {})));
    } catch (RuntimeException e) {
      SCHEMA_CONTRACTS_IN_FLIGHT.remove(schemaContract.getId());
      throw e;
    }
  }

  private static Outcome logOutcome(DataContract schemaContract, Outcome outcome) {
    LOG.info(
        "Validated {} table(s) governed by schema contract {}, {} failed",
        outcome.processed(),
        schemaContract.getFullyQualifiedName(),
        outcome.failures().size());
    return outcome;
  }

  public Outcome validateTablesOf(
      DataContract schemaContract, Scope scope, String user, Consumer<Outcome> onPage) {
    ListFilter filter =
        new ListFilter(Include.NON_DELETED)
            .addQueryParam(DATABASE_SCHEMA_PARAM, schemaFqn(schemaContract));
    Fields fields = tableRepository.getFields(TABLE_FIELDS);
    int processed = 0;
    List<EntityError> failures = new ArrayList<>();
    String after = null;
    do {
      // Keyset paging without a total: counting the schema's tables on every page grows with the
      // square of their number.
      ResultList<Table> page =
          tableRepository.listAfterKeyset(filter, PAGE_SIZE, after, 0, false, fields);
      Outcome pageOutcome =
          validatePage(schemaContract, tablesIn(page.getData(), scope), user, scope);
      onPage.accept(pageOutcome);
      processed += pageOutcome.processed();
      failures.addAll(pageOutcome.failures());
      after = page.getPaging() == null ? null : page.getPaging().getAfter();
    } while (after != null);
    return new Outcome(processed, failures);
  }

  private static String schemaFqn(DataContract schemaContract) {
    return Entity.getEntityReferenceById(
            Entity.DATABASE_SCHEMA, schemaContract.getEntity().getId(), Include.NON_DELETED)
        .getFullyQualifiedName();
  }

  private List<Table> tablesIn(List<Table> page, Scope scope) {
    List<Table> tables = page;
    if (scope == Scope.TABLES_WITHOUT_CONTRACT && !nullOrEmpty(page)) {
      Set<String> withContract = tablesWithContract(page);
      tables = page.stream().filter(t -> !withContract.contains(t.getId().toString())).toList();
    }
    return tables;
  }

  // One indexed relationship query per page.
  private Set<String> tablesWithContract(List<Table> tables) {
    List<String> tableIds = tables.stream().map(table -> table.getId().toString()).toList();
    return relationshipDAO
        .findToBatch(tableIds, Relationship.CONTAINS.ordinal(), Entity.TABLE, Entity.DATA_CONTRACT)
        .stream()
        .map(CollectionDAO.EntityRelationshipObject::getFromId)
        .collect(Collectors.toSet());
  }

  private Outcome validatePage(
      DataContract schemaContract, List<Table> tables, String user, Scope scope) {
    int processed = 0;
    List<EntityError> failures = new ArrayList<>();
    for (Table table : tables) {
      try {
        processed += validateIfNeeded(schemaContract, table, user, scope) ? 1 : 0;
      } catch (RuntimeException e) {
        failures.add(failureOf(table, schemaContract, e));
      }
    }
    return new Outcome(processed, failures);
  }

  private boolean validateIfNeeded(
      DataContract schemaContract, Table table, String user, Scope scope) {
    boolean isNeeded =
        contractRepository.isGovernedBy(table, schemaContract)
            && (scope != Scope.CHANGED_TABLES || hasChangedSinceItsResult(table, schemaContract));
    if (isNeeded) {
      contractRepository.validateEntityContract(table, user);
    }
    return isNeeded;
  }

  // A table without a stored contract, or with rules of its own, is always validated; one whose
  // contract only holds its results is skipped while nothing it depends on changed.
  private boolean hasChangedSinceItsResult(Table table, DataContract schemaContract) {
    DataContract stored = contractRepository.getEntityDataContractSafely(table);
    return stored == null
        || !DataContractRepository.holdsOnlyResults(stored)
        || freshness.needsValidation(stored, table, schemaContract, System.currentTimeMillis());
  }

  private static EntityError failureOf(
      Table table, DataContract schemaContract, RuntimeException e) {
    String message =
        "Failed to validate table %s against schema contract %s: %s"
            .formatted(
                table.getFullyQualifiedName(),
                schemaContract.getFullyQualifiedName(),
                e.getMessage());
    LOG.error(message, e);
    return new EntityError().withEntity(table.getFullyQualifiedName()).withMessage(message);
  }
}
