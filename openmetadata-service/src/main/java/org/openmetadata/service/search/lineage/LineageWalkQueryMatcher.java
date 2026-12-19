/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.service.search.lineage;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Evaluates exact FQN terms and name/FQN wildcard clauses against an already-walked lineage in
 * memory so the search engine does not scan every index's term dictionary for a leading wildcard or
 * inspect thousands of hashes to reveal one node.
 */
public final class LineageWalkQueryMatcher {

  private static final String FIELD_QUERY = "query";
  private static final String FIELD_BOOL = "bool";
  private static final String FIELD_MUST = "must";
  private static final String FIELD_SHOULD = "should";
  private static final String FIELD_FILTER = "filter";
  private static final String FIELD_MUST_NOT = "must_not";
  private static final String FIELD_MINIMUM_SHOULD_MATCH = "minimum_should_match";
  private static final String FIELD_TERM = "term";
  private static final String FIELD_WILDCARD = "wildcard";
  private static final String FIELD_VALUE = "value";
  private static final String FIELD_CASE_INSENSITIVE = "case_insensitive";
  private static final String FIELD_FQN = "fullyQualifiedName";
  private static final String FIELD_DISPLAY_NAME = "displayName";
  private static final String FIELD_DISPLAY_NAME_KEYWORD = "displayName.keyword";

  private LineageWalkQueryMatcher() {}

  public record FqnTermFilter(String fqn, boolean isSoleConstraint) {}

  public record ScopedQuery(List<String> fqnHashes, JsonNode remainingQuery) {}

  private record WildcardClause(String field, String pattern, boolean caseInsensitive) {}

  private enum TokenKind {
    ANY_SEQ,
    ANY_CHAR,
    LITERAL
  }

  private record WildcardToken(TokenKind kind, char literal) {}

  /**
   * Extracts an exact {@code term} filter on {@code fullyQualifiedName} when required by {@code
   * queryFilter}, and reports whether it is the filter's only constraint.
   */
  public static Optional<FqnTermFilter> extractRequiredFqnTerm(String queryFilter) {
    Optional<FqnTermFilter> extracted = Optional.empty();
    JsonNode inner = unwrapInnerQuery(queryFilter);
    if (inner != null && inner.isObject()) {
      String directFqn = extractFqnTermValue(inner);
      if (directFqn != null) {
        extracted = Optional.of(new FqnTermFilter(directFqn, true));
      } else if (inner.has(FIELD_BOOL) && inner.get(FIELD_BOOL).isObject()) {
        extracted = extractFqnTermFromBool(inner.get(FIELD_BOOL));
      }
    }
    return extracted;
  }

  /**
   * Narrows {@code lineage}'s nodes against any in-memory-evaluable FQN/displayName wildcard
   * clauses in {@code innerQuery}, stripping those clauses from the query sent to the search
   * engine.
   */
  public static ScopedQuery narrowAggregationToWalk(
      JsonNode innerQuery, SearchLineageResult lineage) {
    Map<String, NodeInformation> nodes =
        lineage == null || lineage.getNodes() == null ? Map.of() : lineage.getNodes();
    List<Map.Entry<String, NodeInformation>> candidates = new ArrayList<>(nodes.entrySet());
    JsonNode remaining = innerQuery;
    if (innerQuery != null && innerQuery.isObject() && !innerQuery.isEmpty()) {
      List<WildcardClause> directWildcards = extractNameWildcardGroup(innerQuery);
      if (!directWildcards.isEmpty()) {
        candidates = filterCandidates(candidates, directWildcards);
        remaining = null;
      } else if (innerQuery.has(FIELD_BOOL) && innerQuery.get(FIELD_BOOL).isObject()) {
        NarrowedBool narrowed = narrowBoolQuery(innerQuery.get(FIELD_BOOL), candidates);
        candidates = narrowed.candidates();
        remaining = narrowed.remainingQuery();
      }
    }
    List<String> hashes =
        candidates.stream().map(Map.Entry::getKey).map(FullyQualifiedName::buildHash).toList();
    return new ScopedQuery(hashes, remaining);
  }

  /** Non-root FQNs in {@code walk} matching {@code targetFqn} case-insensitively. */
  public static Set<String> matchingWalkFqns(
      SearchLineageResult walk, String rootFqn, String targetFqn) {
    Set<String> matched = new LinkedHashSet<>();
    if (walk != null && !nullOrEmpty(walk.getNodes()) && !nullOrEmpty(targetFqn)) {
      String targetLower = targetFqn.toLowerCase(Locale.ROOT);
      for (String fqn : walk.getNodes().keySet()) {
        if (!fqn.equals(rootFqn) && fqn.toLowerCase(Locale.ROOT).equals(targetLower)) {
          matched.add(fqn);
        }
      }
    }
    return matched;
  }

  private record NarrowedBool(
      List<Map.Entry<String, NodeInformation>> candidates, JsonNode remainingQuery) {}

  private static NarrowedBool narrowBoolQuery(
      JsonNode boolNode, List<Map.Entry<String, NodeInformation>> initialCandidates) {
    List<Map.Entry<String, NodeInformation>> candidates = initialCandidates;
    JsonNode mustNode = boolNode.get(FIELD_MUST);
    JsonNode remaining = wrapBool(boolNode);
    if (mustNode != null && (mustNode.isArray() || mustNode.isObject())) {
      List<JsonNode> keptMust = new ArrayList<>();
      boolean strippedAny = false;
      for (JsonNode clause : asClauseList(mustNode)) {
        List<WildcardClause> wildcards = extractNameWildcardGroup(clause);
        if (!wildcards.isEmpty()) {
          candidates = filterCandidates(candidates, wildcards);
          strippedAny = true;
        } else {
          keptMust.add(clause);
        }
      }
      if (strippedAny) {
        remaining = rebuildBoolWithoutMatchedClauses(boolNode, keptMust);
      }
    }
    return new NarrowedBool(candidates, remaining);
  }

  private static JsonNode rebuildBoolWithoutMatchedClauses(
      JsonNode originalBool, List<JsonNode> keptMust) {
    ObjectNode copy = originalBool.deepCopy();
    if (keptMust.isEmpty()) {
      copy.remove(FIELD_MUST);
      // In ES/OS, a bool with must+should defaults minimum_should_match to 0, whereas
      // a bool with only should defaults to 1. Preserve optional-should semantics.
      if (!nullOrEmpty(copy.get(FIELD_SHOULD))
          && nullOrEmpty(copy.get(FIELD_FILTER))
          && !copy.has(FIELD_MINIMUM_SHOULD_MATCH)) {
        copy.put(FIELD_MINIMUM_SHOULD_MATCH, 0);
      }
    } else {
      ArrayNode mustArray = copy.putArray(FIELD_MUST);
      keptMust.forEach(mustArray::add);
    }
    JsonNode result = null;
    if (!copy.isEmpty()) {
      result =
          copy.size() == 1 && keptMust.size() == 1 && copy.has(FIELD_MUST)
              ? keptMust.getFirst()
              : wrapBool(copy);
    }
    return result;
  }

  private static ObjectNode wrapBool(JsonNode boolContent) {
    ObjectNode wrapper = JsonUtils.getObjectNode();
    wrapper.set(FIELD_BOOL, boolContent);
    return wrapper;
  }

  private static List<JsonNode> asClauseList(JsonNode node) {
    List<JsonNode> clauses = new ArrayList<>();
    if (node.isArray()) {
      node.forEach(clauses::add);
    } else if (node.isObject()) {
      clauses.add(node);
    }
    return clauses;
  }

  private static Optional<FqnTermFilter> extractFqnTermFromBool(JsonNode boolNode) {
    Optional<FqnTermFilter> extracted = Optional.empty();
    JsonNode mustNode = boolNode.get(FIELD_MUST);
    if (mustNode != null && (mustNode.isArray() || mustNode.isObject())) {
      List<JsonNode> clauses = asClauseList(mustNode);
      String foundFqn = findFqnTermInClauses(clauses);
      if (foundFqn != null) {
        boolean isSole = clauses.size() == 1 && hasNoOtherBoolClauses(boolNode);
        extracted = Optional.of(new FqnTermFilter(foundFqn, isSole));
      }
    }
    return extracted;
  }

  private static String findFqnTermInClauses(List<JsonNode> clauses) {
    String found = null;
    for (JsonNode clause : clauses) {
      String value = extractFqnTermValue(clause);
      if (value != null && found == null) {
        found = value;
      }
    }
    return found;
  }

  private static boolean hasNoOtherBoolClauses(JsonNode boolNode) {
    return nullOrEmpty(boolNode.get(FIELD_SHOULD))
        && nullOrEmpty(boolNode.get(FIELD_FILTER))
        && nullOrEmpty(boolNode.get(FIELD_MUST_NOT));
  }

  private static String extractFqnTermValue(JsonNode clause) {
    String value = null;
    if (clause != null && clause.isObject() && clause.size() == 1 && clause.has(FIELD_TERM)) {
      JsonNode termNode = clause.get(FIELD_TERM);
      if (termNode.isObject() && termNode.size() == 1 && termNode.has(FIELD_FQN)) {
        JsonNode fqnNode = termNode.get(FIELD_FQN);
        if (fqnNode.isTextual()) {
          value = fqnNode.asText();
        } else if (fqnNode.isObject()
            && fqnNode.has(FIELD_VALUE)
            && fqnNode.get(FIELD_VALUE).isTextual()) {
          value = fqnNode.get(FIELD_VALUE).asText();
        }
      }
    }
    return value;
  }

  private static List<WildcardClause> extractNameWildcardGroup(JsonNode clause) {
    List<WildcardClause> result = List.of();
    if (clause != null && clause.isObject() && clause.size() == 1) {
      WildcardClause single = extractSingleWildcard(clause);
      if (single != null) {
        result = List.of(single);
      } else if (clause.has(FIELD_BOOL) && clause.get(FIELD_BOOL).isObject()) {
        result = extractWildcardsFromShouldBool(clause.get(FIELD_BOOL));
      }
    }
    return result;
  }

  private static List<WildcardClause> extractWildcardsFromShouldBool(JsonNode boolNode) {
    List<WildcardClause> result = List.of();
    boolean onlyShould =
        nullOrEmpty(boolNode.get(FIELD_MUST))
            && nullOrEmpty(boolNode.get(FIELD_FILTER))
            && nullOrEmpty(boolNode.get(FIELD_MUST_NOT))
            && isMinShouldMatchOne(boolNode.get(FIELD_MINIMUM_SHOULD_MATCH));
    JsonNode shouldNode = boolNode.get(FIELD_SHOULD);
    if (onlyShould && shouldNode != null && shouldNode.isArray() && !shouldNode.isEmpty()) {
      List<WildcardClause> parsed = new ArrayList<>();
      boolean allMatch = true;
      for (JsonNode item : shouldNode) {
        WildcardClause wildcard = extractSingleWildcard(item);
        if (wildcard == null) {
          allMatch = false;
        } else {
          parsed.add(wildcard);
        }
      }
      if (allMatch) {
        result = List.copyOf(parsed);
      }
    }
    return result;
  }

  private static boolean isMinShouldMatchOne(JsonNode minNode) {
    return minNode == null || (minNode.isIntegralNumber() && minNode.asInt() == 1);
  }

  private static WildcardClause extractSingleWildcard(JsonNode clause) {
    WildcardClause result = null;
    if (clause != null && clause.isObject() && clause.size() == 1 && clause.has(FIELD_WILDCARD)) {
      JsonNode wildcardNode = clause.get(FIELD_WILDCARD);
      if (wildcardNode.isObject() && wildcardNode.size() == 1) {
        String field = wildcardNode.fieldNames().next();
        if (FIELD_FQN.equals(field) || FIELD_DISPLAY_NAME_KEYWORD.equals(field)) {
          result = parseWildcardSpec(field, wildcardNode.get(field));
        }
      }
    }
    return result;
  }

  private static WildcardClause parseWildcardSpec(String field, JsonNode spec) {
    WildcardClause result = null;
    if (spec != null
        && spec.isObject()
        && spec.has(FIELD_VALUE)
        && spec.get(FIELD_VALUE).isTextual()
        && spec.path(FIELD_CASE_INSENSITIVE).asBoolean(false)) {
      result = new WildcardClause(field, spec.get(FIELD_VALUE).asText(), true);
    }
    return result;
  }

  private static List<Map.Entry<String, NodeInformation>> filterCandidates(
      List<Map.Entry<String, NodeInformation>> candidates, List<WildcardClause> wildcards) {
    List<Map.Entry<String, NodeInformation>> matched = new ArrayList<>();
    for (Map.Entry<String, NodeInformation> entry : candidates) {
      if (matchesAnyWildcard(entry.getKey(), entry.getValue(), wildcards)) {
        matched.add(entry);
      }
    }
    return matched;
  }

  private static boolean matchesAnyWildcard(
      String fqn, NodeInformation nodeInfo, List<WildcardClause> wildcards) {
    boolean matched = false;
    String displayName = extractDisplayName(nodeInfo);
    for (WildcardClause clause : wildcards) {
      if (!matched) {
        String fieldValue = FIELD_FQN.equals(clause.field()) ? fqn : displayName;
        matched =
            fieldValue != null
                && matchesWildcard(fieldValue, clause.pattern(), clause.caseInsensitive());
      }
    }
    return matched;
  }

  private static String extractDisplayName(NodeInformation nodeInfo) {
    String displayName = null;
    if (nodeInfo != null && nodeInfo.getEntity() instanceof Map<?, ?> entityMap) {
      Object raw = entityMap.get(FIELD_DISPLAY_NAME);
      if (raw instanceof String text) {
        displayName = text;
      }
    }
    return displayName;
  }

  static boolean matchesWildcard(String value, String pattern, boolean caseInsensitive) {
    String target = caseInsensitive ? value.toLowerCase(Locale.ROOT) : value;
    String rawPattern = caseInsensitive ? pattern.toLowerCase(Locale.ROOT) : pattern;
    List<WildcardToken> tokens = tokenizePattern(rawPattern);
    return matchTokens(target, tokens);
  }

  private static List<WildcardToken> tokenizePattern(String pattern) {
    List<WildcardToken> tokens = new ArrayList<>(pattern.length());
    int index = 0;
    while (index < pattern.length()) {
      char ch = pattern.charAt(index);
      if (ch == '\\' && index + 1 < pattern.length()) {
        tokens.add(new WildcardToken(TokenKind.LITERAL, pattern.charAt(index + 1)));
        index += 2;
      } else if (ch == '*') {
        tokens.add(new WildcardToken(TokenKind.ANY_SEQ, ch));
        index++;
      } else if (ch == '?') {
        tokens.add(new WildcardToken(TokenKind.ANY_CHAR, ch));
        index++;
      } else {
        tokens.add(new WildcardToken(TokenKind.LITERAL, ch));
        index++;
      }
    }
    return tokens;
  }

  private static boolean matchTokens(String target, List<WildcardToken> tokens) {
    int textIndex = 0;
    int tokenIndex = 0;
    int starTokenIndex = -1;
    int starTextIndex = 0;
    boolean mismatch = false;
    while (textIndex < target.length() && !mismatch) {
      if (tokenIndex < tokens.size()
          && tokenMatchesChar(tokens.get(tokenIndex), target.charAt(textIndex))) {
        textIndex++;
        tokenIndex++;
      } else if (tokenIndex < tokens.size() && tokens.get(tokenIndex).kind() == TokenKind.ANY_SEQ) {
        starTokenIndex = tokenIndex;
        starTextIndex = textIndex;
        tokenIndex++;
      } else if (starTokenIndex != -1) {
        tokenIndex = starTokenIndex + 1;
        starTextIndex++;
        textIndex = starTextIndex;
      } else {
        mismatch = true;
      }
    }
    while (!mismatch
        && tokenIndex < tokens.size()
        && tokens.get(tokenIndex).kind() == TokenKind.ANY_SEQ) {
      tokenIndex++;
    }
    return !mismatch && tokenIndex == tokens.size();
  }

  private static boolean tokenMatchesChar(WildcardToken token, char ch) {
    return token.kind() == TokenKind.ANY_CHAR
        || (token.kind() == TokenKind.LITERAL && token.literal() == ch);
  }

  private static JsonNode unwrapInnerQuery(String queryFilter) {
    JsonNode inner = null;
    if (!nullOrEmpty(queryFilter)) {
      try {
        JsonNode parsed = JsonUtils.readTree(queryFilter);
        if (parsed != null && parsed.isObject()) {
          inner = parsed.has(FIELD_QUERY) ? parsed.get(FIELD_QUERY) : parsed;
        }
      } catch (RuntimeException e) {
        // Invalid JSON falls back to the search engine's own query parser.
      }
    }
    return inner;
  }
}
