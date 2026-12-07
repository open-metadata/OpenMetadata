package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.TestCaseAuthorizationFixtures.allow;
import static org.openmetadata.it.tests.TestCaseAuthorizationFixtures.createTable;
import static org.openmetadata.it.tests.TestCaseAuthorizationFixtures.createTestCase;
import static org.openmetadata.it.tests.TestCaseAuthorizationFixtures.viewOnlyRules;
import static org.openmetadata.it.util.ApiAssertions.assertForbidden;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.tests.TestCaseAuthorizationFixtures.Grantee;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.tests.CreateTestCaseResult;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;

/**
 * Authorization integration tests for {@code TestCaseResultResource} mutating endpoints.
 *
 * <p>These tests exercise the non-admin authorization path for deleting a test case result, which
 * the admin-only {@code TestCaseResourceIT#test_deleteTestCaseResult} cannot observe (admin
 * short-circuits the authorizer). They assert the DELETE endpoint follows the same "either the
 * owning table's permissions <em>or</em> the test case's permissions suffice" model as POST/PATCH,
 * i.e. it is authorized under {@link
 * org.openmetadata.service.security.AuthorizationLogic#ANY} rather than {@code ALL}.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class TestCaseResultAuthorizationIT {

  private static final String ORIGINAL_RESULT = "original result";

  private static final HttpClient HTTP_CLIENT = HttpClient.newHttpClient();

  /**
   * A principal that holds {@code Delete} on {@code table} but NOT on {@code testCase} must be
   * able to delete a single test case result. The DELETE endpoint builds two auth requests -- one
   * for the owning table ({@code TABLE/DELETE}) and one for the test case ({@code
   * TEST_CASE/DELETE}) -- and evaluates them under {@code AuthorizationLogic.ANY}, so a single
   * matching grant is enough. If the endpoint ever regresses to {@code ALL} (which demands both),
   * this test fails with a 403, matching the original bug.
   */
  @Test
  void tableOnlyDeletePermissionIsSufficient(TestNamespace ns) throws Exception {
    assertDeleteAllowedWithGrantOnlyOn(ns, "table");
  }

  /** The mirror of {@link #tableOnlyDeletePermissionIsSufficient}: test case Delete alone. */
  @Test
  void testCaseOnlyDeletePermissionIsSufficient(TestNamespace ns) throws Exception {
    assertDeleteAllowedWithGrantOnlyOn(ns, "testCase");
  }

  /** The view-only grants cover neither table EditTests nor test case EditAll, so POST is denied. */
  @Test
  void viewOnlyUserCannotCreateResult_403(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    TestCase testCase = createTestCase(ns);

    try (Grantee viewer = Grantee.create(ns, viewOnlyRules())) {
      assertForbidden(
          () ->
              viewer
                  .client()
                  .testCaseResults()
                  .create(
                      testCase.getFullyQualifiedName(),
                      newResult(System.currentTimeMillis(), "should be forbidden")),
          "A view-only user must not create a test case result");
    }

    assertTrue(
        admin.testCaseResults().get(testCase.getFullyQualifiedName()).getData().isEmpty(),
        "The rejected POST must not store a result");
  }

  @Test
  void viewOnlyUserCannotPatchResult_403(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    TestCase testCase = createTestCase(ns);
    admin
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            newResult(System.currentTimeMillis(), ORIGINAL_RESULT));
    long timestamp =
        admin
            .testCaseResults()
            .get(testCase.getFullyQualifiedName())
            .getData()
            .getFirst()
            .getTimestamp();
    JsonNode patch =
        JsonUtils.readTree("[{\"op\":\"replace\",\"path\":\"/result\",\"value\":\"patched\"}]");

    try (Grantee viewer = Grantee.create(ns, viewOnlyRules())) {
      assertForbidden(
          () ->
              viewer
                  .client()
                  .testCaseResults()
                  .patch(testCase.getFullyQualifiedName(), timestamp, patch),
          "A view-only user must not patch a test case result");
    }

    assertEquals(
        ORIGINAL_RESULT,
        admin
            .testCaseResults()
            .get(testCase.getFullyQualifiedName())
            .getData()
            .getFirst()
            .getResult(),
        "The rejected PATCH must leave the result unchanged");
  }

  /**
   * A principal with no {@code Delete} grant on either {@code table} or {@code testCase} must be
   * denied (403). This guards that loosening the combinator to {@code ANY} did not turn the
   * endpoint into an open delete.
   */
  @Test
  void noDeletePermissionReturns403(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = createTable(ns);
    TestCase testCase =
        TestCaseBuilder.create(admin)
            .name(ns.shortPrefix("tc"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    long timestamp = System.currentTimeMillis();
    CreateTestCaseResult result = new CreateTestCaseResult();
    result.setTimestamp(timestamp);
    result.setTestCaseStatus(TestCaseStatus.Success);
    result.setResult("result to deny");
    admin.testCaseResults().create(testCase.getFullyQualifiedName(), result);

    // A user with no roles has neither TABLE/DELETE nor TEST_CASE/DELETE -- both auth requests
    // fail, so ANY (like ALL) must deny.
    String id = ns.uniqueShortId();
    String userName = "tcr_du_" + id;
    String email = userName + "@test.openmetadata.org";
    User denyUser =
        admin
            .users()
            .create(new CreateUser().withName(userName).withEmail(email).withRoles(List.of()));

    HttpResponse<String> response;
    try {
      String token = JwtAuthProvider.tokenFor(email, email, new String[] {}, 3600);
      response = deleteResult(testCase.getFullyQualifiedName(), timestamp, token);
    } finally {
      admin.users().delete(denyUser.getId());
    }

    assertNotNull(response, "DELETE request must have been issued");
    assertNotEquals(200, response.statusCode(), "A user without Delete must not delete a result");
    assertEquals(
        403,
        response.statusCode(),
        "A user without any Delete grant must be rejected with 403, not "
            + response.statusCode()
            + ". Body: "
            + response.body());
  }

  private void assertDeleteAllowedWithGrantOnlyOn(TestNamespace ns, String resource)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    TestCase testCase = createTestCase(ns);
    long timestamp = System.currentTimeMillis();
    admin
        .testCaseResults()
        .create(testCase.getFullyQualifiedName(), newResult(timestamp, "result to delete"));
    Rule deleteOnly = allow("allowDelete", resource, MetadataOperation.DELETE);

    HttpResponse<String> response;
    try (Grantee grantee = Grantee.create(ns, List.of(deleteOnly))) {
      response = deleteResult(testCase.getFullyQualifiedName(), timestamp, grantee.token());
    }

    assertEquals(
        200,
        response.statusCode(),
        "A user with Delete on "
            + resource
            + " only must be able to delete a test case result under AuthorizationLogic.ANY."
            + " A 403 here means the endpoint regressed to ALL. Body: "
            + response.body());
  }

  private static CreateTestCaseResult newResult(long timestamp, String text) {
    return new CreateTestCaseResult()
        .withTimestamp(timestamp)
        .withTestCaseStatus(TestCaseStatus.Success)
        .withResult(text);
  }

  private static HttpResponse<String> deleteResult(String testCaseFqn, long timestamp, String token)
      throws Exception {
    String path = "/v1/dataQuality/testCases/testCaseResults/" + testCaseFqn + "/" + timestamp;
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(SdkClients.getServerUrl() + path))
            .header("Authorization", "Bearer " + token)
            .DELETE()
            .build();
    return HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
  }
}
