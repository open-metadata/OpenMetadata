package org.openmetadata.service.apps.bundles.dataContracts;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.apps.scheduler.OmAppJobListener.APP_RUN_STATS;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.app.FailureContext;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.datacontract.DataContractResult;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.system.EntityError;
import org.openmetadata.schema.system.IndexingError;
import org.openmetadata.schema.system.Stats;
import org.openmetadata.schema.system.StepStats;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.AbstractNativeApplication;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.DataContractInheritedResultsCleanup;
import org.openmetadata.service.jdbi3.DataContractRepository;
import org.openmetadata.service.jdbi3.DataProductRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.util.EntityUtil;
import org.quartz.JobExecutionContext;

@Slf4j
public class DataContractValidationApp extends AbstractNativeApplication {
  private static final String SYSTEM_USER = "system";

  private final Stats stats = new Stats();
  private JobExecutionContext jobExecutionContext;
  private final IndexingError failureDetails =
      new IndexingError().withFailedEntities(new ArrayList<>());
  // Collected while the first phase lists every contract, so the schema phase needs no extra scan.
  private final List<DataContract> approvedSchemaContracts = new ArrayList<>();
  private ResultsContractFreshness freshness = new ResultsContractFreshness();

  public DataContractValidationApp(CollectionDAO collectionDAO, SearchRepository searchRepository) {
    super(collectionDAO, searchRepository);
  }

  @Override
  public void startApp(JobExecutionContext jobExecutionContext) {
    this.jobExecutionContext = jobExecutionContext;
    approvedSchemaContracts.clear();
    freshness = new ResultsContractFreshness();
    try {
      LOG.info("Starting DataContractValidationApp to validate existing data contracts");
      setStats(0, 0, 0);
      jobExecutionContext.getJobDetail().getJobDataMap().put(APP_RUN_STATS, stats);
      updateStatsRecord(AppRunRecord.Status.RUNNING);

      DataContractRepository repository =
          (DataContractRepository) Entity.getEntityRepository(Entity.DATA_CONTRACT);

      int totalProcessed = 0;
      int totalErrors = 0;

      // Phase 1: Validate existing data contracts
      LOG.info("Phase 1: Validating existing data contracts");
      int[] phase1Results = validateExistingContracts(repository);
      totalProcessed += phase1Results[0];
      totalErrors += phase1Results[1];

      // Phase 2: Process Data Products with contracts to materialize inherited contracts
      LOG.info("Phase 2: Processing Data Products to materialize inherited contracts for assets");
      int[] phase2Results = processDataProductContracts(repository, totalProcessed, totalErrors);
      totalProcessed += phase2Results[0];
      totalErrors += phase2Results[1];

      LOG.info("Phase 3: Validating tables that inherit an approved schema contract");
      int[] phase3Results = processSchemaContracts(repository, totalProcessed, totalErrors);
      totalProcessed += phase3Results[0];
      totalErrors += phase3Results[1];

      LOG.info(
          "DataContractValidationApp completed. Processed: {}, Errors: {}",
          totalProcessed,
          totalErrors);
      setStats(totalProcessed + totalErrors, totalProcessed, totalErrors);
      updateStatsRecord(AppRunRecord.Status.COMPLETED);
    } catch (Exception e) {
      LOG.error("Error running DataContractValidationApp", e);
      failureDetails
          .withErrorSource(IndexingError.ErrorSource.JOB)
          .withMessage(e.getMessage())
          .withStackTrace(ExceptionUtils.getStackTrace(e));
      updateStatsRecord(AppRunRecord.Status.FAILED);
    }
  }

  private int[] validateExistingContracts(DataContractRepository repository) {
    ListFilter filter = new ListFilter();
    int limit = 100;
    String after = null;
    int totalProcessed = 0;
    int totalErrors = 0;
    int unchangedResults = 0;
    boolean hasMore = true;
    // Counted once: one contract per asset makes a count on every page grow with the square of the
    // catalog, so the pages below are read by keyset without one.
    int total =
        repository
            .listAfter(null, EntityUtil.Fields.EMPTY_FIELDS, filter, 0, null)
            .getPaging()
            .getTotal();

    while (hasMore) {
      ResultList<DataContract> dataContracts =
          repository.listAfterKeyset(
              filter, limit, after, total, false, EntityUtil.Fields.EMPTY_FIELDS);

      List<DataContract> contractBatch = dataContracts.getData();
      LOG.info("Processing batch of {} data contracts", contractBatch.size());

      if (nullOrEmpty(contractBatch)) {
        LOG.info("No more data contracts to process.");
        break;
      }

      for (DataContract dataContract : contractBatch) {
        collectIfApprovedSchemaContract(dataContract);
        try {
          Check check = checkContract(repository, dataContract);
          LOG.debug("Data contract {}: {}", dataContract.getFullyQualifiedName(), check);
          totalProcessed++;
          unchangedResults += check == Check.UNCHANGED ? 1 : 0;
        } catch (Exception e) {
          String msg =
              String.format(
                  "Failed to validate data contract %s: %s",
                  dataContract.getFullyQualifiedName(), e.getMessage());
          LOG.error(msg, e);
          recordEntityFailure(dataContract.getFullyQualifiedName(), msg);
          totalErrors++;
        }
      }
      if (dataContracts.getPaging() != null) {
        setStats(dataContracts.getPaging().getTotal(), totalProcessed, totalErrors);
        after = dataContracts.getPaging().getAfter();
        hasMore = after != null;
      } else {
        hasMore = false;
      }
      updateStatsRecord(AppRunRecord.Status.RUNNING);
    }

    LOG.info(
        "Checked {} data contracts; {} holding an asset's results were unchanged and not re-run",
        totalProcessed,
        unchangedResults);
    return new int[] {totalProcessed, totalErrors};
  }

  /** What the first phase did with one stored contract. */
  private enum Check {
    VALIDATED,
    UNCHANGED,
    REMOVED
  }

  // A contract that only holds an asset's results is re-run only when something it depends on
  // changed, and deleted once its asset no longer inherits a contract; any other is always re-run.
  private Check checkContract(DataContractRepository repository, DataContract dataContract) {
    Check check = Check.VALIDATED;
    if (DataContractRepository.holdsOnlyResults(dataContract)) {
      EntityReference ref = dataContract.getEntity();
      EntityInterface<?> asset =
          Entity.getEntity(ref.getType(), ref.getId(), "dataProducts", Include.NON_DELETED);
      Optional<DataContract> parent = repository.findInheritableContract(asset);
      if (parent.isEmpty()) {
        check =
            DataContractInheritedResultsCleanup.removeIfOrphaned(dataContract, asset)
                ? Check.REMOVED
                : Check.VALIDATED;
      } else if (!freshness.needsValidation(
          dataContract, asset, parent.get(), System.currentTimeMillis())) {
        check = Check.UNCHANGED;
      }
    }
    if (check == Check.VALIDATED) {
      validateWithInheritance(repository, dataContract);
    }
    return check;
  }

  private int[] processDataProductContracts(
      final DataContractRepository contractRepository,
      final int baseProcessed,
      final int baseErrors) {
    final int[] tally = {0, 0};
    try {
      final DataProductRepository dataProducts =
          (DataProductRepository) Entity.getEntityRepository(Entity.DATA_PRODUCT);
      // The Data Product table has no deleted column.
      final List<DataProduct> products =
          dataProducts.listAll(
              dataProducts.getFields("id,fullyQualifiedName"), new ListFilter(null));
      for (final DataProduct product : products) {
        processDataProduct(
            contractRepository,
            dataProducts,
            product,
            page -> {
              page.forEach(asset -> processProductAsset(contractRepository, product, asset, tally));
              recordProgress(tally, baseProcessed, baseErrors);
            },
            tally);
      }
    } catch (RuntimeException e) {
      LOG.error("Error listing Data Products for contract validation", e);
      recordEntityFailure("dataProductProcessing", e.getMessage());
      tally[1]++;
    }
    return tally;
  }

  private void processDataProduct(
      final DataContractRepository contractRepository,
      final DataProductRepository dataProducts,
      final DataProduct product,
      final Consumer<List<EntityReference>> visit,
      final int[] tally) {
    try {
      final DataContract contract = contractRepository.getEntityDataContractSafely(product);
      if (contract != null && contract.getEntityStatus() == EntityStatus.APPROVED) {
        dataProducts.forEachAssetPage(product.getId(), visit);
      }
    } catch (IOException | RuntimeException e) {
      final String message =
          "Failed to process Data Product %s: %s".formatted(product.getName(), e.getMessage());
      LOG.error(message, e);
      recordEntityFailure(product.getFullyQualifiedName(), message);
      tally[1]++;
    }
  }

  private void processProductAsset(
      final DataContractRepository contractRepository,
      final DataProduct product,
      final EntityReference assetRef,
      final int[] tally) {
    if (contractRepository.isEntityTypeSupported(assetRef.getType())) {
      try {
        if (materializeProductAssetContract(contractRepository, assetRef)) {
          tally[0]++;
        }
      } catch (RuntimeException e) {
        final String message =
            "Failed to process asset %s from Data Product %s: %s"
                .formatted(assetRef.getName(), product.getName(), e.getMessage());
        LOG.error(message, e);
        recordEntityFailure(assetRef.getFullyQualifiedName(), message);
        tally[1]++;
      }
    } else {
      LOG.warn(
          "Skipping asset {} with unsupported type {}", assetRef.getName(), assetRef.getType());
    }
  }

  private boolean materializeProductAssetContract(
      final DataContractRepository repository, final EntityReference assetRef) {
    final EntityInterface<?> asset =
        Entity.getEntity(assetRef.getType(), assetRef.getId(), "*", Include.NON_DELETED);
    // Phase 1 already validated assets with stored contracts, including those from previous runs.
    final boolean materialized =
        repository.getEntityDataContractSafely(asset) == null
            && repository.validateEntityContract(asset, SYSTEM_USER).isPresent();
    return materialized;
  }

  private void collectIfApprovedSchemaContract(DataContract dataContract) {
    if (SchemaContractTableValidator.isApprovedSchemaContract(dataContract)) {
      approvedSchemaContracts.add(dataContract);
    }
  }

  // The validation app has already validated every stored contract in the first phase, so only
  // the tables with no contract of their own are left; progress is recorded after every page.
  private int[] processSchemaContracts(
      DataContractRepository contractRepository, int baseProcessed, int baseErrors) {
    SchemaContractTableValidator validator =
        new SchemaContractTableValidator(
            contractRepository,
            (TableRepository) Entity.getEntityRepository(Entity.TABLE),
            collectionDAO.relationshipDAO());
    int[] tally = {0, 0};
    for (DataContract schemaContract : approvedSchemaContracts) {
      try {
        validator.validateTablesOf(
            schemaContract,
            SchemaContractTableValidator.Scope.TABLES_WITHOUT_CONTRACT,
            SYSTEM_USER,
            page -> recordPage(page, tally, baseProcessed, baseErrors));
      } catch (RuntimeException e) {
        String msg =
            "Failed to process the tables of schema contract %s: %s"
                .formatted(schemaContract.getFullyQualifiedName(), e.getMessage());
        LOG.error(msg, e);
        recordEntityFailure(schemaContract.getFullyQualifiedName(), msg);
        tally[1]++;
      }
    }
    return tally;
  }

  private void recordPage(
      SchemaContractTableValidator.Outcome page, int[] tally, int baseProcessed, int baseErrors) {
    tally[0] += page.processed();
    tally[1] += page.failures().size();
    failureDetails.getFailedEntities().addAll(page.failures());
    recordProgress(tally, baseProcessed, baseErrors);
  }

  private void recordProgress(final int[] tally, final int baseProcessed, final int baseErrors) {
    setStats(
        baseProcessed + baseErrors + tally[0] + tally[1],
        baseProcessed + tally[0],
        baseErrors + tally[1]);
    updateStatsRecord(AppRunRecord.Status.RUNNING);
  }

  /**
   * Validates a contract with what its entity inherits from a Data Product, as on-demand validation
   * does; validating the stored contract alone would skip every inherited rule.
   */
  private static DataContractResult validateWithInheritance(
      DataContractRepository repository, DataContract dataContract) {
    EntityReference entityRef = dataContract.getEntity();
    EntityInterface<?> entity =
        Entity.getEntity(entityRef.getType(), entityRef.getId(), "*", Include.NON_DELETED);
    return repository
        .validateEntityContract(entity, SYSTEM_USER)
        .orElseGet(() -> repository.validateContract(dataContract))
        .getEntity();
  }

  private void setStats(Integer totalRecords, Integer successRecords, Integer failedRecords) {
    StepStats jobStats =
        new StepStats()
            .withTotalRecords(totalRecords)
            .withSuccessRecords(successRecords)
            .withFailedRecords(failedRecords);
    stats.setJobStats(jobStats);
  }

  private void recordEntityFailure(String entity, String message) {
    failureDetails
        .getFailedEntities()
        .add(new EntityError().withEntity(entity).withMessage(message));
  }

  private boolean hasFailures() {
    return failureDetails.getMessage() != null || !nullOrEmpty(failureDetails.getFailedEntities());
  }

  private void updateStatsRecord(AppRunRecord.Status status) {
    AppRunRecord appRecord = getJobRecord(jobExecutionContext);
    appRecord.setStatus(status);

    if (hasFailures()) {
      appRecord.setFailureContext(new FailureContext().withFailure(failureDetails));
      appRecord.setStatus(AppRunRecord.Status.FAILED);
    }

    LOG.info("AppRecord before DB save: {}", JsonUtils.pojoToJson(appRecord));
    pushAppStatusUpdates(jobExecutionContext, appRecord, true);
    LOG.info("Final AppRunRecord update: {}", JsonUtils.pojoToJson(appRecord));
  }
}
