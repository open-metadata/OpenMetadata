package org.openmetadata.service.context.center;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.ContextFileTextResponse;
import org.openmetadata.schema.entity.data.ContextFile;

class ContextFileTextServiceTest {
  private static final String TEXT = "a😀b😀c";
  private final ContextFile file = new ContextFile().withName("Extracted text");

  @Test
  void movesTheStartBeforeASplitSurrogatePair() {
    final ContextFileTextResponse slice = ContextFileTextService.slice(file, TEXT, 2, 2);

    assertEquals(1, slice.getOffset());
    assertEquals("😀", slice.getText());
  }

  @Test
  void movesTheEndBeforeASplitSurrogatePair() {
    final ContextFileTextResponse slice = ContextFileTextService.slice(file, TEXT, 3, 2);

    assertEquals(3, slice.getOffset());
    assertEquals("b", slice.getText());
  }

  @Test
  void clampsAnOffsetBeyondTheEndOfTheText() {
    final ContextFileTextResponse slice =
        ContextFileTextService.slice(file, TEXT, Integer.MAX_VALUE, 2);

    assertEquals(TEXT.length(), slice.getOffset());
    assertEquals(TEXT.length(), slice.getTotalChars());
    assertEquals("", slice.getText());
  }
}
