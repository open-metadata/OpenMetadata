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
package org.openmetadata.service.search.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Which part of a read's index expression is the Data Insights snapshot copy. A read's policy
 * rendering is chosen from the indexes it can reach, not from the kind of read
 * (ADR:2026-12-10-data-insights-snapshot-charts-apply-the-callers-search-policy).
 */
public final class DataInsightCopyIndexes {
  private static final String COPY_PREFIX = "di-data-assets";
  private static final String BACKING_INDEX_PREFIX = ".ds-";
  private static final String INDEX_SEPARATOR = ",";
  private static final String EXCLUSION_PREFIX = "-";
  private static final String ALL_INDICES = "_all";
  private static final String SAMPLE_BACKING_SUFFIX = "-2026.01.01-000001";

  /** How much of an index expression is the snapshot copy. */
  public enum Reach {
    /** No name or pattern can reach the copy. */
    NONE,
    /** Every name or pattern reaches the copy only. */
    COPY_ONLY,
    /** Some name or pattern reaches the copy, and some reaches live indexes too. */
    MIXED
  }

  private enum TokenReach {
    LIVE,
    COPY,
    BOTH
  }

  private DataInsightCopyIndexes() {}

  /**
   * The reach of {@code index}, a comma-separated list of names and patterns, with or without the
   * {@code clusterAlias} prefix. A pattern that could match a copy name and does not start with the
   * copy's prefix may reach live indexes too, so it counts as both.
   */
  public static Reach reach(String index, String clusterAlias) {
    boolean reachesCopy = false;
    boolean reachesLive = false;
    for (String token : tokens(index)) {
      TokenReach tokenReach = reachOf(token, clusterAlias);
      reachesCopy |= tokenReach != TokenReach.LIVE;
      reachesLive |= tokenReach != TokenReach.COPY;
    }
    Reach reach = Reach.NONE;
    if (reachesCopy) {
      reach = reachesLive ? Reach.MIXED : Reach.COPY_ONLY;
    }
    return reach;
  }

  private static List<String> tokens(String index) {
    List<String> tokens = new ArrayList<>();
    for (String token : index == null ? new String[0] : index.split(INDEX_SEPARATOR)) {
      String trimmed = token.trim();
      if (!trimmed.isEmpty() && !trimmed.startsWith(EXCLUSION_PREFIX)) {
        tokens.add(trimmed);
      }
    }
    return tokens;
  }

  private static TokenReach reachOf(String token, String clusterAlias) {
    String name = streamName(token, clusterAlias).toLowerCase(Locale.ROOT);
    TokenReach reach;
    if (ALL_INDICES.equals(name)) {
      reach = TokenReach.BOTH;
    } else if (!isPattern(name)) {
      reach = isCopyName(name) ? TokenReach.COPY : TokenReach.LIVE;
    } else if (isCopyName(literalPrefix(name))) {
      reach = TokenReach.COPY;
    } else {
      reach = matchesACopyName(token, clusterAlias) ? TokenReach.BOTH : TokenReach.LIVE;
    }
    return reach;
  }

  private static boolean isCopyName(String name) {
    return name.startsWith(COPY_PREFIX);
  }

  /** The data stream a name belongs to: without its backing-index prefix and cluster alias. */
  private static String streamName(String token, String clusterAlias) {
    String name =
        token.startsWith(BACKING_INDEX_PREFIX)
            ? token.substring(BACKING_INDEX_PREFIX.length())
            : token;
    return withoutClusterAlias(name, clusterAlias);
  }

  private static boolean isPattern(String name) {
    return name.indexOf('*') >= 0 || name.indexOf('?') >= 0;
  }

  private static String literalPrefix(String pattern) {
    int star = pattern.indexOf('*');
    int question = pattern.indexOf('?');
    int end = star < 0 ? question : (question < 0 ? star : Math.min(star, question));
    return pattern.substring(0, end);
  }

  private static boolean matchesACopyName(String pattern, String clusterAlias) {
    Pattern glob = globToRegex(pattern.toLowerCase(Locale.ROOT));
    return copySampleNames(clusterAlias).stream().anyMatch(name -> glob.matcher(name).matches());
  }

  /** Every name a copy index or its backing index can have, with and without the cluster alias. */
  private static List<String> copySampleNames(String clusterAlias) {
    List<String> prefixes = new ArrayList<>(List.of(""));
    if (clusterAlias != null && !clusterAlias.isEmpty()) {
      prefixes.add(clusterAlias.toLowerCase(Locale.ROOT) + "-");
    }
    List<String> names = new ArrayList<>();
    for (String prefix : prefixes) {
      for (String type : DataInsightSnapshotFields.snapshotTypes()) {
        String stream = prefix + COPY_PREFIX + "-" + type.toLowerCase(Locale.ROOT);
        names.add(stream);
        names.add(BACKING_INDEX_PREFIX + stream + SAMPLE_BACKING_SUFFIX);
      }
    }
    return names;
  }

  private static Pattern globToRegex(String glob) {
    StringBuilder regex = new StringBuilder();
    for (char character : glob.toCharArray()) {
      switch (character) {
        case '*' -> regex.append(".*");
        case '?' -> regex.append('.');
        default -> regex.append(Pattern.quote(String.valueOf(character)));
      }
    }
    return Pattern.compile(regex.toString());
  }

  private static String withoutClusterAlias(String name, String clusterAlias) {
    String prefix = clusterAlias == null || clusterAlias.isEmpty() ? null : clusterAlias + "-";
    return prefix != null && name.startsWith(prefix) ? name.substring(prefix.length()) : name;
  }
}
