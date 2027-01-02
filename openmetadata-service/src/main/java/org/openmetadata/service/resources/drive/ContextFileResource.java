package org.openmetadata.service.resources.drive;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.jdbi3.ContextFileRepository.CONTEXT_FILE_ENTITY;
import static org.openmetadata.service.jdbi3.ContextFileRepository.FIELD_RELATED_ENTITIES;
import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.core.UriInfo;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import lombok.extern.slf4j.Slf4j;
import org.glassfish.jersey.media.multipart.FormDataContentDisposition;
import org.glassfish.jersey.media.multipart.FormDataParam;
import org.openmetadata.schema.api.data.ContextFilePassages;
import org.openmetadata.schema.api.data.CreateContextFile;
import org.openmetadata.schema.api.data.ImportedArticle;
import org.openmetadata.schema.api.data.MoveContextFileRequest;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.attachments.Asset;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.ContextFileContent;
import org.openmetadata.schema.entity.data.ContextFileType;
import org.openmetadata.schema.entity.data.ProcessingStatus;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.api.BulkResponse;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.attachments.AssetService;
import org.openmetadata.service.attachments.AssetServiceFactory;
import org.openmetadata.service.attachments.AzureAssetService;
import org.openmetadata.service.attachments.S3AssetService;
import org.openmetadata.service.authoring.WordDocument;
import org.openmetadata.service.context.center.ContextFilePassageService;
import org.openmetadata.service.context.center.ContextFileProcessingService;
import org.openmetadata.service.context.center.MemoryExtractionState;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.ContextFileRepository;
import org.openmetadata.service.jdbi3.ContextFileRepository.ContextFileListFilter;
import org.openmetadata.service.jdbi3.EntityTimeSeriesDAO.OrderBy;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.ContainedEntityView;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.resources.SingleReferenceField;
import org.openmetadata.service.resources.context.ContextMemoryResource;
import org.openmetadata.service.resources.context.MemoryExtractionAccess;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.listaccess.CallerScope;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.RowDecisionGate;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.RestUtil;

@Tag(
    name = "Context Center Drive Files",
    description = "APIs for managing files in the Context Center Drive.")
@Path("/v1/contextCenter/drive/files")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "contextCenterDriveFiles")
@Slf4j
public class ContextFileResource extends EntityResource<ContextFile, ContextFileRepository> {
  private static final SingleReferenceField<ContextFile> FOLDER =
      new SingleReferenceField<>("folder", ContextFile::getFolder, ContextFile::setFolder);
  private static final ReferenceListField<ContextFile> RELATED_ENTITIES =
      new ReferenceListField<>(
          FIELD_RELATED_ENTITIES, ContextFile::getRelatedEntities, ContextFile::setRelatedEntities);

  /** For callers that read a file past this resource. */
  public static final ContainedEntityView<ContextFile> VIEW =
      new ContainedEntityView<>(ContextFile.class, FOLDER, RELATED_ENTITIES);

  public static final String COLLECTION_PATH = "v1/contextCenter/drive/files/";

  /**
   * What a folder's contents return of each file: all but its linked assets, which that path does
   * not filter by the caller's view rights (ADR:2026-12-07-documents-link-data-assets-through-related-entities).
   */
  public static final String FOLDER_CONTENT_FIELDS =
      "owners,tags,folder,domains,dataProducts,followers,votes";

  public static final String FIELDS = FOLDER_CONTENT_FIELDS + "," + FIELD_RELATED_ENTITIES;

  /**
   * What the Documents list reads of a file, so an Extract response can replace its row; the UI's
   * CONTEXT_FILE_FIELDS changes with it
   * (ADR:2026-11-09-a-documents-owner-or-an-admin-starts-or-retries-its-extraction).
   */
  private static final String EXTRACTION_RESPONSE_FIELDS =
      "owners,tags,domains,dataProducts,"
          + FIELD_RELATED_ENTITIES
          + ",folder,memoryCount,"
          + MemoryExtractionState.NEVER_EXTRACTED;

  private final ContextFileMapper mapper = new ContextFileMapper();
  private final ContextFileProcessingService extractionService;
  private final ContextFilePassageService passageService;
  private long maxFileSize = 5 * 1024 * 1024L;

  public ContextFileResource(Authorizer authorizer, Limits limits) {
    super(CONTEXT_FILE_ENTITY, authorizer, limits);
    this.extractionService = new ContextFileProcessingService(repository);
    this.passageService = new ContextFilePassageService(repository);
  }

  @Override
  public void initialize(OpenMetadataApplicationConfig config) {
    AssetServiceFactory.init(config);
    if (config.getObjectStorage() != null) {
      maxFileSize = config.getObjectStorage().getMaxFileSize();
    }
    extractionService.recoverInterruptedProcessing();
  }

  public static class ContextFileList extends ResultList<ContextFile> {}

  public static class BulkFileIdsRequest {
    public List<UUID> ids;
  }

  public static class BulkDeleteFilesRequest extends BulkFileIdsRequest {
    public Boolean hardDelete;
  }

  public static class BulkMoveFilesRequest extends BulkFileIdsRequest {
    public EntityReference folder;
  }

  public static class BulkDownloadFilesRequest extends BulkFileIdsRequest {
    public String fileName;
  }

  private record ResolvedDownloadEntry(ContextFile file, Asset asset) {}

  private record DownloadEntry(ContextFile file, Asset asset, java.nio.file.Path contentPath) {}

  @Override
  protected List<MetadataOperation> getEntitySpecificOperations() {
    addViewOperation("folder," + FIELD_RELATED_ENTITIES, MetadataOperation.VIEW_BASIC);
    return List.of();
  }

  @Override
  protected List<ReferenceListField<ContextFile>> viewFilteredReferenceFields() {
    return List.of(RELATED_ENTITIES);
  }

  @Override
  protected void retainViewableValues(
      SecurityContext securityContext, Fields fields, List<ContextFile> entities) {
    clearHiddenReference(securityContext, entities, FOLDER);
  }

  @Override
  protected ContextFile viewableValues(SecurityContext securityContext, ContextFile entity) {
    return withoutHiddenReference(securityContext, entity, FOLDER);
  }

  /**
   * A PUT that names an existing file updates it, and the PUT path — unlike PATCH, move and
   * relatedEntities — did not enforce read visibility on the stored file. A caller who could not
   * read a Private/Shared document could still update it by policy alone. The stored entity is
   * loaded with owners and shareConfig by the resource context, so the guard has what it needs.
   */
  @Override
  protected void authorizeCreateOrUpdate(
      SecurityContext securityContext, ContextFile entity, ContextFile stored) {
    if (stored != null) {
      ContextFileVisibility.enforceVisibility(stored, securityContext);
    }
  }

  @Override
  public ContextFile addHref(UriInfo uriInfo, ContextFile file) {
    super.addHref(uriInfo, file);
    Entity.withHref(uriInfo, file.getFolder());
    Entity.withHref(uriInfo, file.getRelatedEntities());
    return file;
  }

  @GET
  @Operation(
      operationId = "listDriveFiles",
      summary = "List files",
      responses = {
        @ApiResponse(
            responseCode = "200",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ContextFileList.class)))
      })
  public ResultList<ContextFile> list(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @QueryParam("fields") String fieldsParam,
      @Parameter(description = "Limit the number of files returned. (0 to 1000000, default = 10)")
          @QueryParam("limit")
          @DefaultValue("10")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          int limit,
      @QueryParam("before") String before,
      @QueryParam("after") String after,
      @QueryParam("include") @DefaultValue("non-deleted") Include include,
      @Parameter(description = "Sort files by updatedAt. Supported values: ASC, DESC.")
          @QueryParam("orderBy")
          String orderBy,
      @Parameter(description = "Filter files by folder ID.") @QueryParam("folderId")
          String folderId,
      @Parameter(
              description =
                  "Filter files by the user who last updated them (their username). Combine with "
                      + "include=deleted to scope the archive page to files archived by that user - "
                      + "an archived file cannot be edited, so updatedBy stays the user who archived it.")
          @QueryParam("updatedBy")
          String updatedBy,
      @Parameter(
              description =
                  "Filter files by the stored asset they are a view of. A file uploaded to a chat "
                      + "keeps its asset id, which is how a link from that chat finds the document.")
          @QueryParam("assetId")
          String assetId,
      @Parameter(
              description =
                  "Filter files by a data asset they are linked to through relatedEntities, so an "
                      + "asset's page can list its documents.")
          @QueryParam("relatedEntityId")
          String relatedEntityId) {
    ListFilter filter = new ContextFileListFilter(include);
    if (folderId != null && !folderId.isBlank()) {
      filter.addQueryParam("folderId", folderId);
    }
    if (assetId != null && !assetId.isBlank()) {
      filter.addQueryParam("assetId", assetId);
    }
    if (relatedEntityId != null && !relatedEntityId.isBlank()) {
      filter.addQueryParam(ContextFileListFilter.RELATED_ENTITY_ID, relatedEntityId);
    }
    if (updatedBy != null && !updatedBy.isBlank()) {
      filter.addQueryParam("updatedBy", updatedBy);
    }
    Fields fields = getFields(ContextFileVisibility.guardFields(fieldsParam));
    if (orderBy == null || orderBy.isBlank()) {
      return visibleOnly(
          securityContext,
          filter,
          fields,
          super.listInternal(
              uriInfo,
              securityContext,
              ContextFileVisibility.guardFields(fieldsParam),
              filter,
              limit,
              before,
              after));
    }

    RestUtil.validateCursors(before, after);
    OperationContext operationContext = new OperationContext(entityType, getViewOperations(fields));
    ResourceContextInterface resourceContext = filter.getResourceContext(entityType);
    // Scoped like an unordered listing: a check on the type alone refuses the whole list when a
    // rule depends on the row, as "deny unless isOwner()" does
    // (ADR:2026-11-03-a-listing-returns-only-rows-the-caller-may-read).
    CallerScope scope = listScope(securityContext, fields);
    authorizeListing(securityContext, operationContext, resourceContext, scope);
    EntityUtil.addDomainQueryParam(securityContext, filter, entityType);
    final ListFilter scoped = filter.withAccessScope(scope);
    final String beforeCursor = openCursor(securityContext, scope, before);
    final String afterCursor = openCursor(securityContext, scope, after);
    final OrderBy order = resolveOrderBy(orderBy);
    ResultList<ContextFile> resultList =
        repository.listByUpdatedAt(
            uriInfo, fields, scoped, limit, beforeCursor, afterCursor, order);
    if (checksEachRow(securityContext, scope)) {
      resultList =
          readableUpdatedAtPage(
              securityContext,
              new UpdatedAtRead(uriInfo, fields, scoped, limit, order),
              nullOrEmpty(beforeCursor) ? afterCursor : beforeCursor,
              !nullOrEmpty(beforeCursor),
              resultList);
    }
    retainViewableReferences(securityContext, fields, resultList.getData());
    return visibleOnly(securityContext, filter, fields, addHref(uriInfo, resultList));
  }

  /**
   * The page of an update-time listing as the caller may see it: files a rule or the file's sharing
   * refuses are replaced from the pages that follow, within the bounds of {@code FilteredListScan},
   * and the cursors are built from the files returned and sealed.
   */
  private ResultList<ContextFile> readableUpdatedAtPage(
      SecurityContext securityContext,
      UpdatedAtRead read,
      String requested,
      boolean backward,
      ResultList<ContextFile> first) {
    return filledPage(
        backward,
        read.limit(),
        requested,
        first,
        new RowSource<>(
            batch -> listedRows(securityContext, read.fields(), batch),
            (size, cursor) ->
                repository.listByUpdatedAt(
                    read.uriInfo(),
                    read.fields(),
                    read.filter(),
                    size,
                    backward ? cursor : null,
                    backward ? null : cursor,
                    read.order()),
            repository::updatedAtCursor));
  }

  private record UpdatedAtRead(
      UriInfo uriInfo, Fields fields, ListFilter filter, int limit, OrderBy order) {}

  /**
   * Every caller but an admin has each file checked against the file's sharing, as well as against
   * the rules, so such a listing is read row by row and pages with sealed cursors.
   */
  @Override
  protected boolean checksEachRow(final SecurityContext securityContext, final CallerScope scope) {
    return super.checksEachRow(securityContext, scope)
        || !ContextFileVisibility.seesEveryFile(securityContext);
  }

  /** As the file's own endpoint decides: the rules of its policies, then its sharing. */
  @Override
  protected List<ContextFile> listedRows(
      SecurityContext securityContext, Fields fields, List<ContextFile> files) {
    final RowAuthorization<ContextFile> rules = rowAuthorization(fields);
    return ContextFileVisibility.filterVisible(
        RowDecisionGate.mayDiffer(
                getSubjectContext(securityContext), rules.resource(), rules.operations())
            ? rules.readable().apply(securityContext, files)
            : files,
        securityContext);
  }

  /**
   * Reports the total of the files this caller may see. A listing that checks its rows has dropped
   * the others already and built its cursors from the files it returns. The total counts only
   * files the caller may see, as Context Center memories do
   * (ADR:2026-11-03-context-center-listings-show-and-count-only-what-the-caller-may-read).
   */
  private ResultList<ContextFile> visibleOnly(
      SecurityContext securityContext,
      ListFilter filter,
      Fields fields,
      ResultList<ContextFile> files) {
    ResultList<ContextFile> visible =
        ContextFileVisibility.filterByVisibility(files, securityContext);
    Paging paging = visible.getPaging();
    if (paging != null
        && paging.getTotal() != null
        && !ContextFileVisibility.seesEveryFile(securityContext)) {
      paging.setTotal(
          ContextMemoryResource.listedTotal(
              paging.getTotal(),
              visible.getData().size(),
              () -> visibleCount(securityContext, filter, fields)));
    }
    return visible;
  }

  /**
   * How many files under {@code filter} the caller may see, passing the same row and sharing checks
   * as a page listed with {@code fields}: a field that needs ViewAll makes the count need it too.
   */
  private int visibleCount(SecurityContext securityContext, ListFilter filter, Fields fields) {
    return repository.countVisible(
        filter, securityContext, viewPermissionFilter, rowAuthorization(fields).operations());
  }

  @GET
  @Path("/{id}")
  @Operation(operationId = "getDriveFile", summary = "Get a file by ID")
  public ContextFile get(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @QueryParam("fields") String fieldsParam,
      @QueryParam("include") @DefaultValue("non-deleted") Include include) {
    return visibleFile(uriInfo, securityContext, id, fieldsParam, include);
  }

  @GET
  @Path("/{id}/text")
  @Produces(MediaType.TEXT_PLAIN)
  @Operation(operationId = "readDriveFileText", summary = "Read the text agents use from a file")
  public String readText(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id) {
    final ContextFile file = visibleFile(uriInfo, securityContext, id, Include.NON_DELETED);
    return passageService.readText(file, securityContext);
  }

  @GET
  @Path("/{id}/wordDocument")
  @Operation(
      operationId = "readDriveWordDocument",
      summary = "Read a Word file's words and structure, to preview it",
      description = "Keeps headings, lists, tables, links and emphasis, and leaves pictures out.")
  public ImportedArticle readWordDocument(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @QueryParam("include") @DefaultValue("non-deleted") Include include)
      throws IOException {
    final Asset asset = resolveAsset(visibleFile(uriInfo, securityContext, id, include));
    if (asset == null) {
      throw new NotFoundException("No current content found for this file");
    }
    try (InputStream content = repository.readAsset(asset).join()) {
      return WordDocument.read(content);
    }
  }

  @GET
  @Path("/{id}/passages")
  @Operation(operationId = "searchDriveFilePassages", summary = "Search a file's extracted text")
  public ContextFilePassages searchPassages(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @QueryParam("q") @NotBlank String query,
      @QueryParam("limit") @DefaultValue("5") @Min(1) @Max(10) int limit) {
    final ContextFile file = visibleFile(uriInfo, securityContext, id, Include.NON_DELETED);
    return passageService.searchPassages(file, securityContext, query, limit);
  }

  @GET
  @Path("/{id}/passages/{index}")
  @Operation(operationId = "readDriveFilePassage", summary = "Read a file passage by index")
  public ContextFilePassages readPassage(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @PathParam("index") @Min(0) int index) {
    final ContextFile file = visibleFile(uriInfo, securityContext, id, Include.NON_DELETED);
    return passageService.readPassage(file, securityContext, index);
  }

  @GET
  @Path("/name/{fqn}")
  @Operation(operationId = "getDriveFileByFqn", summary = "Get a file by FQN")
  public ContextFile getByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("fqn") String fqn,
      @QueryParam("fields") String fieldsParam,
      @QueryParam("include") @DefaultValue("non-deleted") Include include) {
    ContextFile file =
        getByNameInternal(
            uriInfo, securityContext, fqn, ContextFileVisibility.guardFields(fieldsParam), include);
    ContextFileVisibility.enforceVisibility(file, securityContext);
    return file;
  }

  @POST
  @Operation(operationId = "createDriveFile", summary = "Create a file entry")
  public Response create(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateContextFile createFile) {
    ContextFile file =
        mapper.createToEntity(createFile, securityContext.getUserPrincipal().getName());
    return create(uriInfo, securityContext, file);
  }

  @PUT
  @Operation(operationId = "createOrUpdateDriveFile", summary = "Create or update a file")
  public Response createOrUpdate(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateContextFile createFile) {
    ContextFile file =
        mapper.createToEntity(createFile, securityContext.getUserPrincipal().getName());
    return createOrUpdate(uriInfo, securityContext, file);
  }

  @PATCH
  @Path("/{id}")
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  @Operation(operationId = "patchDriveFile", summary = "Update a file via JSON Patch")
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @Valid jakarta.json.JsonPatch patch) {
    // Sharing is edited through this endpoint, so the guard runs here too: a caller who cannot see
    // a document must not be able to change who else can.
    ContextFile file = visibleFile(uriInfo, securityContext, id, Include.NON_DELETED);
    if (ContextFileVisibility.touchesSharing(patch)) {
      ContextFileVisibility.requireOwnerToRestrict(
          file, JsonUtils.applyPatch(file, patch, ContextFile.class), securityContext);
    }
    return patchInternal(uriInfo, securityContext, id, patch);
  }

  /** The file, for a caller who may see it; anybody else is refused. */
  private ContextFile visibleFile(
      UriInfo uriInfo, SecurityContext securityContext, UUID id, Include include) {
    return visibleFile(uriInfo, securityContext, id, "", include);
  }

  private ContextFile visibleFile(
      UriInfo uriInfo, SecurityContext securityContext, UUID id, String fields, Include include) {
    final ContextFile file =
        getInternal(
            uriInfo, securityContext, id, ContextFileVisibility.guardFields(fields), include);
    ContextFileVisibility.enforceVisibility(file, securityContext);
    return file;
  }

  @POST
  @Path("/upload")
  @Consumes(MediaType.MULTIPART_FORM_DATA)
  @Operation(
      operationId = "uploadDriveFile",
      summary = "Upload a file to Drive",
      description = "Uploads a file to S3 and creates a ContextFile entity.",
      responses = {
        @ApiResponse(
            responseCode = "201",
            description = "File uploaded",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ContextFile.class)))
      })
  public Response uploadFile(
      @FormDataParam("file") InputStream fileInputStream,
      @FormDataParam("file") FormDataContentDisposition fileDetail,
      @FormDataParam("displayName") String displayName,
      @FormDataParam("description") String description,
      @FormDataParam("folder") String folderFqn,
      @FormDataParam("domain") String domainFqn,
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext)
      throws IOException {
    String user = securityContext.getUserPrincipal().getName();
    String originalFileName =
        ContextFileUploadSupport.decodeMultipartFileName(
            fileDetail.getFileName() != null ? fileDetail.getFileName() : fileDetail.getName());
    String fileExtension = "";
    int dotIdx = originalFileName.lastIndexOf('.');
    if (dotIdx != -1) {
      fileExtension = originalFileName.substring(dotIdx + 1).toLowerCase(Locale.ROOT);
    }
    String contentType =
        ContextFileUploadSupport.detectContentType(originalFileName, fileExtension);

    AssetService assetService = AssetServiceFactory.getService();
    if (assetService == null) {
      return Response.status(Response.Status.SERVICE_UNAVAILABLE)
          .entity("{\"message\":\"Object storage is not configured\"}")
          .type(MediaType.APPLICATION_JSON)
          .build();
    }

    String pageName = ContextFileUploadSupport.sanitizeEntityName(originalFileName);
    ContextFileType fileType = ContextFileUploadSupport.detectFileType(contentType, fileExtension);

    CreateContextFile createFile = new CreateContextFile();
    createFile.setName(pageName);
    createFile.setDisplayName(displayName != null ? displayName : originalFileName);
    createFile.setDescription(description);
    createFile.setFileType(fileType);
    createFile.setContentType(contentType);
    createFile.setFileExtension(fileExtension);
    createFile.setProcessingStatus(ProcessingStatus.Uploaded);
    if (folderFqn != null && !folderFqn.isEmpty()) {
      createFile.setFolder(folderFqn);
    }
    if (!nullOrEmpty(domainFqn)) {
      createFile.setDomains(List.of(domainFqn));
    }

    ContextFile file = mapper.createToEntity(createFile, user);
    // Whoever uploads a file owns it, which is what lets them make it private and still see it.
    if (nullOrEmpty(file.getOwners())) {
      file.setOwners(
          List.of(Entity.getEntityReferenceByName(Entity.USER, user, Include.NON_DELETED)));
    }
    authorizeCreate(securityContext, file);
    // prepareInternal validates the name (incl. archived namesakes) before we stream to storage,
    // so a duplicate upload fails fast without a wasted object-store write.
    repository.prepareInternal(file, false);

    try (ContextFileUploadSupport.BufferedUpload bufferedUpload =
        ContextFileUploadSupport.bufferUpload(fileInputStream, maxFileSize)) {
      createFile.setFileSize(Math.toIntExact(bufferedUpload.getSize()));
      file.setFileSize(createFile.getFileSize());

      Asset asset =
          ContextFileUploadSupport.buildAsset(
              file, originalFileName, contentType, fileExtension, bufferedUpload.getSize(), user);
      ContextFileContent content =
          ContextFileUploadSupport.buildContent(file, asset, bufferedUpload.getChecksum(), user);
      file.setAssetId(asset.getId());
      file.setHeadContentId(content.getId().toString());

      boolean assetUploaded = false;
      boolean assetPersisted = false;
      boolean contentPersisted = false;
      ContextFile createdFile = null;
      try {
        try (InputStream uploadStream = bufferedUpload.newInputStream()) {
          assetService.upload(asset, uploadStream).join();
        }
        assetUploaded = true;
        repository.getAssetRepository().create(asset);
        assetPersisted = true;

        Response createResponse = createAuthorized(uriInfo, securityContext, file);
        createdFile = (ContextFile) createResponse.getEntity();

        repository
            .getContentRepository()
            .create(null, content, user, ImpersonationContext.getImpersonatedBy());
        contentPersisted = true;
        extractionService.submit(createdFile.getId(), content.getId());
        return createResponse;
      } catch (Exception e) {
        if (contentPersisted) {
          try {
            repository.getContentRepository().delete(user, content.getId(), false, true);
          } catch (Exception ignored) {
            // Best-effort cleanup.
          }
        }
        if (createdFile != null) {
          cleanupFailedUpload(user, createdFile.getId());
        }
        if (assetPersisted) {
          try {
            repository.getAssetRepository().delete(asset.getId());
          } catch (Exception ignored) {
            // Best-effort cleanup.
          }
        }
        if (assetUploaded) {
          try {
            assetService.delete(asset).join();
          } catch (Exception ignored) {
            // Best-effort cleanup.
          }
        }
        if (isDuplicateKeyException(e)) {
          repository.validateNoDuplicateFileName(pageName, file.getFolder(), null);
        }
        throw e;
      }
    } catch (ContextFileUploadSupport.MaxFileSizeExceededException e) {
      return Response.status(Response.Status.REQUEST_ENTITY_TOO_LARGE)
          .entity(
              String.format(
                  "{\"message\":\"File size %d exceeds configured limit %d bytes\"}",
                  e.getActualSize(), e.getMaxFileSize()))
          .type(MediaType.APPLICATION_JSON)
          .build();
    }
  }

  @GET
  @Path("/{id}/download")
  @Operation(operationId = "downloadDriveFile", summary = "Download a file by ID")
  public Response downloadFile(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @QueryParam("include") @DefaultValue("non-deleted") Include include,
      @QueryParam("redirect") @DefaultValue("true") boolean redirect,
      @QueryParam("expiry") @DefaultValue("300") int expirySeconds) {
    ContextFile file =
        getInternal(uriInfo, securityContext, id, ContextFileVisibility.guardFields(""), include);
    ContextFileVisibility.enforceVisibility(file, securityContext);
    Asset asset = resolveAsset(file);
    if (asset == null) {
      return Response.status(Response.Status.NOT_FOUND)
          .entity("{\"message\":\"No current content found for this file\"}")
          .type(MediaType.APPLICATION_JSON)
          .build();
    }

    AssetService assetService = AssetServiceFactory.getService();
    if (assetService == null) {
      return Response.status(Response.Status.SERVICE_UNAVAILABLE)
          .entity("{\"message\":\"Object storage is not configured\"}")
          .type(MediaType.APPLICATION_JSON)
          .build();
    }

    try {
      if (redirect && supportsRedirectDownload(assetService)) {
        String signedUrl =
            assetService.generateDownloadUrlWithExpiry(
                asset, Duration.ofSeconds(clampExpiry(expirySeconds)));
        if (signedUrl != null && !signedUrl.isEmpty()) {
          return Response.temporaryRedirect(URI.create(signedUrl)).build();
        }
      }

      InputStream fileStream = repository.readAsset(asset).join();
      if (fileStream == null) {
        return Response.status(Response.Status.NOT_FOUND)
            .entity("{\"message\":\"No current content found for this file\"}")
            .type(MediaType.APPLICATION_JSON)
            .build();
      }

      StreamingOutput output =
          stream -> {
            try (InputStream input = fileStream) {
              input.transferTo(stream);
            } catch (IOException e) {
              throw new WebApplicationException("Failed to stream file content", e);
            }
          };

      return buildDownloadResponse(output, asset);
    } catch (Exception e) {
      return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
          .entity("{\"message\":\"Failed to download file content\"}")
          .type(MediaType.APPLICATION_JSON)
          .build();
    }
  }

  @POST
  @Path("/bulk/delete")
  @Operation(
      operationId = "bulkDeleteDriveFiles",
      summary = "Delete multiple drive files",
      description = "Delete multiple drive files in one request.")
  public Response bulkDeleteFiles(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid BulkDeleteFilesRequest request) {
    List<UUID> ids = validateBulkIds(request == null ? null : request.ids);
    limits.enforceBulkSizeLimit(entityType, ids.size());
    boolean hardDelete = request != null && Boolean.TRUE.equals(request.hardDelete);
    List<BulkResponse> successful = new ArrayList<>();
    List<BulkResponse> failed = new ArrayList<>();

    for (UUID id : ids) {
      try {
        Response response = delete(uriInfo, securityContext, id, hardDelete);
        successful.add(bulkResponse(id.toString(), response.getStatus(), null));
      } catch (Exception e) {
        failed.add(bulkResponse(id.toString(), statusFromException(e), e.getMessage()));
      }
    }

    return buildBulkOperationResponse(buildBulkOperationResult(ids.size(), successful, failed));
  }

  @PUT
  @Path("/bulk/move")
  @Operation(
      operationId = "bulkMoveDriveFiles",
      summary = "Move multiple drive files",
      description =
          "Move multiple drive files to a new parent folder. When `folder` is omitted or null, "
              + "files are moved to the drive root.")
  public Response bulkMoveFiles(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid BulkMoveFilesRequest request) {
    List<UUID> ids = validateBulkIds(request == null ? null : request.ids);
    limits.enforceBulkSizeLimit(entityType, ids.size());
    List<BulkResponse> successful = new ArrayList<>();
    List<BulkResponse> failed = new ArrayList<>();
    EntityReference newFolder = request == null ? null : request.folder;

    for (UUID id : ids) {
      try {
        OperationContext operationContext =
            new OperationContext(entityType, MetadataOperation.EDIT_ALL);
        authorizer.authorize(
            securityContext,
            operationContext,
            getResourceContextById(id, ResourceContextInterface.Operation.PUT));
        visibleFile(uriInfo, securityContext, id, Include.NON_DELETED);
        ContextFile moved =
            repository.moveContextFile(id, newFolder, securityContext.getUserPrincipal().getName());
        addHref(uriInfo, moved);
        successful.add(bulkResponse(id.toString(), Response.Status.OK.getStatusCode(), null));
      } catch (Exception e) {
        failed.add(bulkResponse(id.toString(), statusFromException(e), e.getMessage()));
      }
    }

    return buildBulkOperationResponse(buildBulkOperationResult(ids.size(), successful, failed));
  }

  @POST
  @Path("/bulk/download")
  @Produces("application/zip")
  @Operation(
      operationId = "bulkDownloadDriveFiles",
      summary = "Download multiple drive files",
      description = "Download multiple drive files as a zip archive.")
  public Response bulkDownloadFiles(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid BulkDownloadFilesRequest request,
      @QueryParam("include") @DefaultValue("non-deleted") Include include) {
    List<UUID> ids = validateBulkIds(request == null ? null : request.ids);
    limits.enforceBulkSizeLimit(entityType, ids.size());

    AssetService assetService = AssetServiceFactory.getService();
    if (assetService == null) {
      return Response.status(Response.Status.SERVICE_UNAVAILABLE)
          .entity("{\"message\":\"Object storage is not configured\"}")
          .type(MediaType.APPLICATION_JSON)
          .build();
    }

    List<ResolvedDownloadEntry> resolvedEntries = new ArrayList<>();
    for (UUID id : ids) {
      ContextFile file = visibleFile(uriInfo, securityContext, id, include);
      Asset asset = resolveAsset(file);
      if (asset == null) {
        throw new EntityNotFoundException("No current content found for file " + id);
      }
      resolvedEntries.add(new ResolvedDownloadEntry(file, asset));
    }

    List<DownloadEntry> entries = new ArrayList<>();
    for (ResolvedDownloadEntry entry : resolvedEntries) {
      java.nio.file.Path contentPath = null;
      try {
        contentPath = Files.createTempFile("context-file-download-", ".bin");
        InputStream inputStream = repository.readAsset(entry.asset()).join();
        if (inputStream == null) {
          cleanupDownloadEntries(entries);
          Files.deleteIfExists(contentPath);
          return Response.status(Response.Status.NOT_FOUND)
              .entity(
                  "{\"message\":\"No current content found for file "
                      + entry.file().getId()
                      + "\"}")
              .type(MediaType.APPLICATION_JSON)
              .build();
        }
        try (InputStream input = inputStream;
            OutputStream output = Files.newOutputStream(contentPath)) {
          input.transferTo(output);
        }
        entries.add(new DownloadEntry(entry.file(), entry.asset(), contentPath));
      } catch (IOException | RuntimeException e) {
        cleanupDownloadEntries(entries);
        if (contentPath != null) {
          try {
            Files.deleteIfExists(contentPath);
          } catch (IOException cleanupException) {
            LOG.warn(
                "Failed to clean up bulk download temp file {}", contentPath, cleanupException);
          }
        }
        LOG.error("Failed to prepare content for bulk drive file download", e);
        return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
            .entity("{\"message\":\"Failed to download file content\"}")
            .type(MediaType.APPLICATION_JSON)
            .build();
      }
    }

    StreamingOutput output =
        stream -> {
          Set<String> usedNames = new HashSet<>();
          try (ZipOutputStream zipOutputStream = new ZipOutputStream(stream)) {
            for (DownloadEntry entry : entries) {
              try (InputStream inputStream = Files.newInputStream(entry.contentPath())) {
                String fileName = zipEntryName(entry, usedNames);
                zipOutputStream.putNextEntry(new ZipEntry(fileName));
                inputStream.transferTo(zipOutputStream);
                zipOutputStream.closeEntry();
              }
            }
          } catch (IOException e) {
            LOG.error("Failed to stream bulk drive file download", e);
            throw new WebApplicationException("Failed to stream file content", e);
          } catch (RuntimeException e) {
            LOG.error("Failed to stream bulk drive file download", e);
            throw new WebApplicationException("Failed to stream file content", e);
          } finally {
            cleanupDownloadEntries(entries);
          }
        };

    String fileName =
        request != null && request.fileName != null && !request.fileName.isBlank()
            ? request.fileName
            : "context-center-documents.zip";
    return Response.ok(output, "application/zip")
        .header("Content-Disposition", buildContentDisposition(fileName))
        .header("X-Content-Type-Options", "nosniff")
        .build();
  }

  @DELETE
  @Path("/{id}")
  @Operation(operationId = "deleteDriveFile", summary = "Delete a file")
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @Parameter(description = "Permanently delete the file asynchronously.")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete) {
    ContextFileVisibility.enforceVisibility(
        getInternal(
            uriInfo, securityContext, id, ContextFileVisibility.guardFields(""), Include.ALL),
        securityContext);
    if (hardDelete) {
      ContextFile file = getInternal(uriInfo, securityContext, id, "", Include.ALL);
      if (!Boolean.TRUE.equals(file.getDeleted())) {
        super.delete(uriInfo, securityContext, id, false, false);
      }
      return deleteByIdAsync(uriInfo, securityContext, id, false, true);
    }
    return super.delete(uriInfo, securityContext, id, false, false);
  }

  @PUT
  @Path("/restore")
  @Operation(
      operationId = "restoreDriveFile",
      summary = "Restore a soft deleted drive file",
      description = "Restore a drive file from the trash.")
  public Response restore(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid RestoreEntity restore) {
    return restoreEntity(uriInfo, securityContext, restore.getId());
  }

  @PUT
  @Path("/{id}/move")
  @Operation(
      operationId = "moveDriveFile",
      summary = "Move a drive file to a different folder",
      description =
          "Move a drive file to a new parent folder. When the request body omits `folder` "
              + "(or sets it to null), the file is moved to the drive root.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The moved drive file",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ContextFile.class)))
      })
  public Response moveFile(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @Valid MoveContextFileRequest moveRequest) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_ALL);
    authorizer.authorize(
        securityContext,
        operationContext,
        getResourceContextById(id, ResourceContextInterface.Operation.PUT));
    visibleFile(uriInfo, securityContext, id, Include.NON_DELETED);
    EntityReference newFolder = moveRequest == null ? null : moveRequest.getFolder();
    ContextFile moved =
        repository.moveContextFile(id, newFolder, securityContext.getUserPrincipal().getName());
    return Response.ok(
            VIEW.visibleTo(securityContext, viewPermissionFilter, addHref(uriInfo, moved)))
        .build();
  }

  @POST
  @Path("/{id}/extract")
  @Operation(
      operationId = "extractDriveFileMemories",
      summary = "Extract or retry a file's memories",
      description =
          "Queue memory extraction for a file whose extraction failed or never ran, from the stage"
              + " it lacks: text extraction when its content has no text, memory extraction"
              + " otherwise. The file's owners, an owning team's members and admins only. Returns"
              + " the file in its new state; the extraction itself runs in the background.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The file, now queued",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ContextFile.class))),
        @ApiResponse(responseCode = "403", description = "Not an owner of the file or an admin"),
        @ApiResponse(responseCode = "404", description = "File not found"),
        @ApiResponse(
            responseCode = "409",
            description =
                "Already queued or being extracted, nothing to extract, or extraction unavailable"),
        @ApiResponse(
            responseCode = "503",
            description =
                "Memory extraction could not be queued, or the text extraction queue is full."
                    + " The file is left Failed to retry, unless concurrent writes keep that from"
                    + " being recorded: it then stays in progress, and a retry gets 409 until a"
                    + " restart resubmits it")
      })
  public ContextFile requestExtraction(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the file", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    MemoryExtractionAccess.requireOwnerOrAdmin(
        visibleFile(uriInfo, securityContext, id, Include.NON_DELETED), securityContext);
    extractionService.requestExtraction(id);
    return listRow(uriInfo, securityContext, id);
  }

  /** The file as a Documents list row shows it, so a response can replace that row. */
  private ContextFile listRow(UriInfo uriInfo, SecurityContext securityContext, UUID id) {
    Fields fields = getFields(EXTRACTION_RESPONSE_FIELDS);
    return addHref(
        uriInfo,
        retainViewableReferences(
            securityContext,
            fields,
            repository.get(uriInfo, id, fields, Include.NON_DELETED, false)));
  }

  @PUT
  @Path("/{id}/relatedEntities")
  @Operation(
      operationId = "addDriveFileRelatedEntities",
      summary = "Link data assets to a file",
      description =
          "Adds the given data assets to the file's relatedEntities, so the file is listed on their"
              + " pages. An asset already linked is left as it is; an asset that does not exist"
              + " or is deleted is a 404. Needs EditAll on the file.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The file with its links",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ContextFile.class))),
        @ApiResponse(responseCode = "400", description = "A reference is not a data asset"),
        @ApiResponse(responseCode = "404", description = "File or asset not found")
      })
  public Response addRelatedEntities(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the file", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      List<EntityReference> assets) {
    authorizeRelatedEntitiesChange(uriInfo, securityContext, id);
    repository.linkRelatedEntities(securityContext.getUserPrincipal().getName(), id, assets);
    return Response.ok(listRow(uriInfo, securityContext, id)).build();
  }

  @DELETE
  @Path("/{id}/relatedEntities")
  @Operation(
      operationId = "removeDriveFileRelatedEntities",
      summary = "Unlink data assets from a file",
      description =
          "Removes the given data assets from the file's relatedEntities. An asset that is not"
              + " linked, including one that no longer exists, is ignored. Needs EditAll on the"
              + " file.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The file with its links",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ContextFile.class))),
        @ApiResponse(responseCode = "404", description = "File not found")
      })
  public Response removeRelatedEntities(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the file", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      List<EntityReference> assets) {
    authorizeRelatedEntitiesChange(uriInfo, securityContext, id);
    repository.unlinkRelatedEntities(securityContext.getUserPrincipal().getName(), id, assets);
    return Response.ok(listRow(uriInfo, securityContext, id)).build();
  }

  /**
   * EditAll on the file, as an article's usage endpoints ask of the article, and a file its sharing
   * hides is refused as a read would be
   * (ADR:2026-12-07-documents-link-data-assets-through-related-entities).
   */
  private void authorizeRelatedEntitiesChange(
      UriInfo uriInfo, SecurityContext securityContext, UUID id) {
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, MetadataOperation.EDIT_ALL),
        getResourceContextById(id));
    ContextFile file =
        getInternal(
            uriInfo,
            securityContext,
            id,
            ContextFileVisibility.guardFields(""),
            Include.NON_DELETED);
    ContextFileVisibility.enforceVisibility(file, securityContext);
  }

  static Response buildDownloadResponse(StreamingOutput output, Asset asset) {
    Response.ResponseBuilder responseBuilder =
        Response.ok(output, asset.getContentType())
            .header("Content-Disposition", buildContentDisposition(asset.getFileName()))
            .header("X-Content-Type-Options", "nosniff")
            .header("Content-Security-Policy", "sandbox");
    if (asset.getSize() != null) {
      responseBuilder.header("Content-Length", asset.getSize().longValue());
    }
    return responseBuilder.build();
  }

  Asset resolveAsset(ContextFile file) {
    Asset resolved = null;
    if (file.getHeadContentId() != null && !file.getHeadContentId().isEmpty()) {
      try {
        ContextFileContent content = repository.getContentById(file.getHeadContentId());
        resolved = resolveAsset(content);
      } catch (EntityNotFoundException e) {
        LOG.debug(
            "Context file {} head content {} not found", file.getId(), file.getHeadContentId(), e);
      }
    }
    if (resolved == null && file.getAssetId() != null && !file.getAssetId().isEmpty()) {
      resolved = resolveAsset(file.getAssetId());
    }
    if (resolved == null) {
      resolved =
          repository.getContentRepository().listByContextFileId(file.getId()).stream()
              .sorted(
                  Comparator.comparing(
                          (ContextFileContent content) ->
                              Boolean.TRUE.equals(content.getIsCurrent()) ? 0 : 1)
                      .thenComparing(
                          content ->
                              content.getIngestedAt() == null
                                  ? Long.MIN_VALUE
                                  : content.getIngestedAt(),
                          Comparator.reverseOrder()))
              .map(this::resolveAsset)
              .filter(Objects::nonNull)
              .findFirst()
              .orElse(null);
    }
    return resolved;
  }

  private Asset resolveAsset(ContextFileContent content) {
    if (content == null || content.getAssetId() == null || content.getAssetId().isEmpty()) {
      return null;
    }
    return resolveAsset(content.getAssetId());
  }

  private Asset resolveAsset(String assetId) {
    try {
      return repository.getAssetRepository().getById(assetId);
    } catch (Exception e) {
      return null;
    }
  }

  private List<UUID> validateBulkIds(List<UUID> ids) {
    if (ids == null || ids.isEmpty()) {
      throw new BadRequestException("ids must not be empty");
    }
    Set<UUID> uniqueIds = new HashSet<>(ids);
    if (uniqueIds.size() != ids.size()) {
      throw new BadRequestException("ids must not contain duplicates");
    }
    return ids;
  }

  private Response buildBulkOperationResponse(BulkOperationResult result) {
    if (result.getStatus() == ApiStatus.FAILURE) {
      return Response.status(Response.Status.BAD_REQUEST).entity(result).build();
    }
    return Response.ok(result).build();
  }

  private BulkOperationResult buildBulkOperationResult(
      int processed, List<BulkResponse> successful, List<BulkResponse> failed) {
    BulkOperationResult result = new BulkOperationResult();
    result.setNumberOfRowsProcessed(processed);
    result.setNumberOfRowsPassed(successful.size());
    result.setNumberOfRowsFailed(failed.size());
    result.setSuccessRequest(successful);
    result.setFailedRequest(failed);
    if (failed.isEmpty()) {
      result.setStatus(ApiStatus.SUCCESS);
    } else if (successful.isEmpty()) {
      result.setStatus(ApiStatus.FAILURE);
    } else {
      result.setStatus(ApiStatus.PARTIAL_SUCCESS);
    }
    return result;
  }

  private BulkResponse bulkResponse(Object request, int status, Object message) {
    BulkResponse response = new BulkResponse();
    response.setRequest(request);
    response.setStatus(status);
    if (message != null) {
      response.setMessage(String.valueOf(message));
    }
    return response;
  }

  private int statusFromException(Exception exception) {
    if (exception instanceof AuthorizationException) {
      return Response.Status.FORBIDDEN.getStatusCode();
    }
    if (exception instanceof EntityNotFoundException) {
      return Response.Status.NOT_FOUND.getStatusCode();
    }
    if (exception instanceof BadRequestException) {
      return Response.Status.BAD_REQUEST.getStatusCode();
    }
    if (exception instanceof WebApplicationException webApplicationException
        && webApplicationException.getResponse() != null) {
      return webApplicationException.getResponse().getStatus();
    }
    return Response.Status.INTERNAL_SERVER_ERROR.getStatusCode();
  }

  private void cleanupDownloadEntries(List<DownloadEntry> entries) {
    for (DownloadEntry entry : entries) {
      try {
        Files.deleteIfExists(entry.contentPath());
      } catch (IOException e) {
        LOG.warn("Failed to clean up bulk download temp file {}", entry.contentPath(), e);
      }
    }
  }

  private String zipEntryName(DownloadEntry entry, Set<String> usedNames) {
    String sourceName =
        entry.asset().getFileName() != null && !entry.asset().getFileName().isBlank()
            ? entry.asset().getFileName()
            : entry.file().getDisplayName() != null && !entry.file().getDisplayName().isBlank()
                ? entry.file().getDisplayName()
                : entry.file().getName();
    String safeName = sanitizeFileName(sourceName).replace('/', '_');
    String candidate = safeName;
    int count = 2;
    while (!usedNames.add(candidate)) {
      candidate = zipEntryNameWithSuffix(safeName, count);
      count++;
    }
    return candidate;
  }

  private String zipEntryNameWithSuffix(String safeName, int count) {
    int dotIndex = safeName.lastIndexOf('.');
    if (dotIndex <= 0) {
      return safeName + " (" + count + ")";
    }
    return safeName.substring(0, dotIndex) + " (" + count + ")" + safeName.substring(dotIndex);
  }

  private OrderBy resolveOrderBy(String orderBy) {
    try {
      return OrderBy.valueOf(orderBy.trim().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new BadRequestException("orderBy must be one of: ASC, DESC");
    }
  }

  private void cleanupFailedUpload(String user, UUID fileId) {
    try {
      repository.delete(user, fileId, false, true);
    } catch (Exception ignored) {
      // Best-effort cleanup after a partially completed upload.
    }
  }

  private boolean supportsRedirectDownload(AssetService assetService) {
    // The configured service is wrapped by QueuedDeleteAssetService, so unwrap to inspect the
    // real provider when deciding whether to issue a signed-URL redirect.
    AssetService unwrapped = AssetServiceFactory.unwrap(assetService);
    return unwrapped instanceof S3AssetService || unwrapped instanceof AzureAssetService;
  }

  static final int MAX_EXPIRY_SECONDS = 3600;

  /** Delegate to {@link ContextFileUploadSupport#sanitizeFileName(String)}. */
  static String sanitizeFileName(String fileName) {
    return ContextFileUploadSupport.sanitizeFileName(fileName);
  }

  static boolean isDuplicateKeyException(Throwable exception) {
    Throwable current = exception;
    while (current != null) {
      if (current instanceof SQLException sqlException
          && (sqlException.getErrorCode() == 1062
              || "23505".equals(sqlException.getSQLState())
              || isDuplicateKeyMessage(sqlException.getMessage()))) {
        return true;
      }
      current = current.getCause();
    }
    return false;
  }

  private static boolean isDuplicateKeyMessage(String message) {
    if (message == null) {
      return false;
    }
    String normalized = message.toLowerCase(Locale.ROOT);
    return normalized.contains("duplicate entry")
        || normalized.contains("duplicate key")
        || normalized.contains("unique constraint");
  }

  /** Delegate to {@link ContextFileUploadSupport#buildContentDisposition(String)}. */
  static String buildContentDisposition(String fileName) {
    return ContextFileUploadSupport.buildContentDisposition(fileName);
  }

  /** Clamp expiry to [1, MAX_EXPIRY_SECONDS]. */
  static int clampExpiry(int expirySeconds) {
    return Math.max(1, Math.min(expirySeconds, MAX_EXPIRY_SECONDS));
  }

  /**
   * A snapshot is decided on its file as it is now, as a read by id is: making a file private takes
   * back the versions it was visible in.
   */
  @Override
  protected List<ContextFile> retainReadableHistory(
      SecurityContext securityContext, List<ContextFile> snapshots) {
    return snapshots.isEmpty()
        ? snapshots
        : ContextFileVisibility.retainVisibleNow(
            snapshots, currentFiles(snapshots), securityContext);
  }

  private List<ContextFile> currentFiles(List<ContextFile> snapshots) {
    return repository.get(
        null,
        snapshots.stream().map(ContextFile::getId).distinct().toList(),
        getFields(ContextFileVisibility.guardFields("")),
        Include.ALL);
  }
}
