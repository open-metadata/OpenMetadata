/*
 *  Copyright 2021 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.EventType.ENTITY_CREATED;
import static org.openmetadata.schema.type.EventType.ENTITY_UPDATED;
import static org.openmetadata.service.Entity.ADMIN_USER_NAME;

import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.Response;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.FieldInterface;
import org.openmetadata.schema.api.data.ContractSLA;
import org.openmetadata.schema.api.data.ContractSecurity;
import org.openmetadata.schema.api.services.ingestionPipelines.CreateIngestionPipeline;
import org.openmetadata.schema.api.tests.CreateTestSuite;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.LatestResult;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.TermsOfUse;
import org.openmetadata.schema.entity.datacontract.ContractValidation;
import org.openmetadata.schema.entity.datacontract.DataContractResult;
import org.openmetadata.schema.entity.datacontract.FailedRule;
import org.openmetadata.schema.entity.datacontract.QualityValidation;
import org.openmetadata.schema.entity.datacontract.SchemaValidation;
import org.openmetadata.schema.entity.datacontract.SemanticsValidation;
import org.openmetadata.schema.entity.datacontract.SlaValidation;
import org.openmetadata.schema.entity.services.ingestionPipelines.AirflowConfig;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatusType;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.metadataIngestion.LogLevels;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.metadataIngestion.TestSuitePipeline;
import org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection;
import org.openmetadata.schema.tests.ResultSummary;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ContractExecutionStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.SemanticsRule;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.datacontract.odcs.ODCSPreservedFields;
import org.openmetadata.service.datacontract.sla.ContractSlaValidator;
import org.openmetadata.service.datacontract.sla.TableRefreshHistoryLoader;
import org.openmetadata.service.events.ChangeEvents;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.DataContractValidationException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.resources.data.DataContractResource;
import org.openmetadata.service.resources.dqtests.TestSuiteMapper;
import org.openmetadata.service.resources.services.ingestionpipelines.IngestionPipelineMapper;
import org.openmetadata.service.rules.RuleEngine;
import org.openmetadata.service.secrets.SecretsManagerFactory;
import org.openmetadata.service.util.ChildFieldResolver;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.OpenMetadataConnectionBuilder;
import org.openmetadata.service.util.RestUtil;
import org.openmetadata.service.util.ValidatorUtil;

@Slf4j
@Repository
public class DataContractRepository extends EntityRepository<DataContract> {
  private static final List<StoredParentReference<DataContract>> STORED_PARENT_REFERENCES =
      List.of(new StoredParentReference<>(DataContract::getEntity, DataContract::setEntity, true));

  private static final String DATA_CONTRACT_UPDATE_FIELDS =
      "entity,owners,reviewers,entityStatus,schema,qualityExpectations,contractUpdates,semantics,termsOfUse,security,sla,latestResult,extension,odcsQualityRules,odcsElementExtensions,odcsPreservedFields";
  private static final String DATA_CONTRACT_PATCH_FIELDS =
      "entity,owners,reviewers,entityStatus,schema,qualityExpectations,contractUpdates,semantics,termsOfUse,security,sla,latestResult,extension,odcsQualityRules,odcsElementExtensions,odcsPreservedFields";

  public static final String RESULT_EXTENSION = "dataContract.dataContractResult";
  public static final String RESULT_SCHEMA = "dataContractResult";
  public static final String RESULT_EXTENSION_KEY = "id";
  public static final int DOMAIN_REINDEX_BATCH_SIZE = 100;
  private static final String INITIAL_CONTRACT_ID_CURSOR = "";

  private static final Set<String> SUPPORTED_ENTITY_TYPES =
      Set.of(
          Entity.TABLE,
          Entity.STORED_PROCEDURE,
          Entity.DATABASE,
          Entity.DATABASE_SCHEMA,
          Entity.DASHBOARD,
          Entity.CHART,
          Entity.DASHBOARD_DATA_MODEL,
          Entity.PIPELINE,
          Entity.TOPIC,
          Entity.SEARCH_INDEX,
          Entity.API_COLLECTION,
          Entity.API_ENDPOINT,
          Entity.API,
          Entity.API_SERVICE,
          Entity.METRIC,
          Entity.MLMODEL,
          Entity.CONTAINER,
          Entity.DIRECTORY,
          Entity.FILE,
          Entity.SPREADSHEET,
          Entity.WORKSHEET,
          Entity.DATA_PRODUCT);

  private static final Set<String> ANCESTOR_DOMAIN_SOURCE_TYPES =
      Set.of(
          Entity.DATABASE_SERVICE,
          Entity.DATABASE,
          Entity.DATABASE_SCHEMA,
          Entity.DASHBOARD_SERVICE,
          Entity.PIPELINE_SERVICE,
          Entity.MESSAGING_SERVICE,
          Entity.SEARCH_SERVICE,
          Entity.MLMODEL_SERVICE,
          Entity.API_SERVICE,
          Entity.API_COLLECTION,
          Entity.STORAGE_SERVICE,
          Entity.DRIVE_SERVICE,
          Entity.DIRECTORY,
          Entity.SPREADSHEET);

  private static final Set<String> DOMAIN_REINDEX_SOURCE_TYPES =
      Stream.concat(SUPPORTED_ENTITY_TYPES.stream(), ANCESTOR_DOMAIN_SOURCE_TYPES.stream())
          .collect(Collectors.toUnmodifiableSet());

  /** Prefix of the error raised when a contract's columns do not match its entity. */
  public static final String SCHEMA_VALIDATION_FAILED = "Schema validation failed.";

  // deleteLogicalTestSuite walks the suite's tests and pipelines, so both have to be hydrated
  // before it runs.
  private static final String TEST_SUITE_LIFECYCLE_FIELDS = "tests,pipelines";
  // Statuses an own contract has before anyone reviews it: Draft for the empty contract validation
  // stores, Unprocessed for a plain create.
  private static final Set<EntityStatus> UNREVIEWED_STATUSES =
      Set.of(EntityStatus.DRAFT, EntityStatus.UNPROCESSED);
  // data_contract_entity.name is varchar(256).
  private static final int MAX_CONTRACT_NAME_LENGTH = 256;
  private static final int NAME_HASH_LENGTH = 8;

  private final TestSuiteMapper testSuiteMapper = new TestSuiteMapper();
  private final IngestionPipelineMapper ingestionPipelineMapper;
  @Getter @Setter private PipelineServiceClientInterface pipelineServiceClient;
  private final OpenMetadataApplicationConfig openMetadataApplicationConfig;
  private final ContractSlaValidator slaValidator;

  private static final List<TestCaseStatus> FAILED_DQ_STATUSES =
      List.of(TestCaseStatus.Failed, TestCaseStatus.Aborted);

  public DataContractRepository(OpenMetadataApplicationConfig config) {
    super(
        DataContractResource.COLLECTION_PATH,
        Entity.DATA_CONTRACT,
        DataContract.class,
        Entity.getCollectionDAO().dataContractDAO(),
        DATA_CONTRACT_PATCH_FIELDS,
        DATA_CONTRACT_UPDATE_FIELDS);
    // A contract's rules and inheritance apply only once it is Approved, so a new contract starts
    // in Draft until it is reviewed.
    onlyReviewersDeleteInReview = true;
    approvalTaskReviewsEntityStatus = true;
    this.ingestionPipelineMapper = new IngestionPipelineMapper(config);
    this.openMetadataApplicationConfig = config;
    Clock clock = Clock.systemUTC();
    this.slaValidator =
        new ContractSlaValidator(
            clock,
            table ->
                Entity.getEntity(
                    Entity.TABLE, table.getId(), "columns,lifeCycle", Include.NON_DELETED),
            new TableRefreshHistoryLoader(daoCollection.profilerDataTimeSeriesDao(), clock));
    supportsSearch = true;
  }

  @Override
  public void setFullyQualifiedName(DataContract dataContract) {
    EntityReference entityRef =
        Entity.getEntityReferenceById(
            dataContract.getEntity().getType(),
            dataContract.getEntity().getId(),
            Include.NON_DELETED);
    String entityFQN = entityRef.getFullyQualifiedName();
    String name = dataContract.getName();
    dataContract.setFullyQualifiedName(entityFQN + ".dataContract_" + name);
  }

  @Override
  public void setFields(
      DataContract dataContract, Fields fields, RelationIncludes relationIncludes) {}

  @Override
  public void clearFields(DataContract dataContract, Fields fields) {}

  @Override
  public void prepare(DataContract dataContract, boolean update) {
    EntityReference requestedRef = dataContract.getEntity();
    if (requestedRef == null) {
      throw BadRequestException.of("Entity reference is required for data contract");
    }
    validateEntitySpecificConstraints(dataContract, requestedRef);

    if (!update) {
      validateEntityReference(requestedRef);
      dataContract.setCreatedAt(dataContract.getUpdatedAt());
      dataContract.setCreatedBy(dataContract.getUpdatedBy());
      // A new contract has no result or history yet, and is never a virtual inherited one. Its
      // suite reference is kept for createOrUpdateDataContractTestSuite to check: a PUT that
      // creates runs prepare twice, and the first pass has already made the contract's own suite.
      dataContract.setLatestResult(null);
      dataContract.setContractUpdates(null);
      dataContract.setInherited(null);
    }

    // Store the entity's own reference, not what the request sent (often only id and type), so
    // responses and change events carry its name and FQN.
    EntityReference entityRef =
        Entity.getEntityReferenceById(requestedRef.getType(), requestedRef.getId(), Include.ALL);
    dataContract.setEntity(entityRef);

    // Validate schema fields and throw exception if there are failures
    SchemaValidation schemaValidation = validateSchemaFieldsAgainstEntity(dataContract, entityRef);
    List<String> errors = new ArrayList<>();

    if (!nullOrEmpty(schemaValidation.getDuplicateFields())) {
      errors.add(
          String.format(
              "Duplicate column names in contract schema: %s",
              String.join(", ", schemaValidation.getDuplicateFields())));
    }

    if (!nullOrEmpty(schemaValidation.getFailedFields())) {
      errors.add(
          String.format(
              "The following fields specified in the data contract do not exist in the %s: %s",
              entityRef.getType(), String.join(", ", schemaValidation.getFailedFields())));
    }

    // Note: Type mismatches are tracked for informational purposes but do not block contract
    // creation.
    // ODCS contracts define data expectations, not necessarily matching physical schema exactly.
    // Type mismatches can be viewed via schema validation results but are non-blocking.

    if (!errors.isEmpty()) {
      throw BadRequestException.of(
          String.format("%s %s", SCHEMA_VALIDATION_FAILED, String.join(". ", errors)));
    }

    if (!nullOrEmpty(dataContract.getOwners())) {
      dataContract.setOwners(EntityUtil.populateEntityReferences(dataContract.getOwners()));
    }
    if (!nullOrEmpty(dataContract.getReviewers())) {
      dataContract.setReviewers(EntityUtil.populateEntityReferences(dataContract.getReviewers()));
    }
    createOrUpdateDataContractTestSuite(dataContract, update);
  }

  // Ensure we have a pipeline after creation if needed
  @Override
  protected void postCreate(DataContract dataContract) {
    super.postCreate(dataContract);
    postCreateOrUpdate(dataContract);
  }

  // If we update the contract adding DQ validation, add the pipeline if needed
  @Override
  protected void postUpdate(DataContract original, DataContract updated) {
    super.postUpdate(original, updated);
    unlinkForeignTestSuite(original, updated);
    postCreateOrUpdate(updated);
    if (isNoLongerInherited(original, updated)) {
      DataContractInheritedResultsCleanup.removeInBackground(updated);
    }
  }

  @Override
  protected void postDelete(DataContract entity, boolean hardDelete) {
    super.postDelete(entity, hardDelete);
    if (entity.getEntityStatus() == EntityStatus.APPROVED) {
      DataContractInheritedResultsCleanup.removeInBackground(entity);
    }
  }

  // A parent contract that leaves Approved is no longer inherited by its assets.
  private static boolean isNoLongerInherited(DataContract original, DataContract updated) {
    return original.getEntityStatus() == EntityStatus.APPROVED
        && updated.getEntityStatus() != EntityStatus.APPROVED;
  }

  /**
   * Contract results are destroyed only on hard delete: {@code entitySpecificCleanup} is reached
   * exclusively from {@code cleanup()}, which the delete path runs on the hard-delete branch only.
   */
  @Override
  protected void entitySpecificCleanup(DataContract dataContract) {
    daoCollection
        .entityExtensionTimeSeriesDao()
        .delete(dataContract.getFullyQualifiedName(), RESULT_EXTENSION);
  }

  /**
   * The logical test suite is linked as {@code testSuite --CONTAINS--> dataContract}, i.e. the
   * contract is the <i>target</i> of the edge, so the delete cascade — which walks from → to —
   * never reaches it and the repository has to drive it explicitly. Destroying the suite (and, via
   * {@code deleteLogicalTestSuite}, its DQ ingestion pipeline) is irreversible, so it belongs on
   * the hard-delete hook only: a soft-deleted contract keeps a working suite to come back to.
   *
   * <p>Deliberately no soft-delete/restore counterpart. That same {@code testSuite CONTAINS
   * dataContract} edge makes the contract a restore-cascade <i>child</i> of the suite, and
   * {@code bulkRestoreSubtree} runs {@code restoreAdditionalChildren} unconditionally — so a
   * contract → suite restore hook and the suite → contract cascade would call each other forever.
   */
  @Override
  protected void hardDeleteAdditionalChildren(UUID id, String updatedBy) {
    deleteContractTestSuite(findContractTestSuite(find(id, Include.ALL), Include.ALL), updatedBy);
  }

  /**
   * A contract's suite is always named after the contract's id, so a reference to any other suite
   * is never followed. ADR:2026-10-26-a-data-contract-only-acts-on-the-test-suite-named-after-it
   */
  static boolean isOwnSuite(DataContract dataContract, TestSuite testSuite) {
    return testSuite != null && getTestSuiteName(dataContract).equals(testSuite.getName());
  }

  /** The suite this contract owns, or null. */
  private TestSuite findContractTestSuite(DataContract dataContract, Include include) {
    TestSuite testSuite =
        Entity.getEntityOrNull(dataContract.getTestSuite(), TEST_SUITE_LIFECYCLE_FIELDS, include);
    return isOwnSuite(dataContract, testSuite) ? testSuite : null;
  }

  /** The suite this contract stores a reference to but does not own, or null. */
  private TestSuite findForeignTestSuite(DataContract dataContract) {
    TestSuite referenced = Entity.getEntityOrNull(dataContract.getTestSuite(), "", Include.ALL);
    return referenced != null && !isOwnSuite(dataContract, referenced) ? referenced : null;
  }

  /**
   * Drops a stored reference to a suite this contract does not own. The contract then gets a suite
   * of its own if it has expectations; {@link #unlinkForeignTestSuite} removes the old link.
   */
  private void releaseForeignTestSuite(DataContract dataContract) {
    TestSuite foreign = findForeignTestSuite(dataContract);
    if (foreign != null) {
      LOG.warn(
          "Data contract {} referenced test suite {}, which belongs to another contract; "
              + "releasing it",
          dataContract.getId(),
          foreign.getId());
      dataContract.setTestSuite(null);
    }
  }

  /**
   * Removes the link from a suite the contract used to reference but does not own, so that suite's
   * runs stop writing this contract's results. Runs after the update, not in prepare(), because a
   * PUT prepares before it authorizes. Follow, vote and result updates also reach postUpdate, so
   * it acts only when this update dropped the reference.
   */
  private void unlinkForeignTestSuite(DataContract original, DataContract updated) {
    boolean referenceDropped =
        !Objects.equals(
            EntityUtil.getId(original.getTestSuite()), EntityUtil.getId(updated.getTestSuite()));
    TestSuite foreign = referenceDropped ? findForeignTestSuite(original) : null;
    if (foreign != null) {
      deleteRelationship(
          foreign.getId(),
          Entity.TEST_SUITE,
          original.getId(),
          Entity.DATA_CONTRACT,
          Relationship.CONTAINS);
    }
  }

  /**
   * No-op when the contract never owned a suite — it must never be created on a delete path.
   * {@code deletedBy} is the operator the delete came in as, so the suite's audit trail credits
   * them rather than a hard-coded system user.
   */
  private void deleteContractTestSuite(TestSuite testSuite, String deletedBy) {
    if (testSuite != null) {
      TestSuiteRepository testSuiteRepository =
          (TestSuiteRepository) Entity.getEntityRepository(Entity.TEST_SUITE);
      testSuiteRepository.deleteLogicalTestSuite(deletedBy, testSuite, true);
      testSuiteRepository.deleteFromSearch(testSuite, true);
    }
  }

  private void postCreateOrUpdate(DataContract dataContract) {
    if (!nullOrEmpty(dataContract.getQualityExpectations())) {
      // Find, never create: prepare() makes the suite and stores its reference. A result update
      // reaches here without prepare(), and a suite created now would not be stored on the
      // contract, so its next update would fail creating a suite with the same name.
      TestSuite testSuite = findContractTestSuite(dataContract, Include.NON_DELETED);
      // Write the reverse edge testSuite -> dataContract BEFORE any pipeline work so a
      // pipeline-service outage cannot leave the contract without its reverse link.
      // TestSuiteRepository.onTestSuiteExecutionComplete guards on
      // testSuite.getDataContract() != null; without this link every future callback silently
      // skips updateContractDQResults and the contract sits at Running indefinitely.
      if (testSuite != null) {
        ensureTestSuiteToDataContractRelationship(testSuite.getId(), dataContract.getId());
      }
      // Create the ingestion pipeline only if needed
      if (testSuite != null && nullOrEmpty(testSuite.getPipelines())) {
        attachPipeline(testSuite, new AirflowConfig(), dataContract.getFullyQualifiedName());
      }
    }
  }

  /**
   * Gives a test suite that has no pipeline one that runs on {@code scheduleInterval}, a cron
   * expression, and deploys it. Deploying is best-effort, as for a data contract, and this path
   * runs in the repository, so the limits that a resource enforces on a request to create a
   * pipeline do not apply to it. A suite that has a pipeline is left as it is.
   */
  public void ensureScheduledPipeline(TestSuite testSuite, String scheduleInterval) {
    if (nullOrEmpty(testSuite.getPipelines())) {
      attachPipeline(
          testSuite,
          new AirflowConfig().withScheduleInterval(scheduleInterval),
          testSuite.getFullyQualifiedName());
    }
  }

  private void attachPipeline(TestSuite testSuite, AirflowConfig schedule, String owner) {
    IngestionPipeline pipeline = createIngestionPipeline(testSuite, schedule);
    EntityReference pipelineRef =
        Entity.getEntityReference(
            new EntityReference().withId(pipeline.getId()).withType(Entity.INGESTION_PIPELINE),
            Include.NON_DELETED);
    testSuite.setPipelines(List.of(pipelineRef));
    TestSuiteRepository testSuiteRepository =
        (TestSuiteRepository) Entity.getEntityRepository(Entity.TEST_SUITE);
    testSuiteRepository.createOrUpdate(null, testSuite, ADMIN_USER_NAME);
    if (!pipeline.getDeployed()) {
      // Deploy is best-effort at creation time: a pipeline-service outage or misconfiguration
      // must not block the write that asked for the pipeline, nor lose the reverse relationship
      // a data contract wrote before it. A data contract can re-deploy via /validate later.
      try {
        prepareAndDeployIngestionPipeline(pipeline, testSuite);
      } catch (RuntimeException e) {
        // Narrow to RuntimeException: deployPipeline throws
        // IngestionPipelineDeploymentException (WebServiceException) on transport failures
        // and NPE when the pipeline client is not wired (test harness). Both are recoverable
        // at /validate time. Checked exceptions still propagate.
        LOG.warn("Failed to deploy DQ pipeline for {}: {}", owner, e.getMessage());
      }
    }
  }

  private void ensureTestSuiteToDataContractRelationship(UUID testSuiteId, UUID dataContractId) {
    List<CollectionDAO.EntityRelationshipRecord> existing =
        daoCollection
            .relationshipDAO()
            .findTo(testSuiteId, Entity.TEST_SUITE, Relationship.CONTAINS.ordinal());
    boolean alreadyLinked =
        existing.stream()
            .anyMatch(
                r -> Entity.DATA_CONTRACT.equals(r.getType()) && dataContractId.equals(r.getId()));
    if (!alreadyLinked) {
      addRelationship(
          testSuiteId,
          dataContractId,
          Entity.TEST_SUITE,
          Entity.DATA_CONTRACT,
          Relationship.CONTAINS);
    }
  }

  /**
   * Public method to validate a data contract's schema against an entity without creating the
   * contract. This is useful for pre-validation during ODCS import preview.
   */
  public SchemaValidation validateContractSchema(
      DataContract dataContract, EntityReference entityRef) {
    return validateSchemaFieldsAgainstEntity(dataContract, entityRef);
  }

  /**
   * Comprehensive validation that collects all errors without throwing exceptions.
   * Performs validation logic without side effects (no test suite creation).
   *
   * @param dataContract The data contract to validate (from CreateDataContract conversion)
   * @return ContractValidation with comprehensive error reporting
   */
  public ContractValidation validateContractWithoutThrowing(DataContract dataContract) {
    ContractValidation validation = new ContractValidation();
    validation.setValid(true);
    List<String> entityErrors = new ArrayList<>();
    List<String> constraintErrors = new ArrayList<>();

    // First, run Jakarta Bean Validation to catch schema-level errors
    // (e.g., name too long, invalid pattern, required fields)
    String beanViolations = ValidatorUtil.validate(dataContract);
    if (beanViolations != null) {
      validation.setValid(false);
      // Parse the violations string "[field1 message1, field2 message2]" into individual errors
      String violations = beanViolations.substring(1, beanViolations.length() - 1);
      for (String violation : violations.split(", ")) {
        entityErrors.add(violation.trim());
      }
    }

    // Run domain-specific validation WITHOUT side effects (no test suite creation)
    // This validates entity constraints and schema fields only
    try {
      prepareForValidation(dataContract);
    } catch (Exception e) {
      validation.setValid(false);
      constraintErrors.add(e.getMessage());
    }

    // Get schema validation results (prepareForValidation already validated but we want the
    // details). This call can throw (e.g. NPE when entity is null, EntityNotFoundException when the
    // referenced entity does not exist); those failures are collected as constraint errors so the
    // method still returns a structured ContractValidation instead of propagating the exception.
    try {
      SchemaValidation schemaValidation =
          validateSchemaFieldsAgainstEntity(dataContract, dataContract.getEntity());
      validation.setSchemaValidation(schemaValidation);
    } catch (Exception e) {
      validation.setValid(false);
      constraintErrors.add(e.getMessage());
    }

    validation.setEntityErrors(entityErrors.isEmpty() ? null : entityErrors);
    validation.setConstraintErrors(constraintErrors.isEmpty() ? null : constraintErrors);

    return validation;
  }

  /**
   * Rejects a contract that {@link #prepare} would reject, without side effects. Callers that
   * create other entities for a contract before storing it use this so a rejected contract leaves
   * nothing behind.
   */
  public void assertImportable(DataContract dataContract, boolean update) {
    if (!update) {
      validateEntityReference(dataContract.getEntity());
    }
    prepareForValidation(dataContract);
  }

  /**
   * Validation-only version of prepare() that validates without creating any entities.
   * This is used for ODCS import preview and contract validation endpoints.
   * Unlike prepare(), this method has NO side effects (no test suite or pipeline creation).
   */
  private void prepareForValidation(DataContract dataContract) {
    EntityReference entityRef = dataContract.getEntity();

    validateEntitySpecificConstraints(dataContract, entityRef);

    // Validate schema fields and throw exception if there are failures
    SchemaValidation schemaValidation = validateSchemaFieldsAgainstEntity(dataContract, entityRef);
    List<String> errors = new ArrayList<>();

    if (!nullOrEmpty(schemaValidation.getDuplicateFields())) {
      errors.add(
          String.format(
              "Duplicate column names in contract schema: %s",
              String.join(", ", schemaValidation.getDuplicateFields())));
    }

    if (!nullOrEmpty(schemaValidation.getFailedFields())) {
      errors.add(
          String.format(
              "The following fields specified in the data contract do not exist in the %s: %s",
              entityRef.getType(), String.join(", ", schemaValidation.getFailedFields())));
    }

    if (!errors.isEmpty()) {
      throw BadRequestException.of(
          String.format("%s %s", SCHEMA_VALIDATION_FAILED, String.join(". ", errors)));
    }

    // Validate owners and reviewers references exist (without populating)
    if (!nullOrEmpty(dataContract.getOwners())) {
      for (EntityReference owner : dataContract.getOwners()) {
        Entity.getEntityReferenceById(owner.getType(), owner.getId(), Include.NON_DELETED);
      }
    }
    if (!nullOrEmpty(dataContract.getReviewers())) {
      List<EntityReference> reviewersToValidate =
          dataContract.getReviewers().stream()
              .map(ref -> JsonUtils.deepCopy(ref, EntityReference.class))
              .collect(Collectors.toList());
      EntityRepository.validateReviewers(reviewersToValidate);
    }
  }

  private SchemaValidation validateSchemaFieldsAgainstEntity(
      DataContract dataContract, EntityReference entityRef) {
    SchemaValidation validation = new SchemaValidation();

    if (dataContract.getSchema() == null || dataContract.getSchema().isEmpty()) {
      return validation.withPassed(0).withFailed(0).withTotal(0);
    }

    // Check for duplicate column names in the contract schema
    List<String> duplicateFields = findDuplicateColumnNames(dataContract);
    validation.setDuplicateFields(duplicateFields.isEmpty() ? null : duplicateFields);

    String entityType = entityRef.getType();
    List<String> failedFields = new ArrayList<>();
    List<String> typeMismatchFields = new ArrayList<>();

    if (ChildFieldResolver.supports(entityType)) {
      SchemaValidationResult result = validateFieldsAgainstEntity(dataContract, entityRef);
      failedFields = result.failedFields;
      typeMismatchFields = result.typeMismatchFields;
    }

    validation.setTypeMismatchFields(typeMismatchFields.isEmpty() ? null : typeMismatchFields);

    int totalFields = dataContract.getSchema().size();
    // Note: Type mismatches are tracked for informational purposes but don't count as failures.
    // Only missing fields and duplicates are counted as failures.
    int failedCount = failedFields.size() + duplicateFields.size();
    int passedCount = Math.max(0, totalFields - failedCount);

    return validation
        .withPassed(passedCount)
        .withFailed(failedCount)
        .withTotal(totalFields)
        .withFailedFields(failedFields.isEmpty() ? null : failedFields);
  }

  private List<String> findDuplicateColumnNames(DataContract dataContract) {
    List<String> duplicates = new ArrayList<>();
    Set<String> seen = new HashSet<>();

    for (Column column : dataContract.getSchema()) {
      String name = column.getName();
      if (!seen.add(name)) {
        if (!duplicates.contains(name)) {
          duplicates.add(name);
        }
      }
    }
    return duplicates;
  }

  private static class SchemaValidationResult {
    List<String> failedFields = new ArrayList<>();
    List<String> typeMismatchFields = new ArrayList<>();
  }

  /**
   * Validate a contract's declared fields against whatever child collection the entity type
   * actually has, per the child-field registry. Replaces four near-identical per-type validators.
   * Column-shaped children (table, dashboardDataModel, container, worksheet) additionally get the
   * dataType compatibility check; name-shaped children are matched by name only, as before.
   */
  private SchemaValidationResult validateFieldsAgainstEntity(
      DataContract dataContract, EntityReference entityRef) {
    ChildFieldResolver.ChildContainerSpec spec = ChildFieldResolver.specFor(entityRef.getType());
    EntityInterface<?> parent =
        Entity.getEntity(
            entityRef.getType(), entityRef.getId(), spec.requiredFields(), Include.NON_DELETED);
    List<FieldInterface> children = ChildFieldResolver.childrenOf(parent, entityRef.getType());
    return children.isEmpty()
        ? allFieldsFailed(dataContract)
        : matchContractFields(dataContract, children, spec);
  }

  private SchemaValidationResult allFieldsFailed(DataContract dataContract) {
    SchemaValidationResult result = new SchemaValidationResult();
    result.failedFields = getAllContractFieldNames(dataContract);
    return result;
  }

  private SchemaValidationResult matchContractFields(
      DataContract dataContract,
      List<FieldInterface> children,
      ChildFieldResolver.ChildContainerSpec spec) {
    SchemaValidationResult result = new SchemaValidationResult();
    Map<String, FieldInterface> childByName = flattenChildrenByName(children);
    for (Column contractColumn : dataContract.getSchema()) {
      FieldInterface child = childByName.get(contractColumn.getName());
      if (child == null) {
        result.failedFields.add(contractColumn.getName());
      } else if (spec.childClass() == Column.class) {
        recordTypeMismatch(result, contractColumn, (Column) child);
      }
    }
    return result;
  }

  private void recordTypeMismatch(
      SchemaValidationResult result, Column contractColumn, Column entityColumn) {
    boolean mismatch =
        contractColumn.getDataType() != null
            && !areTypesCompatible(contractColumn.getDataType(), entityColumn.getDataType());
    if (mismatch) {
      result.typeMismatchFields.add(
          String.format(
              "%s: expected %s, got %s",
              contractColumn.getName(), entityColumn.getDataType(), contractColumn.getDataType()));
    }
  }

  /**
   * Flatten a child collection to a name-keyed map, recursing into nested children. Mirrors the
   * behavior of the deleted buildColumnMap and extractFieldNames, both of which keyed by bare name
   * across all nesting levels, so contract fields keep matching nested struct children.
   */
  @SuppressWarnings("unchecked")
  private Map<String, FieldInterface> flattenChildrenByName(List<FieldInterface> children) {
    Map<String, FieldInterface> byName = new HashMap<>();
    for (FieldInterface child : children) {
      byName.putIfAbsent(child.getName(), child);
      if (child.getChildren() != null) {
        flattenChildrenByName((List<FieldInterface>) child.getChildren())
            .forEach(byName::putIfAbsent);
      }
    }
    return byName;
  }

  private List<String> getAllContractFieldNames(DataContract dataContract) {
    return dataContract.getSchema().stream()
        .map(org.openmetadata.schema.type.Column::getName)
        .collect(Collectors.toList());
  }

  /**
   * Checks if two column data types are compatible. Types are considered compatible
   * if they belong to the same type family. This allows ODCS contracts (which use
   * logical types like STRING, INTEGER) to validate against tables with specific
   * types (VARCHAR, BIGINT, etc.).
   *
   * Type families:
   * - String types: STRING, VARCHAR, CHAR, TEXT, MEDIUMTEXT, NTEXT, CLOB
   * - Integer types: INT, BIGINT, SMALLINT, TINYINT, BYTEINT, LONG
   * - Decimal types: DECIMAL, NUMERIC, NUMBER, DOUBLE, FLOAT, MONEY
   * - Boolean types: BOOLEAN
   * - Date/Time types: DATE, DATETIME, TIMESTAMP, TIMESTAMPZ, TIME
   * - Binary types: BINARY, VARBINARY, BLOB, BYTEA, BYTES, LONGBLOB, MEDIUMBLOB
   * - Complex types: ARRAY, MAP, STRUCT, JSON
   */
  private boolean areTypesCompatible(ColumnDataType type1, ColumnDataType type2) {
    if (type1 == null || type2 == null) {
      return true;
    }
    if (type1.equals(type2)) {
      return true;
    }

    Set<ColumnDataType> stringTypes =
        Set.of(
            ColumnDataType.STRING,
            ColumnDataType.VARCHAR,
            ColumnDataType.CHAR,
            ColumnDataType.TEXT,
            ColumnDataType.MEDIUMTEXT,
            ColumnDataType.NTEXT,
            ColumnDataType.CLOB);

    Set<ColumnDataType> integerTypes =
        Set.of(
            ColumnDataType.INT,
            ColumnDataType.BIGINT,
            ColumnDataType.SMALLINT,
            ColumnDataType.TINYINT,
            ColumnDataType.BYTEINT,
            ColumnDataType.LONG);

    Set<ColumnDataType> decimalTypes =
        Set.of(
            ColumnDataType.DECIMAL,
            ColumnDataType.NUMERIC,
            ColumnDataType.NUMBER,
            ColumnDataType.DOUBLE,
            ColumnDataType.FLOAT,
            ColumnDataType.MONEY);

    Set<ColumnDataType> booleanTypes = Set.of(ColumnDataType.BOOLEAN);

    Set<ColumnDataType> dateTimeTypes =
        Set.of(
            ColumnDataType.DATE,
            ColumnDataType.DATETIME,
            ColumnDataType.TIMESTAMP,
            ColumnDataType.TIMESTAMPZ,
            ColumnDataType.TIME);

    Set<ColumnDataType> binaryTypes =
        Set.of(
            ColumnDataType.BINARY,
            ColumnDataType.VARBINARY,
            ColumnDataType.BLOB,
            ColumnDataType.BYTEA,
            ColumnDataType.BYTES,
            ColumnDataType.LONGBLOB,
            ColumnDataType.MEDIUMBLOB);

    Set<ColumnDataType> complexTypes =
        Set.of(
            ColumnDataType.ARRAY, ColumnDataType.MAP, ColumnDataType.STRUCT, ColumnDataType.JSON);

    if (stringTypes.contains(type1) && stringTypes.contains(type2)) {
      return true;
    }
    if (integerTypes.contains(type1) && integerTypes.contains(type2)) {
      return true;
    }
    if (decimalTypes.contains(type1) && decimalTypes.contains(type2)) {
      return true;
    }
    if (booleanTypes.contains(type1) && booleanTypes.contains(type2)) {
      return true;
    }
    if (dateTimeTypes.contains(type1) && dateTimeTypes.contains(type2)) {
      return true;
    }
    if (binaryTypes.contains(type1) && binaryTypes.contains(type2)) {
      return true;
    }
    return complexTypes.contains(type1) && complexTypes.contains(type2);
  }

  /**
   * Validates entity-specific constraints for data contracts based on entity type.
   * Throws BadRequestException if any constraints are violated.
   *
   * Supported entities: table, storedProcedure, database, databaseSchema, dashboard, chart,
   * dashboardDataModel, pipeline, topic, searchIndex, apiCollection, apiEndpoint, api, apiService,
   * metric, mlmodel, container, directory, file, spreadsheet, worksheet, dataProduct
   *
   * Validation support by entity type:
   * - All entities: Support semantics validation
   * - Schema validation: table, topic, apiEndpoint, dashboardDataModel
   * - Quality expectations (DQ): table only
   */
  private void validateEntitySpecificConstraints(
      DataContract dataContract, EntityReference entityRef) {
    String entityType = entityRef.getType();
    List<String> violations = new ArrayList<>();

    // First, check if the entity type is supported for data contracts
    if (!isEntityTypeSupported(entityType)) {
      violations.add(
          String.format("Entity type '%s' is not supported for data contracts", entityType));
    } else {
      // Validate schema constraints
      if (!nullOrEmpty(dataContract.getSchema()) && !supportsSchemaValidation(entityType)) {
        violations.add(
            String.format(
                "Schema validation is not supported for %s entities. Only table, topic, "
                    + "apiEndpoint, and dashboardDataModel entities support schema validation",
                entityType));
      }

      // Validate quality expectations constraints
      if (!nullOrEmpty(dataContract.getQualityExpectations())
          && !supportsQualityValidation(entityType)) {
        violations.add(
            String.format(
                "Quality expectations are not supported for %s entities. Only table entities "
                    + "support quality expectations",
                entityType));
      }
    }

    if (!violations.isEmpty()) {
      throw BadRequestException.of(
          String.format(
              "Data contract validation failed for %s entity: %s",
              entityType, String.join("; ", violations)));
    }
  }

  /**
   * Checks if the given entity type is supported for data contracts.
   */
  public boolean isEntityTypeSupported(String entityType) {
    return entityType != null && SUPPORTED_ENTITY_TYPES.contains(entityType);
  }

  public static boolean isDomainReindexSource(String entityType) {
    return entityType != null && DOMAIN_REINDEX_SOURCE_TYPES.contains(entityType);
  }

  public void forEachDataContractBatchForDomainSource(
      String sourceType,
      UUID sourceId,
      String sourceFqn,
      Consumer<List<EntityReference>> batchConsumer) {
    final Set<String> emittedDirectIds =
        emitDirectContractsForDomainSource(sourceType, sourceId, batchConsumer);
    emitDescendantContractsForDomainSource(
        sourceType, sourceId, sourceFqn, emittedDirectIds, batchConsumer);
  }

  private Set<String> emitDirectContractsForDomainSource(
      String sourceType, UUID sourceId, Consumer<List<EntityReference>> batchConsumer) {
    final Set<String> emittedIds = new HashSet<>();
    if (sourceType != null && SUPPORTED_ENTITY_TYPES.contains(sourceType) && sourceId != null) {
      String afterId = INITIAL_CONTRACT_ID_CURSOR;
      List<String> contractIds = findDirectContractIds(sourceId, sourceType, afterId);
      while (!contractIds.isEmpty()) {
        emittedIds.addAll(contractIds);
        batchConsumer.accept(toDataContractReferences(contractIds));
        afterId = contractIds.getLast();
        contractIds =
            contractIds.size() == DOMAIN_REINDEX_BATCH_SIZE
                ? findDirectContractIds(sourceId, sourceType, afterId)
                : List.of();
      }
    }
    return emittedIds;
  }

  private void emitDescendantContractsForDomainSource(
      String sourceType,
      UUID sourceId,
      String sourceFqn,
      Set<String> emittedDirectIds,
      Consumer<List<EntityReference>> batchConsumer) {
    if (sourceType != null && ANCESTOR_DOMAIN_SOURCE_TYPES.contains(sourceType)) {
      final String resolvedFqn = resolveSourceFqn(sourceType, sourceId, sourceFqn);
      if (!nullOrEmpty(resolvedFqn)) {
        emitDescendantContractPages(
            FullyQualifiedName.buildHash(resolvedFqn) + ".%", emittedDirectIds, batchConsumer);
      }
    }
  }

  private void emitDescendantContractPages(
      String prefix, Set<String> emittedDirectIds, Consumer<List<EntityReference>> batchConsumer) {
    String afterId = INITIAL_CONTRACT_ID_CURSOR;
    List<String> contractIds = findDescendantContractIds(prefix, afterId);
    while (!contractIds.isEmpty()) {
      final List<String> unemitted =
          contractIds.stream().filter(id -> !emittedDirectIds.contains(id)).toList();
      if (!unemitted.isEmpty()) {
        batchConsumer.accept(toDataContractReferences(unemitted));
      }
      afterId = contractIds.getLast();
      contractIds =
          contractIds.size() == DOMAIN_REINDEX_BATCH_SIZE
              ? findDescendantContractIds(prefix, afterId)
              : List.of();
    }
  }

  private static String resolveSourceFqn(String sourceType, UUID sourceId, String sourceFqn) {
    String resolved = sourceFqn;
    if (nullOrEmpty(resolved) && sourceId != null && Entity.hasEntityRepository(sourceType)) {
      try {
        final EntityReference ref =
            Entity.getEntityReferenceById(sourceType, sourceId, Include.ALL);
        resolved = ref != null ? ref.getFullyQualifiedName() : null;
      } catch (EntityNotFoundException ex) {
        LOG.debug(
            "Skipping descendant data contract reindex for missing {} {}", sourceType, sourceId);
      }
    }
    return resolved;
  }

  private List<String> findDirectContractIds(UUID entityId, String entityType, String afterId) {
    return daoCollection
        .relationshipDAO()
        .findDataContractIdsForEntityAfter(
            entityId,
            entityType,
            Relationship.CONTAINS.ordinal(),
            afterId,
            DOMAIN_REINDEX_BATCH_SIZE);
  }

  private List<String> findDescendantContractIds(String fqnHashPrefix, String afterId) {
    return daoCollection
        .dataContractDAO()
        .findContractIdsByFqnPrefixAfter(fqnHashPrefix, afterId, DOMAIN_REINDEX_BATCH_SIZE);
  }

  private static List<EntityReference> toDataContractReferences(List<String> contractIds) {
    return contractIds.stream()
        .map(UUID::fromString)
        .map(id -> new EntityReference().withId(id).withType(Entity.DATA_CONTRACT))
        .toList();
  }

  /** Whether {@code target} names, by type and id, an entity of a type a contract can govern. */
  public static boolean isSupportedTarget(EntityReference target) {
    return target != null
        && target.getId() != null
        && target.getType() != null
        && SUPPORTED_ENTITY_TYPES.contains(target.getType());
  }

  /**
   * A contract has no domain of its own, so policies decide it in the current domains of the entity
   * it governs (ADR:2026-11-27-a-data-contract-is-in-the-domains-of-the-entity-it-governs).
   */
  public static List<EntityReference> getGovernedEntityDomains(DataContract dataContract) {
    EntityReference target = dataContract.getEntity();
    EntityInterface<?> governed =
        isSupportedTarget(target)
            ? Entity.getEntityOrNull(target, Entity.FIELD_DOMAINS, Include.ALL)
            : null;
    return governed == null ? null : governed.getDomains();
  }

  /**
   * Checks if the given entity type supports schema validation.
   * Only table, topic, apiEndpoint, and dashboardDataModel support schema validation.
   */
  private boolean supportsSchemaValidation(String entityType) {
    return Set.of(Entity.TABLE, Entity.TOPIC, Entity.API_ENDPOINT, Entity.DASHBOARD_DATA_MODEL)
        .contains(entityType);
  }

  /**
   * Checks if the given entity type supports quality expectations (DQ validation).
   * Only table entities support quality expectations.
   */
  private boolean supportsQualityValidation(String entityType) {
    return Entity.TABLE.equals(entityType);
  }

  private static final String FIELD_TEST_SUITE = "testSuite";

  public static String getTestSuiteName(DataContract dataContract) {
    return dataContract.getId().toString();
  }

  private TestSuite createOrUpdateDataContractTestSuite(DataContract dataContract, boolean update) {
    try {
      if (update) { // If we're running an update, fetch the existing test suite information
        restoreExistingDataContract(dataContract);
      }
      releaseForeignTestSuite(dataContract);

      // If we don't have quality expectations or a test suite, we don't need to create one
      if (nullOrEmpty(dataContract.getQualityExpectations())
          && !contractHasTestSuite(dataContract)) {
        return null;
      }

      // If we had a test suite from older tests, but we removed them, we can delete the suite
      if (nullOrEmpty(dataContract.getQualityExpectations())) {
        deleteContractTestSuite(
            findContractTestSuite(dataContract, Include.ALL), dataContract.getUpdatedBy());
        dataContract.setTestSuite(null);
        return null;
      }

      TestSuite testSuite = getOrCreateTestSuite(dataContract);
      updateTestSuiteTests(dataContract, testSuite);

      // Add the test suite to the data contract
      dataContract.setTestSuite(
          new EntityReference()
              .withId(testSuite.getId())
              .withFullyQualifiedName(testSuite.getFullyQualifiedName())
              .withType(Entity.TEST_SUITE));

      return testSuite;

    } catch (Exception e) {
      LOG.error("Error creating/updating test suite for data contract", e);
      throw e;
    }
  }

  // Include.ALL, as the upsert itself uses: a PUT on a soft-deleted contract restores it under its
  // own id, so it must keep that contract's suite rather than make one named after a fresh id.
  private void restoreExistingDataContract(DataContract dataContract) {
    setFullyQualifiedName(dataContract);
    Optional<DataContract> existing =
        getByNameOrNull(
            null, dataContract.getFullyQualifiedName(), Fields.EMPTY_FIELDS, Include.ALL, false);
    dataContract.setTestSuite(existing.map(DataContract::getTestSuite).orElse(null));
    dataContract.setLatestResult(existing.map(DataContract::getLatestResult).orElse(null));
    dataContract.setId(existing.map(DataContract::getId).orElse(dataContract.getId()));
  }

  private void updateTestSuiteTests(DataContract dataContract, TestSuite testSuite) {
    TestCaseRepository testCaseRepository =
        (TestCaseRepository) Entity.getEntityRepository(Entity.TEST_CASE);

    // Collect test case references from quality expectations
    List<UUID> testCaseRefs =
        dataContract.getQualityExpectations().stream().map(EntityReference::getId).toList();
    List<UUID> currentTests =
        testSuite.getTests() != null
            ? testSuite.getTests().stream().map(EntityReference::getId).toList()
            : Collections.emptyList();

    // Add only new tests to the test suite
    List<UUID> newTestCases =
        testCaseRefs.stream().filter(testCaseRef -> !currentTests.contains(testCaseRef)).toList();
    if (!nullOrEmpty(newTestCases)) {
      testCaseRepository.addTestCasesToLogicalTestSuite(testSuite, newTestCases);
    }

    // Then, remove any tests that are no longer in the quality expectations
    List<UUID> testsToRemove =
        currentTests.stream().filter(testId -> !testCaseRefs.contains(testId)).toList();
    if (!nullOrEmpty(testsToRemove)) {
      for (UUID test : testsToRemove) {
        testCaseRepository.deleteTestCaseFromLogicalTestSuite(testSuite.getId(), test);
      }
    }
  }

  private TestSuite getOrCreateTestSuite(DataContract dataContract) {
    String testSuiteName = getTestSuiteName(dataContract);
    TestSuiteRepository testSuiteRepository =
        (TestSuiteRepository) Entity.getEntityRepository(Entity.TEST_SUITE);

    // A non-null reference can point to a suite that was soft-deleted via the DQ API without
    // clearing DataContract.testSuite; returning null would NPE in updateTestSuiteTests.
    if (contractHasTestSuite(dataContract)) {
      TestSuite existing = findContractTestSuite(dataContract, Include.NON_DELETED);
      if (existing != null) {
        return existing;
      }
      TestSuite softDeleted = findContractTestSuite(dataContract, Include.ALL);
      if (softDeleted != null) {
        // Restore (not re-create): entity tables have a UNIQUE constraint on fqnHash and the
        // soft-deleted row keeps it, so a fresh insert would collide with the dangling reference.
        LOG.info(
            "Test suite {} referenced by data contract {} is soft-deleted; restoring it so the "
                + "contract update can proceed",
            softDeleted.getId(),
            dataContract.getId());
        testSuiteRepository.restoreEntity(dataContract.getUpdatedBy(), softDeleted.getId());
        return Entity.getEntityOrNull(
            dataContract.getTestSuite(), TEST_SUITE_LIFECYCLE_FIELDS, Include.NON_DELETED);
      }
      LOG.warn(
          "Test suite {} referenced by data contract {} no longer exists; creating a new suite to "
              + "replace the reference",
          dataContract.getTestSuite(),
          dataContract.getId());
    }
    // Create new test suite
    LOG.debug(
        "Test suite [{}] not found when initializing the Data Contract, creating a new one",
        testSuiteName);
    CreateTestSuite createTestSuite =
        new CreateTestSuite()
            .withName(testSuiteName)
            .withDisplayName("Data Contract - " + dataContract.getName())
            .withDescription("Logical test suite for Data Contract: " + dataContract.getName())
            .withDataContract(
                new EntityReference()
                    .withId(dataContract.getId())
                    .withFullyQualifiedName(dataContract.getFullyQualifiedName())
                    .withType(Entity.DATA_CONTRACT));
    TestSuite newTestSuite = testSuiteMapper.createToEntity(createTestSuite, ADMIN_USER_NAME);
    return testSuiteRepository.create(null, newTestSuite);
  }

  private Boolean contractHasTestSuite(DataContract dataContract) {
    return dataContract.getTestSuite() != null;
  }

  /** A basic suite tests one entity, which its pipeline names. */
  private static TestSuitePipeline testSuitePipeline(TestSuite testSuite) {
    TestSuitePipeline config = new TestSuitePipeline();
    if (Boolean.TRUE.equals(testSuite.getBasic()) && testSuite.getBasicEntityReference() != null) {
      config.setEntityFullyQualifiedName(
          testSuite.getBasicEntityReference().getFullyQualifiedName());
    }
    return config;
  }

  // Prepare the Ingestion Pipeline from the test suite that will handle the execution
  private IngestionPipeline createIngestionPipeline(TestSuite testSuite, AirflowConfig schedule) {
    IngestionPipelineRepository pipelineRepository =
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);

    CreateIngestionPipeline createPipeline =
        new CreateIngestionPipeline()
            .withName(UUID.randomUUID().toString())
            .withDisplayName(testSuite.getDisplayName())
            .withPipelineType(PipelineType.TEST_SUITE)
            .withService(
                new EntityReference().withId(testSuite.getId()).withType(Entity.TEST_SUITE))
            .withSourceConfig(new SourceConfig().withConfig(testSuitePipeline(testSuite)))
            .withLoggerLevel(LogLevels.INFO)
            .withAirflowConfig(schedule);

    IngestionPipeline pipeline =
        ingestionPipelineMapper.createToEntity(createPipeline, ADMIN_USER_NAME);

    // Create the Ingestion Pipeline
    return pipelineRepository.create(null, pipeline);
  }

  private void abortRunningValidation(DataContract dataContract) {
    if (dataContract.getLatestResult() != null
        && ContractExecutionStatus.Running.equals(dataContract.getLatestResult().getStatus())) {

      LOG.info(
          "Aborting running validation for data contract: {}",
          dataContract.getFullyQualifiedName());

      try {
        DataContractResult runningResult = getLatestResult(dataContract);
        runningResult
            .withContractExecutionStatus(ContractExecutionStatus.Aborted)
            .withResult(
                runningResult.getResult() != null
                    ? runningResult.getResult() + "; Aborted due to new validation request"
                    : "Aborted due to new validation request");

        addContractResult(dataContract, runningResult);
      } catch (Exception e) {
        LOG.warn(
            "Failed to abort running validation for data contract {}: {}",
            dataContract.getFullyQualifiedName(),
            e.getMessage());
      }
    }
  }

  public RestUtil.PutResponse<DataContractResult> validateContract(DataContract dataContract) {
    // Check if there's a running validation and abort it before starting a new one
    abortRunningValidation(dataContract);

    DataContractResult result =
        new DataContractResult()
            .withId(UUID.randomUUID())
            .withDataContractFQN(dataContract.getFullyQualifiedName())
            .withContractExecutionStatus(ContractExecutionStatus.Running)
            .withTimestamp(System.currentTimeMillis());
    addContractResult(dataContract, result);

    // Validate schema fields against the entity
    if (dataContract.getSchema() != null && !dataContract.getSchema().isEmpty()) {
      SchemaValidation schemaValidation =
          validateSchemaFieldsAgainstEntity(dataContract, dataContract.getEntity());
      result.withSchemaValidation(schemaValidation);
    }

    if (!nullOrEmpty(dataContract.getSemantics())) {
      SemanticsValidation semanticsValidation = validateSemantics(dataContract);
      result.withSemanticsValidation(semanticsValidation);
    }
    result.withSlaValidation(validateSla(dataContract));

    // If we don't have quality expectations, flag the results based on schema and semantics
    // Otherwise, keep it Running and wait for the DQ results to kick in
    if (!nullOrEmpty(dataContract.getQualityExpectations())) {
      try {
        deployAndTriggerDQValidation(dataContract);
        // Don't compile result yet - keep status as "Running"
        // Final compilation will happen in updateContractDQResults() with complete data
      } catch (Exception e) {
        LOG.error(
            "Failed to trigger DQ validation for data contract {}: {}",
            dataContract.getFullyQualifiedName(),
            e.getMessage());
        result
            .withContractExecutionStatus(ContractExecutionStatus.Aborted)
            .withResult("Failed to trigger DQ validation: " + e.getMessage());
        compileResult(result, ContractExecutionStatus.Aborted);
      }
    } else {
      compileResult(result, ContractExecutionStatus.Success);
    }

    // Add the result to the data contract and update the time series
    return addContractResult(dataContract, result);
  }

  /**
   * {@code "<parent contract> - <asset>"}, cut to fit the name column. A hash of the full name keeps
   * two long names that share a prefix apart.
   */
  static String resultsContractName(String parentContractName, String assetName) {
    String name = "%s - %s".formatted(parentContractName, assetName);
    return name.length() <= MAX_CONTRACT_NAME_LENGTH ? name : shortenedName(name);
  }

  private static String shortenedName(String name) {
    String suffix = " - %s".formatted(EntityUtil.hash(name).substring(0, NAME_HASH_LENGTH));
    return "%s%s".formatted(name.substring(0, MAX_CONTRACT_NAME_LENGTH - suffix.length()), suffix);
  }

  /**
   * Materialize an empty contract for an entity that currently only has an inherited contract.
   * This allows the entity to have its own contract to store validation results, while still
   * inheriting properties from the Data Product contract.
   *
   * @param entity The entity to create the contract for
   * @param dataProductContractName The name of the Data Product contract being inherited from
   * @param user The user creating the contract
   */
  public DataContract materializeInheritedContract(
      EntityInterface<?> entity, String dataProductContractName, String user) {
    String contractName = resultsContractName(dataProductContractName, entity.getName());
    String contractFqn = entity.getFullyQualifiedName() + ".contract";

    DataContract newContract =
        new DataContract()
            .withId(UUID.randomUUID())
            .withName(contractName)
            .withFullyQualifiedName(contractFqn)
            .withEntity(entity.getEntityReference())
            .withEntityStatus(EntityStatus.DRAFT)
            .withUpdatedBy(user)
            .withUpdatedAt(System.currentTimeMillis());

    return createInternal(newContract);
  }

  /**
   * Validates the contract that applies to an entity: its own contract together with what it
   * inherits from an approved Data Product contract. An entity that only inherits one gets an empty
   * contract of its own to hold the results.
   *
   * @return the stored result, or empty when no contract applies to the entity
   */
  public Optional<RestUtil.PutResponse<DataContractResult>> validateEntityContract(
      EntityInterface<?> entity, String user) {
    return Optional.ofNullable(getEffectiveDataContract(entity))
        .map(
            effective ->
                validateContractWithEffective(
                    contractForResults(entity, effective, user), effective));
  }

  private DataContract contractForResults(
      EntityInterface<?> entity, DataContract effective, String user) {
    DataContract direct = getEntityDataContractSafely(entity);
    DataContract contract = direct != null ? direct : effective;
    if (direct == null && Boolean.TRUE.equals(effective.getInherited())) {
      contract = materializeInheritedContract(entity, effective.getName(), user);
    }
    return contract;
  }

  /**
   * Validate a contract using the effective contract rules (which may include inherited properties)
   * but store the results against the provided contract entity.
   */
  public RestUtil.PutResponse<DataContractResult> validateContractWithEffective(
      DataContract contractForResults, DataContract effectiveContract) {
    // Check if there's a running validation and abort it
    abortRunningValidation(contractForResults);

    DataContractResult result =
        new DataContractResult()
            .withId(UUID.randomUUID())
            .withDataContractFQN(contractForResults.getFullyQualifiedName())
            .withContractExecutionStatus(ContractExecutionStatus.Running)
            .withTimestamp(System.currentTimeMillis());
    addContractResult(contractForResults, result);

    // Validate schema using effective contract's schema (if any)
    if (effectiveContract.getSchema() != null && !effectiveContract.getSchema().isEmpty()) {
      SchemaValidation schemaValidation =
          validateSchemaFieldsAgainstEntity(effectiveContract, effectiveContract.getEntity());
      result.withSchemaValidation(schemaValidation);
    }

    // Validate semantics using effective contract's rules (includes inherited rules)
    if (!nullOrEmpty(effectiveContract.getSemantics())) {
      SemanticsValidation semanticsValidation = validateSemantics(effectiveContract);
      result.withSemanticsValidation(semanticsValidation);
    }
    result.withSlaValidation(validateSla(effectiveContract));

    // Handle quality expectations
    if (!nullOrEmpty(effectiveContract.getQualityExpectations())) {
      try {
        deployAndTriggerDQValidation(effectiveContract);
      } catch (Exception e) {
        LOG.error(
            "Failed to trigger DQ validation for data contract {}: {}",
            contractForResults.getFullyQualifiedName(),
            e.getMessage());
        result
            .withContractExecutionStatus(ContractExecutionStatus.Aborted)
            .withResult("Failed to trigger DQ validation: " + e.getMessage());
        compileResult(result, ContractExecutionStatus.Aborted);
      }
    } else {
      compileResult(result, ContractExecutionStatus.Success);
    }

    // Store results against the entity's own contract
    return addContractResult(contractForResults, result);
  }

  public void deployAndTriggerDQValidation(DataContract dataContract) {
    TestSuite testSuite = findContractTestSuite(dataContract, Include.NON_DELETED);
    if (testSuite == null) {
      throw DataContractValidationException.byMessage(
          String.format(
              "Data contract %s does not have a test suite defined, cannot trigger DQ validation",
              dataContract.getFullyQualifiedName()));
    }

    if (nullOrEmpty(testSuite.getPipelines())) {
      throw DataContractValidationException.byMessage(
          String.format(
              "Test suite %s does not have any pipelines defined, cannot trigger DQ validation",
              testSuite.getFullyQualifiedName()));
    }

    IngestionPipeline pipeline =
        Entity.getEntity(testSuite.getPipelines().get(0), "*", Include.NON_DELETED);

    IngestionPipelineRepository.validateTestSuiteConfig(pipeline, testSuite);
    refreshDeployedPipelineBeforeRun(pipeline, testSuite);
    prepareAndRunIngestionPipeline(pipeline, testSuite);
  }

  /**
   * The pipeline service pins the bot JWT into the generated DAG configuration when a pipeline is
   * deployed and never reads it again, so a contract deployed once keeps running with the token it
   * was born with. Re-deploying on every validation rewrites that configuration with a freshly
   * minted token, which is what makes a rotated or expired token self-healing (issue #24806).
   * Refreshing an already deployed pipeline is best-effort so that an installation which validated
   * fine before this refresh existed cannot start failing because of it. That fallback assumes the
   * deploy left the previous DAG artifacts usable, which holds for every failure that reaches a
   * decision before Airflow rewrites them - transport failures, a payload the deploy endpoint
   * rejects, and a DagBag reparse failure, which happens only after both files have been written in
   * full with the new token. It does not hold if the write itself fails part way through
   * (DagDeployer.store_airflow_pipeline_config and store_and_validate_dag_file truncate in place and
   * validate afterwards), which can leave a half-written config or DAG file. That hazard is not
   * introduced here - every deploy caller runs the same non-atomic code - but this is the only
   * caller that does not surface it, so a persistent failure shows up as a WARN plus a failing DAG
   * run rather than an aborted validation.
   *
   * <p>Only runners that pin the credentials at deploy time are refreshed. The Kubernetes and Argo
   * runners rebuild the whole run spec from the pipeline on every run, so they already carry the
   * current token; re-deploying them would rewrite a ConfigMap, a Secret and a CronWorkflow per
   * validation - and DataContractValidationApp sweeps every contract nightly - to fix a problem they
   * do not have. Those keep the pre-refresh behaviour of deploying only when nothing is deployed
   * yet.
   */
  private void refreshDeployedPipelineBeforeRun(IngestionPipeline pipeline, TestSuite testSuite) {
    boolean alreadyDeployed = Boolean.TRUE.equals(pipeline.getDeployed());
    if (alreadyDeployed && !pipelineServiceClient.pinsCredentialsAtDeployTime()) {
      return;
    }
    try {
      prepareAndDeployIngestionPipeline(pipeline, testSuite);
    } catch (RuntimeException e) {
      if (!alreadyDeployed) {
        throw e;
      }
      LOG.warn(
          "Could not refresh DQ pipeline '{}' before validation, running the DAG already deployed: {}",
          pipeline.getFullyQualifiedName(),
          e.getMessage(),
          e);
    }
  }

  private void prepareAndDeployIngestionPipeline(IngestionPipeline pipeline, TestSuite testSuite) {
    boolean alreadyDeployed = Boolean.TRUE.equals(pipeline.getDeployed());
    refreshOpenMetadataServerConnection(pipeline);

    IngestionPipelineRepository ingestionPipelineRepository =
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);
    PipelineServiceClientResponse response =
        ingestionPipelineRepository.deployIngestionPipeline(pipeline, testSuite);
    // Re-deploying an already deployed pipeline must not reach createOrUpdate: storeEntity runs
    // encryptIngestionPipeline with store=true, a remote write on an external secrets manager, and
    // the only thing this branch persists is a deployed flag that is already true.
    if (response.getCode() == Response.Status.OK.getStatusCode() && !alreadyDeployed) {
      pipeline.setDeployed(true);
      ingestionPipelineRepository.createOrUpdate(null, pipeline, ADMIN_USER_NAME);
    }
  }

  private void prepareAndRunIngestionPipeline(IngestionPipeline pipeline, TestSuite testSuite) {
    // Do not fold this refresh into the deploy step. On a first deploy, createOrUpdate runs
    // storeEntity -> encryptIngestionPipeline, which swaps openMetadataServerConnection for its
    // store=true form - a secret reference rather than the token on an external secrets manager.
    // Rebuilding here is what puts the usable token back before the runner reads it.
    refreshOpenMetadataServerConnection(pipeline);
    pipelineServiceClient.runPipeline(pipeline, testSuite);
  }

  private void refreshOpenMetadataServerConnection(IngestionPipeline pipeline) {
    OpenMetadataConnection openMetadataServerConnection =
        new OpenMetadataConnectionBuilder(openMetadataApplicationConfig, pipeline).build();
    pipeline.setOpenMetadataServerConnection(
        SecretsManagerFactory.getSecretsManager()
            .encryptOpenMetadataConnection(openMetadataServerConnection, false));
  }

  private SemanticsValidation validateSemantics(DataContract dataContract) {
    SemanticsValidation validation = new SemanticsValidation();

    try {
      // Get the entity that the contract applies to
      EntityInterface<?> entity =
          Entity.getEntity(
              dataContract.getEntity().getType(),
              dataContract.getEntity().getId(),
              "*",
              Include.NON_DELETED);

      // We don't enforce the contract since we don't want to load it again. We're already passing
      // its rules
      List<SemanticsRule> failedRules =
          RuleEngine.getInstance()
              .evaluateAndReturn(entity, dataContract.getSemantics(), false, false);

      int total = dataContract.getSemantics().size();
      int applied =
          (int)
              dataContract.getSemantics().stream()
                  .filter(rule -> RuleEngine.getInstance().shouldApplyRule(entity, rule))
                  .count();
      validation
          .withFailed(failedRules.size())
          .withPassed(applied - failedRules.size())
          .withSkipped(total - applied)
          .withTotal(total)
          .withFailedRules(
              failedRules.stream()
                  .map(
                      rule ->
                          new FailedRule()
                              .withRuleName(rule.getName())
                              .withReason(rule.getDescription()))
                  .collect(Collectors.toList()));

    } catch (Exception e) {
      LOG.error(
          "Error during semantics validation for contract {}: {}",
          dataContract.getFullyQualifiedName(),
          e.getMessage(),
          e);
      int totalRules = Optional.ofNullable(dataContract.getSemantics()).map(List::size).orElse(0);
      validation.withFailed(totalRules).withPassed(0).withSkipped(0).withTotal(totalRules);
    }

    return validation;
  }

  private QualityValidation validateDQ(TestSuite testSuite) {
    QualityValidation validation = new QualityValidation();
    if (nullOrEmpty(testSuite.getTestCaseResultSummary())) {
      return validation; // return the existing result without updates
    }

    List<String> currentTests =
        testSuite.getTests().stream().map(EntityReference::getFullyQualifiedName).toList();
    List<ResultSummary> testSummary =
        testSuite.getTestCaseResultSummary().stream()
            .filter(test -> currentTests.contains(test.getTestCaseName()))
            .toList();
    if (testSummary.isEmpty()) {
      return validation; // all referenced test cases filtered out (e.g. soft-deleted); avoid 0/0 ->
      // NaN
    }

    List<ResultSummary> failedTests =
        testSummary.stream().filter(test -> FAILED_DQ_STATUSES.contains(test.getStatus())).toList();

    validation
        .withFailed(failedTests.size())
        .withPassed(testSummary.size() - failedTests.size())
        .withTotal(testSummary.size())
        .withQualityScore(
            (((testSummary.size() - failedTests.size()) / (double) testSummary.size())) * 100);

    return validation;
  }

  public void compileResult(DataContractResult result, ContractExecutionStatus fallbackStatus) {
    result.withContractExecutionStatus(fallbackStatus);

    if (!nullOrEmpty(result.getSchemaValidation())) {
      Integer schemaFailed = result.getSchemaValidation().getFailed();
      if (schemaFailed != null && schemaFailed > 0) {
        result.withContractExecutionStatus(ContractExecutionStatus.Failed);
      }
    }

    if (!nullOrEmpty(result.getSemanticsValidation())) {
      Integer semanticsFailed = result.getSemanticsValidation().getFailed();
      if (semanticsFailed != null && semanticsFailed > 0) {
        result.withContractExecutionStatus(ContractExecutionStatus.Failed);
      }
    }

    if (!nullOrEmpty(result.getQualityValidation())) {
      Integer qualityFailed = result.getQualityValidation().getFailed();
      if (qualityFailed != null && qualityFailed > 0) {
        result.withContractExecutionStatus(ContractExecutionStatus.Failed);
      }
    }

    if (missesSla(result.getSlaValidation())) {
      result.withContractExecutionStatus(ContractExecutionStatus.Failed);
    }
  }

  /** An SLA requirement that was not evaluated does not fail the run; one that was missed does. */
  private static boolean missesSla(SlaValidation sla) {
    return sla != null
        && Stream.of(sla.getRefreshFrequencyMet(), sla.getLatencyMet(), sla.getAvailabilityMet())
            .anyMatch(Boolean.FALSE::equals);
  }

  private SlaValidation validateSla(DataContract dataContract) {
    SlaValidation validation;
    try {
      validation = slaValidator.validate(dataContract);
    } catch (EntityNotFoundException e) {
      LOG.warn(
          "Could not check the SLA of data contract {}: {}",
          dataContract.getFullyQualifiedName(),
          e.getMessage());
      validation = new SlaValidation().withMessage("Not evaluated: " + e.getMessage());
    }
    return validation;
  }

  public RestUtil.PutResponse<DataContractResult> addContractResult(
      DataContract dataContract, DataContractResult result) {
    EntityTimeSeriesDAO timeSeriesDAO = Entity.getCollectionDAO().entityExtensionTimeSeriesDao();

    DataContractResult storedResult =
        JsonUtils.readValue(
            timeSeriesDAO.getLatestExtensionByKey(
                RESULT_EXTENSION_KEY,
                result.getId().toString(),
                dataContract.getFullyQualifiedName(),
                RESULT_EXTENSION),
            DataContractResult.class);

    if (storedResult != null) {
      timeSeriesDAO.updateExtensionByKey(
          RESULT_EXTENSION_KEY,
          result.getId().toString(),
          dataContract.getFullyQualifiedName(),
          RESULT_EXTENSION,
          JsonUtils.pojoToJson(result));
    } else {
      timeSeriesDAO.insert(
          dataContract.getFullyQualifiedName(),
          RESULT_EXTENSION,
          RESULT_SCHEMA,
          JsonUtils.pojoToJson(result));
    }

    // Update latest result in data contract if it is indeed the latest
    // or if we're updating the same result with a newer status
    if (dataContract.getLatestResult() == null
        || dataContract.getLatestResult().getTimestamp() < result.getTimestamp()
        || dataContract.getLatestResult().getResultId().equals(result.getId())) {
      updateLatestResult(dataContract, result);
      return new RestUtil.PutResponse<>(Response.Status.OK, result, ENTITY_UPDATED);
    }

    return new RestUtil.PutResponse<>(Response.Status.CREATED, result, ENTITY_CREATED);
  }

  public DataContractResult updateContractDQResults(
      EntityReference contractReference, TestSuite testSuite, PipelineStatusType pipelineState) {
    DataContract dataContract =
        Entity.getEntity(contractReference, "entity,owners,reviewers", Include.NON_DELETED);
    if (dataContract == null) {
      throw EntityNotFoundException.byMessage(
          String.format("Data contract not found for Test Suite %s", testSuite.getName()));
    }

    if (nullOrEmpty(dataContract.getQualityExpectations())) {
      throw DataContractValidationException.byMessage(
          String.format(
              "Data contract %s does not have any quality expectations defined, cannot update DQ results",
              dataContract.getFullyQualifiedName()));
    }

    // Get the latest result or throw if none exists
    DataContractResult result = getLatestResult(dataContract);
    applyDQPipelineOutcome(result, testSuite, pipelineState);
    // Update the last result in the data contract
    addContractResult(dataContract, result);

    // Sync the in-memory latestResult to reflect the updated status
    dataContract.setLatestResult(
        new LatestResult()
            .withTimestamp(result.getTimestamp())
            .withStatus(result.getContractExecutionStatus())
            .withMessage(result.getResult())
            .withResultId(result.getId()));

    ChangeEvent changeEvent =
        ChangeEvents.getDataContractResultEvent(result, ADMIN_USER_NAME, ENTITY_UPDATED);
    changeEvent.setEntity(JsonUtils.pojoToMaskedJson(dataContract));
    Entity.getCollectionDAO().changeEventDAO().insert(JsonUtils.pojoToJson(changeEvent));

    return result;
  }

  void applyDQPipelineOutcome(
      DataContractResult result, TestSuite testSuite, PipelineStatusType pipelineState) {
    if (didPipelineAbort(pipelineState)) {
      // The test suite summary may carry results from an earlier run, so it is not trusted here.
      result.withResult(
          "DQ validation pipeline ended with status "
              + pipelineState
              + " before recording test results");
      compileResult(result, ContractExecutionStatus.Aborted);
    } else {
      result.withQualityValidation(validateDQ(testSuite));
      compileResult(result, ContractExecutionStatus.Success);
    }
  }

  static boolean didPipelineAbort(PipelineStatusType pipelineState) {
    return pipelineState == PipelineStatusType.FAILED
        || pipelineState == PipelineStatusType.PARTIAL_SUCCESS;
  }

  public DataContractResult getLatestResult(DataContract dataContract) {
    if (dataContract.getLatestResult() == null
        || dataContract.getLatestResult().getResultId() == null) {
      throw BadRequestException.of(
          String.format(
              "Data contract %s does not have a latest result defined",
              dataContract.getFullyQualifiedName()));
    }

    return getResult(dataContract, dataContract.getLatestResult().getResultId());
  }

  public DataContractResult getResult(DataContract dataContract, UUID resultId) {
    final String resultJson =
        Entity.getCollectionDAO()
            .entityExtensionTimeSeriesDao()
            .getLatestExtensionByKey(
                RESULT_EXTENSION_KEY,
                resultId.toString(),
                dataContract.getFullyQualifiedName(),
                RESULT_EXTENSION);
    if (resultJson == null) {
      throw EntityNotFoundException.byMessage(
          String.format(
              "Data contract result %s not found for %s",
              resultId, dataContract.getFullyQualifiedName()));
    }
    return JsonUtils.readValue(resultJson, DataContractResult.class);
  }

  @Override
  public EntityUpdater getUpdater(
      DataContract original, DataContract updated, Operation operation, ChangeSource changeSource) {
    return new DataContractUpdater(original, updated, operation, changeSource);
  }

  public class DataContractUpdater extends EntityUpdater {
    public DataContractUpdater(
        DataContract original,
        DataContract updated,
        Operation operation,
        ChangeSource changeSource) {
      super(original, updated, operation, changeSource);
    }

    /**
     * prepare() sets testSuite itself, so it is compared whichever fields a PATCH names: a PATCH of
     * other fields can still have replaced another contract's suite with this contract's own.
     */
    @Override
    protected boolean shouldCompare(String fieldName) {
      return FIELD_TEST_SUITE.equals(fieldName) || super.shouldCompare(fieldName);
    }

    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      preserveUnspecifiedODCSPassthrough();
      updated.setOdcsPreservedFields(
          ODCSPreservedFields.bindNativeCustomProperties(
              updated.getOdcsPreservedFields(), updated.getExtension()));
      compareAndUpdate(
          "latestResult",
          () ->
              recordChange("latestResult", original.getLatestResult(), updated.getLatestResult()));
      compareAndUpdate(
          FIELD_TEST_SUITE,
          () -> recordChange(FIELD_TEST_SUITE, original.getTestSuite(), updated.getTestSuite()));
      compareAndUpdate(
          "termsOfUse",
          () -> recordChange("termsOfUse", original.getTermsOfUse(), updated.getTermsOfUse()));
      compareAndUpdate(
          "security",
          () -> recordChange("security", original.getSecurity(), updated.getSecurity()));
      compareAndUpdate("sla", () -> recordChange("sla", original.getSla(), updated.getSla()));
      compareAndUpdate("schema", () -> updateSchema(original, updated));
      compareAndUpdate("qualityExpectations", () -> updateQualityExpectations(original, updated));
      compareAndUpdate("semantics", () -> updateSemantics(original, updated));
      compareAndUpdate(
          "odcsQualityRules",
          () ->
              recordChange(
                  "odcsQualityRules",
                  original.getOdcsQualityRules(),
                  updated.getOdcsQualityRules()));
      compareAndUpdate(
          "odcsElementExtensions",
          () ->
              recordChange(
                  "odcsElementExtensions",
                  original.getOdcsElementExtensions(),
                  updated.getOdcsElementExtensions()));
      compareAndUpdate(
          "odcsPreservedFields",
          () ->
              recordChange(
                  "odcsPreservedFields",
                  original.getOdcsPreservedFields(),
                  updated.getOdcsPreservedFields()));
      // Preserve immutable creation fields
      updated.setCreatedAt(original.getCreatedAt());
      updated.setCreatedBy(original.getCreatedBy());
    }

    /**
     * The ODCS passthrough fields exist only so that an imported ODCS document can be exported back
     * unchanged. They are not part of the OpenMetadata contract editing surface, so a PUT that never
     * mentions them comes from a client unaware they exist rather than from a user asking to drop
     * them — carry them forward. An explicit empty list still clears them, which is how
     * PUT /odcs?mode=replace drops the rules a re-imported document no longer declares. PATCH is
     * left alone so that removing a field there stays an explicit removal.
     */
    private void preserveUnspecifiedODCSPassthrough() {
      if (operation.isPut()) {
        if (updated.getOdcsQualityRules() == null) {
          updated.setOdcsQualityRules(original.getOdcsQualityRules());
        }
        if (updated.getOdcsPreservedFields() == null) {
          updated.setOdcsPreservedFields(original.getOdcsPreservedFields());
        }
        if (updated.getOdcsElementExtensions() == null) {
          updated.setOdcsElementExtensions(original.getOdcsElementExtensions());
        }
      }
    }

    private void updateSchema(DataContract original, DataContract updated) {
      List<Column> addedColumns = new ArrayList<>();
      List<Column> deletedColumns = new ArrayList<>();
      recordListChange(
          "schema",
          original.getSchema(),
          updated.getSchema(),
          addedColumns,
          deletedColumns,
          EntityUtil.columnMatch);
    }

    private void updateQualityExpectations(DataContract original, DataContract updated) {
      List<EntityReference> addedQualityExpectations = new ArrayList<>();
      List<EntityReference> deletedQualityExpectations = new ArrayList<>();
      recordListChange(
          "qualityExpectations",
          original.getQualityExpectations(),
          updated.getQualityExpectations(),
          addedQualityExpectations,
          deletedQualityExpectations,
          EntityUtil.entityReferenceMatch);
    }

    private void updateSemantics(DataContract original, DataContract updated) {
      List<SemanticsRule> addedSemantics = new ArrayList<>();
      List<SemanticsRule> deletedSemantics = new ArrayList<>();
      recordListChange(
          "semantics",
          original.getSemantics(),
          updated.getSemantics(),
          addedSemantics,
          deletedSemantics,
          this::semanticsRuleMatch);
    }

    private boolean semanticsRuleMatch(SemanticsRule rule1, SemanticsRule rule2) {
      if (rule1 == null || rule2 == null) {
        return false;
      }
      return Objects.equals(rule1.getName(), rule2.getName())
          && Objects.equals(rule1.getRule(), rule2.getRule())
          && Objects.equals(rule1.getDescription(), rule2.getDescription())
          && Objects.equals(rule1.getEnabled(), rule2.getEnabled())
          && Objects.equals(rule1.getEntityType(), rule2.getEntityType())
          && Objects.equals(rule1.getProvider(), rule2.getProvider());
    }
  }

  private void updateLatestResult(DataContract dataContract, DataContractResult result) {
    try {
      // Callers pass contracts loaded without owners/reviewers/extension. The updater diffs every
      // patch field, so a field missing here would be recorded as deleted (#34343).
      DataContract original = get(null, dataContract.getId(), getPatchFields());
      DataContract updated = JsonUtils.deepCopy(original, DataContract.class);
      updated.setLatestResult(
          new LatestResult()
              .withTimestamp(result.getTimestamp())
              .withStatus(result.getContractExecutionStatus())
              .withMessage(result.getResult())
              .withResultId(result.getId()));
      EntityRepository.EntityUpdater entityUpdater =
          getUpdater(original, updated, EntityRepository.Operation.PATCH, null);
      entityUpdater.update();
    } catch (Exception e) {
      LOG.error(
          "Failed to update latest result for data contract {}",
          dataContract.getFullyQualifiedName(),
          e);
    }
  }

  public DataContract loadEntityDataContract(EntityReference entity) {
    return JsonUtils.readValue(
        daoCollection
            .dataContractDAO()
            .getContractByEntityId(entity.getId().toString(), entity.getType()),
        DataContract.class);
  }

  public DataContract getEntityDataContractSafely(EntityInterface<?> entity) {
    try {
      return loadEntityDataContract(entity.getEntityReference());
    } catch (Exception e) {
      LOG.debug("Failed to load data contracts for entity {}: {}", entity.getId(), e.getMessage());
      return null;
    }
  }

  public DataContract getEffectiveDataContract(EntityInterface<?> entity) {
    return getEffectiveDataContract(entity, getEntityDataContractSafely(entity));
  }

  public DataContract getEffectiveDataContract(
      EntityInterface<?> entity, DataContract entityContract) {
    DataContract parentContract = getInheritableContract(entity);
    return parentContract == null
        ? entityContract
        : applyParentContract(entity, entityContract, parentContract);
  }

  private DataContract applyParentContract(
      EntityInterface<?> entity, DataContract entityContract, DataContract parentContract) {
    return entityContract == null
        ? inheritFromParentContract(entity, parentContract)
        : mergeOwnContract(entityContract, parentContract);
  }

  /**
   * An own contract with no terms of its own, such as the empty Draft one validation stores to hold
   * an inheriting entity's results, enforces only the approved parent's terms, so it reads with the
   * parent's status. A status someone set on it, such as Rejected or In Review, is kept. Without a
   * description of its own it shows the parent's, as it does the parent's other unset terms.
   */
  private DataContract mergeOwnContract(DataContract entityContract, DataContract parentContract) {
    DataContract merged = mergeContracts(entityContract, parentContract);
    if (onlyHoldsInheritedTerms(entityContract)) {
      merged.setEntityStatus(parentContract.getEntityStatus());
    }
    if (nullOrEmpty(merged.getDescription())) {
      merged.setDescription(parentContract.getDescription());
    }
    return merged;
  }

  /**
   * Whether a stored contract only holds results: nobody has reviewed it and it adds no rules or
   * terms of its own, like the contract validation stores for an asset that inherits one.
   */
  public static boolean holdsOnlyResults(DataContract contract) {
    return onlyHoldsInheritedTerms(contract);
  }

  private static boolean onlyHoldsInheritedTerms(DataContract contract) {
    return isUnreviewed(contract.getEntityStatus())
        && !definesOwnRules(contract)
        && !definesOwnTerms(contract);
  }

  private static boolean isUnreviewed(EntityStatus status) {
    return status == null || UNREVIEWED_STATUSES.contains(status);
  }

  private static boolean definesOwnRules(DataContract contract) {
    return !nullOrEmpty(contract.getSchema())
        || !nullOrEmpty(contract.getSemantics())
        || !nullOrEmpty(contract.getQualityExpectations())
        || !nullOrEmpty(contract.getOdcsQualityRules())
        || !nullOrEmpty(contract.getOdcsElementExtensions());
  }

  private static boolean definesOwnTerms(DataContract contract) {
    return contract.getTermsOfUse() != null
        || contract.getSecurity() != null
        || contract.getSla() != null
        || contract.getEffectiveFrom() != null
        || contract.getEffectiveUntil() != null;
  }

  /**
   * Whether {@code parentContract} is the one {@code entity} inherits. A table in a Data Product
   * with an approved contract inherits that one, not its schema's.
   */
  public boolean isGovernedBy(EntityInterface<?> entity, DataContract parentContract) {
    DataContract inherited = getInheritableContract(entity);
    return inherited != null && inherited.getId().equals(parentContract.getId());
  }

  /** The approved parent contract {@code entity} inherits, if any. */
  public Optional<DataContract> findInheritableContract(EntityInterface<?> entity) {
    return Optional.ofNullable(getInheritableContract(entity));
  }

  /**
   * The approved contract an entity inherits from: its Data Product's, else (for a table) its
   * schema's, so one contract set on a schema governs every table under it.
   */
  private DataContract getInheritableContract(EntityInterface<?> entity) {
    DataContract dataProductContract = getDataProductContract(entity);
    return dataProductContract == null && entity instanceof Table table
        ? loadApprovedContract(table.getDatabaseSchema())
        : dataProductContract;
  }

  // An entity in several data products inherits from none of them: which one would be ambiguous.
  private DataContract getDataProductContract(EntityInterface<?> entity) {
    List<EntityReference> dataProducts = entity.getDataProducts();
    boolean inSingleDataProduct = dataProducts != null && dataProducts.size() == 1;
    if (!nullOrEmpty(dataProducts) && !inSingleDataProduct) {
      LOG.debug(
          "Entity {} belongs to {} data products. Skipping contract inheritance to avoid ambiguity.",
          entity.getId(),
          dataProducts.size());
    }
    return inSingleDataProduct ? loadApprovedContract(dataProducts.getFirst()) : null;
  }

  private DataContract loadApprovedContract(EntityReference parent) {
    DataContract contract = parent == null ? null : loadContractOf(parent);
    return contract != null && contract.getEntityStatus() == EntityStatus.APPROVED
        ? contract
        : null;
  }

  // A missing contract reads as null; only an unreadable stored contract is skipped, so a parent
  // with corrupt JSON does not take its children's contracts down with it.
  private DataContract loadContractOf(EntityReference parent) {
    DataContract contract = null;
    try {
      contract = loadEntityDataContract(parent);
    } catch (JsonParsingException e) {
      LOG.warn(
          "Unreadable contract for {} {}: {}", parent.getType(), parent.getId(), e.getMessage());
    }
    return contract;
  }

  private DataContract inheritFromParentContract(
      EntityInterface<?> entity, DataContract parentContract) {
    DataContract inherited = JsonUtils.deepCopy(parentContract, DataContract.class);

    // Update the entity reference to point to the actual entity, not the parent
    inherited.setEntity(entity.getEntityReference());

    // Clear entity-specific fields that should not be inherited
    inherited.setQualityExpectations(null);
    inherited.setSchema(null);
    inherited.setTestSuite(null);

    // Clear execution-related fields - inherited contracts have no execution history
    inherited.setLatestResult(null);
    inherited.setContractUpdates(null);
    // entityStatus stays the parent's: only an approved parent contract is inherited, and the copy
    // is in force just as that contract is
    // (ADR:2026-10-30-an-inherited-data-contract-carries-its-approved-parents-status).

    // Mark all fields as inherited
    if (inherited.getTermsOfUse() != null) {
      inherited.getTermsOfUse().setInherited(true);
    }
    if (inherited.getSecurity() != null) {
      inherited.getSecurity().setInherited(true);
    }
    if (inherited.getSla() != null) {
      inherited.getSla().setInherited(true);
    }

    // Mark semantic rules as inherited
    if (inherited.getSemantics() != null) {
      for (SemanticsRule rule : inherited.getSemantics()) {
        rule.setInherited(true);
      }
    }

    // Mark the entire contract as inherited (asset has no contract of its own)
    inherited.setInherited(true);

    return inherited;
  }

  private DataContract mergeContracts(
      DataContract entityContract, DataContract dataProductContract) {
    DataContract merged = JsonUtils.deepCopy(entityContract, DataContract.class);

    // Inherit terms of use if not defined in entity
    if (merged.getTermsOfUse() == null && dataProductContract.getTermsOfUse() != null) {
      merged.setTermsOfUse(
          JsonUtils.deepCopy(dataProductContract.getTermsOfUse(), TermsOfUse.class));
      if (merged.getTermsOfUse() != null) {
        merged.getTermsOfUse().setInherited(true);
      }
    }

    // Merge semantics - inherited rules from Data Product + entity's own rules
    if (dataProductContract.getSemantics() != null) {
      List<SemanticsRule> mergedSemantics = new ArrayList<>();

      // Collect entity rule names to avoid duplicates
      Set<String> entityRuleNames =
          merged.getSemantics() != null
              ? merged.getSemantics().stream()
                  .map(SemanticsRule::getName)
                  .collect(Collectors.toSet())
              : Collections.emptySet();

      // Add Data Product semantics and mark as inherited (skip if entity already has the rule)
      for (SemanticsRule dpRule : dataProductContract.getSemantics()) {
        if (!entityRuleNames.contains(dpRule.getName())) {
          SemanticsRule inheritedRule = JsonUtils.deepCopy(dpRule, SemanticsRule.class);
          inheritedRule.setInherited(true);
          mergedSemantics.add(inheritedRule);
        }
      }

      // Add entity's own semantics (not inherited)
      if (merged.getSemantics() != null) {
        // Keep the inherited flag as-is from the entity rule (should be false/null for native
        // rules)
        mergedSemantics.addAll(merged.getSemantics());
      }

      merged.setSemantics(mergedSemantics);
    }

    // Inherit security if not defined in entity
    if (merged.getSecurity() == null && dataProductContract.getSecurity() != null) {
      merged.setSecurity(
          JsonUtils.deepCopy(dataProductContract.getSecurity(), ContractSecurity.class));
      if (merged.getSecurity() != null) {
        merged.getSecurity().setInherited(true);
      }
    }

    // Inherit SLA if not defined in entity
    if (merged.getSla() == null && dataProductContract.getSla() != null) {
      merged.setSla(JsonUtils.deepCopy(dataProductContract.getSla(), ContractSLA.class));
      if (merged.getSla() != null) {
        merged.getSla().setInherited(true);
      }
    }

    return merged;
  }

  @Override
  public void storeEntity(DataContract dataContract, boolean update) {
    store(dataContract, update);
  }

  @Override
  public void storeEntities(List<DataContract> entities) {
    List<String> fqns = new ArrayList<>(entities.size());
    List<String> jsons = new ArrayList<>(entities.size());
    for (DataContract entity : entities) {
      fqns.add(entity.getFullyQualifiedName());
      jsons.add(serializeForStorage(entity));
    }
    dao.insertMany(dao.getTableName(), dao.getNameHashColumn(), fqns, jsons);
  }

  @Override
  public void storeRelationships(DataContract dataContract) {
    addRelationship(
        dataContract.getEntity().getId(),
        dataContract.getId(),
        dataContract.getEntity().getType(),
        Entity.DATA_CONTRACT,
        Relationship.CONTAINS);

    storeOwners(dataContract, dataContract.getOwners());
    storeReviewers(dataContract, dataContract.getReviewers());
  }

  /**
   * A PATCH keeps the entity the contract governs. That entity's domains decide who may write the
   * contract, and a contract for another entity is a create, authorized against that entity's.
   */
  @Override
  protected void validatePatch(DataContract original, DataContract updated, JsonPatch patch) {
    super.validatePatch(original, updated, patch);
    updated.setEntity(original.getEntity());
  }

  @Override
  public void restorePatchAttributes(DataContract original, DataContract updated) {
    updated
        .withId(original.getId())
        .withName(original.getName())
        .withFullyQualifiedName(original.getFullyQualifiedName())
        .withCreatedAt(original.getCreatedAt())
        .withCreatedBy(original.getCreatedBy());
  }

  private void validateEntityReference(EntityReference entity) {
    // Check the entity exists
    Entity.getEntityReferenceById(entity.getType(), entity.getId(), Include.NON_DELETED);
    DataContract existingContract = loadEntityDataContract(entity);

    if (existingContract != null) {
      throw BadRequestException.of(
          String.format(
              "A data contract already exists for entity '%s' with ID %s",
              entity.getType(), entity.getId()));
    }
  }

  @Override
  protected void preDelete(DataContract entity, String deletedBy, boolean hardDelete) {
    // Inherited contracts cannot be deleted - they are virtual contracts derived from Data Product
    if (Boolean.TRUE.equals(entity.getInherited())) {
      throw BadRequestException.of(
          "Cannot delete an inherited data contract. The contract is inherited from a Data Product "
              + "and can only be removed by removing the entity from the Data Product or by creating "
              + "an entity-specific contract that overrides the inherited one.");
    }
  }

  @Override
  protected List<StoredParentReference<DataContract>> getStoredParentReferences() {
    return STORED_PARENT_REFERENCES;
  }
}
