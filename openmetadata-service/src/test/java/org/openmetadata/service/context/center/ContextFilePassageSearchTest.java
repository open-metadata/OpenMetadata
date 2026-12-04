package org.openmetadata.service.context.center;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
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
  void ranksTheChinesePassageContainingTheQueryFirst() {
    final String matchingText = "这个水库供应灌溉";
    final String text = "农田需要灌溉。 " + "Background material. ".repeat(120) + matchingText;

    final List<ContextFilePassage> matches = ContextFilePassageSearch.search(text, "水库", 2);
    assertEquals(1, matches.size());
    assertTrue(matches.getFirst().getText().contains(matchingText));

    final List<ContextFilePassage> ranked = ContextFilePassageSearch.search(text, "水库 灌溉", 2);
    assertEquals(2, ranked.size());
    assertTrue(ranked.getFirst().getText().contains(matchingText));
    assertEquals(0, ranked.getLast().getOffset());
    assertTrue(ranked.getFirst().getScore() > ranked.getLast().getScore());
  }

  @ParameterizedTest
  @ValueSource(strings = {"タカナ", "ひら"})
  void findsKanaInsideUnspacedJapaneseText(String query) {
    final String text = "カタカナとひらがなを読みます。";

    final List<ContextFilePassage> passages = ContextFilePassageSearch.search(text, query, 1);
    assertEquals(1, passages.size());
    assertEquals(text, passages.getFirst().getText());
  }

  @Test
  void findsTheKatakanaLoanwordInOnlyOneWindow() {
    final String matchingText = "データを確認します。";
    final String text = "テーブルを作成します。 " + "Background material. ".repeat(120) + matchingText;

    final List<ContextFilePassage> passages = ContextFilePassageSearch.search(text, "データ", 2);

    assertEquals(1, passages.size());
    final ContextFilePassage passage = passages.getFirst();
    assertTrue(passage.getText().endsWith(matchingText));
    assertEquals(text.substring(passage.getOffset()), passage.getText());
    assertEquals(text.length(), passage.getOffset() + passage.getLength());
  }

  @Test
  void keepsProlongedSoundMarksInsideLoanwords() {
    final String text = "コーヒーを飲みます。";
    final List<ContextFilePassage> passages = ContextFilePassageSearch.search(text, "コーヒー", 1);

    assertEquals(1, passages.size());
    assertEquals(text, passages.getFirst().getText());
    assertTrue(ContextFilePassageSearch.search("「コ」はカタカナです。", "コーヒー", 1).isEmpty());
  }

  @ParameterizedTest
  @CsvSource({"ガス, カ\u3099スを止めます。, カスタムを選びます。", "パン, パンを食べます。, ハンコを押します。"})
  void distinguishesKanaVoicing(String query, String matchingText, String otherText) {
    final List<ContextFilePassage> passages =
        ContextFilePassageSearch.search(matchingText, query, 1);

    assertEquals(1, passages.size());
    assertEquals(matchingText, passages.getFirst().getText());
    assertTrue(ContextFilePassageSearch.search(otherText, query, 1).isEmpty());
  }

  @ParameterizedTest
  @CsvSource({"ｶﾀｶﾅを読みます。, カタカナ", "ＳＱＬを実行します。, sql"})
  void matchesWidthVariants(String text, String query) {
    final List<ContextFilePassage> passages = ContextFilePassageSearch.search(text, query, 1);

    assertEquals(1, passages.size());
    assertEquals(text, passages.getFirst().getText());
    assertEquals(text.length(), passages.getFirst().getLength());
  }

  @Test
  void findsAnUnspacedMultiWordQueryWhenTheWordsAreSeparated() {
    final String text = "订单的状态码说明。";

    final List<ContextFilePassage> passages = ContextFilePassageSearch.search(text, "订单状态", 1);
    assertEquals(1, passages.size());
    assertEquals(text, passages.getFirst().getText());
  }

  @Test
  void findsHangulBeforeAnAttachedParticle() {
    final String text = "한국에서 일합니다.";
    final List<ContextFilePassage> passages = ContextFilePassageSearch.search(text, "한국", 1);

    assertEquals(1, passages.size());
    assertEquals(text, passages.getFirst().getText());
  }

  @Test
  void findsAdjacentLatinAndChineseTerms() {
    final String text = "ABC这个水库供应灌溉。";

    final List<ContextFilePassage> passages = ContextFilePassageSearch.search(text, "abc水库", 1);
    assertEquals(1, passages.size());
    assertEquals(passages, ContextFilePassageSearch.search(text, "abc 水库", 1));
    assertEquals(text, ContextFilePassageSearch.search(text, "abc", 1).getFirst().getText());
  }

  @Test
  void matchesAnIsolatedSupplementaryHanCharacter() {
    final String text = "𠮷。";

    final List<ContextFilePassage> passages = ContextFilePassageSearch.search(text, "𠮷", 1);
    assertEquals(1, passages.size());
    assertEquals(text, passages.getFirst().getText());
  }

  @Test
  void keepsSupplementaryHanCharactersWholeInBigrams() {
    final String text = "在𠮷野家吃饭。";

    final List<ContextFilePassage> passages = ContextFilePassageSearch.search(text, "𠮷野", 1);
    assertEquals(1, passages.size());
    assertEquals(text, passages.getFirst().getText());
    assertTrue(ContextFilePassageSearch.search(text, "𠮷", 1).isEmpty());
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
