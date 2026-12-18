package org.openmetadata.it.observability.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;

/** The test suite a data contract owns: create, reject, delete then update, restore, forbidden. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DataContractTestSuiteIT {

  private TestNamespace classNs;
  private DatabaseService service;
  private DatabaseSchema schema;

  @BeforeAll
  void createSharedSchema() {
    classNs = new TestNamespace(getClass().getSimpleName());
    service = DatabaseServiceTestFactory.createPostgres(classNs);
    schema = DatabaseSchemaTestFactory.createSimple(classNs, service);
  }

  @AfterAll
  void deleteSharedSchema() {
    NamespaceCleanup.deleteRoots(classNs.drainTrackedRoots());
  }

  /**
   * Regression guard for the 1.13.0 defect where {@code dataContract} was added to
   * FIELDS_STORED_AS_RELATIONSHIPS on TestSuite but the reverse edge {@code testSuite CONTAINS
   * dataContract} was never persisted on create. Symptom: contract validations with quality
   * expectations stayed at Running forever because
   * TestSuiteRepository.onTestSuiteExecutionComplete guards on testSuite.getDataContract() != null.
   * Fix: DataContractRepository.postCreateOrUpdate now writes the reverse relationship.
   *
   * <p>Assertion: after creating a contract with qualityExpectations, fetching the logical
   * TestSuite with {@code fields=dataContract} must return the DataContract EntityReference.
   */
  @Test
  void testDataContractCreatesReverseTestSuiteRelationship(TestNamespace ns) {
    Table table = createTable(ns);

    TestCase testCase =
        SdkClients.adminClient()
            .testCases()
            .create(
                new CreateTestCase()
                    .withName(ns.prefix("qe_tc"))
                    .withEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">")
                    .withTestDefinition("tableRowCountToBeBetween")
                    .withParameterValues(
                        List.of(
                            new TestCaseParameterValue().withName("minValue").withValue("0"),
                            new TestCaseParameterValue().withName("maxValue").withValue("100"))));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("dc_reverse_rel"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED)
            .withQualityExpectations(List.of(testCase.getEntityReference()))
            .withDescription("Guard: reverse testSuite -> dataContract relationship is stored");

    DataContract contract = SdkClients.adminClient().dataContracts().create(request);
    assertNotNull(
        contract.getTestSuite(), "Contract with qualityExpectations must have a testSuite");

    TestSuite testSuite =
        SdkClients.adminClient()
            .testSuites()
            .get(contract.getTestSuite().getId().toString(), "dataContract");

    assertNotNull(
        testSuite.getDataContract(),
        "TestSuite.dataContract must be populated so onTestSuiteExecutionComplete can flip the "
            + "contract status when the pipeline finishes");
    assertEquals(
        contract.getId(),
        testSuite.getDataContract().getId(),
        "TestSuite.dataContract must point back at the owning contract");
  }

  /**
   * The UI's Replace import (#39904) is a single PUT that keeps the contract's name. It is safe
   * only because prepare rejects the contract before anything is written: if the test-suite step
   * ran first, a rejected Replace whose file has no qualityExpectations would drop the suite.
   */
  @Test
  void testRejectedPutUpdateLeavesContractAndTestSuiteUnchanged(TestNamespace ns) {
    Table table = createTable(ns);
    TestCase testCase =
        SdkClients.adminClient()
            .testCases()
            .create(
                new CreateTestCase()
                    .withName(ns.prefix("rejected_put_tc"))
                    .withEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">")
                    .withTestDefinition("tableRowCountToBeBetween")
                    .withParameterValues(
                        List.of(
                            new TestCaseParameterValue().withName("minValue").withValue("0"),
                            new TestCaseParameterValue().withName("maxValue").withValue("100"))));
    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("rejected_put"))
                    .withEntity(table.getEntityReference())
                    .withQualityExpectations(List.of(testCase.getEntityReference())));
    assertNotNull(contract.getTestSuite());

    CreateDataContract rejectedReplace =
        new CreateDataContract()
            .withName(contract.getName())
            .withEntity(table.getEntityReference())
            .withSchema(
                List.of(new Column().withName("not_in_table").withDataType(ColumnDataType.STRING)));
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () -> SdkClients.adminClient().dataContracts().createOrUpdate(rejectedReplace));
    assertEquals(400, error.getStatusCode());

    DataContract stored =
        SdkClients.adminClient()
            .dataContracts()
            .get(contract.getId().toString(), "qualityExpectations");
    assertEquals(contract.getVersion(), stored.getVersion());
    assertEquals(contract.getTestSuite().getId(), stored.getTestSuite().getId());
    assertEquals(1, stored.getQualityExpectations().size());
    assertNotNull(
        SdkClients.adminClient().testSuites().get(contract.getTestSuite().getId().toString()));
  }

  /**
   * Regression guard for the contract-update NPE that fired when the contract's logical TestSuite
   * was soft-deleted through the Data Quality API. {@code getOrCreateTestSuite} resolved the {@code
   * DataContract.testSuite} reference with {@code Include.NON_DELETED}, got {@code null} for the
   * soft-deleted suite, returned it, and {@code updateTestSuiteTests} dereferenced it: a permanent
   * {@code NullPointerException} / HTTP 500 on every subsequent PUT/PATCH of the contract, even
   * unrelated edits. The fix restores the soft-deleted suite (or re-creates it when the reference
   * is fully dangling) and re-links the contract, so the update succeeds.
   *
   * <p>Reproduces the original trigger: create a contract with qualityExpectations (which mints a
   * logical TestSuite + DQ pipeline), soft-delete that suite directly via the DQ API (which does
   * <em>not</em> clear {@code DataContract.testSuite}), then PATCH the contract's display name.
   * Pre-fix the PATCH returned HTTP 500; with the fix it returns 200 and the suite is restored.
   */
  @Test
  void testUpdateContractAfterTestSuiteSoftDeleted(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    // Create a test case referenced by the contract's qualityExpectations.
    TestCase tc =
        TestCaseBuilder.create(client)
            .name(ns.prefix("qe_dangling_suite"))
            .forTable(table)
            .testDefinition("tableRowCountToBeBetween")
            .parameter("minValue", "0")
            .parameter("maxValue", "100")
            .create();
    TestCase deletedTest =
        TestCaseBuilder.create(client)
            .name(ns.prefix("qe_deleted_before_suite"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();

    // Create the contract with quality expectations; this mints a logical TestSuite and a DQ
    // ingestion pipeline (postCreateOrUpdate) and links the contract's testSuite reference.
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("dc_dangling_suite"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED)
            .withQualityExpectations(
                List.of(tc.getEntityReference(), deletedTest.getEntityReference()))
            .withDescription(
                "Guard: contract update must survive its test suite being soft-deleted");
    DataContract contract = client.dataContracts().create(request);
    assertNotNull(
        contract.getTestSuite(), "Contract with qualityExpectations must have a testSuite");
    UUID suiteId = contract.getTestSuite().getId();

    // Sanity: the suite is live and resolvable before the soft-delete.
    TestSuite suite = client.testSuites().get(suiteId.toString(), "tests,pipelines");
    assertNotNull(suite);
    assertFalse(Boolean.TRUE.equals(suite.getDeleted()), "Suite must start non-deleted");
    assertNotNull(suite.getPipelines());
    assertEquals(1, suite.getPipelines().size());
    UUID pipelineId = suite.getPipelines().getFirst().getId();

    client.testCases().delete(deletedTest.getId().toString());
    assertTrue(
        client
            .testCases()
            .get(deletedTest.getId().toString(), null, Include.ALL.value())
            .getDeleted());

    // Soft-delete the suite through the standard Data Quality DELETE endpoint. This flips
    // deleted=true on the suite (and its DQ pipeline) but leaves DataContract.testSuite pointing
    // at it: the dangling reference the bug turns into a permanent HTTP 500.
    client.testSuites().delete(suiteId.toString());

    // Confirm the suite is now soft-deleted (NON_DELETED no longer finds it), while the contract
    // still carries the reference. This pins the trigger condition the bug relies on.
    OpenMetadataException notFound =
        assertThrows(
            OpenMetadataException.class,
            () -> client.testSuites().get(suiteId.toString(), "tests,pipelines"),
            "Soft-deleted suite must be invisible to the default NON_DELETED fetch");
    assertTrue(
        notFound.getMessage().contains("404") || notFound.getMessage().contains("not found"),
        "Fetch of soft-deleted suite should surface a 404/not-found error, got: " + notFound);
    DataContract preUpdate = client.dataContracts().get(contract.getId().toString());
    assertNotNull(
        preUpdate.getTestSuite(),
        "Contract must still carry the dangling testSuite reference after the suite is "
            + "soft-deleted (the DELETE endpoint does not clear it)");

    // PATCH the contract on a field unrelated to DQ (display name). Pre-fix this throws because
    // getOrCreateTestSuite returns null into updateTestSuiteTests; with the fix it succeeds and
    // re-links a live suite.
    DataContract toPatch = client.dataContracts().get(contract.getId().toString());
    toPatch.setDisplayName("Updated after suite soft-delete");
    DataContract updated = client.dataContracts().update(contract.getId().toString(), toPatch);
    assertEquals(
        "Updated after suite soft-delete",
        updated.getDisplayName(),
        "The contract PATCH must succeed after its test suite was soft-deleted");
    assertNotNull(
        updated.getTestSuite(),
        "The updated contract must still carry a test suite reference (the fix re-links it)");
    assertEquals(
        suiteId,
        updated.getTestSuite().getId(),
        "The restored suite keeps the same id, so the contract reference stays stable");

    // The suite is back as a live, non-deleted entity (the fix restored it).
    TestSuite restoredSuite = client.testSuites().get(suiteId.toString(), "tests,pipelines");
    assertNotNull(restoredSuite, "Restored suite must be visible again to NON_DELETED fetches");
    assertFalse(
        Boolean.TRUE.equals(restoredSuite.getDeleted()), "Restored suite must have deleted=false");
    assertEquals(
        List.of(pipelineId),
        restoredSuite.getPipelines().stream().map(EntityReference::getId).toList());
    assertFalse(client.ingestionPipelines().get(pipelineId.toString()).getDeleted());
    assertTrue(
        client
            .testCases()
            .get(deletedTest.getId().toString(), null, Include.ALL.value())
            .getDeleted(),
        "Recovering the contract's suite must not restore independently deleted tests");
    assertEquals(
        List.of(tc.getId()),
        restoredSuite.getTests().stream().map(EntityReference::getId).toList());

    // A second update still succeeds: the recovery is not a one-shot side effect that leaves the
    // contract stuck on the next edit.
    DataContract toPatch2 = client.dataContracts().get(contract.getId().toString());
    toPatch2.setDescription("Second update after suite soft-delete");
    DataContract updated2 = client.dataContracts().update(contract.getId().toString(), toPatch2);
    assertEquals("Second update after suite soft-delete", updated2.getDescription());

    // The test case referenced by the contract is still linked to the restored suite, so DQ
    // validation works against the same tests.
    TestSuite suiteWithTests = client.testSuites().get(suiteId.toString(), "tests");
    assertNotNull(
        suiteWithTests.getTests(),
        "Restored suite must retain its test case associations (soft-delete keeps the rows)");
    assertTrue(
        suiteWithTests.getTests().stream().anyMatch(t -> tc.getId().equals(t.getId())),
        "The DQ test case referenced by the contract's qualityExpectations must still be linked "
            + "to the restored suite");

    // Removing the qualityExpectations (the only previously-working escape hatch) must still
    // clean the suite up: guard against a regression that flips the suite back from soft-deleted
    // but then forgets to hard-delete it when the user drops the qualityExpectations.
    DataContract toPatch3 = client.dataContracts().get(contract.getId().toString());
    toPatch3.setQualityExpectations(List.of());
    DataContract droppedQE = client.dataContracts().update(contract.getId().toString(), toPatch3);
    assertNull(
        droppedQE.getTestSuite(),
        "Removing all qualityExpectations must clear DataContract.testSuite");
    OpenMetadataException suiteGone =
        assertThrows(
            OpenMetadataException.class,
            () -> client.testSuites().get(suiteId.toString(), "tests,pipelines"),
            "After dropping the contract's qualityExpectations the contract's suite must be gone");
    assertTrue(
        suiteGone.getMessage().contains("404") || suiteGone.getMessage().contains("not found"),
        "Suite must be unretrievable once the qualityExpectations drop hard-deletes it");
  }

  /**
   * Variant of {@link #testUpdateContractAfterTestSuiteSoftDeleted} for the harder-to-hit case
   * where the suite is hard-deleted out-of-band (e.g. by an admin running a hard-delete on the DQ
   * API), leaving a fully dangling reference. The fix must fall through to mint a brand-new logical
   * suite and re-link the contract, rather than crashing on the missing row.
   */
  @Test
  void testUpdateContractAfterTestSuiteHardDeleted(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    TestCase tc =
        TestCaseBuilder.create(client)
            .name(ns.prefix("qe_dangling_hard_delete"))
            .forTable(table)
            .testDefinition("tableRowCountToBeBetween")
            .parameter("minValue", "0")
            .parameter("maxValue", "100")
            .create();

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("dc_dangling_hard_delete"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED)
            .withQualityExpectations(List.of(tc.getEntityReference()))
            .withDescription(
                "Guard: contract update must survive its test suite being hard-deleted");
    DataContract contract = client.dataContracts().create(request);
    assertNotNull(contract.getTestSuite());
    UUID suiteId = contract.getTestSuite().getId();

    // Hard-delete the suite through the DQ DELETE endpoint (recursive hard-delete, since a logical
    // suite does not own the test cases it aggregates).
    Map<String, String> hardDeleteParams = new HashMap<>();
    hardDeleteParams.put("hardDelete", "true");
    client.testSuites().delete(suiteId.toString(), hardDeleteParams);

    // The row is gone, but the contract still references it.
    assertThrows(
        OpenMetadataException.class,
        () -> client.testSuites().get(suiteId.toString(), "tests,pipelines"),
        "Hard-deleted suite must be gone entirely");
    DataContract preUpdate = client.dataContracts().get(contract.getId().toString());
    assertNotNull(preUpdate.getTestSuite(), "The contract still carries the dangling reference");

    // The fix must mint a brand-new suite (no fqnHash collision because the row is gone) and
    // re-link the contract to it. Update must not crash.
    DataContract toPatch = client.dataContracts().get(contract.getId().toString());
    toPatch.setDisplayName("Updated after suite hard-delete");
    DataContract updated = client.dataContracts().update(contract.getId().toString(), toPatch);
    assertEquals("Updated after suite hard-delete", updated.getDisplayName());
    assertNotNull(updated.getTestSuite(), "The fix must re-link a new suite to the contract");
    assertNotEquals(
        suiteId,
        updated.getTestSuite().getId(),
        "Hard-deleted suite is gone, so the fix mints a new suite with a different id");

    // The new suite is live and the contract references it consistently.
    TestSuite newSuite =
        client.testSuites().get(updated.getTestSuite().getId().toString(), "tests");
    assertNotNull(newSuite);
    assertFalse(Boolean.TRUE.equals(newSuite.getDeleted()));
  }

  /** A PUT that restores a soft-deleted contract keeps the suite named after that contract. */
  @Test
  void testPutRestoringASoftDeletedContractKeepsItsOwnSuite(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    TestCase test = rowCountTest(client, ns, table, "restored_tc");
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("restored"))
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED)
            .withQualityExpectations(List.of(test.getEntityReference()));
    DataContract created = client.dataContracts().create(request);
    client.dataContracts().delete(created.getId().toString());

    DataContract restored = client.dataContracts().createOrUpdate(request);

    assertEquals(created.getId(), restored.getId());
    assertFalse(Boolean.TRUE.equals(restored.getDeleted()));
    TestSuite suite = client.testSuites().get(restored.getTestSuite().getId().toString(), "");
    assertEquals(created.getId().toString(), suite.getName());
  }

  /**
   * A PUT the caller may not make leaves the contract's suite alone. PUT prepares a contract before
   * it authorizes, so the suite is only changed once the update itself runs.
   */
  @Test
  void testForbiddenPutLeavesTheContractsTestSuite(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    TestCase test = rowCountTest(client, ns, table, "forbidden_put_tc");
    DataContract contract =
        client
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("forbidden_put"))
                    .withEntity(table.getEntityReference())
                    .withEntityStatus(EntityStatus.APPROVED)
                    .withQualityExpectations(List.of(test.getEntityReference())));
    CreateDataContract withoutExpectations =
        new CreateDataContract()
            .withName(contract.getName())
            .withEntity(table.getEntityReference())
            .withEntityStatus(EntityStatus.APPROVED);

    assertThrows(
        ForbiddenException.class,
        () -> SdkClients.user2Client().dataContracts().createOrUpdate(withoutExpectations));

    TestSuite suite = client.testSuites().get(contract.getTestSuite().getId().toString(), "tests");
    assertEquals(
        List.of(test.getId()), suite.getTests().stream().map(EntityReference::getId).toList());
  }

  /** A PUT that may not create a contract does not put its test cases in a new suite. */
  @Test
  void testForbiddenPutCreateLeavesTheTestCasesSuites(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    TestCase test = rowCountTest(client, ns, table, "forbidden_create_tc");
    int suitesBefore = suitesOf(client, test);
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("forbidden_create"))
            .withEntity(table.getEntityReference())
            .withQualityExpectations(List.of(test.getEntityReference()));

    assertThrows(
        ForbiddenException.class,
        () -> SdkClients.user2Client().dataContracts().createOrUpdate(request));

    assertEquals(suitesBefore, suitesOf(client, test));
  }

  private Table createTable(TestNamespace ns) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(ns.prefix("table_" + ns.uniqueShortId()))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT))));
  }

  private static TestCase rowCountTest(
      OpenMetadataClient client, TestNamespace ns, Table table, String name) {
    return TestCaseBuilder.create(client)
        .name(ns.prefix(name))
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();
  }

  private static int suitesOf(OpenMetadataClient client, TestCase test) {
    List<TestSuite> suites =
        client.testCases().get(test.getId().toString(), "testSuites").getTestSuites();
    return suites == null ? 0 : suites.size();
  }
}
