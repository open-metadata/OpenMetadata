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

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchAggregation;
import org.openmetadata.service.search.SearchAggregationNode;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.fitness.SearchClusterFitnessAnalyzer;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Declarative registry of search fields whose values are hidden from callers outside their
 * permitted {@link Audience}. A hidden field is left out of returned {@code _source} documents and
 * top hits, and {@link org.openmetadata.service.search.SearchGateway} refuses sorting, aggregating
 * or scripting on it. Matching on it stays open: every caller can find a user by email
 * (ADR:2026-12-04-every-caller-searches-user-email).
 */
public final class FieldVisibility {
  public static final String EMAIL_FIELD = "email";
  public static final String BOUND_ASSETS_FIELD = "boundAssets";
  public static final String TOP_HITS_SOURCE_EXCLUDES_PARAM = "source_excludes";

  private static final String TOP_HITS_TYPE = "top_hits";
  private static final String ALL_INDICES = "_all";
  private static final String WILDCARD = "*";

  /** Callers permitted to read a restricted field from returned {@code _source} documents. */
  public enum Audience {
    ADMINS_AND_BOTS,
    ADMINS;

    public boolean admits(SubjectContext subject) {
      return switch (this) {
        case ADMINS_AND_BOTS -> subject.isAdmin() || subject.isBot();
        case ADMINS -> subject.isAdmin();
      };
    }
  }

  /** One entity-type field restriction enforced via {@code _source.excludes}. */
  public record RestrictedField(String entityType, String field, Audience audience) {
    public RestrictedField {
      Objects.requireNonNull(entityType, "entityType");
      Objects.requireNonNull(field, "field");
      Objects.requireNonNull(audience, "audience");
    }
  }

  public static final List<RestrictedField> DEFAULT_RULES =
      List.of(
          new RestrictedField(Entity.USER, EMAIL_FIELD, Audience.ADMINS_AND_BOTS),
          new RestrictedField(Entity.ONTOLOGY_CONCEPT, BOUND_ASSETS_FIELD, Audience.ADMINS),
          // Older indexes can still carry consumer references without the application's read check.
          new RestrictedField(Entity.LLM_MODEL, "usedByAgents", Audience.ADMINS),
          new RestrictedField(Entity.PROMPT_TEMPLATE, "usedByAgents", Audience.ADMINS),
          new RestrictedField(Entity.MCP_SERVER, "usedByApplications", Audience.ADMINS));

  private final List<RestrictedField> rules;
  private final Function<String, IndexMapping> mappingLookup;
  private final Supplier<String> clusterAlias;

  public FieldVisibility(SearchRepository searchRepository) {
    this(DEFAULT_RULES, resolveLookup(searchRepository), searchRepository::getClusterAlias);
  }

  public FieldVisibility(
      List<RestrictedField> rules, Function<String, IndexMapping> mappingLookup) {
    this(rules, mappingLookup, () -> "");
  }

  public FieldVisibility(
      List<RestrictedField> rules,
      Function<String, IndexMapping> mappingLookup,
      Supplier<String> clusterAlias) {
    this.rules = List.copyOf(Objects.requireNonNull(rules, "rules"));
    this.mappingLookup = Objects.requireNonNull(mappingLookup, "mappingLookup");
    this.clusterAlias = Objects.requireNonNull(clusterAlias, "clusterAlias");
  }

  public static FieldVisibility defaults() {
    return new FieldVisibility(
        DEFAULT_RULES, FieldVisibility::lookupMapping, FieldVisibility::currentClusterAlias);
  }

  /** Fields that must be excluded from {@code _source} for {@code scope} reading {@code index}. */
  public Set<String> hiddenFields(AccessScope scope, String index) {
    Objects.requireNonNull(scope, "scope");
    return switch (scope) {
      case AccessScope.System ignored -> Set.of();
      case AccessScope.User user -> hiddenFieldsForSubject(user.subject(), index);
    };
  }

  /**
   * Returns a copy of {@code aggregation} whose {@code top_hits} sub-aggregations carry {@code
   * hiddenFields} in {@link #TOP_HITS_SOURCE_EXCLUDES_PARAM}, without mutating the caller's tree.
   */
  public static SearchAggregation withTopHitsExcludes(
      Set<String> hiddenFields, SearchAggregation aggregation) {
    SearchAggregation result = aggregation;
    if (aggregation != null
        && aggregation.getAggregationTree() != null
        && hiddenFields != null
        && !hiddenFields.isEmpty()) {
      SearchAggregationNode copied =
          copyWithTopHitsExcludes(
              aggregation.getAggregationTree(),
              hiddenFields,
              Collections.newSetFromMap(new IdentityHashMap<>()));
      result = new SearchAggregation(copied, aggregation.getRawAggregationMetadata());
    }
    return result;
  }

  private Set<String> hiddenFieldsForSubject(SubjectContext subject, String index) {
    Set<String> hidden = new LinkedHashSet<>();
    for (RestrictedField rule : rules) {
      if (!rule.audience().admits(subject) && targetsEntityType(index, rule.entityType())) {
        hidden.add(rule.field());
      }
    }
    return Collections.unmodifiableSet(hidden);
  }

  /**
   * Whether an index expression reaches the entity's documents. Each part is compared without its
   * remote-cluster and cluster-alias prefixes, which callers add through getIndexOrAliasName; an
   * excluded part ({@code -name}) never reaches.
   */
  private boolean targetsEntityType(String index, String entityType) {
    boolean targets = false;
    if (!nullOrEmpty(index)) {
      Set<String> names = entityIndexNames(entityType);
      targets =
          Arrays.stream(index.split(","))
              .map(String::trim)
              .filter(part -> !part.startsWith("-"))
              .map(this::withoutClusterPrefixes)
              .map(SearchClusterFitnessAnalyzer::stripRebuildSuffix)
              .anyMatch(part -> partMatchesEntity(part, names));
    }
    return targets;
  }

  private String withoutClusterPrefixes(String part) {
    String local = part.substring(part.lastIndexOf(':') + 1);
    String alias = clusterAlias.get();
    String prefix = nullOrEmpty(alias) ? "" : alias + IndexMapping.INDEX_NAME_SEPARATOR;
    return !prefix.isEmpty() && local.startsWith(prefix) ? local.substring(prefix.length()) : local;
  }

  private boolean partMatchesEntity(String part, Set<String> entityIndexNames) {
    boolean matches = false;
    if (!part.isEmpty()) {
      matches =
          ALL_INDICES.equals(part)
              || SearchClient.GLOBAL_SEARCH_ALIAS.equals(part)
              || entityIndexNames.stream().anyMatch(name -> matchesPattern(part, name));
    }
    return matches;
  }

  private Set<String> entityIndexNames(String entityType) {
    Set<String> names = new LinkedHashSet<>();
    names.add(entityType);
    names.add(entityType + "_search_index");
    IndexMapping mapping = mappingLookup.apply(entityType);
    if (mapping != null) {
      addIfPresent(names, mapping.getIndexName());
      addIfPresent(names, mapping.getAlias());
      if (mapping.getParentAliases() != null) {
        mapping.getParentAliases().forEach(alias -> addIfPresent(names, alias));
      }
      if (mapping.getChildAliases() != null) {
        mapping.getChildAliases().forEach(alias -> addIfPresent(names, alias));
      }
    }
    return names;
  }

  private static void addIfPresent(Set<String> target, String value) {
    if (!nullOrEmpty(value)) {
      target.add(value);
    }
  }

  private static boolean matchesPattern(String pattern, String candidate) {
    boolean matches;
    if (!pattern.contains(WILDCARD)) {
      matches = pattern.equalsIgnoreCase(candidate);
    } else {
      String regex =
          Arrays.stream(pattern.split("\\*", -1))
              .map(Pattern::quote)
              .collect(Collectors.joining(".*"));
      matches = Pattern.compile(regex, Pattern.CASE_INSENSITIVE).matcher(candidate).matches();
    }
    return matches;
  }

  private static Function<String, IndexMapping> resolveLookup(SearchRepository searchRepository) {
    return entityType ->
        searchRepository != null ? searchRepository.getIndexMapping(entityType) : null;
  }

  private static IndexMapping lookupMapping(String entityType) {
    SearchRepository repository = Entity.getSearchRepository();
    return repository != null ? repository.getIndexMapping(entityType) : null;
  }

  private static String currentClusterAlias() {
    SearchRepository repository = Entity.getSearchRepository();
    return repository != null ? repository.getClusterAlias() : "";
  }

  private static SearchAggregationNode copyWithTopHitsExcludes(
      SearchAggregationNode node, Set<String> hiddenFields, Set<SearchAggregationNode> visiting) {
    SearchAggregationNode copy = node;
    if (node != null && visiting.add(node)) {
      Map<String, String> params =
          node.getValue() == null ? new HashMap<>() : new HashMap<>(node.getValue());
      if (TOP_HITS_TYPE.equals(node.getType())) {
        params.put(
            TOP_HITS_SOURCE_EXCLUDES_PARAM,
            mergeExcludesCsv(params.get(TOP_HITS_SOURCE_EXCLUDES_PARAM), hiddenFields));
      }
      copy = new SearchAggregationNode(node.getType(), node.getName(), params);
      if (node.getChildren() != null) {
        for (SearchAggregationNode child : node.getChildren()) {
          copy.addChild(copyWithTopHitsExcludes(child, hiddenFields, visiting));
        }
      }
      visiting.remove(node);
    }
    return copy;
  }

  /** Splits a comma-separated field list into trimmed non-empty field names. */
  public static List<String> splitCsv(String csv) {
    List<String> fields = List.of();
    if (!nullOrEmpty(csv)) {
      fields =
          Arrays.stream(csv.split(","))
              .map(String::trim)
              .filter(field -> !field.isEmpty())
              .toList();
    }
    return fields;
  }

  /** Merges existing excludes with mandatory hidden fields while preserving order. */
  public static List<String> mergeExcludes(
      Collection<String> existingExcludes, Collection<String> hiddenFields) {
    Set<String> merged = new LinkedHashSet<>();
    if (existingExcludes != null) {
      merged.addAll(existingExcludes);
    }
    if (hiddenFields != null) {
      merged.addAll(hiddenFields);
    }
    return new ArrayList<>(merged);
  }

  /** Merges CSV excludes from a node parameter with mandatory hidden fields. */
  public static List<String> mergeExcludes(String csvExcludes, Collection<String> hiddenFields) {
    return mergeExcludes(splitCsv(csvExcludes), hiddenFields);
  }

  private static String mergeExcludesCsv(String existingCsv, Set<String> hiddenFields) {
    return String.join(",", mergeExcludes(existingCsv, hiddenFields));
  }
}
