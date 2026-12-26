package org.openmetadata.service.resources.drive;

import static org.openmetadata.service.jdbi3.FolderRepository.FOLDER_ENTITY;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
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
import java.util.Map;
import java.util.UUID;
import org.openmetadata.schema.api.data.CreateFolder;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.Folder;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.ContextFileRepository;
import org.openmetadata.service.jdbi3.FolderRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.ContainedEntityView;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.resources.SingleReferenceField;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ViewOperations;
import org.openmetadata.service.util.EntityUtil.Fields;

@Tag(
    name = "Context Center Drive Folders",
    description = "APIs for managing folders in the Context Center Drive.")
@Path("/v1/contextCenter/drive/folders")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "contextCenterDriveFolders")
public class FolderResource extends EntityResource<Folder, FolderRepository> {
  private static final SingleReferenceField<Folder> PARENT =
      new SingleReferenceField<>("parent", Folder::getParent, Folder::setParent);
  private static final ReferenceListField<Folder> CHILDREN =
      new ReferenceListField<>("children", Folder::getChildren, Folder::setChildren);

  /** For callers that read a folder past this resource. */
  public static final ContainedEntityView<Folder> VIEW =
      new ContainedEntityView<>(Folder.class, PARENT, CHILDREN);

  public static final String COLLECTION_PATH = "v1/contextCenter/drive/folders/";
  public static final String FIELDS = "owners,tags,parent,children,domains,followers,childrenCount";
  private static final List<MetadataOperation> VIEW_BASIC_ONLY =
      List.of(MetadataOperation.VIEW_BASIC);
  private final FolderMapper mapper = new FolderMapper();

  public static class FolderContents {
    public Folder folder;
    public List<Folder> folders;
    public List<ContextFile> files;
    public int childrenFolderCount;
    public int childrenFileCount;
    public int itemCount;
  }

  public FolderResource(Authorizer authorizer, Limits limits) {
    super(FOLDER_ENTITY, authorizer, limits);
  }

  public static class FolderList extends ResultList<Folder> {}

  @Override
  protected List<MetadataOperation> getEntitySpecificOperations() {
    addViewOperation("parent,children,childrenCount", MetadataOperation.VIEW_BASIC);
    return List.of();
  }

  @Override
  protected List<ReferenceListField<Folder>> viewFilteredReferenceFields() {
    return List.of(CHILDREN);
  }

  @Override
  protected void retainViewableValues(
      SecurityContext securityContext, Fields fields, List<Folder> entities) {
    clearHiddenReference(securityContext, entities, PARENT);
  }

  @Override
  protected Folder viewableValues(SecurityContext securityContext, Folder entity) {
    return withoutHiddenReference(securityContext, entity, PARENT);
  }

  @Override
  public Folder addHref(UriInfo uriInfo, Folder folder) {
    super.addHref(uriInfo, folder);
    Entity.withHref(uriInfo, folder.getParent());
    Entity.withHref(uriInfo, folder.getChildren());
    return folder;
  }

  @GET
  @Operation(
      operationId = "listDriveFolders",
      summary = "List folders",
      responses = {
        @ApiResponse(
            responseCode = "200",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = FolderList.class)))
      })
  public ResultList<Folder> list(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @QueryParam("fields") String fieldsParam,
      @Parameter(description = "Limit the number of folders returned. (0 to 1000000, default = 10)")
          @DefaultValue("10")
          @QueryParam("limit")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          int limit,
      @QueryParam("before") String before,
      @QueryParam("after") String after,
      @QueryParam("include") @DefaultValue("non-deleted") Include include,
      @Parameter(description = "List only the folders directly inside this folder.")
          @QueryParam("parentId")
          UUID parentId,
      @Parameter(description = "List only the folders that are not inside another folder.")
          @QueryParam("root")
          @DefaultValue("false")
          boolean root) {
    ListFilter filter = folderLevelFilter(include, parentId, root);
    ResultList<Folder> folders =
        super.listInternal(uriInfo, securityContext, fieldsParam, filter, limit, before, after);
    countVisibleFiles(securityContext, folders.getData());
    return folders;
  }

  @GET
  @Path("/{id}")
  @Operation(operationId = "getDriveFolder", summary = "Get a folder by ID")
  public Folder get(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @QueryParam("fields") String fieldsParam,
      @QueryParam("include") @DefaultValue("non-deleted") Include include) {
    Folder folder = getInternal(uriInfo, securityContext, id, fieldsParam, include);
    countVisibleFiles(securityContext, List.of(folder));
    return folder;
  }

  @GET
  @Path("/name/{fqn}")
  @Operation(operationId = "getDriveFolderByFqn", summary = "Get a folder by FQN")
  public Folder getByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("fqn") String fqn,
      @QueryParam("fields") String fieldsParam,
      @QueryParam("include") @DefaultValue("non-deleted") Include include) {
    Folder folder = getByNameInternal(uriInfo, securityContext, fqn, fieldsParam, include);
    countVisibleFiles(securityContext, List.of(folder));
    return folder;
  }

  private static ListFilter folderLevelFilter(Include include, UUID parentId, boolean root) {
    if (parentId != null && root) {
      throw new IllegalArgumentException(
          "Pass either 'parentId' or 'root' to list one level of folders, not both.");
    }
    ListFilter filter = new ListFilter(include);
    if (parentId != null) {
      filter.addQueryParam(ListFilter.PARENT_FOLDER_ID, parentId.toString());
    } else if (root) {
      filter.addQueryParam(ListFilter.ROOT_FOLDERS_ONLY, Boolean.TRUE.toString());
    }
    return filter;
  }

  /**
   * A folder's {@code childrenCount} counts only the files the caller may see, as its file listing
   * does (ADR:2026-11-03-context-center-listings-show-and-count-only-what-the-caller-may-read).
   */
  private void countVisibleFiles(SecurityContext securityContext, List<Folder> folders) {
    List<Folder> counted =
        folders.stream().filter(folder -> folder.getChildrenCount() != null).toList();
    if (counted.isEmpty() || ContextFileVisibility.seesEveryFile(securityContext)) {
      return;
    }
    Map<UUID, Integer> counts =
        fileRepository()
            .countVisibleByFolder(
                counted.stream().map(Folder::getId).toList(),
                securityContext,
                viewPermissionFilter,
                VIEW_BASIC_ONLY);
    counted.forEach(folder -> folder.setChildrenCount(counts.getOrDefault(folder.getId(), 0)));
  }

  /** The subfolders the caller may read, as the folder listing returns them. */
  private List<Folder> readableFolders(SecurityContext securityContext, List<Folder> folders) {
    Fields fields = getFields(FIELDS);
    return rowsMayDiffer(securityContext, fields)
        ? rowAuthorization(fields).readable().apply(securityContext, folders)
        : folders;
  }

  /** The files the caller may read, as the file listing returns them. */
  private List<ContextFile> visibleFiles(SecurityContext securityContext, List<ContextFile> files) {
    ContextFileRepository fileRepository = fileRepository();
    List<MetadataOperation> operations =
        ViewOperations.forFields(
            ContextFileRepository.CONTEXT_FILE_ENTITY,
            fileRepository.getFields(ContextFileResource.FOLDER_CONTENT_FIELDS));
    return fileRepository.retainVisible(files, securityContext, viewPermissionFilter, operations);
  }

  private static ContextFileRepository fileRepository() {
    return (ContextFileRepository)
        Entity.getEntityRepository(ContextFileRepository.CONTEXT_FILE_ENTITY);
  }

  @GET
  @Path("/{id}/contents")
  @Operation(
      operationId = "getDriveFolderContents",
      summary = "Get the direct contents of a folder")
  public FolderContents getContents(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @QueryParam("include") @DefaultValue("non-deleted") Include include) {
    Folder folder = getInternal(uriInfo, securityContext, id, "parent,children", include);
    List<Folder> folders =
        readableFolders(securityContext, repository.getChildFolderEntities(folder));
    retainViewableReferences(securityContext, getFields("children"), folders);
    countVisibleFiles(securityContext, folders);
    List<ContextFile> files =
        visibleFiles(securityContext, repository.getChildFileEntities(folder));

    FolderContents response = new FolderContents();
    response.folder = folder;
    response.folders = folders;
    response.files = files;
    response.childrenFolderCount = folders.size();
    response.childrenFileCount = files.size();
    response.itemCount = folders.size() + files.size();
    return response;
  }

  @POST
  @Operation(operationId = "createDriveFolder", summary = "Create a folder")
  public Response create(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateFolder create) {
    Folder folder = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    return create(uriInfo, securityContext, folder);
  }

  @PUT
  @Operation(operationId = "createOrUpdateDriveFolder", summary = "Create or update a folder")
  public Response createOrUpdate(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateFolder create) {
    Folder folder = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    return createOrUpdate(uriInfo, securityContext, folder);
  }

  @PATCH
  @Path("/{id}")
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  @Operation(operationId = "patchDriveFolder", summary = "Update a folder via JSON Patch")
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @Valid jakarta.json.JsonPatch patch) {
    return patchInternal(uriInfo, securityContext, id, patch);
  }

  @DELETE
  @Path("/{id}")
  @Operation(
      operationId = "deleteDriveFolder",
      summary = "Delete a folder",
      description = "Delete a folder and all contained folders and files.")
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @Parameter(description = "Permanently delete the folder asynchronously.")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete) {
    if (hardDelete) {
      Folder folder = getInternal(uriInfo, securityContext, id, "", Include.ALL);
      if (!Boolean.TRUE.equals(folder.getDeleted())) {
        super.delete(uriInfo, securityContext, id, true, false);
      }
      return deleteByIdAsync(uriInfo, securityContext, id, true, true);
    }
    return super.delete(uriInfo, securityContext, id, true, false);
  }

  @PUT
  @Path("/restore")
  @Operation(
      operationId = "restoreDriveFolder",
      summary = "Restore a soft deleted drive folder",
      description = "Restore a folder from the trash.")
  public Response restore(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid RestoreEntity restore) {
    return restoreEntity(uriInfo, securityContext, restore.getId());
  }
}
