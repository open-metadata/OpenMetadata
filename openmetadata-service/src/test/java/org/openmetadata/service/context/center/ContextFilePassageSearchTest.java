package org.openmetadata.service.context.center;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.ContextFilePassage;

class ContextFilePassageSearchTest {
  @Test
  void ranksThePassageMatchingBothQueryTermsFirst() {
    final String text =
        "Irrigation limits. "
            + "Background material. ".repeat(120)
            + "The reservoir supplies irrigation. Irrigation expands in summer.";

    final List<ContextFilePassage> passages =
        ContextFilePassageSearch.search(text, "reservoir irrigation irrigation", 2);

    assertEquals(2, passages.size());
    assertTrue(passages.getFirst().getText().contains("The reservoir"));
    assertEquals(0, passages.getLast().getOffset());
    assertTrue(passages.getFirst().getScore() > passages.getLast().getScore());
    assertEquals(
        passages,
        ContextFilePassageSearch.search(text, "irrigation reservoir", 2),
        "repeated query terms must not change the ranking");
    assertEquals(
        passages.subList(0, 1), ContextFilePassageSearch.search(text, "reservoir irrigation", 1));
  }

  @Test
  void prefersAParagraphBoundaryNearTheWindowEnd() {
    final String paragraph = "Reservoir " + "filler ".repeat(158) + "ends.\n\n";
    final String text = paragraph + "Other material. ".repeat(90);

    final ContextFilePassage passage =
        ContextFilePassageSearch.search(text, "reservoir", 1).getFirst();

    assertEquals(0, passage.getOffset());
    assertEquals(paragraph.length(), passage.getLength());
    assertEquals(paragraph, passage.getText());
  }

  @Test
  void usesASentenceBoundaryWhenThereIsNoParagraphBreak() {
    final String sentence = "Reservoir " + "filler ".repeat(158) + "ends. ";
    final String text = sentence + "Background " + "material ".repeat(160) + "continues.";

    final ContextFilePassage passage =
        ContextFilePassageSearch.search(text, "reservoir", 1).getFirst();

    assertEquals(sentence, passage.getText());
  }

  @Test
  void keepsOnlyTheBestOfTwoOverlappingMatches() {
    final String text =
        "filler ".repeat(152)
            + "reservoir "
            + "filler ".repeat(29)
            + "reservoir reservoir "
            + "filler ".repeat(132);

    final List<ContextFilePassage> passages =
        ContextFilePassageSearch.search(text, "reservoir", 10);

    assertEquals(1, passages.size());
    final ContextFilePassage best = passages.getFirst();
    assertTrue(best.getOffset() > 0);
    assertTrue(best.getText().contains("reservoir reservoir"));
    assertEquals(
        text.substring(best.getOffset(), best.getOffset() + best.getLength()), best.getText());
  }

  @Test
  void searchesTheEndOfAMillionCharFile() {
    final String text = "xxxx ".repeat(199_996) + "A unique checkpoint.";
    assertEquals(1_000_000, text.length());

    final ContextFilePassage passage =
        ContextFilePassageSearch.search(text, "checkpoint", 1).getFirst();

    assertTrue(passage.getOffset() > 998_000);
    assertTrue(passage.getText().endsWith("A unique checkpoint."));
    assertEquals(text.length(), passage.getOffset() + passage.getLength());
  }

  @Test
  void foldsAccentsAndCaseWithoutChangingExtractedText() {
    final String text = "A CAFÉ and São Paulo. An emoji 😀 before Cafe\u0301.";

    final ContextFilePassage passage = ContextFilePassageSearch.search(text, "CAFE", 1).getFirst();

    assertEquals(text, passage.getText());
    assertEquals(text.length(), passage.getLength());
    assertEquals(text, ContextFilePassageSearch.search(text, "sao", 1).getFirst().getText());
  }

  @Test
  void returnsNoMatchesForSingleCharacterTermsAndEmptyText() {
    assertTrue(ContextFilePassageSearch.search("a b cat", "a b", 5).isEmpty());
    assertTrue(ContextFilePassageSearch.search("cat", "dog", 5).isEmpty());
    assertTrue(ContextFilePassageSearch.search("", "cat", 5).isEmpty());
  }
}
