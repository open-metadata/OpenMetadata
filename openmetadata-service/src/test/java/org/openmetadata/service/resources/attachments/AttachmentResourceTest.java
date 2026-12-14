package org.openmetadata.service.resources.attachments;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.UriInfo;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import org.glassfish.jersey.media.multipart.FormDataContentDisposition;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.attachments.Asset;
import org.openmetadata.schema.attachments.AssetType;
import org.openmetadata.sdk.exception.AssetServiceException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.attachments.AssetServiceFactory;
import org.openmetadata.service.config.ObjectStorageConfiguration;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.security.Authorizer;

class AttachmentResourceTest {
  private static final String ENTITY_LINK = "<#E::glossaryTerm::glossary.term::description>";

  private final CollectionDAO.AssetDAO assetDAO = mock(CollectionDAO.AssetDAO.class);
  private final SecurityContext securityContext = mock(SecurityContext.class);
  private final UriInfo uriInfo = mock(UriInfo.class);
  private AttachmentResource resource;
  private MockedStatic<Entity> entity;

  @BeforeEach
  void setUp() {
    // The authorization context looks up the linked entity's repository.
    entity = mockStatic(Entity.class);
    entity
        .when(() -> Entity.getEntityRepository(anyString()))
        .thenReturn(mock(EntityRepository.class));
    CollectionDAO dao = mock(CollectionDAO.class);
    when(dao.assetDAO()).thenReturn(assetDAO);
    Jdbi jdbi = mock(Jdbi.class);
    when(jdbi.onDemand(CollectionDAO.class)).thenReturn(dao);
    Principal principal = () -> "admin";
    when(securityContext.getUserPrincipal()).thenReturn(principal);
    when(uriInfo.getBaseUriBuilder())
        .thenAnswer(invocation -> UriBuilder.fromUri("http://localhost:8585/api"));
    resource = new AttachmentResource(jdbi, mock(Authorizer.class));
  }

  @AfterEach
  void tearDown() {
    entity.close();
    AssetServiceFactory.shutdown();
  }

  @Test
  void uploadIsRejectedWhenObjectStorageIsNotConfigured() {
    resource.initialize(new OpenMetadataApplicationConfig());

    assertUploadRejected();
  }

  @Test
  void uploadIsRejectedWhenObjectStorageIsDisabled() {
    resource.initialize(configWith(new ObjectStorageConfiguration()));

    assertUploadRejected();
  }

  @Test
  void uploadIsStoredWhenObjectStorageIsEnabled() throws IOException {
    ObjectStorageConfiguration storage = new ObjectStorageConfiguration();
    storage.setEnabled(true);
    storage.setProvider("inmemory");
    resource.initialize(configWith(storage));

    Response response = upload(new ByteArrayInputStream(bytes()));

    assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
    Asset asset = (Asset) response.getEntity();
    assertEquals(ENTITY_LINK, asset.getEntityLink());
    assertTrue(
        asset.getUrl().endsWith("/v1/attachments/" + asset.getId() + "/download?direct=true"));
    verify(assetDAO).insert(eq("glossary.term"), anyString());
  }

  private void assertUploadRejected() {
    InputStream body = spy(new ByteArrayInputStream(bytes()));

    AssetServiceException error = assertThrows(AssetServiceException.class, () -> upload(body));

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), error.getResponse().getStatus());
    assertTrue(error.getMessage().contains("Object storage is disabled"));
    verify(assetDAO, never()).insert(anyString(), anyString());
    verifyNoInteractions(body);
  }

  private Response upload(InputStream body) throws IOException {
    FormDataContentDisposition fileDetail =
        FormDataContentDisposition.name("file").fileName("diagram.png").build();
    return resource.uploadAttachment(
        body, fileDetail, ENTITY_LINK, AssetType.Inline, uriInfo, securityContext);
  }

  private static OpenMetadataApplicationConfig configWith(ObjectStorageConfiguration storage) {
    OpenMetadataApplicationConfig config = new OpenMetadataApplicationConfig();
    config.setObjectStorage(storage);
    return config;
  }

  private static byte[] bytes() {
    return "png".getBytes(StandardCharsets.UTF_8);
  }
}
