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

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.json.JsonPatch;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.api.data.ActivateOntologyRelease;
import org.openmetadata.schema.api.data.CaptureOntologyRelease;
import org.openmetadata.schema.api.data.CreateOntology;
import org.openmetadata.schema.api.data.CreateOntologyChangeSet;
import org.openmetadata.schema.api.data.DeclineOntologyDefinitions;
import org.openmetadata.schema.api.data.InstallNativeOntologyPack;
import org.openmetadata.schema.api.data.MatchOntologyDeclinedDefinitions;
import org.openmetadata.schema.api.data.NativeOntologyDataGraph;
import org.openmetadata.schema.api.data.NativeOntologyDataGraphPage;
import org.openmetadata.schema.api.data.NativeOntologyDataGraphPageRequest;
import org.openmetadata.schema.api.data.NativeOntologyImportDetection;
import org.openmetadata.schema.api.data.NativeOntologyImportFormat;
import org.openmetadata.schema.api.data.NativeOntologyImportPreview;
import org.openmetadata.schema.api.data.NativeOntologyImportSummary;
import org.openmetadata.schema.api.data.OntologyMappingHealth;
import org.openmetadata.schema.api.data.OntologyPackInstallJob;
import org.openmetadata.schema.api.data.OntologyProfileReport;
import org.openmetadata.schema.api.data.OntologyReleaseExportOptions;
import org.openmetadata.schema.api.data.OntologyReleaseReview;
import org.openmetadata.schema.api.data.OntologyWorkingDiff;
import org.openmetadata.schema.api.data.PreviewNativeOntologyImport;
import org.openmetadata.schema.api.data.PreviewNativeOntologyPack;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.api.rdf.SparqlQuery;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyDeclinedDefinitionMatches;
import org.openmetadata.schema.type.OntologyDeclinedDefinitionPage;
import org.openmetadata.schema.type.OntologyReference;
import org.openmetadata.schema.type.OntologyReleaseMember.MemberKind;
import org.openmetadata.schema.type.OntologyState;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.OntologyAxiomRepository;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.jdbi3.OntologyConceptRepository;
import org.openmetadata.service.jdbi3.OntologyPropertyRepository;
import org.openmetadata.service.jdbi3.OntologyReleaseRepository;
import org.openmetadata.service.jdbi3.OntologyRepository;
import org.openmetadata.service.jdbi3.OntologyShapeRepository;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.ontology.NativeOntologyDataGraphPager;
import org.openmetadata.service.ontology.NativeOntologyDataGraphService;
import org.openmetadata.service.ontology.NativeOntologyDataGraphService.Query;
import org.openmetadata.service.ontology.NativeOntologyTopologyCursorCodec;
import org.openmetadata.service.ontology.OntologyCheckReconcileQueue;
import org.openmetadata.service.ontology.OntologyConceptBindingService;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.ontology.OntologyDraftQuery;
import org.openmetadata.service.ontology.OntologyFormatDetector;
import org.openmetadata.service.ontology.OntologyMappingHealthService;
import org.openmetadata.service.ontology.OntologyPackCatalog;
import org.openmetadata.service.ontology.OntologyPackContentLoader;
import org.openmetadata.service.ontology.OntologyPackInstallJobManager;
import org.openmetadata.service.ontology.OntologyPackInstallations;
import org.openmetadata.service.ontology.OntologyPackModels;
import org.openmetadata.service.ontology.OntologyReleaseActivation;
import org.openmetadata.service.ontology.OntologyReleaseCapture;
import org.openmetadata.service.ontology.OntologyReleaseComparison;
import org.openmetadata.service.ontology.OntologyReleaseHistory;
import org.openmetadata.service.ontology.OntologyReleaseQuery;
import org.openmetadata.service.ontology.OntologyReleaseReviewReader;
import org.openmetadata.service.ontology.OntologyStructureValidator;
import org.openmetadata.service.ontology.OntologyWorkingSnapshot;
import org.openmetadata.service.rdf.NativeOntologyRdfImporter;
import org.openmetadata.service.rdf.OntologyExportFormat;
import org.openmetadata.service.rdf.OntologyReleaseExporter;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.rdf.RdfUpdater;
import org.openmetadata.service.rdf.SparqlQueryExecutionGuard;
import org.openmetadata.service.rdf.federation.SparqlFederationGuard;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;

@Path("/v1/ontologies")
@Tag(
    name = "Ontologies",
    description = "Independent ontology definitions governed through approval workflows.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "ontologies", order = 3)
public class OntologyResource extends EntityResource<Ontology, OntologyRepository> {
  public static final String COLLECTION_PATH = "/v1/ontologies/";
  private static final String MAPPING_SOURCE = "mappingSource";
  private static final String VIEW_BASIC_FIELDS = "publicationStatus," + MAPPING_SOURCE;
  private final OntologyMapper mapper = new OntologyMapper();
  private final OntologyReleaseCapture releaseCapture;
  private final OntologyReleaseActivation releaseActivation;
  private final OntologyReleaseHistory releaseHistory;
  private final OntologyPackCatalog packCatalog;
  private final OntologyPackContentLoader packContentLoader;
  private final OntologyPackInstallJobManager installJobs;
  private final OntologyConceptBindingStore bindingStore =
      new OntologyConceptBindingStore(
          Entity.getCollectionDAO(), OntologyConceptBindingStore.registeredAssetTables());
  private final NativeOntologyDataGraphService dataGraph =
      new NativeOntologyDataGraphService(
          Entity.getCollectionDAO(),
          bindingStore,
          (OntologyConceptRepository) Entity.getEntityRepository(Entity.ONTOLOGY_CONCEPT),
          authorizer,
          Entity::getEntityReferencesByIds,
          Entity::getEntityRepository);
  private final NativeOntologyDataGraphPager dataGraphPages =
      new NativeOntologyDataGraphPager(
          dataGraph,
          Entity.getCollectionDAO(),
          bindingStore,
          new OntologyConceptBindingService(bindingStore, authorizer, Entity::getEntityRepository),
          NativeOntologyTopologyCursorCodec.forServerKeys(Fernet.getInstance().getCachedKeys()));
  private final OntologyMappingHealthService mappingHealth =
      new OntologyMappingHealthService(bindingStore, authorizer, Entity::getEntityRepository);
  private final OntologyDeclinedDefinitionEndpoint declinedDefinitions =
      new OntologyDeclinedDefinitionEndpoint(authorizer);

  public OntologyResource(final Authorizer authorizer, final Limits limits) {
    super(Entity.ONTOLOGY, authorizer, limits);
    addViewOperation(VIEW_BASIC_FIELDS, MetadataOperation.VIEW_BASIC);
    packCatalog = new OntologyPackCatalog(getClass().getClassLoader());
    packContentLoader = new OntologyPackContentLoader(getClass().getClassLoader());
    installJobs = new OntologyPackInstallJobManager(Entity.getJobDAO(), Clock.systemUTC());
    releaseHistory = new OntologyReleaseHistory(repository.getDaoCollection().ontologyReleaseDAO());
    releaseActivation =
        new OntologyReleaseActivation(
            repository,
            (OntologyReleaseRepository) Entity.getEntityRepository(Entity.ONTOLOGY_RELEASE),
            Clock.systemUTC(),
            id -> RdfUpdater.enqueueOntologyGraph(repository.getDaoCollection(), id));
    releaseCapture =
        new OntologyReleaseCapture(
            (OntologyReleaseRepository) Entity.getEntityRepository(Entity.ONTOLOGY_RELEASE),
            repository,
            Map.of(
                MemberKind.CONCEPT,
                (OntologyConceptRepository) Entity.getEntityRepository(Entity.ONTOLOGY_CONCEPT),
                MemberKind.PROPERTY,
                (OntologyPropertyRepository) Entity.getEntityRepository(Entity.ONTOLOGY_PROPERTY),
                MemberKind.AXIOM,
                (OntologyAxiomRepository) Entity.getEntityRepository(Entity.ONTOLOGY_AXIOM),
                MemberKind.SHAPE,
                (OntologyShapeRepository) Entity.getEntityRepository(Entity.ONTOLOGY_SHAPE)),
            Clock.systemUTC());
  }

  public static class OntologyList extends ResultList<Ontology> {}

  @POST
  @Path("/{id}/sparql")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces({
    "application/sparql-results+json",
    "application/sparql-results+xml",
    "text/csv",
    "text/tab-separated-values",
    "text/turtle",
    "application/rdf+xml",
    "application/n-triples",
    "application/ld+json"
  })
  @Operation(
      operationId = "queryActiveOntologyRelease",
      summary = "Query the active ontology release",
      description =
          "Runs read-only SPARQL over the active release's verified SQL projection. Requires view access to every captured member and cannot access other graphs or external services. Working edits are excluded unless scope=draft, which queries the working draft and requires EditAll on the ontology. A release too large to evaluate in memory is answered from its served knowledge-graph copy, without statement sources or inference.")
  public Response query(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext context,
      @PathParam("id") final UUID id,
      @QueryParam("scope")
          @DefaultValue("release")
          @Pattern(
              regexp = "release|draft",
              message = "Invalid scope. Allowed values: release, draft.")
          final String scope,
      @Valid final SparqlQuery request) {
    getInternal(uriInfo, context, id, "", Include.NON_DELETED, null);
    final Consumer<List<? extends OntologyDefinition>> authorize =
        definition -> OntologyResourceAccess.requireView(authorizer, context, definition);
    final boolean draft = "draft".equals(scope);
    if (draft) {
      OntologyResourceAccess.requireDraftRead(authorizer, context, getResourceContextById(id));
    }
    final var release =
        new OntologyReleaseQuery(
            repository,
            (OntologyReleaseRepository) Entity.getEntityRepository(Entity.ONTOLOGY_RELEASE),
            RdfRepository::getInstanceOrNull);
    try {
      final var result =
          SparqlQueryExecutionGuard.shared()
              .execute(
                  user(context),
                  () ->
                      draft
                          ? new OntologyDraftQuery(releaseCapture.snapshot()::readUnlocked)
                              .query(id, request, authorize)
                          : release.query(id, request, authorize));
      return Response.ok(result.body(), result.mediaType()).build();
    } catch (SparqlFederationGuard.FederationDisallowedException exception) {
      throw new ForbiddenException(exception.getMessage(), exception);
    } catch (SparqlQueryExecutionGuard.QueryCapacityException exception) {
      throw new ClientErrorException(
          exception.getMessage(),
          Response.status(Response.Status.TOO_MANY_REQUESTS)
              .header(HttpHeaders.RETRY_AFTER, 1)
              .build());
    } catch (SparqlQueryExecutionGuard.QueryTimeoutException exception) {
      throw new ServiceUnavailableException(
          Response.status(Response.Status.SERVICE_UNAVAILABLE)
              .entity(exception.getMessage())
              .build(),
          exception);
    }
  }

  @PUT
  @Path("/{id}/activation")
  @Operation(
      operationId = "activateOntologyRelease",
      summary = "Activate an approved ontology release or roll back to an older release")
  public OntologyState activateRelease(
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid final ActivateOntologyRelease request) {
    if (request == null) {
      throw new BadRequestException("Activation request body is required");
    }
    final String caller = user(securityContext);
    final var resourceContext = getResourceContextById(id);
    authorizer.authorize(
        securityContext,
        new OperationContext(Entity.ONTOLOGY, MetadataOperation.VIEW_BASIC),
        resourceContext);
    final Runnable requireEditAll =
        () ->
            authorizer.authorize(
                securityContext,
                new OperationContext(Entity.ONTOLOGY, MetadataOperation.EDIT_ALL),
                resourceContext);
    if (!releaseActivation.isDecidingReviewer(id, request.getReleaseId(), caller)) {
      requireEditAll.run();
    }
    final OntologyState state =
        releaseActivation.activate(
            id,
            request,
            new OntologyReleaseActivation.Access(
                caller,
                definition ->
                    OntologyResourceAccess.requireView(authorizer, securityContext, definition),
                requireEditAll));
    OntologyCheckReconcileQueue.instance().afterActivation(id, caller);
    return state;
  }

  @POST
  @Path("/{id}/declinedDefinitions")
  @Operation(
      operationId = "declineOntologyDefinitions",
      summary = "Decline the definitions of operations of a change set")
  public OntologyDeclinedDefinitionPage declineDefinitions(
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid final DeclineOntologyDefinitions request) {
    return declinedDefinitions.decline(securityContext, id, request);
  }

  @GET
  @Path("/{id}/declinedDefinitions")
  @Operation(
      operationId = "listOntologyDeclinedDefinitions",
      summary = "List the definitions declined for an ontology")
  public OntologyDeclinedDefinitionPage listDeclinedDefinitions(
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @QueryParam("limit") @DefaultValue("50") @Min(1) @Max(1000) final int limit,
      @QueryParam("after") final String after) {
    return declinedDefinitions.list(securityContext, id, limit, after);
  }

  @POST
  @Path("/{id}/declinedDefinitions/match")
  @Operation(
      operationId = "matchOntologyDeclinedDefinitions",
      summary = "Match candidate operations against the declined definitions")
  public OntologyDeclinedDefinitionMatches matchDeclinedDefinitions(
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid final MatchOntologyDeclinedDefinitions request) {
    return declinedDefinitions.match(securityContext, id, request);
  }

  @GET
  @Path("/{id}/state")
  @Operation(
      operationId = "getOntologyState",
      summary = "Get ontology working and activation revisions")
  public OntologyState getState(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id) {
    getInternal(uriInfo, securityContext, id, "", Include.NON_DELETED, null);
    return repository.getState(id);
  }

  @GET
  @Path("/{id}/working/diff")
  @Operation(
      operationId = "getOntologyWorkingDiff",
      summary = "Preview working ontology changes against the active release")
  public OntologyWorkingDiff workingDiff(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @QueryParam("limit") @DefaultValue("25") @Min(1) @Max(1000) final int limit,
      @QueryParam("after") final String after,
      @QueryParam("groupBy")
          @Pattern(regexp = "concept", message = "Invalid groupBy. Allowed value: concept.")
          final String groupBy) {
    getInternal(uriInfo, securityContext, id, "", Include.NON_DELETED, null);
    OntologyResourceAccess.requireDraftRead(
        authorizer, securityContext, getResourceContextById(id));
    final var comparison =
        new OntologyReleaseComparison(
            (OntologyReleaseRepository) Entity.getEntityRepository(Entity.ONTOLOGY_RELEASE));
    final Consumer<List<? extends OntologyDefinition>> authorize =
        definitions -> OntologyResourceAccess.requireView(authorizer, securityContext, definitions);
    return releaseCapture
        .snapshot()
        .readUnlocked(
            id,
            authorize,
            working ->
                groupBy == null
                    ? comparison.compareWorking(working, limit, after, authorize)
                    : comparison.compareWorkingByConcept(working, limit, after, authorize));
  }

  @GET
  @Path("/{id}/working/validation")
  @Operation(
      operationId = "validateOntologyWorkingDraft",
      summary = "Validate every definition in the working draft")
  public OntologyProfileReport validateWorking(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id) {
    getInternal(uriInfo, securityContext, id, "", Include.NON_DELETED, null);
    OntologyResourceAccess.requireDraftRead(
        authorizer, securityContext, getResourceContextById(id));
    final Consumer<List<? extends OntologyDefinition>> authorize =
        definitions -> OntologyResourceAccess.requireView(authorizer, securityContext, definitions);
    return releaseCapture
        .snapshot()
        .readUnlocked(
            id,
            authorize,
            working ->
                OntologyStructureValidator.validateDraft(
                    working.entries().stream()
                        .map(OntologyWorkingSnapshot.Entry::definition)
                        .toList()));
  }

  @POST
  @Path("/{id}/library/{packId}/preview")
  @Operation(
      operationId = "previewNativeOntologyPack",
      summary = "Preview verified library modules as native ontology draft operations")
  public CreateOntologyChangeSet previewLibraryPack(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @PathParam("packId") final String packId,
      @NotNull @Valid final PreviewNativeOntologyPack request) {
    return reviewLibraryPack(uriInfo, securityContext, id, packId, request).getChangeSet();
  }

  @POST
  @Path("/{id}/library/{packId}/summary")
  @Operation(
      operationId = "summarizeNativeOntologyPack",
      summary = "Review verified library modules without returning draft operations",
      description =
          "Returns counts, at most 5,000 definition statuses, and any disjointness clash the install would create against the current working draft. Nothing is persisted.")
  public NativeOntologyImportSummary summarizeLibraryPack(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @PathParam("packId") final String packId,
      @NotNull @Valid final PreviewNativeOntologyPack request) {
    return reviewLibraryPack(uriInfo, securityContext, id, packId, request).getSummary();
  }

  @POST
  @Path("/{id}/library/{packId}/review")
  @Operation(
      operationId = "reviewNativeOntologyPack",
      summary = "Review verified library modules item by item before they install",
      description =
          "The same dry run as the pack preview, with the status of every definition the modules state and any disjointness clash the install would create. Nothing is persisted.")
  public NativeOntologyImportPreview reviewLibraryPack(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @PathParam("packId") final String packId,
      @NotNull @Valid final PreviewNativeOntologyPack request) {
    getInternal(uriInfo, securityContext, id, "", Include.NON_DELETED, null);
    final var selected = packContentLoader.select(packCatalog, packId, request.getModuleIds());
    final NativeOntologyRdfImporter importer =
        new NativeOntologyRdfImporter(OntologyPackInstallations.namePrefix(packId));
    final NativeOntologyRdfImporter.Source source = bundledSource(selected);
    final NativeOntologyImportPreview preview =
        releaseCapture
            .snapshot()
            .readUnlocked(
                id,
                definitions ->
                    OntologyResourceAccess.requireView(authorizer, securityContext, definitions),
                working -> importer.previewUnbounded(source, working));
    preview
        .getChangeSet()
        .withSourcePack(
            OntologyPackInstallations.sourcePack(selected.manifest(), selected.modules()));
    return preview;
  }

  private NativeOntologyRdfImporter.Source bundledSource(
      final OntologyPackContentLoader.Selection selected) {
    return new NativeOntologyRdfImporter.Source(
        NativeOntologyImportFormat.fromValue(selected.format()),
        OntologyPackModels.bundled().document(selected));
  }

  @POST
  @Path("/{id}/library/{packId}/install")
  @Operation(
      operationId = "installNativeOntologyPack",
      summary = "Install verified library modules into a native ontology as a background job",
      description =
          "Queues one job that applies the modules in dependency-ordered slices of at most 1,000 definitions. Poll the job for progress; installing again after a failure or cancellation resumes from what already landed.")
  public Response installLibraryPack(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @PathParam("packId") final String packId,
      @NotNull @Valid final InstallNativeOntologyPack request) {
    final Ontology ontology =
        getInternal(uriInfo, securityContext, id, "", Include.NON_DELETED, null);
    OntologyResourceAccess.requireLibraryInstall(authorizer, securityContext, ontology);
    final OntologyPackInstallJob job =
        installJobs.start(packCatalog, id, packId, request.getModuleIds(), user(securityContext));
    return Response.accepted(job).build();
  }

  @GET
  @Path("/{id}/library/jobs/{jobId}")
  @Operation(
      operationId = "getNativeOntologyPackInstallJob",
      summary = "Get a library install job of this ontology")
  public OntologyPackInstallJob getLibraryInstallJob(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @PathParam("jobId") final long jobId) {
    getInternal(uriInfo, securityContext, id, "", Include.NON_DELETED, null);
    return requireJobOf(id, jobId);
  }

  @PUT
  @Path("/{id}/library/jobs/{jobId}/cancel")
  @Operation(
      operationId = "cancelNativeOntologyPackInstallJob",
      summary = "Cancel a library install job after its current slice")
  public OntologyPackInstallJob cancelLibraryInstallJob(
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @PathParam("jobId") final long jobId) {
    authorizer.authorize(
        securityContext,
        new OperationContext(Entity.ONTOLOGY, MetadataOperation.EDIT_ALL),
        getResourceContextById(id));
    requireJobOf(id, jobId);
    return installJobs.requestCancel(jobId);
  }

  private OntologyPackInstallJob requireJobOf(final UUID ontologyId, final long jobId) {
    final OntologyPackInstallJob job = installJobs.get(jobId);
    if (!ontologyId.equals(job.getOntologyId())) {
      throw new NotFoundException("Library install job '" + jobId + "' was not found");
    }
    return job;
  }

  @POST
  @Path("/{id}/imports/preview")
  @Operation(
      operationId = "previewNativeOntologyImport",
      summary = "Preview a local RDF or native CSV file as native ontology draft operations",
      description =
          "Dry run against this ontology's working revision: the detected format, per-kind counts of what the file would add, update, or repeat, and the change-set request that applies it. Nothing is persisted.")
  public NativeOntologyImportPreview previewImport(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @NotNull @Valid final PreviewNativeOntologyImport request) {
    getInternal(uriInfo, securityContext, id, "", Include.NON_DELETED, null);
    final NativeOntologyRdfImporter importer = new NativeOntologyRdfImporter();
    final NativeOntologyRdfImporter.Source source = importer.read(request);
    return releaseCapture
        .snapshot()
        .readUnlocked(
            id,
            definitions ->
                OntologyResourceAccess.requireView(authorizer, securityContext, definitions),
            working -> importer.preview(source, working));
  }

  @POST
  @Path("/imports/preview")
  @Operation(
      operationId = "previewNativeOntologyImportWithoutTarget",
      summary = "Count what a local RDF or native CSV file would import into a new ontology",
      description =
          "Parses the file against an empty target and returns the detected format, the source ontology's label, and per-kind counts. Nothing is persisted and no ontology is created.")
  public NativeOntologyImportSummary previewImportWithoutTarget(
      @Context final SecurityContext securityContext,
      @NotNull @Valid final PreviewNativeOntologyImport request) {
    authorizer.authorize(
        securityContext,
        new OperationContext(Entity.ONTOLOGY, MetadataOperation.CREATE),
        getResourceContext());
    final NativeOntologyRdfImporter importer = new NativeOntologyRdfImporter();
    return importer.summarize(importer.read(request));
  }

  @POST
  @Path("/imports/detect")
  @Operation(
      operationId = "detectNativeOntologyImportFormat",
      summary = "Name the format of a local ontology file",
      description =
          "Reads at most the first 65536 characters of the file and returns the format the preview would parse it with, from the content first and the file name second. Nothing is persisted.")
  public NativeOntologyImportDetection detectImportFormat(
      @Context final SecurityContext securityContext,
      @NotNull @Valid final PreviewNativeOntologyImport request) {
    return new NativeOntologyImportDetection()
        .withDetectedFormat(OntologyFormatDetector.resolve(request).orElse(null));
  }

  @GET
  @Path("/{id}/references")
  @Operation(
      operationId = "listOntologyReferences",
      summary = "Find working definitions that reference an exact IRI in this ontology")
  public ResultList<OntologyReference> listReferences(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @QueryParam("iri") final URI iri,
      @QueryParam("limit") @DefaultValue("50") @Min(1) @Max(1000) final int limit,
      @QueryParam("after") final String after) {
    getInternal(uriInfo, securityContext, id, "", Include.NON_DELETED, null);
    OntologyResourceAccess.requireDraftRead(
        authorizer, securityContext, getResourceContextById(id));
    final ResultList<OntologyReference> references =
        repository.listReferences(id, iri, limit, after);
    for (final OntologyReference reference : references.getData()) {
      final var source = reference.getSource();
      final ResourceContext<?> context =
          new ResourceContext<>(source.getType(), source.getId(), null);
      authorizer.authorize(
          securityContext,
          new OperationContext(source.getType(), MetadataOperation.VIEW_ALL),
          context);
      reference.setSource(context.getEntity().getEntityReference());
    }
    return references;
  }

  @GET
  @Path("/{id}/dataGraph")
  @Operation(
      operationId = "getNativeOntologyDataGraph",
      summary =
          "Get one page of bound concepts ranked by binding count, each with the assets the caller may view")
  public NativeOntologyDataGraph getDataGraph(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid @BeanParam final DataGraphQuery query) {
    getInternal(uriInfo, securityContext, id, "", Include.NON_DELETED, null);
    return dataGraph.graph(new Access(uriInfo, securityContext), id, query.toQuery());
  }

  /** The data graph page shape; JAX-RS fills the fields, so they cannot be final. */
  public static final class DataGraphQuery {
    @QueryParam("limit")
    @DefaultValue("12")
    @Min(1)
    @Max(12)
    private int limit;

    @QueryParam("offset")
    @DefaultValue("0")
    @Min(0)
    private int offset;

    @QueryParam("assetsPerConcept")
    @DefaultValue("4")
    @Min(1)
    @Max(4)
    private int assetsPerConcept;

    @QueryParam("edgeLimit")
    @DefaultValue("100")
    @Min(1)
    @Max(500)
    private int edgeLimit;

    @QueryParam("lineageEdgeLimit")
    @DefaultValue("100")
    @Min(1)
    @Max(500)
    private int lineageEdgeLimit;

    Query toQuery() {
      return new Query(limit, offset, assetsPerConcept, edgeLimit, lineageEdgeLimit);
    }
  }

  @POST
  @Path("/{id}/dataGraph/pages")
  @Operation(
      operationId = "getNativeOntologyDataGraphPage",
      summary = "Read a graph page with bounded topology over loaded concept prefixes")
  public NativeOntologyDataGraphPage getDataGraphPage(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid final NativeOntologyDataGraphPageRequest request) {
    getInternal(uriInfo, securityContext, id, "", Include.NON_DELETED, null);
    return dataGraphPages.page(new Access(uriInfo, securityContext), id, request);
  }

  @GET
  @Path("/{id}/mappingHealth")
  @Operation(
      operationId = "getOntologyMappingHealth",
      summary =
          "List what the table bindings of an ontology's classes still need before their rows can be read as records, from catalog metadata alone")
  public OntologyMappingHealth getMappingHealth(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @QueryParam("limit")
          @DefaultValue("50")
          @Min(1)
          @Max(OntologyMappingHealthService.MAX_PAGE_SIZE)
          final int limit,
      @QueryParam("after") final String after) {
    final Ontology ontology =
        getInternal(uriInfo, securityContext, id, MAPPING_SOURCE, Include.NON_DELETED, null);
    return mappingHealth.page(new Access(uriInfo, securityContext), ontology, after, limit);
  }

  @GET
  @Path("/reviews")
  @Operation(
      operationId = "listOntologyReleaseReviews",
      summary = "List the open release reviews the calling user is part of",
      description =
          "view=assigned lists open reviews with an assignee entry for the caller or one of their teams, view=created lists the open reviews the caller requested, and view=pending lists the assigned reviews the caller can still vote on. ontologyId narrows any view to one ontology. A decided review is read through its release.")
  public ResultList<OntologyReleaseReview> listReviews(
      @Context final SecurityContext securityContext,
      @QueryParam("view") @DefaultValue("assigned") final String view,
      @QueryParam("ontologyId") final UUID ontologyId,
      @QueryParam("limit") @DefaultValue("25") @Min(1) @Max(100) final int limit,
      @QueryParam("after") final String after) {
    final var releases =
        (OntologyReleaseRepository) Entity.getEntityRepository(Entity.ONTOLOGY_RELEASE);
    return releases.listReviews(
        OntologyReleaseReviewReader.View.parse(view),
        user(securityContext),
        ontologyId,
        limit,
        after,
        release -> canViewRelease(securityContext, release));
  }

  private boolean canViewRelease(
      final SecurityContext securityContext, final OntologyRelease release) {
    try {
      authorizer.authorize(
          securityContext,
          new OperationContext(Entity.ONTOLOGY_RELEASE, MetadataOperation.VIEW_ALL),
          new ResourceContext<>(Entity.ONTOLOGY_RELEASE, release.getId(), null));
      return true;
    } catch (AuthorizationException denied) {
      return false;
    }
  }

  @GET
  @Path("/{id}/export")
  @Produces({
    "text/turtle",
    "application/rdf+xml",
    "application/n-triples",
    "application/ld+json",
    "text/csv",
    MediaType.APPLICATION_JSON
  })
  @Operation(
      operationId = "exportOntologyDraft",
      summary = "Export the unpublished working content of an ontology",
      description =
          "Writes what the ontology holds now, including changes no release has captured, in the same formats as a release export. Nothing is captured or stored, so the release history does not change. Bound asset links and the SHACL gate apply to releases only.")
  public Response exportDraft(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @QueryParam("format") final String format,
      @QueryParam("includeInverses") @DefaultValue("true") final boolean includeInverses) {
    getInternal(uriInfo, securityContext, id, "", Include.NON_DELETED, null);
    OntologyResourceAccess.requireDraftRead(
        authorizer, securityContext, getResourceContextById(id));
    final OntologyExportFormat target = OntologyExportFormat.parse(format);
    final OntologyReleaseExportOptions options =
        new OntologyReleaseExportOptions().withIncludeInverses(includeInverses);
    final String content =
        releaseCapture
            .snapshot()
            .readUnlocked(
                id,
                definitions ->
                    OntologyResourceAccess.requireView(authorizer, securityContext, definitions),
                working -> {
                  final var draft = releaseCapture.draftContent(working);
                  return OntologyReleaseExporter.exportDraft(
                      draft.release(), draft.members(), target, options);
                });
    return Response.ok(content, target.mediaType())
        .header(
            "Content-Disposition",
            "attachment; filename=\"ontology-draft-%s.%s\"".formatted(id, target.extension()))
        .build();
  }

  @GET
  @Path("/{id}/releases")
  @Operation(
      operationId = "listOntologyReleaseHistory",
      summary = "List this ontology's sealed releases, newest first")
  public ResultList<OntologyRelease> listReleaseHistory(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @QueryParam("limit") @DefaultValue("50") @Min(1) @Max(100) final int limit,
      @QueryParam("after") final String after) {
    getInternal(uriInfo, securityContext, id, "", Include.NON_DELETED, null);
    final ResultList<OntologyRelease> page = releaseHistory.list(id, limit, after);
    OntologyResourceAccess.requireView(authorizer, securityContext, page.getData());
    return page;
  }

  @POST
  @Path("/{id}/releases")
  @Operation(
      operationId = "captureOntologyRelease",
      summary = "Capture immutable ontology release content")
  public Response captureRelease(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid final CaptureOntologyRelease request) {
    authorizer.authorize(
        securityContext,
        new OperationContext(Entity.ONTOLOGY, MetadataOperation.EDIT_ALL),
        getResourceContextById(id));
    final OntologyRelease release =
        releaseCapture.capture(
            id,
            request,
            new OntologyReleaseCapture.Access(
                user(securityContext),
                definition ->
                    OntologyResourceAccess.requireView(authorizer, securityContext, definition)));
    final URI location =
        uriInfo
            .getBaseUriBuilder()
            .path("v1/ontologyReleases")
            .path(release.getId().toString())
            .build();
    release.setHref(location);
    return Response.created(location).entity(release).build();
  }

  @GET
  @Operation(operationId = "listOntologies", summary = "List ontology definitions")
  public ResultList<Ontology> list(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @QueryParam("fields") final String fields,
      @QueryParam("limit") @DefaultValue("50") @Min(0) @Max(1000000) final int limit,
      @QueryParam("before") final String before,
      @QueryParam("after") final String after,
      @QueryParam("include") @DefaultValue("non-deleted") final Include include) {
    final ListFilter filter = new ListFilter(include);
    final var page = listInternal(uriInfo, securityContext, fields, filter, limit, before, after);
    final Access access = new Access(uriInfo, securityContext);
    page.getData().forEach(ontology -> mappingHealth.withViewableMappingSource(access, ontology));
    return page;
  }

  @GET
  @Path("/{id}")
  @Operation(operationId = "getOntologyById", summary = "Get an ontology")
  public Ontology get(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @QueryParam("fields") final String fields,
      @QueryParam("include") @DefaultValue("non-deleted") final Include include) {
    final Ontology ontology = getInternal(uriInfo, securityContext, id, fields, include, null);
    return mappingHealth.withViewableMappingSource(new Access(uriInfo, securityContext), ontology);
  }

  @GET
  @Path("/name/{fqn}")
  @Operation(operationId = "getOntologyByName", summary = "Get an ontology by name")
  public Ontology getByName(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("fqn") final String fqn,
      @QueryParam("fields") final String fields,
      @QueryParam("include") @DefaultValue("non-deleted") final Include include) {
    final Ontology ontology =
        getByNameInternal(uriInfo, securityContext, fqn, fields, include, null);
    return mappingHealth.withViewableMappingSource(new Access(uriInfo, securityContext), ontology);
  }

  @POST
  @Operation(operationId = "createOntology", summary = "Create an ontology")
  public Response create(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @Valid final CreateOntology request) {
    final Ontology entity = mapper.createToEntity(request, user(securityContext));
    return OntologyResourceAccess.createOrRecreate(
        repository,
        entity,
        () -> create(uriInfo, securityContext, entity),
        () -> createOrUpdate(uriInfo, securityContext, entity));
  }

  @PUT
  @Operation(operationId = "createOrUpdateOntology", summary = "Create or update an ontology")
  public Response createOrUpdate(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @Valid final CreateOntology request) {
    final Ontology entity = mapper.createToEntity(request, user(securityContext));
    return createOrUpdate(uriInfo, securityContext, entity);
  }

  @PATCH
  @Path("/{id}")
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  @Operation(operationId = "patchOntology", summary = "Patch an ontology")
  public Response patch(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      final JsonPatch patch) {
    OntologyResourceAccess.requireEditForContentPatch(
        authorizer, securityContext, Entity.ONTOLOGY, id, patch);
    return patchInternal(uriInfo, securityContext, id, patch);
  }

  @GET
  @Path("/{id}/versions")
  @Operation(operationId = "listOntologyVersions", summary = "List ontology versions")
  public EntityHistory listVersions(
      @Context final SecurityContext securityContext, @PathParam("id") final UUID id) {
    return listVersionsInternal(securityContext, id);
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(operationId = "getOntologyVersion", summary = "Get an ontology version")
  public Ontology getVersion(
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @PathParam("version") final String version) {
    return getVersionInternal(securityContext, id, version);
  }

  @DELETE
  @Path("/{id}")
  @Operation(operationId = "deleteOntology", summary = "Delete an ontology")
  public Response delete(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @QueryParam("recursive") @DefaultValue("false") final boolean recursive,
      @QueryParam("hardDelete") @DefaultValue("false") final boolean hardDelete) {
    return super.delete(uriInfo, securityContext, id, recursive, hardDelete);
  }

  @DELETE
  @Path("/name/{fqn}")
  @Operation(
      operationId = "deleteOntologyByName",
      summary = "Delete an ontology definition by name")
  public Response deleteByName(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("fqn") final String fqn,
      @QueryParam("recursive") @DefaultValue("false") final boolean recursive,
      @QueryParam("hardDelete") @DefaultValue("false") final boolean hardDelete) {
    return super.deleteByName(uriInfo, securityContext, fqn, recursive, hardDelete);
  }

  @PUT
  @Path("/restore")
  @Operation(operationId = "restoreOntology", summary = "Restore an ontology")
  public Response restore(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @Valid final RestoreEntity restore) {
    return OntologyResourceAccess.restoreOrKeepLive(
        authorizer,
        securityContext,
        repository,
        restore.getId(),
        () -> restoreEntity(uriInfo, securityContext, restore.getId()));
  }

  private static String user(final SecurityContext securityContext) {
    return securityContext.getUserPrincipal().getName();
  }
}
