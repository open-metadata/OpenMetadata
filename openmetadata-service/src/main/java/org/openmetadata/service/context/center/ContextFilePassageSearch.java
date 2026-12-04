package org.openmetadata.service.context.center;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.openmetadata.schema.api.data.ContextFilePassage;

public final class ContextFilePassageSearch {
  private static final int WINDOW_SIZE = 1200;
  private static final int OVERLAP = 200;
  private static final int END_LOOKBACK = 160;
  private static final int START_LOOKBACK = 80;
  private static final double BM25_K1 = 1.2;
  private static final double BM25_B = 0.75;
  private static final Pattern PARAGRAPH_END = Pattern.compile("\\R\\h*\\R");
  private static final String SENTENCE_CLOSERS = "[\"'”’»）)」』]{0,3}";
  private static final Pattern SENTENCE_END =
      Pattern.compile(
          "[.!?]" + SENTENCE_CLOSERS + "\\s|[。！？]" + SENTENCE_CLOSERS + "\\s?",
          Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern WHITESPACE = Pattern.compile("\\s", Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern FOLDABLE_MARKS =
      Pattern.compile(
          "([\\p{L}&&[\\p{IsLatin}\\p{IsGreek}\\p{IsCyrillic}\\p{IsArabic}\\p{IsHebrew}]])\\p{M}++");
  private static final Map<String, String> LETTER_FOLDS =
      Map.of(
          "ł", "l", "ø", "o", "æ", "ae", "œ", "oe", "ß", "ss", "đ", "d", "ð", "d", "þ", "th", "ħ",
          "h", "ı", "i");
  private static final Pattern FOLDABLE_LETTERS =
      Pattern.compile("[" + String.join("", LETTER_FOLDS.keySet()) + "]");
  // The prolonged sound mark has script Common and belongs in kana runs.
  private static final String CJK_CHARACTERS =
      "\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}\\x{30FC}";
  private static final String SOUTHEAST_ASIAN_LETTERS =
      "[\\p{L}&&[\\p{IsThai}\\p{IsLao}\\p{IsKhmer}\\p{IsMyanmar}]]";
  private static final String BIGRAM_BASE =
      "[" + CJK_CHARACTERS + SOUTHEAST_ASIAN_LETTERS + "&&[^\\p{M}]]";
  private static final String WORD_NON_DIGIT =
      "[\\p{L}\\p{N}\\p{M}&&[^\\p{Nd}" + BIGRAM_BASE + "]]";
  private static final String NUMBER = "\\p{Nd}++(?:[.,]\\p{Nd}++)*+";
  private static final String BIGRAM_GROUP = "bigram";
  private static final Pattern TERM =
      Pattern.compile(
          "(?<"
              + BIGRAM_GROUP
              + ">(?:"
              + BIGRAM_BASE
              + "\\p{M}*+)++)|(?:"
              + WORD_NON_DIGIT
              + "++|"
              + NUMBER
              + ")++");

  private ContextFilePassageSearch() {}

  /** Ranks windows in extracted text. Offsets point into the original UTF-16 string. */
  public static List<ContextFilePassage> search(String text, String query, int limit) {
    final Set<String> queryTerms = new HashSet<>();
    forEachTerm(foldForSearch(query == null ? "" : query), queryTerms::add);
    final List<ContextFilePassage> passages =
        nullOrEmpty(text) || queryTerms.isEmpty() || limit <= 0
            ? List.of()
            : selectPassages(
                text, rankWindows(measureWindows(text, queryTerms)), queryTerms, limit);
    return passages;
  }

  private static List<Window> measureWindows(String text, Set<String> queryTerms) {
    final List<Window> windows = new ArrayList<>();
    int start = 0;
    while (start < text.length()) {
      final int end =
          text.length() - start <= WINDOW_SIZE
              ? text.length()
              : boundaryBefore(text, start + WINDOW_SIZE, END_LOOKBACK);
      windows.add(measureWindow(text, start, end, queryTerms));
      start = end == text.length() ? end : boundaryBefore(text, end - OVERLAP, START_LOOKBACK);
    }
    return windows;
  }

  private static Window measureWindow(String text, int start, int end, Set<String> queryTerms) {
    final Map<String, Integer> matches = new LinkedHashMap<>();
    final int wordCount =
        forEachTerm(
            foldForSearch(text.substring(start, end)),
            term -> {
              if (queryTerms.contains(term)) {
                matches.merge(term, 1, Integer::sum);
              }
            });
    return new Window(start, end, wordCount, matches);
  }

  private static int boundaryBefore(String text, int target, int lookback) {
    final int lower = target - lookback;
    int boundary = lastMatchEnd(PARAGRAPH_END, text, lower, target);
    if (boundary < 0) {
      boundary = lastMatchEnd(SENTENCE_END, text, lower, target);
    }
    if (boundary < 0) {
      boundary = lastMatchEnd(WHITESPACE, text, lower, target);
    }
    if (boundary < 0) {
      boundary = Character.isLowSurrogate(text.charAt(target)) ? target - 1 : target;
    }
    return boundary;
  }

  private static int lastMatchEnd(Pattern pattern, String text, int lower, int upper) {
    final Matcher matcher = pattern.matcher(text).region(lower, upper);
    int end = -1;
    while (matcher.find()) {
      end = matcher.end();
    }
    return end;
  }

  private static int forEachTerm(String folded, Consumer<String> consumer) {
    int count = 0;
    final Matcher matcher = TERM.matcher(folded);
    while (matcher.find()) {
      if (matcher.start(BIGRAM_GROUP) >= 0) {
        count += forEachBigram(folded, matcher.start(), matcher.end(), consumer);
      } else if (folded.codePointCount(matcher.start(), matcher.end()) > 1
          || Character.isDigit(folded.codePointAt(matcher.start()))) {
        consumer.accept(matcher.group());
        count++;
      }
    }
    return count;
  }

  private static String foldForSearch(String text) {
    final String decomposed = Normalizer.normalize(text, Normalizer.Form.NFKD);
    final String stripped = FOLDABLE_MARKS.matcher(decomposed).replaceAll("$1");
    final String lower =
        Normalizer.normalize(stripped, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    return FOLDABLE_LETTERS.matcher(lower).replaceAll(match -> LETTER_FOLDS.get(match.group()));
  }

  private static int forEachBigram(String text, int start, int end, Consumer<String> consumer) {
    int first = start;
    int second = bigramUnitEnd(text, start, end);
    int count = 0;
    // Overlapping pairs let queries match inside unspaced text.
    do {
      final int termEnd = second < end ? bigramUnitEnd(text, second, end) : end;
      consumer.accept(text.substring(first, termEnd));
      count++;
      first = second;
      second = termEnd;
    } while (second < end);
    return count;
  }

  private static int bigramUnitEnd(String text, int start, int end) {
    int boundary = text.offsetByCodePoints(start, 1);
    while (boundary < end && isCombiningMark(text.codePointAt(boundary))) {
      boundary = text.offsetByCodePoints(boundary, 1);
    }
    return boundary;
  }

  private static boolean isCombiningMark(int codePoint) {
    return switch (Character.getType(codePoint)) {
      case Character.NON_SPACING_MARK,
          Character.COMBINING_SPACING_MARK,
          Character.ENCLOSING_MARK -> true;
      default -> false;
    };
  }

  private static List<ScoredWindow> rankWindows(List<Window> windows) {
    final double averageLength = windows.stream().mapToInt(Window::wordCount).average().orElse(0);
    final Map<String, Integer> documentFrequency = new HashMap<>();
    for (Window window : windows) {
      window.matches().keySet().forEach(term -> documentFrequency.merge(term, 1, Integer::sum));
    }
    return windows.stream()
        .filter(window -> !window.matches().isEmpty())
        .map(window -> score(window, averageLength, windows.size(), documentFrequency))
        .sorted(
            Comparator.comparingDouble(ScoredWindow::score)
                .reversed()
                .thenComparingInt(ScoredWindow::start))
        .toList();
  }

  private static ScoredWindow score(
      Window window,
      double averageLength,
      int windowCount,
      Map<String, Integer> documentFrequency) {
    final double normalizedLength = Math.max(window.wordCount(), averageLength) / averageLength;
    final double lengthPenalty = BM25_K1 * (1 - BM25_B + BM25_B * normalizedLength);
    double score = 0;
    for (Map.Entry<String, Integer> match : window.matches().entrySet()) {
      final int matchingWindows = documentFrequency.get(match.getKey());
      final double idf =
          Math.log1p((windowCount - matchingWindows + 0.5) / (matchingWindows + 0.5));
      final int frequency = match.getValue();
      score += idf * frequency * (BM25_K1 + 1) / (frequency + lengthPenalty);
    }
    return new ScoredWindow(window.start(), window.end(), score);
  }

  private static List<ContextFilePassage> selectPassages(
      String text, List<ScoredWindow> ranked, Set<String> queryTerms, int limit) {
    final List<ScoredWindow> selected = new ArrayList<>();
    for (ScoredWindow candidate : ranked) {
      final ScoredWindow clipped = clipToUncoveredText(candidate, selected);
      if (stillMatches(text, candidate, clipped, queryTerms)) {
        selected.add(clipped);
        if (selected.size() == limit) {
          break;
        }
      }
    }
    return selected.stream().map(window -> window.toPassage(text)).toList();
  }

  private static ScoredWindow clipToUncoveredText(
      ScoredWindow candidate, List<ScoredWindow> selected) {
    ScoredWindow clipped = candidate;
    for (ScoredWindow passage : selected) {
      clipped = clipped.exclude(passage);
    }
    return clipped;
  }

  private static boolean stillMatches(
      String text, ScoredWindow original, ScoredWindow clipped, Set<String> queryTerms) {
    return original.equals(clipped)
        || (clipped.start() < clipped.end()
            && !measureWindow(text, clipped.start(), clipped.end(), queryTerms)
                .matches()
                .isEmpty());
  }

  private record Window(int start, int end, int wordCount, Map<String, Integer> matches) {}

  private record ScoredWindow(int start, int end, double score) {
    ScoredWindow exclude(ScoredWindow other) {
      ScoredWindow uncovered = this;
      if (start < other.end && other.start < end) {
        // Windows advance farther than they overlap, so a selected neighbor covers only an edge.
        uncovered =
            start < other.start
                ? new ScoredWindow(start, other.start, score)
                : new ScoredWindow(Math.min(end, other.end), end, score);
      }
      return uncovered;
    }

    ContextFilePassage toPassage(String text) {
      return new ContextFilePassage()
          .withOffset(start)
          .withLength(end - start)
          .withText(text.substring(start, end))
          .withScore(score);
    }
  }
}
