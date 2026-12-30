package org.openmetadata.service.search.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.ContextFileContent;
import org.openmetadata.service.jdbi3.ContextFileRepository;

class ContextFileBodyTextContributorTest {
  private final ContextFileRepository repository =
      mock(ContextFileRepository.class, CALLS_REAL_METHODS);
  private final ContextFileBodyTextContributor contributor =
      new ContextFileBodyTextContributor(() -> repository);

  @Test
  void usesTheFullCurrentSnapshot() {
    final String text = "background ".repeat(20_000) + "Snapshot-only fact.";
    final ContextFile file =
        new ContextFile()
            .withId(UUID.randomUUID())
            .withHeadContentId(UUID.randomUUID().toString())
            .withExtractedText("Stored copy");
    doReturn(
            new ContextFileContent()
                .withContextFile(file.getEntityReference())
                .withExtractedText(text))
        .when(repository)
        .getContentById(file.getHeadContentId());

    assertEquals(text, contributor.extractor().extract(file));
  }

  @Test
  void usesStoredTextWhenThereIsNoSnapshot() {
    final ContextFile file = new ContextFile().withExtractedText("Stored copy");
    assertEquals(file.getExtractedText(), contributor.extractor().extract(file));
  }

  @Test
  void suppliesNoBodyForBlankExtractedText() {
    final ContextFile file = new ContextFile().withExtractedText(" \n\t");
    assertEquals("", contributor.extractor().extract(file));
  }
}
