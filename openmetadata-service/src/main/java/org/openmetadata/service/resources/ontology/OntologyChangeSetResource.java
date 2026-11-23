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

package org.openmetadata.service.resources.ontology;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.time.Clock;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.openmetadata.schema.api.data.ApplyOntologyChangeSet;
import org.openmetadata.schema.api.data.CreateOntologyChangeSet;
import org.openmetadata.schema.api.data.OntologyChangeSetCommand;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.api.data.UpdateOntologyChangeSet;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeSetState;
import org.openmetadata.schema.type.OntologyEditLeaseToken;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.GlossaryTermRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.OntologyChangeSetRepository;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.ontology.NativeOntologyChanges;
import org.openmetadata.service.ontology.OntologyBindingChangeExecutor;
import org.openmetadata.service.ontology.OntologyBindingChanges;
import org.openmetadata.service.ontology.OntologyChangeApplicationService;
import org.openmetadata.service.ontology.OntologyChangeEvidenceView;
import org.openmetadata.service.ontology.OntologyChangeSetReadAccess;
import org.openmetadata.service.ontology.OntologyChangeSetValidator;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.ontology.OntologyDraftPreflight;
import org.openmetadata.service.ontology.OntologyEditLeasePolicy;
import org.openmetadata.service.ontology.OntologyEditLockService;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.util.RestUtil.PutResponse;

@Path("/v1/ontologyChangeSets")
@Tag(
    name = "Ontology Change Sets",
    description = "Durable, reversible Ontology authoring sessions.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "ontologyChangeSets", order = 4)
public class OntologyChangeSetResource
    extends EntityResource<OntologyChangeSet, OntologyChangeSetRepository> {
  public static final String COLLECTION_PATH = "/v1/ontologyChangeSets/";
  private static final String FIELDS = "operations,applicationResult";
  private final OntologyChangeSetMapper mapper = new OntologyChangeSetMapper();
  private final OntologyChangeApplicationService applicationService;
  private final OntologyDraftPreflight draftPreflight;
  private final OntologyEditLockService lockService;

  public OntologyChangeSetResource(final Authorizer authorizer, final Limits limits) {
    super(Entity.ONTOLOGY_CHANGE_SET, authorizer, limits);
    final Clock clock = Clock.systemUTC();
    applicationService =
        new OntologyChangeApplicationService(
            repository,
            (GlossaryTermRepository) Entity.getEntityRepository(Entity.GLOSSARY_TERM),
            clock,
            OntologyBindingChangeExecutor.production(authorizer));
    draftPreflight = OntologyDraftPreflight.production();
    lockService =
        new OntologyEditLockService(Entity.getJdbi(), clock, new OntologyEditLeasePolicy());
  }

  public static class OntologyChangeSetList extends ResultList<OntologyChangeSet> {}

  @GET
  @Operation(operationId = "listOntologyChangeSets", summary = "List ontology change sets")
  public ResultList<OntologyChangeSet> list(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @QueryParam("fields") final String fields,
      @Parameter(description = "Only change sets scoped to the ontology with this name")
          @QueryParam("ontology")
          final String ontology,
      @Parameter(description = "Only change sets scoped to the ontology with this id")
          @QueryParam("ontologyId")
          final UUID ontologyId,
      @Parameter(description = "Comma-separated change set states to include") @QueryParam("state")
          final String state,
      @Parameter(description = "Return only drafts proposed from context memories")
          @QueryParam("memorySourced")
          @DefaultValue("false")
          final boolean memorySourced,
      @QueryParam("limit") @DefaultValue("50") @Min(0) @Max(1000000) final int limit,
      @QueryParam("before") final String before,
      @QueryParam("after") final String after,
      @QueryParam("include") @DefaultValue("non-deleted") final Include include) {
    final UUID scopeId = requestedOntologyId(ontology, ontologyId);
    OntologyResourceAccess.requireDraftListRead(authorizer, securityContext, scopeId);
    final ListFilter filter = new ListFilter(include);
    if (scopeId != null) {
      filter.addQueryParam("changeSetOntologyId", scopeId.toString());
    }
    if (state != null && !state.isBlank()) {
      filter.addQueryParam("state", requireStates(state));
    }
    if (memorySourced) {
      filter.addQueryParam("memorySourced", "true");
    }
    final ResultList<OntologyChangeSet> page =
        listInternal(uriInfo, securityContext, fields, filter, limit, before, after);
    if (scopeId == null) {
      authorizeListedScopes(securityContext, page.getData());
    }
    evidence(uriInfo, securityContext).applyAll(page.getData());
    return page;
  }

  private void authorizeListedScopes(
      final SecurityContext securityContext, final List<OntologyChangeSet> rows) {
    OntologyResourceAccess.requireDraftRowsRead(
        authorizer,
        securityContext,
        null,
        rows.stream()
            .filter(row -> row.getOntology() != null)
            .map(row -> row.getOntology().getId())
            .toList());
    glossaryScopeChecks(rows)
        .forEach(
            check ->
                authorizeGlossary(
                    securityContext,
                    check.glossary(),
                    check.planned(),
                    MetadataOperation.EDIT_ALL));
  }

  /** One glossary a page of glossary-scope rows touches, and the glossary a row plans to create. */
  record GlossaryScopeCheck(EntityReference glossary, Glossary planned) {}

  /**
   * The rows of a list already carry {@code glossaries} and {@code operations}, so the distinct
   * glossary checks come from the page itself, not from a read per row.
   */
  static java.util.Collection<GlossaryScopeCheck> glossaryScopeChecks(
      final java.util.Collection<OntologyChangeSet> rows) {
    final Map<String, GlossaryScopeCheck> distinct = new LinkedHashMap<>();
    for (final OntologyChangeSet row : rows) {
      if (row.getOntology() != null) {
        continue;
      }
      for (final EntityReference glossary : listOrEmpty(row.getGlossaries())) {
        final Glossary planned = plannedGlossary(row, glossary);
        distinct.putIfAbsent(
            glossary.getId() + (planned == null ? ":existing" : ":planned"),
            new GlossaryScopeCheck(glossary, planned));
      }
    }
    return distinct.values();
  }

  @GET
  @Path("/{id}")
  @Operation(operationId = "getOntologyChangeSetById", summary = "Get an ontology change set")
  public OntologyChangeSet get(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @QueryParam("fields") final String fields,
      @QueryParam("include") @DefaultValue("non-deleted") final Include include) {
    authorizeScopeRead(securityContext, readableChangeSet(id));
    return evidence(uriInfo, securityContext)
        .apply(getInternal(uriInfo, securityContext, id, fields, include, null));
  }

  @POST
  @Operation(operationId = "createOntologyChangeSet", summary = "Create a change set")
  public Response create(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @Valid final CreateOntologyChangeSet request) {
    final OntologyChangeSet entity = mapper.createToEntity(request, user(securityContext));
    authorizeScope(securityContext, entity, MetadataOperation.EDIT_ALL);
    requireResolved(entity);
    final OntologyChangeEvidenceView evidence = evidence(uriInfo, securityContext);
    evidence.savedByReader(List.of(), entity.getOperations());
    return masked(evidence, create(uriInfo, securityContext, entity));
  }

  @PUT
  @Path("/{id}/operations")
  @Operation(operationId = "replaceOntologyChangeOperations", summary = "Replace draft operations")
  public Response replaceOperations(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid final UpdateOntologyChangeSet request) {
    authorizeChangeSet(securityContext, id);
    requireLease(id, request.getLease(), securityContext);
    final OntologyChangeEvidenceView evidence = evidence(uriInfo, securityContext);
    return masked(
        evidence,
        repository
            .replaceOperations(
                uriInfo,
                user(securityContext),
                id,
                savable(evidence, id, request),
                request.getUndoCursor())
            .toResponse());
  }

  /**
   * The operations a save stores. They pass the rules the repository applies, then name classes,
   * properties, tables and columns that exist, and they carry the evidence the writer may write
   * beside the evidence the writer was not shown.
   */
  private List<OntologyChangeOperation> savable(
      final OntologyChangeEvidenceView evidence,
      final UUID id,
      final UpdateOntologyChangeSet request) {
    final OntologyChangeSet draft = scopedChangeSet(id);
    final List<OntologyChangeOperation> stored = listOrEmpty(draft.getOperations());
    final Map<UUID, Integer> readWithheld = withheldCountsRead(request.getOperations());
    draft.setOperations(request.getOperations());
    draft.setUndoCursor(request.getUndoCursor());
    OntologyChangeSetValidator.normalizeAndValidate(draft);
    requireResolved(draft);
    return evidence.savedByReader(stored, draft.getOperations(), readWithheld);
  }

  /** What each operation says its writer's read withheld, taken before validation clears it. */
  private static Map<UUID, Integer> withheldCountsRead(final List<OntologyChangeOperation> sent) {
    final Map<UUID, Integer> counts = new LinkedHashMap<>();
    listOrEmpty(sent).stream()
        .filter(operation -> operation.getId() != null)
        .filter(operation -> operation.getWithheldEvidenceCount() != null)
        .forEach(operation -> counts.put(operation.getId(), operation.getWithheldEvidenceCount()));
    return counts;
  }

  private void requireResolved(final OntologyChangeSet draft) {
    if (draft.getOntology() != null) {
      draftPreflight.validate(draft.getOntology().getId(), draft.getOperations());
    }
  }

  private OntologyChangeEvidenceView evidence(
      final UriInfo uriInfo, final SecurityContext securityContext) {
    return OntologyChangeEvidenceView.of(authorizer, new Access(uriInfo, securityContext));
  }

  /**
   * A write answers with the instance the repository stored and passed to its listeners, so the
   * reader's view is taken from a copy of it.
   */
  private Response masked(final OntologyChangeEvidenceView evidence, final Response response) {
    return withRedactedEntity(
        response, stored -> evidence.apply(JsonUtils.deepCopy(stored, OntologyChangeSet.class)));
  }

  /** A stored version carries every evidence entry, so it is read through the reader's view. */
  @Override
  protected Optional<UnaryOperator<OntologyChangeSet>> snapshotRedaction(
      final SecurityContext securityContext) {
    return Optional.of(evidence(null, securityContext));
  }

  /**
   * A snapshot is a version of a change set, so it is kept only when its change set may be read
   * with the draft read right. The right is asked once for each change set in the page, and a
   * refusal, or a change set that cannot be loaded, drops its snapshots and leaves the answer a 200.
   */
  @Override
  protected List<OntologyChangeSet> retainReadableHistory(
      final SecurityContext securityContext, final List<OntologyChangeSet> snapshots) {
    final Map<UUID, Boolean> readable = new LinkedHashMap<>();
    return snapshots.stream()
        .filter(
            snapshot ->
                readable.computeIfAbsent(
                    snapshot.getId(),
                    id ->
                        OntologyChangeSetReadAccess.mayRead(
                            authorizer, securityContext, () -> readableChangeSet(id))))
        .toList();
  }

  @POST
  @Path("/{id}/undo")
  @Operation(operationId = "undoOntologyChange", summary = "Move the draft cursor backward")
  public Response undo(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid final OntologyChangeSetCommand request) {
    authorizeChangeSet(securityContext, id);
    requireLease(id, request.getLease(), securityContext);
    return masked(
        evidence(uriInfo, securityContext),
        repository.moveCursor(uriInfo, user(securityContext), id, -1).toResponse());
  }

  @POST
  @Path("/{id}/redo")
  @Operation(operationId = "redoOntologyChange", summary = "Move the draft cursor forward")
  public Response redo(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid final OntologyChangeSetCommand request) {
    authorizeChangeSet(securityContext, id);
    requireLease(id, request.getLease(), securityContext);
    return masked(
        evidence(uriInfo, securityContext),
        repository.moveCursor(uriInfo, user(securityContext), id, 1).toResponse());
  }

  @POST
  @Path("/{id}/submit")
  @Operation(operationId = "submitOntologyChangeSet", summary = "Submit a draft for review")
  public Response submit(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid final OntologyChangeSetCommand request) {
    final OntologyChangeSet changeSet = scopedChangeSet(id);
    authorizeScope(securityContext, changeSet, MetadataOperation.EDIT_ALL);
    requireLease(id, request.getLease(), securityContext);
    return masked(
        evidence(uriInfo, securityContext),
        repository
            .transition(uriInfo, user(securityContext), id, OntologyChangeSetState.SUBMITTED, null)
            .toResponse());
  }

  @POST
  @Path("/{id}/apply")
  @Operation(operationId = "applyOntologyChangeSet", summary = "Apply active operations")
  public Response apply(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid final ApplyOntologyChangeSet request) {
    final OntologyChangeSet changeSet = scopedChangeSet(id);
    authorizeScope(securityContext, changeSet, MetadataOperation.EDIT_ALL);
    requireLease(id, request.getLease(), securityContext);
    final PutResponse<OntologyChangeSet> response =
        applicationService.apply(new Access(uriInfo, securityContext), id);
    releaseAppliedLease(response.getEntity(), request.getLease(), securityContext);
    return masked(evidence(uriInfo, securityContext), response.toResponse());
  }

  @POST
  @Path("/{id}/discard")
  @Operation(operationId = "discardOntologyChangeSet", summary = "Discard a change set")
  public Response discard(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid final OntologyChangeSetCommand request) {
    authorizeChangeSet(securityContext, id);
    requireLease(id, request.getLease(), securityContext);
    return masked(
        evidence(uriInfo, securityContext),
        repository
            .transition(uriInfo, user(securityContext), id, OntologyChangeSetState.DISCARDED, null)
            .toResponse());
  }

  @GET
  @Path("/{id}/versions")
  @Operation(operationId = "listOntologyChangeSetVersions", summary = "List change-set versions")
  public EntityHistory listVersions(
      @Context final SecurityContext securityContext, @PathParam("id") final UUID id) {
    authorizeScopeRead(securityContext, readableChangeSet(id));
    return listVersionsInternal(securityContext, id);
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(operationId = "getOntologyChangeSetVersion", summary = "Get a change-set version")
  public OntologyChangeSet getVersion(
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @PathParam("version") final String version) {
    authorizeScopeRead(securityContext, readableChangeSet(id));
    return getVersionInternal(securityContext, id, version);
  }

  @DELETE
  @Path("/{id}")
  @Operation(operationId = "deleteOntologyChangeSet", summary = "Delete a change set")
  public Response delete(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @QueryParam("hardDelete") @DefaultValue("false") final boolean hardDelete) {
    authorizeScopeRead(securityContext, readableChangeSet(id));
    return masked(
        evidence(uriInfo, securityContext),
        delete(uriInfo, securityContext, id, false, hardDelete));
  }

  @PUT
  @Path("/restore")
  @Operation(operationId = "restoreOntologyChangeSet", summary = "Restore a change set")
  public Response restore(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @Valid final RestoreEntity restore) {
    authorizeScopeRead(securityContext, readableChangeSet(restore.getId()));
    return masked(
        evidence(uriInfo, securityContext),
        restoreEntity(uriInfo, securityContext, restore.getId()));
  }

  private OntologyChangeSet scopedChangeSet(final UUID id) {
    return repository.get(null, id, repository.getFields(FIELDS), Include.NON_DELETED, false);
  }

  private OntologyChangeSet readableChangeSet(final UUID id) {
    return repository.get(null, id, repository.getFields(FIELDS), Include.ALL, false);
  }

  private static UUID requestedOntologyId(final String name, final UUID id) {
    final UUID named =
        name == null
            ? null
            : Entity.getEntityReferenceByName(Entity.ONTOLOGY, name, Include.NON_DELETED).getId();
    if (named != null && id != null && !named.equals(id)) {
      throw new BadRequestException("ontology and ontologyId name different ontologies");
    }
    return named != null ? named : id;
  }

  // Normalizes a comma-separated filter such as "DRAFT,SUBMITTED" and rejects unknown states.
  private static String requireStates(final String states) {
    try {
      return Arrays.stream(states.split(","))
          .map(String::trim)
          .map(value -> OntologyChangeSetState.fromValue(value).value())
          .distinct()
          .collect(Collectors.joining(","));
    } catch (IllegalArgumentException exception) {
      throw new BadRequestException("Unknown ontology change set state in: " + states);
    }
  }

  /**
   * A command on a draft answers with its operations and may write them, so it asks the draft read
   * right before the edit right on the change set, and before any write.
   */
  private void authorizeChangeSet(final SecurityContext securityContext, final UUID changeSetId) {
    authorizeScopeRead(securityContext, readableChangeSet(changeSetId));
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, MetadataOperation.EDIT_ALL),
        getResourceContextById(changeSetId));
  }

  /**
   * Operations no release has published are read with the right that edits their scope
   * (ADR:2026-11-03-ontology-working-draft-reads-require-edit-rights), whatever the change set's
   * state: applying one writes the working draft, and a release is a separate publish.
   */
  private void authorizeScopeRead(
      final SecurityContext securityContext, final OntologyChangeSet changeSet) {
    OntologyChangeSetReadAccess.requireRead(authorizer, securityContext, changeSet);
  }

  private void authorizeScope(
      final SecurityContext securityContext,
      final OntologyChangeSet changeSet,
      final MetadataOperation operation) {
    OntologyChangeSetValidator.normalizeAndValidate(changeSet);
    if (changeSet.getOntology() != null) {
      authorizeNativeScope(securityContext, changeSet);
      return;
    }
    authorizeGlossaryScope(securityContext, changeSet, operation);
  }

  private void authorizeGlossaryScope(
      final SecurityContext securityContext,
      final OntologyChangeSet changeSet,
      final MetadataOperation operation) {
    for (final EntityReference glossary : changeSet.getGlossaries()) {
      authorizeGlossary(securityContext, glossary, plannedGlossary(changeSet, glossary), operation);
    }
  }

  private static Glossary plannedGlossary(
      final OntologyChangeSet changeSet, final EntityReference glossary) {
    return listOrEmpty(changeSet.getOperations()).stream()
        .filter(change -> change.getGlossary() != null)
        .map(change -> change.getGlossary())
        .filter(candidate -> candidate.getId().equals(glossary.getId()))
        .findFirst()
        .orElse(null);
  }

  private void authorizeGlossary(
      final SecurityContext securityContext,
      final EntityReference glossary,
      final Glossary planned,
      final MetadataOperation operation) {
    if (planned != null) {
      authorizer.authorize(
          securityContext,
          new OperationContext(Entity.GLOSSARY, MetadataOperation.CREATE),
          new CreateResourceContext<>(Entity.GLOSSARY, planned));
      return;
    }
    authorizer.authorize(
        securityContext,
        new OperationContext(Entity.GLOSSARY, operation),
        new ResourceContext<>(Entity.GLOSSARY, glossary.getId(), null));
  }

  /**
   * A definition operation is authorized here, when the draft is saved, submitted or applied. A
   * binding operation is authorized where it is written, with the rights of the caller who applies
   * the draft, whoever saved it.
   */
  private void authorizeNativeScope(
      final SecurityContext context, final OntologyChangeSet changeSet) {
    authorizer.authorize(
        context,
        new OperationContext(Entity.ONTOLOGY, MetadataOperation.EDIT_ALL),
        new ResourceContext<>(Entity.ONTOLOGY, changeSet.getOntology().getId(), null));
    for (final OntologyChangeOperation change :
        changeSet.getOperations().subList(0, changeSet.getUndoCursor())) {
      if (!OntologyBindingChanges.isBinding(change)) {
        authorizeDefinition(context, change);
      }
      authorizeSourceMemories(context, change);
    }
  }

  private void authorizeDefinition(
      final SecurityContext context, final OntologyChangeOperation change) {
    final String type = NativeOntologyChanges.entityType(change);
    if (change.getTargetId() == null) {
      authorizer.authorize(
          context,
          new OperationContext(type, MetadataOperation.CREATE),
          new CreateResourceContext<>(type, NativeOntologyChanges.definition(change)));
      return;
    }
    final MetadataOperation operation =
        NativeOntologyChanges.isDelete(change)
            ? MetadataOperation.DELETE
            : MetadataOperation.EDIT_ALL;
    authorizer.authorize(
        context,
        new OperationContext(type, operation),
        new ResourceContext<>(type, change.getTargetId(), null));
  }

  private void authorizeSourceMemories(
      final SecurityContext context, final OntologyChangeOperation change) {
    final Set<UUID> memoryIds =
        change.getSourceMemoryIds() == null ? Set.of() : change.getSourceMemoryIds();
    for (final UUID memoryId : memoryIds) {
      authorizer.authorize(
          context,
          new OperationContext(Entity.CONTEXT_MEMORY, MetadataOperation.VIEW_ALL),
          new ResourceContext<>(Entity.CONTEXT_MEMORY, memoryId, null));
    }
  }

  private void requireLease(
      final UUID changeSetId,
      final OntologyEditLeaseToken lease,
      final SecurityContext securityContext) {
    lockService.requireOwned(
        Entity.ONTOLOGY_CHANGE_SET,
        changeSetId,
        lease.getSessionId(),
        lease.getVersion(),
        user(securityContext));
  }

  private void releaseAppliedLease(
      final OntologyChangeSet changeSet,
      final OntologyEditLeaseToken lease,
      final SecurityContext securityContext) {
    if (changeSet.getState() == OntologyChangeSetState.APPLIED) {
      lockService.release(
          Entity.ONTOLOGY_CHANGE_SET,
          changeSet.getId(),
          lease.getSessionId(),
          user(securityContext));
    }
  }

  private static String user(final SecurityContext securityContext) {
    return securityContext.getUserPrincipal().getName();
  }
}
