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

import java.util.Set;

/**
 * Which part of a read's index expression is the Data Insights snapshot copy. A read's policy
 * rendering is chosen from the indexes it can reach, not from the kind of read
 * (ADR:2026-12-10-data-insights-snapshot-charts-apply-the-callers-search-policy).
 *
 * <p>Only names the server manages are recognised: entity indexes and their aliases, and the copy's
 * own names and patterns. Anything else (a name the server does not manage, a pattern outside the
 * copy, engine syntax such as date math or a remote cluster) is {@link Reach#UNRECOGNISED}, so the
 * caller's filter is never chosen from a guess about what the engine will resolve.
 */
public final class DataInsightCopyIndexes {
  /** Longer expressions are not classified; a filtered read naming one is refused. */
  public static final int MAX_EXPRESSION_LENGTH = 4096;

  private static final String COPY_PREFIX = "di-data-assets";
  private static final String INDEX_SEPARATOR = ",";
  private static final char EXCLUSION_MARK = '-';
  private static final String ALL_INDICES = "_all";
  private static final String LIVE_CLUSTER_SEPARATOR = "_";
  private static final String COPY_CLUSTER_SEPARATOR = "-";

  /** How much of an index expression is the snapshot copy. */
  public enum Reach {
    /** Every name is a live index or alias the server manages. */
    NONE,
    /** Every name or pattern is the copy's. */
    COPY_ONLY,
    /** The expression reaches the copy and live indexes, or names no index and so reaches all. */
    MIXED,
    /** Some part is not a name the server manages, or the expression is too long to classify. */
    UNRECOGNISED
  }

  private enum PartReach {
    LIVE,
    COPY,
    EVERYTHING,
    UNKNOWN
  }

  private DataInsightCopyIndexes() {}

  /**
   * The reach of {@code index}, a comma-separated list of names and patterns, with or without the
   * {@code clusterAlias} prefix. {@code liveNames} are the live names the server manages, without
   * the prefix. Runs in time linear in the length of {@code index}.
   */
  public static Reach reach(String index, String clusterAlias, Set<String> liveNames) {
    Reach reach;
    if (index != null && index.length() > MAX_EXPRESSION_LENGTH) {
      reach = Reach.UNRECOGNISED;
    } else {
      reach =
          combine(
              index == null ? new String[0] : index.split(INDEX_SEPARATOR),
              clusterAlias,
              liveNames);
    }
    return reach;
  }

  private static Reach combine(String[] parts, String clusterAlias, Set<String> liveNames) {
    boolean reachesCopy = false;
    boolean reachesLive = false;
    boolean unknown = false;
    boolean named = false;
    for (String part : parts) {
      String name = part.trim();
      if (!name.isEmpty() && name.charAt(0) != EXCLUSION_MARK) {
        PartReach partReach = reachOf(name, clusterAlias, liveNames);
        named = true;
        unknown |= partReach == PartReach.UNKNOWN;
        reachesCopy |= partReach == PartReach.COPY || partReach == PartReach.EVERYTHING;
        reachesLive |= partReach == PartReach.LIVE || partReach == PartReach.EVERYTHING;
      } else if (!name.isEmpty()) {
        unknown |= !hasIndexCharactersOnly(name.substring(1));
      }
    }
    return summarise(named, unknown, reachesCopy, reachesLive);
  }

  private static Reach summarise(
      boolean named, boolean unknown, boolean reachesCopy, boolean reachesLive) {
    Reach reach;
    if (unknown) {
      reach = Reach.UNRECOGNISED;
    } else if (!named || (reachesCopy && reachesLive)) {
      reach = Reach.MIXED;
    } else {
      reach = reachesCopy ? Reach.COPY_ONLY : Reach.NONE;
    }
    return reach;
  }

  private static PartReach reachOf(String name, String clusterAlias, Set<String> liveNames) {
    PartReach reach;
    if (!hasIndexCharactersOnly(name)) {
      reach = PartReach.UNKNOWN;
    } else if (ALL_INDICES.equals(name) || isOnlyWildcards(name)) {
      reach = PartReach.EVERYTHING;
    } else if (isCopyName(literalPrefix(name), clusterAlias)) {
      reach = PartReach.COPY;
    } else if (isManagedLiveName(name, clusterAlias, liveNames)) {
      reach = PartReach.LIVE;
    } else {
      reach = PartReach.UNKNOWN;
    }
    return reach;
  }

  /**
   * Letters, digits, {@code _ - . * ?}: what an index name or a plain wildcard can hold. Date math
   * ({@code <...>}), remote clusters ({@code cluster:index}) and other engine syntax fall outside.
   */
  private static boolean hasIndexCharactersOnly(String name) {
    boolean valid = !name.isEmpty() && name.charAt(0) != '.';
    for (int i = 0; valid && i < name.length(); i++) {
      char character = name.charAt(i);
      valid =
          Character.isLetterOrDigit(character)
              || character == '_'
              || character == '-'
              || character == '.'
              || character == '*'
              || character == '?';
    }
    return valid;
  }

  private static boolean isOnlyWildcards(String name) {
    boolean onlyWildcards = true;
    for (int i = 0; onlyWildcards && i < name.length(); i++) {
      onlyWildcards = name.charAt(i) == '*' || name.charAt(i) == '?';
    }
    return onlyWildcards;
  }

  private static boolean isPattern(String name) {
    return name.indexOf('*') >= 0 || name.indexOf('?') >= 0;
  }

  /** The part of a name before its first wildcard: every name it can match starts with it. */
  private static String literalPrefix(String name) {
    int end = name.length();
    for (int i = 0; i < name.length() && end == name.length(); i++) {
      end = name.charAt(i) == '*' || name.charAt(i) == '?' ? i : end;
    }
    return name.substring(0, end);
  }

  private static boolean isCopyName(String literalPrefix, String clusterAlias) {
    String copyPrefix =
        hasClusterAlias(clusterAlias)
            ? clusterAlias + COPY_CLUSTER_SEPARATOR + COPY_PREFIX
            : COPY_PREFIX;
    return literalPrefix.startsWith(COPY_PREFIX) || literalPrefix.startsWith(copyPrefix);
  }

  private static boolean isManagedLiveName(
      String name, String clusterAlias, Set<String> liveNames) {
    String withoutPrefix = withoutLiveClusterPrefix(name, clusterAlias);
    return !isPattern(name)
        && !withoutPrefix.startsWith(COPY_PREFIX)
        && liveNames.contains(withoutPrefix);
  }

  private static String withoutLiveClusterPrefix(String name, String clusterAlias) {
    String prefix = hasClusterAlias(clusterAlias) ? clusterAlias + LIVE_CLUSTER_SEPARATOR : null;
    return prefix != null && name.startsWith(prefix) ? name.substring(prefix.length()) : name;
  }

  private static boolean hasClusterAlias(String clusterAlias) {
    return clusterAlias != null && !clusterAlias.isEmpty();
  }
}
