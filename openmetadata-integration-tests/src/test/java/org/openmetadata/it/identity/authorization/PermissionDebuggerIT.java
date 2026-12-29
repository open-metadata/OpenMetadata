package org.openmetadata.it.identity.authorization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.http.client.HttpResponseException;
import org.junit.jupiter.api.Test;
import org.openmetadata.sdk.test.util.RestClient;

class PermissionDebuggerIT {
  private static final String EVALUATE = "v1/permissions/debug/evaluate?user=admin&resource=";

  @Test
  void unknownResourceIsBadRequestEvenForAdmin() {
    final RestClient client = RestClient.admin();
    final HttpResponseException failure =
        assertThrows(
            HttpResponseException.class,
            () -> client.get(EVALUATE + "unknownResource&operation=VIEW_BASIC", JsonNode.class));
    assertEquals(400, failure.getStatusCode());
  }

  @Test
  void adminCannotDebugMissingAsset() {
    final String target =
        EVALUATE + "table&operation=VIEW_BASIC&resourceId=" + java.util.UUID.randomUUID();
    final HttpResponseException failure =
        assertThrows(
            HttpResponseException.class, () -> RestClient.admin().get(target, JsonNode.class));
    assertEquals(404, failure.getStatusCode());
  }

  @Test
  void acceptsOperationValueSentByThePicker() throws HttpResponseException {
    final JsonNode result =
        RestClient.admin().get(EVALUATE + "table&operation=ViewBasic", JsonNode.class);
    assertTrue(result.required("allowed").asBoolean());
    assertEquals("Admins skip every policy", result.at("/summary/reasonsForDecision/0").asText());
  }
}
