package org.openmetadata.it.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.function.Executable;
import org.openmetadata.sdk.exceptions.OpenMetadataException;

/**
 * Assertions on how the server rejects a request made through the SDK. Every SDK call reports a
 * rejection as the exception for its status (ADR:2026-12-02-sdk-calls-report-server-errors-by-type).
 */
public final class ApiAssertions {
  private ApiAssertions() {}

  public static OpenMetadataException assertForbidden(Executable request, String message) {
    return assertRejected(Response.Status.FORBIDDEN, request, message);
  }

  public static OpenMetadataException assertBadRequest(Executable request, String message) {
    return assertRejected(Response.Status.BAD_REQUEST, request, message);
  }

  public static OpenMetadataException assertNotFound(Executable request, String message) {
    return assertRejected(Response.Status.NOT_FOUND, request, message);
  }

  private static OpenMetadataException assertRejected(
      Response.Status status, Executable request, String message) {
    OpenMetadataException failure = assertThrows(OpenMetadataException.class, request, message);
    assertEquals(status.getStatusCode(), failure.getStatusCode(), message);
    return failure;
  }
}
