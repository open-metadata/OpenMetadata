/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.ontology;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.google.common.collect.Lists;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.UriInfo;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.OntologyChangeApplicationResult;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationResult;
import org.openmetadata.schema.type.OntologyChangeOperationResultStatus;
import org.openmetadata.schema.type.OntologyChangeSetState;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.WebServiceException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.GlossaryRepository;
import org.openmetadata.service.jdbi3.GlossaryTermRepository;
import org.openmetadata.service.jdbi3.OntologyAxiomRepository;
import org.openmetadata.service.jdbi3.OntologyChangeSetRepository;
import org.openmetadata.service.jdbi3.OntologyConceptRepository;
import org.openmetadata.service.jdbi3.OntologyPropertyRepository;
import org.openmetadata.service.jdbi3.OntologyRepository;
import org.openmetadata.service.jdbi3.OntologyShapeRepository;
import org.openmetadata.service.ontology.OntologyChangeOperationExecutor.OperationOutcome;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.ontology.OntologyPackInstallations.PreparedPackInstall;
import org.openmetadata.service.util.RestUtil.PutResponse;

public final class OntologyChangeApplicationService {
  private static final Set<OntologyChangeSetState> APPLICABLE_STATES =
      Set.of(
          OntologyChangeSetState.DRAFT,
          OntologyChangeSetState.SUBMITTED,
          OntologyChangeSetState.APPLY_FAILED);
  private static final String APPLICATION_FIELDS =
      "operations,undoCursor,state,applicationResult,glossaries";
  private static final String ROLLBACK_MESSAGE =
      "Rolled back because a later ontology operation failed";
  private static final int DECLARATION_BATCH = 500;
  private static final String SKIP_MESSAGE = "Skipped after an earlier ontology operation failed";

  private final OntologyChangeSetRepository changeSetRepository;
  private final OntologyChangePreflight preflight;
  private final OntologyChangeOperationExecutor executor;
  private final OntologyChangeEventPublisher eventPublisher;
  private final ChangeTransaction transaction;
  private final EntityCacheInvalidator cacheInvalidator;
  private final OntologyPackCatalog packs;
  private final OntologyWorkingSnapshot workingSnapshot;
  private final PackInstallWriter installWriter;
  private final OntologyPackInstallations.PlanLedger planLedger;
  private final BindingWriter bindings;
  private final Clock clock;

  /** For a job, which applies with no caller and so writes no binding. */
  public OntologyChangeApplicationService(
      final OntologyChangeSetRepository changeSetRepository,
      final GlossaryTermRepository termRepository,
      final Clock clock) {
    this(
        changeSetRepository,
        productionDependencies(
            termRepository,
            clock,
            (caller, changeSet) -> OntologyChangeApplicationService::withoutCaller),
        clock);
  }

  /** For the change set API, where a caller applies and each binding is written as that caller. */
  public OntologyChangeApplicationService(
      final OntologyChangeSetRepository changeSetRepository,
      final GlossaryTermRepository termRepository,
      final Clock clock,
      final OntologyBindingChangeExecutor bindings) {
    this(
        changeSetRepository,
        productionDependencies(termRepository, clock, bindings::attempt),
        clock);
  }

  OntologyChangeApplicationService(
      final OntologyChangeSetRepository changeSetRepository,
      final Dependencies dependencies,
      final Clock clock) {
    this.changeSetRepository = changeSetRepository;
    this.preflight = dependencies.preflight();
    this.executor = dependencies.executor();
    this.eventPublisher = dependencies.eventPublisher();
    this.transaction = dependencies.transaction();
    this.cacheInvalidator = dependencies.cacheInvalidator();
    this.packs = dependencies.packs();
    this.workingSnapshot = dependencies.workingSnapshot();
    this.installWriter = dependencies.installWriter();
    this.planLedger = dependencies.planLedger();
    this.bindings = dependencies.bindings();
    this.clock = clock;
  }

  /** Applies with no caller at hand, as a job does. A binding operation is refused. */
  public PutResponse<OntologyChangeSet> apply(
      final UriInfo uriInfo, final UUID changeSetId, final String user) {
    return apply(
        requireApplicable(changeSetId),
        uriInfo,
        user,
        () -> OntologyChangeApplicationService::withoutCaller);
  }

  /**
   * Applies as the caller. Each binding operation is written with the rights this caller holds when
   * the set is applied, whoever built the set.
   */
  public PutResponse<OntologyChangeSet> apply(final Access caller, final UUID changeSetId) {
    final OntologyChangeSet changeSet = requireApplicable(changeSetId);
    return apply(
        changeSet,
        caller.uriInfo(),
        caller.securityContext().getUserPrincipal().getName(),
        () -> bindings.attempt(caller, changeSet));
  }

  private PutResponse<OntologyChangeSet> apply(
      final OntologyChangeSet changeSet,
      final UriInfo uriInfo,
      final String user,
      final Supplier<Function<OntologyChangeOperation, OperationOutcome>> bindingAttempt) {
    final List<OntologyChangeOperation> operations = activeOperations(changeSet);
    preflight.validate(changeSet, operations);
    final ApplicationExecution execution =
        new ApplicationExecution(
            uriInfo, changeSet.getId(), user, new ArrayList<>(), bindingAttempt);
    final PutResponse<OntologyChangeSet> response =
        applyOperations(execution, changeSet, operations);
    publishApplied(response.getEntity(), user);
    return response;
  }

  private static OperationOutcome withoutCaller(final OntologyChangeOperation operation) {
    throw new BadRequestException(
        "Ontology operation '"
            + operation.getId()
            + "' writes a binding, which only a caller of the change set API can apply");
  }

  private PutResponse<OntologyChangeSet> applyOperations(
      final ApplicationExecution execution,
      final OntologyChangeSet changeSet,
      final List<OntologyChangeOperation> operations) {
    PutResponse<OntologyChangeSet> response;
    try {
      response =
          transaction.execute(
              changeSet,
              () -> {
                if (changeSet.getOntology() == null) {
                  return applyAtomically(execution, operations, null);
                }
                return executor.inScope(
                    changeSet,
                    () -> {
                      preflight.validate(changeSet, operations);
                      return applyNative(execution, changeSet, operations);
                    });
              });
    } catch (OperationApplicationException failure) {
      response = recordFailure(execution, operations, failure);
    } finally {
      invalidateMutationCaches(execution);
      if (changeSet.getOntology() != null) {
        cacheInvalidator.invalidate(changeSet.getEntityReference());
        cacheInvalidator.invalidate(changeSet.getOntology());
      }
    }
    return response;
  }

  private PutResponse<OntologyChangeSet> applyNative(
      final ApplicationExecution execution,
      final OntologyChangeSet changeSet,
      final List<OntologyChangeOperation> operations) {
    if (changeSet.getSourcePack() == null) {
      return applyAtomically(execution, operations, null);
    }
    return applyAtomically(execution, operations, preparedInstall(execution, changeSet));
  }

  private PreparedPackInstall preparedInstall(
      final ApplicationExecution execution, final OntologyChangeSet changeSet) {
    if (changeSet.getSourcePack().getSlice() != null) {
      return OntologyPackInstallations.prepareSlice(
          packs, planLedger, changeSet, execution.user(), clock.millis());
    }
    return workingSnapshot.read(
        changeSet.getOntology().getId(),
        ignored -> {},
        snapshot ->
            OntologyPackInstallations.prepare(
                packs, snapshot, changeSet, execution.user(), clock.millis()));
  }

  private void invalidateMutationCaches(final ApplicationExecution execution) {
    execution.results().stream()
        .map(OntologyChangeOperationResult::getEntity)
        .filter(Objects::nonNull)
        .distinct()
        .forEach(cacheInvalidator::invalidate);
  }

  private PutResponse<OntologyChangeSet> applyAtomically(
      final ApplicationExecution execution,
      final List<OntologyChangeOperation> operations,
      final PreparedPackInstall install) {
    execution.results().clear();
    executeOperations(execution, operations);
    if (install != null) {
      installWriter.write(install, execution.user());
    }
    final OntologyChangeApplicationResult result =
        applicationResult(execution.user(), execution.results());
    return transition(execution, OntologyChangeSetState.APPLIED, result);
  }

  /** The transaction can run this more than once, so each run starts its own binding writes. */
  private void executeOperations(
      final ApplicationExecution execution, final List<OntologyChangeOperation> operations) {
    final Function<OntologyChangeOperation, OperationOutcome> bindingWrite =
        execution.bindingAttempt().get();
    for (final OntologyChangeOperation operation : operations) {
      executeOperation(execution, bindingWrite, operation);
    }
  }

  /**
   * A binding operation is checked as a request to the bindings API is. A refusal leaves the
   * transaction and answers the apply with its own status, so nothing is written and the set keeps
   * its state. Any other operation that fails records a failed application.
   */
  private void executeOperation(
      final ApplicationExecution execution,
      final Function<OntologyChangeOperation, OperationOutcome> bindingWrite,
      final OntologyChangeOperation operation) {
    if (OntologyBindingChanges.isBinding(operation)) {
      execution.results().add(appliedResult(operation, bindingWrite.apply(operation)));
    } else {
      executeDefinition(execution, operation);
    }
  }

  private void executeDefinition(
      final ApplicationExecution execution, final OntologyChangeOperation operation) {
    try {
      final OperationOutcome outcome =
          executor.execute(execution.uriInfo(), execution.user(), operation);
      execution.results().add(appliedResult(operation, outcome));
    } catch (RuntimeException exception) {
      execution.results().add(failedResult(operation, exception));
      throw new OperationApplicationException(exception);
    }
  }

  private PutResponse<OntologyChangeSet> recordFailure(
      final ApplicationExecution execution,
      final List<OntologyChangeOperation> operations,
      final OperationApplicationException failure) {
    final List<OntologyChangeOperationResult> results =
        rollbackResults(operations, execution.results());
    final PutResponse<OntologyChangeSet> response =
        transition(
            execution,
            OntologyChangeSetState.APPLY_FAILED,
            applicationResult(execution.user(), results));
    if (!isExpected(failure.getCause())) {
      throw failure.getCause();
    }
    return response;
  }

  private PutResponse<OntologyChangeSet> transition(
      final ApplicationExecution execution,
      final OntologyChangeSetState state,
      final OntologyChangeApplicationResult result) {
    return changeSetRepository.transition(
        execution.uriInfo(), execution.user(), execution.changeSetId(), state, result);
  }

  private static List<OntologyChangeOperationResult> rollbackResults(
      final List<OntologyChangeOperation> operations,
      final List<OntologyChangeOperationResult> attemptedResults) {
    final int failedIndex = attemptedResults.size() - 1;
    final List<OntologyChangeOperationResult> results = new ArrayList<>(operations.size());
    for (int index = 0; index < operations.size(); index++) {
      results.add(rollbackResult(operations.get(index), attemptedResults, index, failedIndex));
    }
    return List.copyOf(results);
  }

  private static OntologyChangeOperationResult rollbackResult(
      final OntologyChangeOperation operation,
      final List<OntologyChangeOperationResult> attemptedResults,
      final int index,
      final int failedIndex) {
    final OntologyChangeOperationResult result =
        switch (Integer.compare(index, failedIndex)) {
          case -1 -> result(
              operation,
              OntologyChangeOperationResultStatus.ROLLED_BACK,
              null,
              null,
              ROLLBACK_MESSAGE);
          case 0 -> attemptedResults.get(index);
          default -> result(
              operation, OntologyChangeOperationResultStatus.SKIPPED, null, null, SKIP_MESSAGE);
        };
    return result;
  }

  private static boolean isExpected(final RuntimeException exception) {
    return exception instanceof WebServiceException
        || exception instanceof WebApplicationException
        || exception instanceof IllegalArgumentException;
  }

  private void publishApplied(final OntologyChangeSet changeSet, final String user) {
    if (changeSet.getState() == OntologyChangeSetState.APPLIED) {
      eventPublisher.publish(EventType.ONTOLOGY_CHANGE_SET_APPLIED, changeSet, user);
    }
  }

  private OntologyChangeSet requireApplicable(final UUID changeSetId) {
    final OntologyChangeSet changeSet =
        changeSetRepository.get(
            null,
            changeSetId,
            changeSetRepository.getFields(APPLICATION_FIELDS),
            Include.NON_DELETED,
            false);
    if (!APPLICABLE_STATES.contains(changeSet.getState())) {
      throw new BadRequestException(
          "Ontology change set '"
              + changeSetId
              + "' cannot be applied in state "
              + changeSet.getState());
    }
    return changeSet;
  }

  private static List<OntologyChangeOperation> activeOperations(final OntologyChangeSet changeSet) {
    final List<OntologyChangeOperation> operations = listOrEmpty(changeSet.getOperations());
    return List.copyOf(operations.subList(0, changeSet.getUndoCursor()));
  }

  private OntologyChangeApplicationResult applicationResult(
      final String user, final List<OntologyChangeOperationResult> results) {
    return new OntologyChangeApplicationResult()
        .withAppliedAt(clock.millis())
        .withAppliedBy(user)
        .withOperationsProcessed(results.size())
        .withOperationsApplied(count(results, OntologyChangeOperationResultStatus.APPLIED))
        .withOperationsFailed(count(results, OntologyChangeOperationResultStatus.FAILED))
        .withResults(List.copyOf(results));
  }

  private static int count(
      final List<OntologyChangeOperationResult> results,
      final OntologyChangeOperationResultStatus status) {
    return Math.toIntExact(results.stream().filter(result -> result.getStatus() == status).count());
  }

  private static OntologyChangeOperationResult appliedResult(
      final OntologyChangeOperation operation, final OperationOutcome outcome) {
    return result(
        operation,
        OntologyChangeOperationResultStatus.APPLIED,
        outcome.entity(),
        outcome.entityVersion(),
        null);
  }

  private static OntologyChangeOperationResult failedResult(
      final OntologyChangeOperation operation, final RuntimeException exception) {
    return result(
        operation, OntologyChangeOperationResultStatus.FAILED, null, null, exception.getMessage());
  }

  private static OntologyChangeOperationResult result(
      final OntologyChangeOperation operation,
      final OntologyChangeOperationResultStatus status,
      final EntityReference entity,
      final Double entityVersion,
      final String message) {
    return new OntologyChangeOperationResult()
        .withOperationId(operation.getId())
        .withStatus(status)
        .withEntity(entity)
        .withEntityVersion(entityVersion)
        .withMessage(message);
  }

  private static Dependencies productionDependencies(
      final GlossaryTermRepository termRepository,
      final Clock clock,
      final BindingWriter bindings) {
    final OntologyRepository ontologies =
        (OntologyRepository) Entity.getEntityRepository(Entity.ONTOLOGY);
    return new Dependencies(
        productionPreflight(),
        new OntologyChangeOperationExecutor(
            (GlossaryRepository) Entity.getEntityRepository(Entity.GLOSSARY),
            termRepository,
            clock,
            new NativeOntologyChangeExecutor(
                ontologies,
                new NativeOntologyChangeExecutor.Definitions(
                    (OntologyConceptRepository) Entity.getEntityRepository(Entity.ONTOLOGY_CONCEPT),
                    (OntologyPropertyRepository)
                        Entity.getEntityRepository(Entity.ONTOLOGY_PROPERTY),
                    (OntologyAxiomRepository) Entity.getEntityRepository(Entity.ONTOLOGY_AXIOM),
                    (OntologyShapeRepository) Entity.getEntityRepository(Entity.ONTOLOGY_SHAPE)),
                clock)),
        new OntologyChangeEventPublisher(),
        (changeSet, work) ->
            changeSet.getOntology() == null
                ? termRepository.executeInTransaction(work)
                : ontologies.executeInTransaction(work),
        OntologyChangeApplicationService::invalidateEntityCache,
        OntologyPackCatalog.bundled(),
        OntologyWorkingSnapshot.production(),
        (install, user) ->
            ontologies.recordPackInstallation(
                install.ontologyId(), install.installation(), install.moduleOrder(), user),
        OntologyPackInstallJobManager.ledger(Entity.getJobDAO()),
        bindings);
  }

  private static void invalidateEntityCache(final EntityReference entity) {
    EntityRepository.invalidateCacheForEntity(
        entity.getType(), entity.getId(), entity.getFullyQualifiedName());
  }

  private static OntologyChangePreflight productionPreflight() {
    return new OntologyChangePreflight(
        (entityType, id) -> Entity.getEntity(entityType, id, "", Include.ALL),
        OntologyChangeApplicationService::declaredConcepts);
  }

  public static Set<String> declaredConcepts(final UUID ontologyId, final Set<String> iris) {
    final var concepts = Entity.getCollectionDAO().ontologyConceptDAO();
    final Set<String> declared = new HashSet<>();
    Lists.partition(new ArrayList<>(iris), DECLARATION_BATCH)
        .forEach(
            batch ->
                concepts
                    .findDeclarations(
                        concepts.getTableName(),
                        ontologyId,
                        batch.stream().map(DigestUtils::md5Hex).toList(),
                        batch.size(),
                        "")
                    .forEach(
                        json ->
                            declared.add(
                                JsonUtils.readValue(json, OntologyConcept.class)
                                    .getIri()
                                    .toString())));
    return declared;
  }

  record Dependencies(
      OntologyChangePreflight preflight,
      OntologyChangeOperationExecutor executor,
      OntologyChangeEventPublisher eventPublisher,
      ChangeTransaction transaction,
      EntityCacheInvalidator cacheInvalidator,
      OntologyPackCatalog packs,
      OntologyWorkingSnapshot workingSnapshot,
      PackInstallWriter installWriter,
      OntologyPackInstallations.PlanLedger planLedger,
      BindingWriter bindings) {}

  /** Starts the binding writes of one attempt to apply a set, as the caller who applies it. */
  @FunctionalInterface
  interface BindingWriter {
    Function<OntologyChangeOperation, OperationOutcome> attempt(
        Access caller, OntologyChangeSet changeSet);
  }

  @FunctionalInterface
  interface PackInstallWriter {
    void write(PreparedPackInstall install, String user);
  }

  @FunctionalInterface
  interface ChangeTransaction {
    PutResponse<OntologyChangeSet> execute(
        OntologyChangeSet changeSet, Supplier<PutResponse<OntologyChangeSet>> work);
  }

  @FunctionalInterface
  interface EntityCacheInvalidator {
    void invalidate(EntityReference entity);
  }

  private record ApplicationExecution(
      UriInfo uriInfo,
      UUID changeSetId,
      String user,
      List<OntologyChangeOperationResult> results,
      Supplier<Function<OntologyChangeOperation, OperationOutcome>> bindingAttempt) {}

  private static final class OperationApplicationException extends RuntimeException {
    private OperationApplicationException(final RuntimeException cause) {
      super(cause);
    }

    @Override
    public synchronized RuntimeException getCause() {
      return (RuntimeException) super.getCause();
    }
  }
}
