package org.openmetadata.sdk.services.governance;

import java.util.UUID;
import org.openmetadata.schema.api.data.BusinessProcessDraft;
import org.openmetadata.schema.api.data.BusinessProcessLinkChange;
import org.openmetadata.schema.api.data.BusinessProcessLinks;
import org.openmetadata.schema.api.data.BusinessProcessUsageList;
import org.openmetadata.schema.api.data.CreateBusinessProcess;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.sdk.services.EntityServiceBase;

public class BusinessProcessService extends EntityServiceBase<BusinessProcess> {
  private static final String XML = "application/xml";
  private static final String DRAFT_SCOPE = "draft";

  public BusinessProcessService(HttpClient httpClient) {
    super(httpClient, "/v1/businessProcesses");
  }

  @Override
  protected Class<BusinessProcess> getEntityClass() {
    return BusinessProcess.class;
  }

  public BusinessProcess create(CreateBusinessProcess request) throws OpenMetadataException {
    return httpClient.execute(HttpMethod.POST, basePath, request, BusinessProcess.class);
  }

  /** The working draft with its validation issues and its XML. Needs EditAll. */
  public BusinessProcessDraft getDraft(UUID id) throws OpenMetadataException {
    return httpClient.execute(HttpMethod.GET, path(id, "draft"), null, BusinessProcessDraft.class);
  }

  /**
   * Saves {@code document} as the draft. {@code draftSha256} is the sha256 of the draft it
   * replaces, and null only when the business process has no draft yet.
   */
  public BusinessProcessDraft saveDraft(UUID id, byte[] document, String draftSha256)
      throws OpenMetadataException {
    RequestOptions options = ifMatch(draftSha256).header("Content-Type", XML).build();
    return httpClient.execute(
        HttpMethod.PUT, path(id, "draft"), document, BusinessProcessDraft.class, options);
  }

  /** Makes the draft whose sha256 is {@code draftSha256}, and its links, public. */
  public BusinessProcess publish(UUID id, String draftSha256) throws OpenMetadataException {
    return httpClient.execute(
        HttpMethod.PUT,
        path(id, "publish"),
        null,
        BusinessProcess.class,
        ifMatch(draftSha256).build());
  }

  /**
   * Publishes as {@link #publish(UUID, String)} does, provided the draft's links are still at
   * {@code linksRevision}, the revision the caller read them at; otherwise nothing is published and
   * the server answers 412.
   */
  public BusinessProcess publish(UUID id, String draftSha256, int linksRevision)
      throws OpenMetadataException {
    return httpClient.execute(
        HttpMethod.PUT,
        path(id, "publish"),
        null,
        BusinessProcess.class,
        ifMatch(draftSha256).queryParam("linksRevision", String.valueOf(linksRevision)).build());
  }

  /** The published links the caller may see. */
  public BusinessProcessLinks getLinks(UUID id) throws OpenMetadataException {
    return httpClient.execute(HttpMethod.GET, path(id, "links"), null, BusinessProcessLinks.class);
  }

  /** The links of the draft the caller may see. Needs EditAll. */
  public BusinessProcessLinks getDraftLinks(UUID id) throws OpenMetadataException {
    return httpClient.execute(
        HttpMethod.GET,
        path(id, "links"),
        null,
        BusinessProcessLinks.class,
        RequestOptions.builder().queryParam("scope", DRAFT_SCOPE).build());
  }

  /** Adds and removes links in the draft and returns the draft's links. */
  public BusinessProcessLinks changeLinks(UUID id, BusinessProcessLinkChange change)
      throws OpenMetadataException {
    return httpClient.execute(
        HttpMethod.PATCH, path(id, "links"), change, BusinessProcessLinks.class);
  }

  /** The business processes whose published links point at an entity, sorted by name. */
  public BusinessProcessUsageList getLinkedTo(String entityType, UUID entityId, int limit)
      throws OpenMetadataException {
    return httpClient.execute(
        HttpMethod.GET,
        basePath + "/linkedTo/" + entityType + "/" + entityId,
        null,
        BusinessProcessUsageList.class,
        RequestOptions.builder().queryParam("limit", String.valueOf(limit)).build());
  }

  /** The bytes of the published BPMN 2.0 document. */
  public byte[] getDocument(UUID id) throws OpenMetadataException {
    return httpClient.executeForBytes(HttpMethod.GET, path(id, "document"), null, null);
  }

  /** The bytes of the document that {@code version} of the business process had. */
  public byte[] getDocument(UUID id, Double version) throws OpenMetadataException {
    return httpClient.executeForBytes(
        HttpMethod.GET,
        path(id, "document"),
        null,
        RequestOptions.builder().queryParam("version", version.toString()).build());
  }

  private String path(UUID id, String resource) {
    return basePath + "/" + id + "/" + resource;
  }

  private static RequestOptions.Builder ifMatch(String sha256) {
    RequestOptions.Builder options = RequestOptions.builder();
    return sha256 == null ? options : options.header("If-Match", "\"" + sha256 + "\"");
  }
}
