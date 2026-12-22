package org.openmetadata.service.resources.attachments;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLConnection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.glassfish.jersey.media.multipart.FormDataContentDisposition;
import org.glassfish.jersey.media.multipart.FormDataParam;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.schema.api.attachments.CreateAsset;
import org.openmetadata.schema.attachments.Asset;
import org.openmetadata.schema.attachments.AssetType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.sdk.exception.AssetServiceException;
import org.openmetadata.sdk.exception.AttachmentException;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.attachments.AssetService;
import org.openmetadata.service.attachments.AssetServiceFactory;
import org.openmetadata.service.attachments.NoOpAssetService;
import org.openmetadata.service.jdbi3.AssetRepository;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.drive.ContextFileUploadSupport;
import org.openmetadata.service.resources.drive.ContextFileUploadSupport.BufferedUpload;
import org.openmetadata.service.resources.drive.ContextFileUploadSupport.MaxFileSizeExceededException;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;

@Slf4j
@Path("/v1/attachments")
@Tag(name = "Attachments", description = "APIs related to uploading attachments.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "Attachments")
public class AttachmentResource {
  // 5 MiB — conservative default when object storage is configured but didn't specify a
  // max file size, and the "storage disabled" case where initialize() still leaves the
  // field at a valid number (so uploads fail with a clear validation error rather than a
  // silent "size > 0" mismatch).
  private static final long DEFAULT_MAX_FILE_SIZE = 5L * 1024 * 1024;

  private final AssetRepository assetRepository;
  private AssetService assetService;
  private final Authorizer authorizer;
  private long maxFileSize = DEFAULT_MAX_FILE_SIZE;
  private String cdnUrl;

  public AttachmentResource(Jdbi jdbi, Authorizer authorizer) {
    CollectionDAO extension = jdbi.onDemand(CollectionDAO.class);
    this.assetRepository = new AssetRepository(extension.assetDAO());
    this.authorizer = authorizer;
  }

  public void initialize(OpenMetadataApplicationConfig config) {
    // Object storage is optional — deployments that don't configure it must not crash
    // the server at startup with an NPE on config.getObjectStorage().getMaxFileSize().
    // Mirrors the guarded ContextFileResource.initialize() flow.
    if (config.getObjectStorage() == null) {
      LOG.info("Object storage is not configured; attachments API will not accept uploads");
      return;
    }
    this.maxFileSize =
        config.getObjectStorage().getMaxFileSize() > 0
            ? config.getObjectStorage().getMaxFileSize()
            : DEFAULT_MAX_FILE_SIZE;
    this.cdnUrl =
        config.getObjectStorage().getAzureConfiguration() != null
                && config.getObjectStorage().getAzureConfiguration().getCdnUrl() != null
            ? config.getObjectStorage().getAzureConfiguration().getCdnUrl()
            : config.getObjectStorage().getS3Configuration() != null
                ? config.getObjectStorage().getS3Configuration().getCloudFrontUrl()
                : null;
    AssetServiceFactory.init(config);
    this.assetService = AssetServiceFactory.getService();
  }

  @GET
  @Path("/{id}")
  public Response getAssetById(
      @PathParam("id") String id, @Context SecurityContext securityContext) {
    Asset asset = assetRepository.getById(id);
    if (asset == null) {
      return Response.status(Response.Status.NOT_FOUND).build();
    }
    authorizeViewOfAttachedEntity(securityContext, asset.getEntityLink());
    return Response.ok(asset).build();
  }

  @POST
  @Path("/upload")
  @Consumes(MediaType.MULTIPART_FORM_DATA)
  public Response uploadAttachment(
      @FormDataParam("file") InputStream fileInputStream,
      @FormDataParam("file") FormDataContentDisposition fileDetail,
      @FormDataParam("entityLink") String entityLink,
      @FormDataParam("assetType") @DefaultValue("Inline") AssetType assetType,
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext)
      throws IOException {
    MessageParser.EntityLink parsedLink = MessageParser.EntityLink.parse(entityLink);
    ResourceContextInterface resourceContext =
        new ResourceContext<>(parsedLink.getEntityType(), null, parsedLink.getEntityFQN());
    OperationContext operationContext =
        new OperationContext(parsedLink.getEntityType(), MetadataOperation.EDIT_DESCRIPTION);
    authorizer.authorize(securityContext, operationContext, resourceContext);
    requireObjectStorage(assetService);

    Asset asset =
        createAssetFromUpload(fileInputStream, fileDetail, entityLink, assetType, securityContext);

    String proxyUrl;
    if (asset.getAssetType() == AssetType.Inline) {
      if (cdnUrl != null && !cdnUrl.isEmpty()) {
        proxyUrl = cdnUrl + "/assets/" + asset.getId();
      } else {
        proxyUrl =
            uriInfo
                .getBaseUriBuilder()
                .path(AttachmentResource.class)
                .path(asset.getId() + "/download")
                .queryParam("direct", true)
                .build()
                .toString();
      }
    } else {
      proxyUrl =
          uriInfo
              .getBaseUriBuilder()
              .path(AttachmentResource.class)
              .path(asset.getId() + "/download")
              .queryParam("direct", false)
              .build()
              .toString();
    }
    asset.setUrl(proxyUrl);
    try {
      assetRepository.create(asset);
    } catch (Exception e) {
      try {
        assetService.delete(asset);
      } catch (Exception ignored) {
        LOG.warn("Failed to enqueue cleanup for asset {}", asset.getId(), ignored);
      }
      throw AttachmentException.byMessage(
          "Failed to create asset in the database. Upload has been rolled back.", e.getMessage());
    }
    return Response.status(Response.Status.CREATED).entity(asset).build();
  }

  @GET
  @Path("/{id}/download")
  public Response downloadAsset(
      @PathParam("id") String id,
      @QueryParam("expiry") @DefaultValue("3600") int expirySeconds,
      @QueryParam("direct") @DefaultValue("false") boolean direct,
      @Context SecurityContext securityContext) {
    Asset asset = assetRepository.getById(id);
    if (asset == null) {
      return Response.status(Response.Status.NOT_FOUND).build();
    }

    authorizeViewOfAttachedEntity(securityContext, asset.getEntityLink());

    boolean isImage = asset.getContentType() != null && asset.getContentType().startsWith("image/");
    boolean useCdn = cdnUrl != null && !cdnUrl.isEmpty();

    if (useCdn) {
      try {
        String signedUrl =
            assetService.generateDownloadUrlWithExpiry(asset, Duration.ofSeconds(expirySeconds));

        if (signedUrl != null) {
          if (isImage && direct) {
            return Response.ok(signedUrl).build();
          } else {
            return Response.temporaryRedirect(URI.create(signedUrl)).build();
          }
        }
      } catch (Exception e) {
        LOG.error("Error generating CDN URL: {}", e.getMessage(), e);
      }
    }

    // Fallback to direct serving
    LOG.debug(
        useCdn
            ? "Falling back to direct serving after CDN URL generation failed"
            : "Serving asset {} directly",
        asset.getId());

    try {
      InputStream fileStream = assetService.read(asset).join();
      if (isImage && direct) {
        return Response.ok(fileStream, asset.getContentType()).build();
      } else {
        // Use the shared RFC-5987-aware Content-Disposition builder to prevent header
        // injection via quotes/CRLF in asset.getFileName() and to round-trip non-ASCII
        // filenames safely. Matches ContextFileResource's download flow.
        return Response.ok(fileStream, asset.getContentType())
            .header(
                "Content-Disposition",
                ContextFileUploadSupport.buildContentDisposition(asset.getFileName()))
            .build();
      }
    } catch (java.util.concurrent.CompletionException e) {
      // Handle timeout and other async exceptions
      Throwable cause = e.getCause();

      // Check if it's a timeout by examining the cause chain
      if (isTimeoutException(cause)) {
        LOG.error("Timeout reading asset {}", asset.getId());
        return Response.status(Response.Status.GATEWAY_TIMEOUT)
            .entity("{\"message\":\"Asset download timed out. Please try again later.\"}")
            .type(MediaType.APPLICATION_JSON)
            .build();
      }

      if (cause instanceof AssetServiceException ase) {
        // Log full details server-side, but return sanitized message to client
        LOG.error("Failed to read asset {}: {}", asset.getId(), ase.getMessage());

        return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
            .entity(
                "{\"message\":\"Failed to download asset. Please contact support if the problem persists.\"}")
            .type(MediaType.APPLICATION_JSON)
            .build();
      }

      LOG.error("Unexpected error reading asset {}: {}", asset.getId(), e.getMessage(), e);
      return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
          .entity("{\"message\":\"Unexpected error downloading asset\"}")
          .type(MediaType.APPLICATION_JSON)
          .build();
    }
  }

  @DELETE
  @Path("/{id}")
  public Response deleteAttachment(
      @PathParam("id") String id,
      @QueryParam("hardDelete") @DefaultValue("false") boolean hardDelete,
      @Context SecurityContext securityContext) {
    Asset asset = assetRepository.getById(id);
    if (asset == null) {
      return Response.status(Response.Status.NOT_FOUND).build();
    }
    MessageParser.EntityLink parsedLink = MessageParser.EntityLink.parse(asset.getEntityLink());
    ResourceContextInterface resourceContext =
        new ResourceContext<>(parsedLink.getEntityType(), null, parsedLink.getEntityFQN());
    OperationContext operationContext =
        new OperationContext(parsedLink.getEntityType(), MetadataOperation.EDIT_DESCRIPTION);
    authorizer.authorize(securityContext, operationContext, resourceContext);

    if (hardDelete) {
      try {
        assetService.delete(asset);
      } catch (RejectedExecutionException e) {
        return Response.status(Response.Status.TOO_MANY_REQUESTS)
            .entity(
                "{\"message\":\"Object delete queue is full. Please retry the attachment delete.\"}")
            .type(MediaType.APPLICATION_JSON)
            .build();
      }
      assetRepository.delete(asset.getId());
    } else {
      assetRepository.markDeleted(asset);
    }
    return Response.ok().build();
  }

  @GET
  @Path("/fqn/{fqn}/{assetType}")
  public Response listAttachmentsByFqn(
      @PathParam("fqn") String fqn,
      @PathParam("assetType") AssetType assetType,
      @QueryParam("sortBy") String sortBy,
      @QueryParam("sortOrder") String sortOrder,
      @QueryParam("limit") Integer limit,
      @QueryParam("offset") @DefaultValue("0") int offset,
      @Context SecurityContext securityContext) {
    List<Asset> assets = assetRepository.getByFQN(fqn, assetType);
    if (assets == null) {
      return Response.status(Response.Status.NOT_FOUND).build();
    }
    // Assets are looked up by FQN and asset type, neither of which pins the parent entity type,
    // so one page can span more than one parent. Authorize each distinct parent rather than
    // assuming the first one speaks for the rest.
    assets.stream()
        .map(Asset::getEntityLink)
        .distinct()
        .forEach(entityLink -> authorizeViewOfAttachedEntity(securityContext, entityLink));
    List<Asset> result = applySortAndPaginate(assets, sortBy, sortOrder, limit, offset);
    return Response.ok(result).build();
  }

  /**
   * Attachments inherit the visibility of the entity they hang off, so every endpoint that returns
   * attachment data resolves the parent entity and checks {@code VIEW_BASIC} against it.
   */
  private void authorizeViewOfAttachedEntity(SecurityContext securityContext, String entityLink) {
    MessageParser.EntityLink parsedLink = MessageParser.EntityLink.parse(entityLink);
    ResourceContextInterface resourceContext =
        new ResourceContext<>(parsedLink.getEntityType(), null, parsedLink.getEntityFQN());
    OperationContext operationContext =
        new OperationContext(parsedLink.getEntityType(), MetadataOperation.VIEW_BASIC);
    authorizer.authorize(securityContext, operationContext, resourceContext);
  }

  private static List<Asset> applySortAndPaginate(
      List<Asset> assets, String sortBy, String sortOrder, Integer limit, int offset) {
    if (offset < 0) {
      throw new IllegalArgumentException("'offset' must be >= 0");
    }
    boolean hasSort = sortBy != null && !sortBy.isEmpty();
    boolean hasPagination = offset > 0 || limit != null;
    if (!hasSort && sortOrder != null && !sortOrder.isEmpty()) {
      throw new IllegalArgumentException("'sortOrder' is only valid when 'sortBy' is provided.");
    }
    if (!hasSort && !hasPagination) {
      return assets;
    }
    List<Asset> ordered = new ArrayList<>(assets);
    if (hasSort) {
      ordered.sort(buildComparator(sortBy, sortOrder));
    } else {
      // Stable default ordering so paged results are deterministic across requests.
      ordered.sort(Comparator.comparing(Asset::getId, Comparator.nullsLast(String::compareTo)));
    }
    int from = Math.min(offset, ordered.size());
    int to = limit == null ? ordered.size() : Math.min(from + Math.max(limit, 0), ordered.size());
    return ordered.subList(from, to);
  }

  private static Comparator<Asset> buildComparator(String sortBy, String sortOrder) {
    Comparator<Asset> comparator =
        switch (sortBy) {
          case "name" -> Comparator.comparing(
              Asset::getFileName, Comparator.nullsLast(String::compareToIgnoreCase));
          case "createdAt", "updatedAt" -> Comparator.comparing(
              Asset::getUpdatedAt, Comparator.nullsLast(Long::compareTo));
          default -> throw new IllegalArgumentException(
              "Unsupported sortBy value '" + sortBy + "'. Allowed: name, createdAt, updatedAt.");
        };
    String direction = sortOrder == null || sortOrder.isEmpty() ? "desc" : sortOrder;
    return switch (direction) {
      case "asc" -> comparator;
      case "desc" -> comparator.reversed();
      default -> throw new IllegalArgumentException(
          "Unsupported sortOrder value '" + sortOrder + "'. Allowed: asc, desc.");
    };
  }

  private Asset buildAsset(CreateAsset createAsset, String url, String updatedBy) {
    MessageParser.EntityLink assetLink =
        MessageParser.EntityLink.parse(createAsset.getEntityLink());
    Asset asset = new Asset();
    asset.setId(UUID.randomUUID().toString());
    asset.setFileName(createAsset.getFileName());
    asset.setContentType(createAsset.getContentType());
    asset.setSize(createAsset.getSize());
    asset.setEntityLink(createAsset.getEntityLink());
    asset.setFullyQualifiedName(assetLink.getEntityFQN());
    asset.setUrl(url);
    asset.setAssetType(createAsset.getAssetType());
    asset.setUpdatedBy(updatedBy);
    asset.setUpdatedAt(System.currentTimeMillis());
    asset.setDeleted(false);
    return asset;
  }

  private Asset createAssetFromUpload(
      InputStream fileInputStream,
      FormDataContentDisposition fileDetail,
      String entityLink,
      AssetType assetType,
      SecurityContext securityContext)
      throws IOException {

    // Stream into a bounded temp file instead of IOUtils.toByteArray so an attacker
    // sending an arbitrarily large body cannot exhaust heap before the size check runs.
    // The helper throws MaxFileSizeExceededException the moment totalBytes passes
    // maxFileSize, which we translate to a 4xx-style AttachmentException below.
    try (BufferedUpload buffered =
        ContextFileUploadSupport.bufferUpload(fileInputStream, maxFileSize)) {
      String originalFileName =
          ContextFileUploadSupport.decodeMultipartFileName(
              fileDetail.getFileName() != null ? fileDetail.getFileName() : fileDetail.getName());
      String extension = "";
      int dotIndex = originalFileName == null ? -1 : originalFileName.lastIndexOf('.');
      if (dotIndex != -1) {
        extension = originalFileName.substring(dotIndex);
      }

      String contentType = URLConnection.guessContentTypeFromName(originalFileName);
      if (contentType == null) {
        contentType = "application/octet-stream";
      }

      CreateAsset createAsset = new CreateAsset();
      createAsset.setEntityLink(entityLink);
      createAsset.setAssetType(assetType);

      Asset asset = buildAsset(createAsset, "", securityContext.getUserPrincipal().getName());
      asset.setFileName(originalFileName);
      asset.setSize(Math.toIntExact(buffered.getSize()));
      asset.setContentType(contentType);
      asset.setAssetType(assetType);
      asset.setExtension(extension);
      try (InputStream bodyStream = buffered.newInputStream()) {
        assetService.upload(asset, bodyStream).join();
      }
      return asset;
    } catch (MaxFileSizeExceededException tooBig) {
      throw AttachmentException.byMessage(
          "File Size Validation",
          String.format(
              "File size (%s) exceeds maximum allowed size of %s",
              formatFileSize(tooBig.getActualSize()), formatFileSize(tooBig.getMaxFileSize())));
    }
  }

  // A NoOp provider discards the bytes, so the saved link would never load.
  static void requireObjectStorage(AssetService assetService) {
    if (assetService == null
        || AssetServiceFactory.unwrap(assetService) instanceof NoOpAssetService) {
      throw AssetServiceException.byMessage(
          "Object storage is disabled",
          "Uploads need objectStorage configured on the server. Please reach out to administrator.");
    }
  }

  private String formatFileSize(long bytes) {
    if (bytes < 1024) return bytes + " B";
    if (bytes < 1024 * 1024) return String.format("%.2f KB", bytes / 1024.0);
    if (bytes < 1024 * 1024 * 1024) return String.format("%.2f MB", bytes / (1024.0 * 1024));
    return String.format("%.2f GB", bytes / (1024.0 * 1024 * 1024));
  }

  /**
   * Checks if the exception or any of its causes is a TimeoutException.
   * More robust than string matching on exception messages.
   */
  private boolean isTimeoutException(Throwable throwable) {
    Throwable current = throwable;
    while (current != null) {
      if (current instanceof TimeoutException) {
        return true;
      }
      current = current.getCause();
    }
    return false;
  }
}
