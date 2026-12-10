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
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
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
import java.util.List;
import java.util.UUID;
import org.openmetadata.schema.api.data.CreateOntologyShape;
import org.openmetadata.schema.api.data.ImportOntologyShapes;
import org.openmetadata.schema.api.data.OntologyShapeImportAction;
import org.openmetadata.schema.api.data.OntologyShapeImportResult;
import org.openmetadata.schema.api.data.OntologyShapeImported;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.OntologyRepository;
import org.openmetadata.service.jdbi3.OntologyShapeRepository;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.ontology.OntologyShapeRules;
import org.openmetadata.service.rdf.OntologyShaclReader;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.util.ValidatorUtil;

@Path("/v1/ontologyShapes")
@Tag(name = "Ontology Shapes", description = "SHACL node shapes authored in an ontology.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "ontologyShapes", order = 3)
public class OntologyShapeResource extends EntityResource<OntologyShape, OntologyShapeRepository> {
  public static final String COLLECTION_PATH = "/v1/ontologyShapes/";
  private final OntologyShapeMapper mapper = new OntologyShapeMapper();

  public OntologyShapeResource(final Authorizer authorizer, final Limits limits) {
    super(Entity.ONTOLOGY_SHAPE, authorizer, limits);
  }

  public static class OntologyShapeList extends ResultList<OntologyShape> {}

  @GET
  @Operation(operationId = "listOntologyShapes", summary = "List ontology shapes")
  public ResultList<OntologyShape> list(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @QueryParam("fields") final String fields,
      @QueryParam("ontologyId") final UUID ontologyId,
      @QueryParam("limit") @DefaultValue("50") @Min(0) @Max(1000000) final int limit,
      @QueryParam("before") final String before,
      @QueryParam("after") final String after,
      @QueryParam("include") @DefaultValue("non-deleted") final Include include) {
    final ListFilter filter = ontologyFilter(include, ontologyId);
    OntologyResourceAccess.requireDraftListRead(authorizer, securityContext, ontologyId);
    final ResultList<OntologyShape> page =
        listInternal(uriInfo, securityContext, fields, filter, limit, before, after);
    OntologyResourceAccess.requireDraftRowsRead(
        authorizer,
        securityContext,
        ontologyId,
        OntologyResourceAccess.ontologyIdsOf(page.getData()));
    return page;
  }

  private static ListFilter ontologyFilter(final Include include, final UUID ontologyId) {
    final ListFilter filter = new ListFilter(include);
    if (ontologyId != null) {
      filter.addQueryParam("ontologyId", ontologyId.toString());
    }
    return filter;
  }

  @GET
  @Path("/{id}")
  @Operation(operationId = "getOntologyShapeById", summary = "Get an ontology shape")
  public OntologyShape get(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @QueryParam("fields") final String fields,
      @QueryParam("include") @DefaultValue("non-deleted") final Include include) {
    return getInternal(uriInfo, securityContext, id, fields, include, null);
  }

  @GET
  @Path("/name/{fqn}")
  @Operation(operationId = "getOntologyShapeByName", summary = "Get an ontology shape by name")
  public OntologyShape getByName(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("fqn") final String fqn,
      @QueryParam("fields") final String fields,
      @QueryParam("include") @DefaultValue("non-deleted") final Include include) {
    return getByNameInternal(uriInfo, securityContext, fqn, fields, include, null);
  }

  @POST
  @Operation(operationId = "createOntologyShape", summary = "Create an ontology shape")
  public Response create(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @Valid final CreateOntologyShape request) {
    final OntologyShape entity = mapper.createToEntity(request, user(securityContext));
    return OntologyResourceAccess.createOrRecreate(
        repository,
        entity,
        () -> create(uriInfo, securityContext, entity),
        () -> createOrUpdate(uriInfo, securityContext, entity));
  }

  @POST
  @Path("/import")
  @Operation(
      operationId = "importOntologyShapes",
      summary = "Import SHACL node shapes into an ontology's working draft",
      description =
          "Reads a Turtle document and creates or updates one shape per sh:NodeShape that has a single sh:targetClass, keyed by name, with the supported constraints of its sh:property nodes. Every other SHACL construct is left out and named in the result; that is a report, not an error. A file holds at most 1,000 shapes, 100,000 statements and 10 MiB, and parses within 30 seconds. A shape whose name or content violates the entity name or shape rules fails the whole request before anything is written, and the writes run in one transaction, so a failing request leaves the draft as it was. With dryRun nothing is written.")
  public OntologyShapeImportResult importShapes(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @Valid final ImportOntologyShapes request) {
    final EntityReference ontology =
        Entity.getEntityReferenceByName(
            Entity.ONTOLOGY, request.getOntology(), Include.NON_DELETED);
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, MetadataOperation.CREATE),
        new CreateResourceContext<>(entityType, new OntologyShape().withOntology(ontology)));
    final OntologyShaclReader.Parsed parsed = OntologyShaclReader.read(request.getContent());
    final List<OntologyShape> shapes =
        parsed.shapes().stream()
            .map(shape -> toEntity(request.getOntology(), shape, user(securityContext)))
            .toList();
    shapes.forEach(OntologyShapeRules::requireValid);
    final boolean dryRun = Boolean.TRUE.equals(request.getDryRun());
    return new OntologyShapeImportResult()
        .withDryRun(dryRun)
        .withShapes(dryRun ? planned(shapes) : write(uriInfo, securityContext, ontology, shapes))
        .withUnsupported(parsed.unsupported());
  }

  /**
   * Every write runs in one transaction under the ontology's lock: a shape that fails leaves the
   * draft as it was. ADR:2026-11-21-ontology-shapes-hold-the-supported-shacl-constraints
   */
  private List<OntologyShapeImported> write(
      final UriInfo uriInfo,
      final SecurityContext securityContext,
      final EntityReference ontology,
      final List<OntologyShape> shapes) {
    final OntologyRepository ontologies =
        (OntologyRepository) Entity.getEntityRepository(Entity.ONTOLOGY);
    return ontologies.writeWorkingDraft(
        ontology.getId(),
        () -> shapes.stream().map(shape -> write(uriInfo, securityContext, shape)).toList());
  }

  private List<OntologyShapeImported> planned(final List<OntologyShape> shapes) {
    return shapes.stream().map(this::planned).toList();
  }

  private OntologyShape toEntity(
      final String ontology, final OntologyShaclReader.ParsedShape shape, final String user) {
    final CreateOntologyShape request =
        new CreateOntologyShape()
            .withName(shape.name())
            .withDisplayName(shape.displayName())
            .withDescription(shape.description())
            .withOntology(ontology)
            .withTargetConcept(shape.targetConcept())
            .withSeverity(shape.severity())
            .withConstraints(shape.constraints());
    final String invalid = ValidatorUtil.validate(request);
    if (invalid != null) {
      throw new BadRequestException(
          "The shape '" + abbreviated(shape.name()) + "' cannot be imported: " + invalid);
    }
    return mapper.createToEntity(request, user);
  }

  private static String abbreviated(final String name) {
    return name.length() > 64 ? name.substring(0, 64) + "..." : name;
  }

  private OntologyShapeImported planned(final OntologyShape shape) {
    repository.setFullyQualifiedName(shape);
    final boolean exists =
        repository.findByNameOrNull(shape.getFullyQualifiedName(), Include.NON_DELETED) != null;
    return imported(
        shape, exists ? OntologyShapeImportAction.UPDATED : OntologyShapeImportAction.CREATED);
  }

  private OntologyShapeImported write(
      final UriInfo uriInfo, final SecurityContext securityContext, final OntologyShape shape) {
    final Response response = createOrUpdate(uriInfo, securityContext, shape);
    return imported(
        shape,
        response.getStatus() == Response.Status.CREATED.getStatusCode()
            ? OntologyShapeImportAction.CREATED
            : OntologyShapeImportAction.UPDATED);
  }

  private static OntologyShapeImported imported(
      final OntologyShape shape, final OntologyShapeImportAction action) {
    return new OntologyShapeImported()
        .withName(shape.getName())
        .withAction(action)
        .withConstraintIds(
            shape.getConstraints().stream().map(OntologyShapeConstraint::getId).toList());
  }

  @PUT
  @Operation(operationId = "createOrUpdateOntologyShape", summary = "Create or update a shape")
  public Response createOrUpdate(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @Valid final CreateOntologyShape request) {
    final OntologyShape entity = mapper.createToEntity(request, user(securityContext));
    return createOrUpdate(uriInfo, securityContext, entity);
  }

  @PATCH
  @Path("/{id}")
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  @Operation(operationId = "patchOntologyShape", summary = "Patch an ontology shape")
  public Response patch(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      final JsonPatch patch) {
    OntologyResourceAccess.requireEditForContentPatch(
        authorizer, securityContext, Entity.ONTOLOGY_SHAPE, id, patch);
    return patchInternal(uriInfo, securityContext, id, patch);
  }

  @GET
  @Path("/{id}/versions")
  @Operation(operationId = "listOntologyShapeVersions", summary = "List shape versions")
  public EntityHistory listVersions(
      @Context final SecurityContext securityContext, @PathParam("id") final UUID id) {
    return listVersionsInternal(securityContext, id);
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(operationId = "getOntologyShapeVersion", summary = "Get a shape version")
  public OntologyShape getVersion(
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @PathParam("version") final String version) {
    return getVersionInternal(securityContext, id, version);
  }

  @DELETE
  @Path("/{id}")
  @Operation(operationId = "deleteOntologyShape", summary = "Delete an ontology shape")
  public Response delete(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @QueryParam("hardDelete") @DefaultValue("false") final boolean hardDelete) {
    return delete(uriInfo, securityContext, id, false, hardDelete);
  }

  @PUT
  @Path("/restore")
  @Operation(operationId = "restoreOntologyShape", summary = "Restore an ontology shape")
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
