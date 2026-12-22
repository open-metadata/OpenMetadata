package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.it.tests.ChangeRequestITSupport.awaitOpenApprovalTask;
import static org.openmetadata.it.tests.ChangeRequestITSupport.deployHookWorkflow;
import static org.openmetadata.it.tests.ChangeRequestITSupport.deployHookWorkflowFor;
import static org.openmetadata.it.tests.ChangeRequestITSupport.deployWorkflowAssigning;
import static org.openmetadata.it.tests.ChangeRequestITSupport.filterScopedTo;
import static org.openmetadata.it.tests.ChangeRequestITSupport.onlyPendingRequest;
import static org.openmetadata.it.tests.ChangeRequestITSupport.resolveAs;
import static org.openmetadata.it.tests.ChangeRequestITSupport.sendAsAdmin;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.createRequest;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.glossary;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.op;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.patch;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.patchDocument;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.property;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.regulatoryScope;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.removeOp;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.term;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.withStored;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.approval.ChangeRequestService;

// The Enforce workflow it deploys receives the events of every glossary term, so the class runs
// alone instead of beside the shared-lane tests.
@Execution(ExecutionMode.SAME_THREAD)
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class GlossaryTermPropertiesApprovalIT {
  private static final String VALUES_ONLY = "\"propertyValues\"";
  private static final String EDITED_VALUES = "{\"regulatoryScope\":[\"CCPA\"]}";

  @Test
  void aPatchOfPropertyValuesIsHeldLikeAnyOtherGovernedTermEdit(TestNamespace ns) {
    Glossary glossary = glossary(ns, "approval", null);
    GlossaryTerm term =
        term(
            glossary,
            null,
            "Governed",
            List.of(regulatoryScope()),
            Map.of("regulatoryScope", List.of("GDPR")));
    deployHookWorkflowFor(
        ns,
        Entity.GLOSSARY_TERM,
        "\"propertyValues\",\"propertyDefinitions\"",
        "",
        filterScopedTo(Entity.GLOSSARY_TERM, term.getFullyQualifiedName()));

    patch(
        SdkClients.adminClient(), term, op("add", "/propertyValues/regulatoryScope", "[\"CCPA\"]"));

    assertEquals(List.of("GDPR"), withStored(term).getPropertyValues().get("regulatoryScope"));
    ChangeRequest held = onlyPendingRequest(term.getId());
    assertTrue(
        held.getActiveRevision().getOps().stream()
            .anyMatch(operation -> operation.getField().startsWith("propertyValues")),
        held.getActiveRevision().getOps().toString());
  }

  @Test
  void aGlossaryLevelDefinitionChangeIsHeldWhenAWorkflowGatesTheGlossary(TestNamespace ns) {
    Glossary glossary = glossary(ns, "heldglossary", null);
    deployHookWorkflow(
        ns, "\"propertyDefinitions\"", "", filterScopedTo(glossary.getFullyQualifiedName()));

    SdkClients.adminClient()
        .glossaries()
        .patch(
            glossary.getId().toString(),
            patchDocument(
                op(
                    "add",
                    "/propertyDefinitions",
                    JsonUtils.pojoToJson(List.of(regulatoryScope().withInheritable(null))))));

    Glossary stored =
        SdkClients.adminClient()
            .glossaries()
            .get(glossary.getId().toString(), "propertyDefinitions");
    assertTrue(
        nullOrEmpty(stored.getPropertyDefinitions()),
        "the definition waits for approval: " + stored.getPropertyDefinitions());
    ChangeRequest held = onlyPendingRequest(glossary.getId());
    assertTrue(
        held.getActiveRevision().getOps().stream()
            .anyMatch(operation -> operation.getField().startsWith("propertyDefinitions")),
        held.getActiveRevision().getOps().toString());
  }

  @Test
  void aPutThatChangesPropertyValuesIsHeld(TestNamespace ns) throws Exception {
    GlossaryTerm term = governedTermWithGdpr(ns, "putheld");
    CreateGlossaryTerm put =
        createRequest(
            glossaryOf(term),
            null,
            term.getName(),
            null,
            Map.of("regulatoryScope", List.of("GDPR", "CCPA")));

    HttpResponse<String> response =
        sendAsAdmin("PUT", "/v1/glossaryTerms", "application/json", JsonUtils.pojoToJson(put));

    assertEquals(202, response.statusCode(), response.body());
    assertEquals(List.of("GDPR"), withStored(term).getPropertyValues().get("regulatoryScope"));
    assertHoldsValueChange(term);
  }

  @Test
  void aCsvRowThatChangesPropertyValuesIsHeld(TestNamespace ns) {
    GlossaryTerm term = governedTermWithGdpr(ns, "csvheld");
    String glossaryName = glossaryOf(term).getName();
    List<List<String>> rows =
        csvRows(SdkClients.adminClient().glossaries().exportCsv(glossaryName, true));
    int propertiesColumn = rows.getFirst().indexOf("properties");
    rows.stream()
        .skip(1)
        .filter(row -> row.get(1).equals(term.getName()))
        .forEach(row -> row.set(propertiesColumn, "regulatoryScope:GDPR|CCPA"));

    CsvImportResult result =
        JsonUtils.readValue(
            SdkClients.adminClient().glossaries().importCsv(glossaryName, csvOf(rows), false, true),
            CsvImportResult.class);

    assertEquals(1, result.getNumberOfRowsPendingApproval(), JsonUtils.pojoToJson(result));
    assertEquals(List.of("GDPR"), withStored(term).getPropertyValues().get("regulatoryScope"));
    assertHoldsValueChange(term);
  }

  @Test
  void aHeldValueChangeCannotBeApprovedAfterItsPropertyWasDeleted(TestNamespace ns) {
    GlossaryTerm term = termWithHeldValueChange(ns, "deletedmeanwhile");
    ChangeRequest held = onlyPendingRequest(term.getId());
    Task task = awaitOpenApprovalTask(term.getFullyQualifiedName());

    patch(SdkClients.adminClient(), term, removeOp("/propertyDefinitions/0"));
    ConflictException refused = assertApprovalRefused(task, held);

    assertTrue(refused.getMessage().contains("can no longer be applied"), refused.getMessage());
    assertTrue(nullOrEmpty(withStored(term).getPropertyDefinitions()));
    assertNull(withStored(term).getPropertyValues());
    assertNotNull(ChangeRequestService.get(held.getId()).getStatusReason());
  }

  @Test
  void aHeldValueChangeCannotBeApprovedAfterAnotherPropertyBecameRequired(TestNamespace ns) {
    GlossaryTerm term = termWithHeldValueChange(ns, "requiredmeanwhile");
    ChangeRequest held = onlyPendingRequest(term.getId());
    Task task = awaitOpenApprovalTask(term.getFullyQualifiedName());

    SdkClients.adminClient()
        .glossaries()
        .patch(
            glossaryOf(term).getId().toString(),
            patchDocument(
                op(
                    "add",
                    "/propertyDefinitions",
                    JsonUtils.pojoToJson(
                        List.of(
                            property("dataClass", GlossaryTermPropertyDatatype.STRING)
                                .withRequired(true))))));
    ConflictException refused = assertApprovalRefused(task, held);

    assertTrue(refused.getMessage().contains("can no longer be applied"), refused.getMessage());
    assertTrue(refused.getMessage().contains("dataClass"), refused.getMessage());
    assertNull(withStored(term).getPropertyValues());
  }

  private static GlossaryTerm governedTermWithGdpr(TestNamespace ns, String prefix) {
    GlossaryTerm term =
        term(
            glossary(ns, prefix, null),
            null,
            "Governed",
            List.of(regulatoryScope()),
            Map.of("regulatoryScope", List.of("GDPR")));
    deployHookWorkflowFor(
        ns,
        Entity.GLOSSARY_TERM,
        VALUES_ONLY,
        "",
        filterScopedTo(Entity.GLOSSARY_TERM, term.getFullyQualifiedName()));
    return term;
  }

  // Only the values are gated, so a test can still change the definitions while the value change
  // waits. The term stores no value yet, so nothing the later edits touch moves under the request.
  private static GlossaryTerm termWithHeldValueChange(TestNamespace ns, String prefix) {
    GlossaryTerm term =
        term(glossary(ns, prefix, null), null, "Governed", List.of(regulatoryScope()), null);
    deployWorkflowAssigning(
        ns,
        Entity.GLOSSARY_TERM,
        VALUES_ONLY,
        "",
        filterScopedTo(Entity.GLOSSARY_TERM, term.getFullyQualifiedName()),
        SharedEntities.get().USER1_REF);
    patch(SdkClients.adminClient(), term, op("add", "/propertyValues", EDITED_VALUES));
    return term;
  }

  private static ConflictException assertApprovalRefused(Task task, ChangeRequest held) {
    return assertThrows(
        ConflictException.class,
        () ->
            resolveAs(
                SdkClients.user1Client(),
                task,
                "approve",
                TaskResolutionType.Approved,
                held.getActiveRevisionNumber()));
  }

  private static void assertHoldsValueChange(GlossaryTerm term) {
    ChangeRequest held = onlyPendingRequest(term.getId());
    assertTrue(
        held.getActiveRevision().getOps().stream()
            .anyMatch(operation -> operation.getField().startsWith("propertyValues")),
        held.getActiveRevision().getOps().toString());
  }

  private static Glossary glossaryOf(GlossaryTerm term) {
    return SdkClients.adminClient().glossaries().get(term.getGlossary().getId().toString());
  }

  private static List<List<String>> csvRows(String csv) {
    try {
      return CSVFormat.DEFAULT.parse(new StringReader(csv)).getRecords().stream()
          .map(CSVRecord::toList)
          .<List<String>>map(ArrayList::new)
          .toList();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String csvOf(List<List<String>> rows) {
    StringWriter writer = new StringWriter();
    try (CSVPrinter printer = new CSVPrinter(writer, CSVFormat.DEFAULT)) {
      for (List<String> row : rows) {
        printer.printRecord(row);
      }
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    return writer.toString();
  }
}
