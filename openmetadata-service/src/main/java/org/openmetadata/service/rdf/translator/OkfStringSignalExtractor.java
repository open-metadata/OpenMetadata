/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.rdf.translator;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.rdf.translator.OkfSignalSupport.OM_NS;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Resource;
import org.openmetadata.schema.type.CardinalityDistribution;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnProfile;

/** Extracts bounded textual OKF signals: sentinels, delimited tokens, noisy tails, enum drift. */
final class OkfStringSignalExtractor {
  static final String COMMA_SPACE_SEPARATOR = ", ";
  static final Set<String> OTHERS_BUCKETS = Set.of("Others", "__others__");

  private static final int MAX_EXHAUSTIVE_CATEGORIES = 25;
  private static final int MAX_DELIMITED_EXAMPLE_CHARS = 60;
  private static final int MIN_NOISY_DOMAIN_TOTAL = 100;
  private static final int MIN_UNDOCUMENTED_ENUM_COUNT = 10;
  private static final String EMPTY_SENTINEL_LABEL = "(empty/blank string)";
  private static final String ANGLE_TAG_SEPARATOR =
      "<tag> (match exact token with LIKE '%<tag>%', NEVER '%tag%')";

  private static final Set<String> SENTINEL_TOKENS =
      Set.of(
          "nan",
          "n/a",
          "n.a.",
          "na",
          "null",
          "(null)",
          "none",
          "unknown",
          "no colour",
          "no color",
          "not applicable",
          "not specified",
          "not known",
          "not available",
          "unassigned",
          "unspecified",
          "missing",
          "blank",
          "(blank)",
          "-",
          "--",
          "?");

  private static final Pattern ANGLE_TAG_PATTERN = Pattern.compile("(?:<[^<>\\s]{1,35}>)+");
  private static final Pattern DOC_EXAMPLE_HINTS =
      Pattern.compile(
          "(?:\\be\\.g\\.|\\bfor example\\b|\\bsuch as\\b|\\betc\\.|\\bincluding\\b)",
          Pattern.CASE_INSENSITIVE);
  private static final Pattern QUOTED_CODE = Pattern.compile("[\"'`]([^\"'`\\n]{1,30})[\"'`]");
  private static final Pattern SKIP_DOMAIN_NAME =
      Pattern.compile(
          "(^|_)(?:id|uuid|guid|date|time|year|phone|fax|email|url|zip|postal|addr|street"
              + "|name|title|desc|body|text|comment|note|bio|html|json|xml|code)($|_)",
          Pattern.CASE_INSENSITIVE);
  private static final Pattern CLEAN_ALPHA_VALUE =
      Pattern.compile("^[A-Za-z]{2,24}(?:[ /-][A-Za-z]{2,24})?$");
  private static final Pattern CORRUPT_TOKEN = Pattern.compile("[\\d_?!@#$%^&*]");

  void emitStringSignals(
      final Column column,
      final boolean fullTableProfile,
      final List<Object> samples,
      final Resource subject) {
    final ColumnProfile profile = column.getProfile();
    final List<String> categories = realCategories(profile);
    emitSentinelValues(samples, profile, categories, subject);
    final boolean commaDelimited = emitDelimitedSignal(samples, subject);
    if (commaDelimited) {
      emitSplitTokenCaseDrift(column, samples, categories, subject);
    }
    if (fullTableProfile && profile != null) {
      emitNoisyEnumDomain(column, profile, subject);
      emitDocEnumDrift(column, profile, subject);
    }
  }

  private void emitSentinelValues(
      final List<Object> samples,
      final ColumnProfile profile,
      final List<String> categories,
      final Resource subject) {
    final boolean hasBlank = hasBlankString(samples, profile);
    final List<String> nonEmpty = new ArrayList<>();
    samples.stream()
        .map(OkfSignalSupport::cleanWhitespace)
        .filter(s -> !s.isEmpty())
        .forEach(nonEmpty::add);
    nonEmpty.addAll(categories);
    final List<String> sentinels = collectSentinelLabels(nonEmpty, hasBlank);
    if (!sentinels.isEmpty()) {
      final Model model = subject.getModel();
      subject.addProperty(
          model.createProperty(OM_NS, "sentinelValues"),
          String.join(COMMA_SPACE_SEPARATOR, sentinels));
    }
  }

  private static boolean hasBlankString(final List<Object> samples, final ColumnProfile profile) {
    final boolean blankSample =
        samples.stream().anyMatch(val -> val instanceof String text && text.trim().isEmpty());
    final CardinalityDistribution card =
        profile == null ? null : profile.getCardinalityDistribution();
    final boolean blankCategory =
        card != null
            && listOrEmpty(card.getCategories()).stream()
                .anyMatch(cat -> cat != null && cat.trim().isEmpty());
    return blankSample || blankCategory;
  }

  private static List<String> collectSentinelLabels(
      final List<String> nonEmpty, final boolean hasBlank) {
    final boolean hasPlusPolarity = nonEmpty.stream().anyMatch(val -> val.contains("+"));
    final boolean allShortSymbols =
        !nonEmpty.isEmpty() && nonEmpty.stream().allMatch(val -> val.length() <= 2);
    final Set<String> found = new TreeSet<>();
    for (final String value : nonEmpty) {
      final String lower = value.toLowerCase(Locale.ROOT);
      final boolean polarityDash =
          (hasPlusPolarity || allShortSymbols) && ("-".equals(value) || "--".equals(value));
      if (SENTINEL_TOKENS.contains(lower) && !polarityDash) {
        found.add(value);
      }
    }
    final List<String> capped = new ArrayList<>(found.stream().limit(hasBlank ? 2 : 3).toList());
    if (hasBlank) {
      capped.add(EMPTY_SENTINEL_LABEL);
    }
    return capped;
  }

  private boolean emitDelimitedSignal(final List<Object> samples, final Resource subject) {
    final List<String> nonEmpty =
        samples.stream().map(OkfSignalSupport::cleanWhitespace).filter(s -> !s.isEmpty()).toList();
    final String angleHit =
        nonEmpty.stream().filter(OkfStringSignalExtractor::isAngleTagList).findFirst().orElse(null);
    final String commaHit =
        angleHit == null
            ? nonEmpty.stream()
                .filter(OkfStringSignalExtractor::isCommaDelimitedList)
                .findFirst()
                .orElse(null)
            : null;
    final Model model = subject.getModel();
    boolean isComma = false;
    if (angleHit != null) {
      subject.addProperty(model.createProperty(OM_NS, "delimitedSeparator"), ANGLE_TAG_SEPARATOR);
      subject.addProperty(
          model.createProperty(OM_NS, "delimitedExample"),
          OkfSignalSupport.truncate(angleHit, MAX_DELIMITED_EXAMPLE_CHARS));
    } else if (commaHit != null) {
      subject.addProperty(model.createProperty(OM_NS, "delimitedSeparator"), COMMA_SPACE_SEPARATOR);
      subject.addProperty(
          model.createProperty(OM_NS, "delimitedExample"),
          OkfSignalSupport.truncate(commaHit, MAX_DELIMITED_EXAMPLE_CHARS));
      isComma = true;
    }
    return isComma;
  }

  private static boolean isAngleTagList(final String value) {
    return value.length() >= 3
        && value.length() <= 120
        && value.startsWith("<")
        && value.endsWith(">")
        && ANGLE_TAG_PATTERN.matcher(value).matches();
  }

  private static boolean isCommaDelimitedList(final String value) {
    boolean matches = false;
    if (value.length() >= 5 && value.length() <= 70 && value.contains(COMMA_SPACE_SEPARATOR)) {
      final String[] parts = value.split(", ", -1);
      if (parts.length >= 2 && parts.length <= 6) {
        matches = true;
        for (final String part : parts) {
          if (part.isEmpty() || part.length() > 25 || part.endsWith(".")) {
            matches = false;
            break;
          }
        }
      }
    }
    return matches;
  }

  private void emitSplitTokenCaseDrift(
      final Column column,
      final List<Object> samples,
      final List<String> categories,
      final Resource subject) {
    final String lowerName =
        column.getName() == null ? "" : column.getName().toLowerCase(Locale.ROOT);
    if (!"name".equals(lowerName)
        && !lowerName.contains("street")
        && !lowerName.contains("addr")
        && !lowerName.contains("address")) {
      final Map<String, Set<String>> variantsByLower =
          collectTokenCaseVariants(samples, categories);
      final List<String> pairs =
          variantsByLower.values().stream()
              .filter(variants -> variants.size() > 1)
              .limit(3)
              .map(
                  variants ->
                      variants.stream()
                          .map(tok -> "'" + tok + "'")
                          .collect(Collectors.joining(" vs ")))
              .toList();
      if (!pairs.isEmpty()) {
        final String message =
            String.format(
                Locale.ROOT,
                "case variants exist across tokens (e.g. %s); use LOWER(TRIM(...)) inside COUNT(DISTINCT ...)",
                String.join("; ", pairs));
        subject.addProperty(
            subject.getModel().createProperty(OM_NS, "splitTokenCaseDrift"), message);
      }
    }
  }

  private static Map<String, Set<String>> collectTokenCaseVariants(
      final List<Object> samples, final List<String> categories) {
    final Map<String, Set<String>> byLower = new LinkedHashMap<>();
    final List<String> combined = new ArrayList<>();
    samples.stream().map(OkfSignalSupport::cleanWhitespace).forEach(combined::add);
    combined.addAll(categories);
    for (final String raw : combined) {
      for (final String part : raw.split(",")) {
        final String trimmed = part.trim();
        if (!trimmed.isEmpty()) {
          byLower
              .computeIfAbsent(trimmed.toLowerCase(Locale.ROOT), ignored -> new TreeSet<>())
              .add(trimmed);
        }
      }
    }
    return byLower;
  }

  private void emitNoisyEnumDomain(
      final Column column, final ColumnProfile profile, final Resource subject) {
    final CardinalityDistribution card = profile.getCardinalityDistribution();
    if (!nullOrEmpty(column.getName())
        && !SKIP_DOMAIN_NAME.matcher(column.getName()).find()
        && hasValidCountDistribution(card)) {
      evaluateNoisyEnumDistribution(card, subject);
    }
  }

  private void evaluateNoisyEnumDistribution(
      final CardinalityDistribution card, final Resource subject) {
    final List<Map.Entry<String, Integer>> pairs = categoryCountPairs(card);
    final int total = pairs.stream().mapToInt(Map.Entry::getValue).sum();
    if (pairs.size() >= 4 && pairs.size() <= 45 && total >= MIN_NOISY_DOMAIN_TOTAL) {
      final List<String> canonical = new ArrayList<>();
      final List<String> tail = new ArrayList<>();
      int canonicalCount = 0;
      int corruptTailCount = 0;
      for (final Map.Entry<String, Integer> entry : pairs) {
        final String val = entry.getKey();
        final int count = entry.getValue();
        final double share = (double) count / total;
        if (isCanonicalDomainValue(val, count, share)) {
          canonical.add(val);
          canonicalCount += count;
        } else if (share < 0.02d) {
          tail.add(val);
          if (CORRUPT_TOKEN.matcher(val).find()
              || SENTINEL_TOKENS.contains(val.toLowerCase(Locale.ROOT))) {
            corruptTailCount++;
          }
        }
      }
      if (canonical.size() >= 2
          && canonical.size() <= 8
          && (double) canonicalCount / total >= 0.85d
          && corruptTailCount >= 2
          && !tail.isEmpty()) {
        final Model model = subject.getModel();
        subject.addProperty(
            model.createProperty(OM_NS, "validDomainValues"), quoteJoined(canonical));
        subject.addProperty(
            model.createProperty(OM_NS, "noisyTailValues"),
            quoteJoined(tail.stream().limit(10).toList()));
      }
    }
  }

  private static boolean isCanonicalDomainValue(
      final String value, final int count, final double share) {
    return CLEAN_ALPHA_VALUE.matcher(value).matches()
        && share >= 0.03d
        && count >= 10
        && !SENTINEL_TOKENS.contains(value.toLowerCase(Locale.ROOT));
  }

  private void emitDocEnumDrift(
      final Column column, final ColumnProfile profile, final Resource subject) {
    final String description = OkfSignalSupport.cleanWhitespace(column.getDescription());
    final CardinalityDistribution card = profile.getCardinalityDistribution();
    if (!description.isEmpty()
        && !DOC_EXAMPLE_HINTS.matcher(description).find()
        && hasValidCountDistribution(card)) {
      final Set<String> docLower = extractQuotedDocTokens(description);
      if (docLower.size() >= 2) {
        emitDocDriftFromPairs(categoryCountPairs(card), docLower, subject);
      }
    }
  }

  private void emitDocDriftFromPairs(
      final List<Map.Entry<String, Integer>> pairs,
      final Set<String> docLower,
      final Resource subject) {
    if (pairs.size() >= 2 && pairs.size() <= MAX_EXHAUSTIVE_CATEGORIES) {
      final long matchedCount =
          pairs.stream()
              .filter(entry -> docLower.contains(entry.getKey().toLowerCase(Locale.ROOT)))
              .count();
      final List<String> undocumented =
          pairs.stream()
              .filter(entry -> entry.getValue() >= MIN_UNDOCUMENTED_ENUM_COUNT)
              .map(Map.Entry::getKey)
              .filter(val -> isUndocumentedEnumValue(val, docLower))
              .toList();
      if (matchedCount >= 2 && !undocumented.isEmpty()) {
        final List<String> allValues = pairs.stream().map(Map.Entry::getKey).toList();
        final String message =
            String.format(
                Locale.ROOT,
                "live values = [%s]; undocumented live value(s) absent from description: [%s] "
                    + "— verify whether to include or filter explicitly",
                quoteJoined(allValues),
                quoteJoined(undocumented));
        subject.addProperty(subject.getModel().createProperty(OM_NS, "docEnumDrift"), message);
      }
    }
  }

  private static Set<String> extractQuotedDocTokens(final String description) {
    final Set<String> tokens = new LinkedHashSet<>();
    final Matcher matcher = QUOTED_CODE.matcher(description);
    while (matcher.find()) {
      final String token = matcher.group(1).trim();
      if (!token.isEmpty()) {
        tokens.add(token.toLowerCase(Locale.ROOT));
      }
    }
    return tokens;
  }

  private static boolean isUndocumentedEnumValue(final String value, final Set<String> docLower) {
    final String lower = value.toLowerCase(Locale.ROOT);
    boolean undocumented = !docLower.contains(lower);
    if (undocumented && value.contains(",")) {
      final boolean allDocumentedParts =
          List.of(value.split(",")).stream()
              .map(String::trim)
              .filter(part -> !part.isEmpty())
              .allMatch(part -> docLower.contains(part.toLowerCase(Locale.ROOT)));
      undocumented = !allDocumentedParts;
    }
    return undocumented;
  }

  private static boolean hasValidCountDistribution(final CardinalityDistribution card) {
    return card != null
        && !nullOrEmpty(card.getCategories())
        && !nullOrEmpty(card.getCounts())
        && card.getCategories().size() == card.getCounts().size()
        && card.getCategories().stream().noneMatch(OTHERS_BUCKETS::contains);
  }

  private static List<Map.Entry<String, Integer>> categoryCountPairs(
      final CardinalityDistribution card) {
    final List<Map.Entry<String, Integer>> pairs = new ArrayList<>();
    for (int index = 0; index < card.getCategories().size(); index++) {
      final String cat = OkfSignalSupport.cleanWhitespace(card.getCategories().get(index));
      final Integer count = card.getCounts().get(index);
      if (!cat.isEmpty() && !OTHERS_BUCKETS.contains(cat) && count != null && count > 0) {
        pairs.add(Map.entry(cat, count));
      }
    }
    return pairs;
  }

  private static List<String> realCategories(final ColumnProfile profile) {
    final CardinalityDistribution card =
        profile == null ? null : profile.getCardinalityDistribution();
    return card == null
        ? List.of()
        : listOrEmpty(card.getCategories()).stream()
            .filter(cat -> !nullOrEmpty(cat) && !OTHERS_BUCKETS.contains(cat))
            .map(String::trim)
            .filter(cat -> !cat.isEmpty())
            .toList();
  }

  private static String quoteJoined(final List<String> values) {
    return values.stream()
        .map(val -> "'" + val + "'")
        .collect(Collectors.joining(COMMA_SPACE_SEPARATOR));
  }
}
