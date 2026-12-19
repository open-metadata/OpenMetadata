package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.openmetadata.it.tests.TestCaseAuthorizationFixtures.createTestCase;
import static org.openmetadata.it.tests.TestCaseAuthorizationFixtures.viewOnlyRules;
import static org.openmetadata.it.util.ApiAssertions.assertForbidden;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.tests.TestCaseAuthorizationFixtures.Grantee;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatus;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * Incident status writes need an edit grant on the test case or its table (the resource's {@code
 * buildEditAuthRequests}, evaluated under {@code AuthorizationLogic.ANY}). A user who can only view
 * them must get 403 and leave the incident as it was.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class TestCaseResolutionStatusAuthorizationIT {

  @Test
  void viewOnlyUserCannotCreateIncidentStatus_403(TestNamespace ns) {
    TestCase testCase = createTestCase(ns);
    TestCaseResolutionStatus incident = openIncident(testCase);

    try (Grantee viewer = Grantee.create(ns, viewOnlyRules())) {
      assertNotNull(
          viewer.client().testCases().get(testCase.getId().toString()),
          "The viewer must be able to read the test case, so the 403 comes from the missing edit grant");
      assertForbidden(
          () ->
              viewer
                  .client()
                  .testCaseResolutionStatuses()
                  .create(
                      new CreateTestCaseResolutionStatus()
                          .withTestCaseReference(testCase.getFullyQualifiedName())
                          .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.Ack)),
          "A view-only user must not add an incident status");
    }

    assertEquals(
        1,
        historyOf(incident.getStateId()).size(),
        "The rejected POST must not add a status to the incident");
  }

  @Test
  void viewOnlyUserCannotPatchIncidentStatus_403(TestNamespace ns) {
    TestCase testCase = createTestCase(ns);
    TestCaseResolutionStatus incident = openIncident(testCase);
    JsonNode patch =
        JsonUtils.readTree("[{\"op\":\"add\",\"path\":\"/severity\",\"value\":\"Severity1\"}]");

    try (Grantee viewer = Grantee.create(ns, viewOnlyRules())) {
      assertNotNull(
          viewer.client().testCases().get(testCase.getId().toString()),
          "The viewer must be able to read the test case, so the 403 comes from the missing edit grant");
      assertForbidden(
          () -> viewer.client().testCaseResolutionStatuses().patch(incident.getId(), patch),
          "A view-only user must not patch an incident status");
    }

    assertNull(
        SdkClients.adminClient().testCaseResolutionStatuses().get(incident.getId()).getSeverity(),
        "The rejected PATCH must leave the incident without a severity");
  }

  private static TestCaseResolutionStatus openIncident(TestCase testCase) {
    return SdkClients.adminClient()
        .testCaseResolutionStatuses()
        .create(
            new CreateTestCaseResolutionStatus()
                .withTestCaseReference(testCase.getFullyQualifiedName())
                .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.New));
  }

  private static JsonNode historyOf(UUID stateId) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String response =
        admin
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testCases/testCaseIncidentStatus/stateId/" + stateId,
                null,
                RequestOptions.builder().build());
    return JsonUtils.readTree(response).get("data");
  }
}
