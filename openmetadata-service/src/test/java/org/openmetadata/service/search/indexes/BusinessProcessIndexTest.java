package org.openmetadata.service.search.indexes;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.schema.type.BusinessProcessDocumentSummary;
import org.openmetadata.schema.type.BusinessProcessDraftSummary;

class BusinessProcessIndexTest {
  private static Map<String, Object> indexed(
      BusinessProcessDocumentSummary document, BusinessProcessDraftSummary draft) {
    BusinessProcess process =
        new BusinessProcess()
            .withId(UUID.randomUUID())
            .withName("orders")
            .withUpdatedAt(1_000L)
            .withUpdatedBy("admin")
            .withDocument(document)
            .withDraft(draft);
    return new BusinessProcessIndex(process).buildSearchIndexDocInternal(new HashMap<>());
  }

  private static BusinessProcessDraftSummary draft(int steps) {
    return new BusinessProcessDraftSummary()
        .withStepCount(steps)
        .withSavedAt(2_000L)
        .withSavedBy("editor");
  }

  @Test
  void aPublishedProcessShowsEveryReaderThePublishedStepCountNotTheDraftsOne() {
    Map<String, Object> doc =
        indexed(new BusinessProcessDocumentSummary().withStepCount(4).withRevision(1), draft(9));

    assertEquals(4, doc.get("stepCount"));
    assertEquals(true, doc.get("published"));
  }

  @Test
  void aProcessNeverPublishedShowsTheStepCountOfItsDraft() {
    assertEquals(9, indexed(null, draft(9)).get("stepCount"));
  }

  @Test
  void aProcessWithNeitherHasNoSteps() {
    assertEquals(0, indexed(null, null).get("stepCount"));
  }
}
