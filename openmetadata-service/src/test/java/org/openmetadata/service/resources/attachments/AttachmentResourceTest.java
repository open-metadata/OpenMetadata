package org.openmetadata.service.resources.attachments;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;
import org.openmetadata.sdk.exception.AssetServiceException;
import org.openmetadata.service.attachments.AssetService;
import org.openmetadata.service.attachments.InMemoryAssetService;
import org.openmetadata.service.attachments.NoOpAssetService;

/**
 * The storage-disabled branches of the upload guard. The integration suite always runs with object
 * storage on, so AttachmentResourceIT covers the enabled path through the real API instead.
 */
class AttachmentResourceTest {

  @Test
  void uploadIsRejectedWhenObjectStorageIsNotConfigured() {
    assertRejected(null);
  }

  @Test
  void uploadIsRejectedWhenObjectStorageIsDisabled() {
    assertRejected(new NoOpAssetService());
  }

  @Test
  void uploadIsAllowedWhenObjectStorageStoresTheBytes() {
    assertDoesNotThrow(() -> AttachmentResource.requireObjectStorage(new InMemoryAssetService()));
  }

  private static void assertRejected(AssetService assetService) {
    AssetServiceException error =
        assertThrows(
            AssetServiceException.class,
            () -> AttachmentResource.requireObjectStorage(assetService));

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), error.getResponse().getStatus());
    assertTrue(error.getMessage().contains("Object storage is disabled"));
  }
}
