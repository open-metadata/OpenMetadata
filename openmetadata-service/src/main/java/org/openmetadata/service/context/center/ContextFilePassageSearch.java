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
  private static final Pattern SENTENCE_END =
      Pattern.compile("[.!?。！？][\"'”’»)]{0,3}\\s", Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern WHITESPACE = Pattern.compile("\\s", Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern ACCENTS = Pattern.compile("\\p{M}+");
  private static final Pattern TERM = Pattern.compile("[\\p{L}\\p{N}]+");

  private ContextFilePassageSearch() {}

  /** Ranks windows in extracted text. Offsets point into the original UTF-16 string. */
  public static List<ContextFilePassage> search(String text, String query, int limit) {
    final Set<String> queryTerms = new HashSet<>();
    forEachTerm(query, queryTerms::add);
    final List<ContextFilePassage> passages =
        nullOrEmpty(text) || queryTerms.isEmpty() || limit <= 0
            ? List.of()
            : selectPassages(text, rankWindows(measureWindows(text, queryTerms)), limit);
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
            text.substring(start, end),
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

  private static int forEachTerm(String text, Consumer<String> consumer) {
    int count = 0;
    if (!nullOrEmpty(text)) {
      final String folded =
          ACCENTS
              .matcher(Normalizer.normalize(text, Normalizer.Form.NFD))
              .replaceAll("")
              .toLowerCase(Locale.ROOT);
      final Matcher matcher = TERM.matcher(folded);
      while (matcher.find()) {
        if (folded.codePointCount(matcher.start(), matcher.end()) > 1) {
          consumer.accept(matcher.group());
          count++;
        }
      }
    }
    return count;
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
    final double lengthPenalty =
        BM25_K1 * (1 - BM25_B + BM25_B * window.wordCount() / averageLength);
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
      String text, List<ScoredWindow> ranked, int limit) {
    final List<ScoredWindow> selected = new ArrayList<>();
    for (ScoredWindow candidate : ranked) {
      if (selected.stream().noneMatch(candidate::overlaps)) {
        selected.add(candidate);
        if (selected.size() == limit) {
          break;
        }
      }
    }
    return selected.stream()
        .map(
            window ->
                new ContextFilePassage()
                    .withOffset(window.start())
                    .withLength(window.end() - window.start())
                    .withText(text.substring(window.start(), window.end()))
                    .withScore(window.score()))
        .toList();
  }

  private record Window(int start, int end, int wordCount, Map<String, Integer> matches) {}

  private record ScoredWindow(int start, int end, double score) {
    boolean overlaps(ScoredWindow other) {
      return start < other.end && other.start < end;
    }
  }
}
