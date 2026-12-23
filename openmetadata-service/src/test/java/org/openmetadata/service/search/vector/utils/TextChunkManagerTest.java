package org.openmetadata.service.search.vector.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.BitSet;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class TextChunkManagerTest {
  private static final String JAPANESE = "毎朝市場を訪れ、季節の野菜や果物を選びます。帰宅したら家族と一緒に夕食の準備をします。";
  private static final String MIXED_RUN_PREFIX = JAPANESE.repeat(12).substring(0, 379);
  private static final String IMAGE_DATA_URI = "data:image/png;base64," + "QUJD".repeat(25_600);
  private static final Pattern GRAPHEME = Pattern.compile("\\X");
  private static final Pattern UNSPACED_SCRIPT =
      Pattern.compile(
          "[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsThai}\\p{IsLao}\\p{IsKhmer}\\p{IsMyanmar}]");

  @Test
  void keepsLongChineseRunsAndSplitsAfterASupplementaryHanGrapheme() {
    String prose = "清晨的街道渐渐热闹起来。居民沿着河岸散步，商贩在路边摆好新鲜的蔬菜。";
    String first = prose.repeat(13).substring(0, 379) + "𠮷";
    String source = first + "祥街上的店铺也陆续开门。" + prose.repeat(10);
    List<String> chunks = TextChunkManager.chunk(source);

    assertEquals(first, chunks.getFirst());
    assertTrue(chunks.stream().allMatch(chunk -> graphemes(chunk).size() <= 380));
    assertLosslessChunks(source, chunks);
  }

  @Test
  void groupsAsciiAndIdeographicSpaceInsideJapaneseRuns() {
    String prefix = "event ".repeat(376) + "処理DATA_42\u3000R2を";
    String source = prefix + "開始します。" + JAPANESE.repeat(12);
    List<String> chunks = TextChunkManager.chunk(source);

    assertEquals(prefix, chunks.getFirst());
    assertLosslessChunks(source, chunks);
  }

  @Test
  void keepsThaiMarksWithTheirBaseAtTheChunkBoundary() {
    String prefix = "note ".repeat(379) + "กิ่";
    String source = prefix + "งไม้ไหวเบาๆเมื่อมีลมพัดผ่านสวนในตอนเช้า".repeat(26);
    List<String> chunks = TextChunkManager.chunk(source);

    assertEquals(prefix, chunks.getFirst());
    assertLosslessChunks(source, chunks);
  }

  @Test
  void preservesSpacedChunksAndOnlyDropsLongRunsWithoutUnspacedScript() {
    String english = "The evening train crosses the river before stopping at the station. ";
    String base64 =
        Base64.getEncoder().encodeToString(english.repeat(8).getBytes(StandardCharsets.UTF_8));
    String url = "https://example.test/updates/" + "report-2026/".repeat(60);
    String corpus =
        "\t"
            + english.repeat(92)
            + "\r\n"
            + "x".repeat(599)
            + " "
            + "y".repeat(600)
            + " "
            + "z".repeat(601)
            + " first\u00A0last "
            + base64
            + " "
            + url;
    for (String spaced : List.of(english.repeat(92), corpus, "alpha\u00A0beta\u3000gamma\tend")) {
      assertEquals(legacyChunks(spaced), TextChunkManager.chunk(spaced));
    }

    String japanese = JAPANESE.repeat(18);
    List<String> mixed = TextChunkManager.chunk(base64 + " " + japanese + " " + url);
    assertLosslessChunks(japanese, mixed);
  }

  @Test
  void omissionsInsideASplitRunKeepBothChunkBoundaries() {
    String run = JAPANESE.repeat(12).substring(0, 480);
    String source = "\t " + run + "\n";
    List<String> chunks = TextChunkManager.chunk(source);
    BitSet omissions = new BitSet();
    omissions.set(2 + 374, 2 + 388);

    assertEquals(List.of(run.substring(0, 380), run.substring(380)), chunks);
    assertEquals(
        List.of(chunks.getFirst().substring(0, 374), chunks.getLast().substring(8)),
        TextChunkManager.chunk(source, omissions));
  }

  @Test
  void dropsAnInlineDataUriWithoutLosingJapanese() {
    final String source = MIXED_RUN_PREFIX + IMAGE_DATA_URI + JAPANESE;
    final List<String> chunks = TextChunkManager.chunk(source);

    assertTrue(chunks.stream().allMatch(chunk -> chunk.length() < 1_000), "Inline URI leaked");
    assertLosslessChunks(MIXED_RUN_PREFIX + JAPANESE, chunks);
    assertTrue(TextChunkManager.hasChangedChunks(source));
  }

  @Test
  void omissionsAfterAnInlineDataUriKeepTheCleanChunkBoundaries() {
    final String source = MIXED_RUN_PREFIX + IMAGE_DATA_URI + JAPANESE;
    final int suffixStart = source.length() - JAPANESE.length();
    final BitSet omissions = new BitSet();
    omissions.set(suffixStart, suffixStart + 3);

    final List<String> chunks = TextChunkManager.chunk(source);
    final List<String> withoutOmissions = TextChunkManager.chunk(MIXED_RUN_PREFIX + JAPANESE);
    assertTrue(withoutOmissions.equals(chunks), "Inline URI shifted the chunk boundary");
    assertEquals(
        List.of(MIXED_RUN_PREFIX, chunks.getLast().substring(2)),
        TextChunkManager.chunk(source, omissions));
  }

  @Test
  void keeps599CodeUnitsAndDrops600CodeUnitsInTheSameMixedRun() {
    final String retained = "x".repeat(597) + "🙂";
    final String dropped = retained + "x";

    assertEquals(
        List.of("図" + retained + "右左"),
        TextChunkManager.chunk("図" + retained + "右" + dropped + "左"));
  }

  private static List<String> legacyChunks(String source) {
    List<String> words =
        Pattern.compile("\\s+")
            .splitAsStream(source.trim())
            .filter(word -> word.length() < 600)
            .toList();
    List<String> chunks = new ArrayList<>();
    for (int first = 0; first < words.size(); first += 380) {
      chunks.add(
          String.join(" ", words.subList(first, Math.min(first + 380, words.size()))).trim());
    }
    return chunks.isEmpty() ? List.of("") : chunks;
  }

  private static void assertLosslessChunks(String source, List<String> chunks) {
    List<String> actual = new ArrayList<>();
    for (String chunk : chunks) {
      assertTrue(unitCount(chunk) <= 380);
      actual.addAll(graphemes(chunk.replaceAll("\\s+", "")));
    }
    assertEquals(graphemes(source.replaceAll("\\s+", "")), actual);
  }

  private static List<String> graphemes(String text) {
    return GRAPHEME.matcher(text).results().map(MatchResult::group).toList();
  }

  private static int unitCount(String chunk) {
    int units = 0;
    for (String run : chunk.split("\\s+")) {
      boolean startsOtherGroup = true;
      for (String grapheme : graphemes(run)) {
        boolean isUnspaced = UNSPACED_SCRIPT.matcher(grapheme).find();
        if (isUnspaced || startsOtherGroup) {
          units++;
        }
        startsOtherGroup = isUnspaced;
      }
    }
    return units;
  }

  @Test
  void testNullInputReturnsSingleBlankChunk() {
    List<String> result = TextChunkManager.chunk(null);
    assertEquals(1, result.size());
    assertEquals("", result.get(0));
  }

  @Test
  void testEmptyInputReturnsSingleBlankChunk() {
    List<String> result = TextChunkManager.chunk("");
    assertEquals(1, result.size());
    assertEquals("", result.get(0));
  }

  @Test
  void testWhitespaceInputReturnsSingleBlankChunk() {
    List<String> result = TextChunkManager.chunk("     ");
    assertEquals(1, result.size());
    assertEquals("", result.get(0));
  }

  @Test
  void testSingleShortChunk() {
    String text = "foo bar baz";
    List<String> result = TextChunkManager.chunk(text);
    assertEquals(1, result.size());
    assertEquals("foo bar baz", result.get(0));
  }

  @Test
  void testSplitsIntoMultipleChunksByWordLimit() {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < 800; i++) {
      sb.append("word").append(" ");
    }
    List<String> result = TextChunkManager.chunk(sb.toString());
    assertEquals(3, result.size());
    assertEquals(380, result.get(0).split("\\s+").length);
    assertEquals(380, result.get(1).split("\\s+").length);
    assertEquals(40, result.get(2).split("\\s+").length);
  }

  @Test
  void testSkipsLongTokens() {
    String normal = "foo";
    String longToken = "x".repeat(601);
    String input = String.join(" ", normal, longToken, normal, normal);
    List<String> result = TextChunkManager.chunk(input);
    assertEquals(1, result.size());
    assertEquals("foo foo foo", result.get(0));
  }

  @Test
  void testHandlesTextWithExactlyWordLimit() {
    StringBuilder sb = new StringBuilder();
    sb.append("a ".repeat(380));
    String input = sb.toString();
    List<String> result = TextChunkManager.chunk(input);
    assertEquals(1, result.size());
    assertEquals(380, result.get(0).split("\\s+").length);
  }

  @Test
  void testTrimsResultingChunks() {
    String input = "   hello   world   ";
    List<String> result = TextChunkManager.chunk(input);
    assertEquals(1, result.size());
    assertEquals("hello world", result.get(0));
  }

  @Test
  void testAllTokensTooLongReturnsFallbackChunk() {
    String s = "a".repeat(601) + " " + "b".repeat(601) + " " + "c".repeat(601);
    List<String> chunks = TextChunkManager.chunk(s);
    assertEquals(1, chunks.size());
    assertEquals("", chunks.get(0));
  }

  @Test
  void omissionsKeepAnEmptyChunkAtTheOriginalOrdinal() {
    String first = "text ".repeat(379);
    String omitted = "x ".repeat(381);
    String source = "\t" + first + omitted + "tail";
    BitSet omissions = new BitSet();
    omissions.set(1 + first.length(), source.length() - "tail".length());

    assertEquals(
        List.of(first.stripTrailing(), "", "tail"), TextChunkManager.chunk(source, omissions));
  }

  @Test
  void testChunkHandlesVeryLongText() {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < 5000; i++) sb.append("token").append(" ");
    List<String> result = TextChunkManager.chunk(sb.toString());

    assertEquals(14, result.size());
    for (int i = 0; i < 13; i++) {
      assertEquals(
          380, result.get(i).split("\\s+").length, "Chunk " + i + " should have 380 words");
    }
    assertEquals(60, result.get(13).split("\\s+").length, "Last chunk should have 60 words");
  }

  @Test
  void testComputeFingerprint() {
    String fingerprint = TextChunkManager.computeFingerprint("hello world");
    assertFalse(fingerprint.isEmpty());
    assertEquals(fingerprint, TextChunkManager.computeFingerprint("hello world"));
  }

  @Test
  void testComputeFingerprintNullAndEmpty() {
    assertEquals("", TextChunkManager.computeFingerprint(null));
    assertEquals("", TextChunkManager.computeFingerprint(""));
  }
}
