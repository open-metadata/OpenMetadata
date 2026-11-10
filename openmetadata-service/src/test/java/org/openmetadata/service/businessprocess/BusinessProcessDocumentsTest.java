package org.openmetadata.service.businessprocess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.bytes;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.process;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.schema.type.BusinessProcessDocumentChanges;
import org.openmetadata.schema.type.BusinessProcessDocumentSummary;
import org.openmetadata.schema.type.BusinessProcessDraftSummary;
import org.openmetadata.schema.type.BusinessProcessPublicationStatus;
import org.openmetadata.service.businessprocess.BpmnDocumentReader.Parsed;
import org.openmetadata.service.businessprocess.BusinessProcessDocuments.Upload;

class BusinessProcessDocumentsTest {
  private static final Path MIWG = Path.of("src/test/resources/bpmn/miwg");
  private static final String ONE_TASK = process("<startEvent id=\"s\"/><task id=\"t\"/>");
  private static final String TWO_TASKS =
      process("<startEvent id=\"s\"/><task id=\"t\" name=\"Renamed\"/><task id=\"u\"/>");

  private static Parsed parsed(Upload upload) {
    return assertInstanceOf(Parsed.class, upload.read());
  }

  private static BusinessProcessDocumentSummary publishedWith(String sha256) {
    return new BusinessProcessDocumentSummary().withSha256(sha256).withSizeBytes(1);
  }

  private static BusinessProcessDraftSummary draftWith(String sha256, boolean linksChanged) {
    return new BusinessProcessDraftSummary().withSha256(sha256).withLinksChanged(linksChanged);
  }

  @ParameterizedTest
  @CsvSource({"A.1.0,5", "B.2.0,94", "C.4.0,40"})
  void stepCountCountsEventsActivitiesAndGateways(String file, int steps) throws IOException {
    Upload upload = Upload.of(Files.readAllBytes(MIWG.resolve(file + ".bpmn")));

    assertEquals(steps, parsed(upload).graph().stepCount());
  }

  @Test
  void dataElementsLanesAndParticipantsAreNotSteps() {
    Upload upload =
        Upload.of(
            bytes(
                process(
                    "<laneSet id=\"ls\"><lane id=\"L\"/></laneSet><startEvent id=\"s\"/>"
                        + "<subProcess id=\"sp\"><task id=\"t\"/></subProcess><exclusiveGateway id=\"g\"/>"
                        + "<callActivity id=\"c\"/><dataStoreReference id=\"store\"/><endEvent id=\"e\"/>")));

    assertEquals(6, parsed(upload).graph().stepCount());
  }

  @Test
  void theFirstPublishedSummaryIsRevisionOneAndAddsEverything() {
    Upload upload = Upload.of(bytes(ONE_TASK));

    BusinessProcessDocumentSummary summary =
        BusinessProcessDocuments.published(
            upload, parsed(upload), null, Optional.of(BpmnGraph.EMPTY));

    assertEquals(upload.sha256(), summary.getSha256());
    assertEquals(64, summary.getSha256().length());
    assertEquals(bytes(ONE_TASK).length, summary.getSizeBytes());
    assertEquals(1, summary.getRevision());
    assertEquals(2, summary.getStepCount());
    assertEquals(4, summary.getReaderVersion());
    assertEquals(
        new BusinessProcessDocumentChanges()
            .withElementsAdded(2)
            .withElementsRemoved(0)
            .withElementsChanged(0)
            .withFlowsAdded(0)
            .withFlowsRemoved(0)
            .withFlowsChanged(0),
        summary.getChanges());
  }

  @Test
  void theNextPublishedSummaryCountsUpAndDiffsAgainstTheOneItReplaces() {
    Upload first = Upload.of(bytes(ONE_TASK));
    Upload second = Upload.of(bytes(TWO_TASKS));
    BusinessProcessDocumentSummary previous =
        BusinessProcessDocuments.published(
            first, parsed(first), null, Optional.of(BpmnGraph.EMPTY));

    BusinessProcessDocumentSummary summary =
        BusinessProcessDocuments.published(
            second, parsed(second), previous, Optional.of(parsed(first).graph()));

    assertEquals(2, summary.getRevision());
    assertEquals(3, summary.getStepCount());
    assertEquals(
        new BusinessProcessDocumentChanges()
            .withElementsAdded(1)
            .withElementsRemoved(0)
            .withElementsChanged(1)
            .withFlowsAdded(0)
            .withFlowsRemoved(0)
            .withFlowsChanged(0),
        summary.getChanges());
  }

  @Test
  void aSummaryReplacingADocumentTheReaderCannotReadCountsUpAndSaysNothingOfChanges() {
    Upload first = Upload.of(bytes(ONE_TASK));
    Upload second = Upload.of(bytes(TWO_TASKS));
    BusinessProcessDocumentSummary previous =
        BusinessProcessDocuments.published(
            first, parsed(first), null, Optional.of(BpmnGraph.EMPTY));

    BusinessProcessDocumentSummary summary =
        BusinessProcessDocuments.published(second, parsed(second), previous, Optional.empty());

    assertEquals(2, summary.getRevision());
    assertEquals(3, summary.getStepCount());
    assertNull(summary.getChanges());
  }

  @Test
  void aDraftSummaryCarriesWhoSavedItAndWhen() {
    Upload upload = Upload.of(bytes(TWO_TASKS));

    BusinessProcessDraftSummary draft =
        BusinessProcessDocuments.draft(upload, parsed(upload), "ada", 1_700_000_000_000L);

    assertEquals(
        new BusinessProcessDraftSummary()
            .withSha256(upload.sha256())
            .withSizeBytes(bytes(TWO_TASKS).length)
            .withStepCount(3)
            .withSavedAt(1_700_000_000_000L)
            .withSavedBy("ada")
            .withLinksChanged(false),
        draft);
  }

  @Test
  void thePublishedDocumentStandsInForAMissingDraft() {
    BusinessProcessDocumentSummary published =
        new BusinessProcessDocumentSummary().withSha256("abc").withSizeBytes(120).withStepCount(4);

    assertEquals(
        new BusinessProcessDraftSummary()
            .withSha256("abc")
            .withSizeBytes(120)
            .withStepCount(4)
            .withSavedAt(42L)
            .withSavedBy("grace")
            .withLinksChanged(false),
        BusinessProcessDocuments.standIn(published, "grace", 42L));
  }

  @Test
  void publicationStatusFollowsThePublishedDocumentAndTheDraft() {
    assertEquals(
        BusinessProcessPublicationStatus.DRAFT, BusinessProcessDocuments.status(null, null));
    assertEquals(
        BusinessProcessPublicationStatus.DRAFT,
        BusinessProcessDocuments.status(null, draftWith("a", false)));
    assertEquals(
        BusinessProcessPublicationStatus.PUBLISHED,
        BusinessProcessDocuments.status(publishedWith("a"), null));
    assertEquals(
        BusinessProcessPublicationStatus.PUBLISHED,
        BusinessProcessDocuments.status(publishedWith("a"), draftWith("a", false)));
    assertEquals(
        BusinessProcessPublicationStatus.UNPUBLISHED_CHANGES,
        BusinessProcessDocuments.status(publishedWith("a"), draftWith("b", false)));
    assertEquals(
        BusinessProcessPublicationStatus.UNPUBLISHED_CHANGES,
        BusinessProcessDocuments.status(publishedWith("a"), draftWith("a", true)));
  }

  @Test
  void onlyADraftThePublicAlreadyHasIsAPublishedDraft() {
    assertFalse(BusinessProcessDocuments.isPublishedDraft(null, draftWith("a", false)));
    assertTrue(
        BusinessProcessDocuments.isPublishedDraft(publishedWith("a"), draftWith("a", false)));
    assertFalse(
        BusinessProcessDocuments.isPublishedDraft(publishedWith("a"), draftWith("a", true)));
  }

  @Test
  void textIsDecodedByTheDeclaredEncodingWithoutAByteOrderMark() {
    String latin = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><a name=\"klären\"/>";

    assertEquals(
        latin,
        BusinessProcessDocuments.text(latin.getBytes(StandardCharsets.ISO_8859_1), "ISO-8859-1"));
    assertEquals(
        "<a/>", BusinessProcessDocuments.text("﻿<a/>".getBytes(StandardCharsets.UTF_8), "UTF-8"));
    assertEquals(
        "<a/>", BusinessProcessDocuments.text("<a/>".getBytes(StandardCharsets.UTF_16), "UTF-16"));
    assertEquals(
        "<a name=\"é\"/>",
        BusinessProcessDocuments.text(
            "<a name=\"é\"/>".getBytes(StandardCharsets.UTF_8), "no-such-charset"));
  }

  @ParameterizedTest
  @CsvSource({"UTF-16LE", "UTF-16BE"})
  void aUtf16DocumentWithoutAByteOrderMarkIsReadBackAsTheReaderDecodedIt(String charset) {
    String xml =
        process("<task id=\"t\" name=\"Klären\"/>")
            .replace("<?xml version=\"1.0\"?>", "<?xml version=\"1.0\" encoding=\"UTF-16\"?>");
    byte[] bytes = xml.getBytes(java.nio.charset.Charset.forName(charset));

    Parsed parsed = parsed(Upload.of(bytes));

    assertEquals("Klären", parsed.graph().nodes().getFirst().name());
    assertEquals(xml, BusinessProcessDocuments.text(bytes, parsed.facts().encoding()));
  }
}
