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

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.openmetadata.service.Entity;

/**
 * Which access attribute each Data Insights snapshot type can be judged on, as stored in the copy
 * ({@code di-data-assets-*}). Every policy leaf that reads an attribute looks its type up here, so
 * no field is dropped silently. {@code DataInsightSnapshotFieldsTest} rebuilds this table from
 * {@code dataInsights/config.json}, the live index mappings and the entity schemas, so drift fails
 * the build (ADR:2026-12-10-data-insights-snapshot-charts-apply-the-callers-search-policy).
 */
public final class DataInsightSnapshotFields {

  /** An entity attribute a policy leaf reads. */
  public enum Attribute {
    OWNERS,
    DOMAINS,
    TAGS,
    REVIEWERS,
    CERTIFICATION,
    SERVICE,
    SERVICE_TYPE
  }

  /** How the copy holds an attribute for one entity type. */
  public enum Availability {
    /** The copy stores it under the live field name. */
    SAME,
    /** The entity type has no such attribute, so a leaf on it decides the same on every row. */
    ABSENT,
    /** The entity has the attribute, but the copy does not hold what the evaluator reads. */
    UNKNOWN
  }

  /**
   * Types whose rows a policy that cannot judge them leaves out, rather than refusing the read:
   * every attribute of a test case row is unknown on the copy, so a condition over all resources
   * would otherwise refuse every snapshot chart
   * (ADR:2026-12-10-data-insights-snapshot-charts-apply-the-callers-search-policy, default 6).
   */
  public static final Set<String> LEFT_OUT_WHEN_UNJUDGED = Set.of(Entity.TEST_CASE);

  /** Data-quality types that reach the copy's wildcard as live index documents, not snapshots. */
  public static final Set<String> LIVE_ALIAS_TYPES =
      Set.of(Entity.TEST_CASE_RESULT, Entity.TEST_CASE_RESOLUTION_STATUS);

  /**
   * Types whose tag rules also read the tags of inline children (columns, tasks, schema fields,
   * features), which the copy does not hold (ADR:2026-11-03-tag-conditions-see-the-tags-of-inline-children).
   */
  public static final Set<String> TYPES_WITH_INLINE_CHILD_TAGS =
      Set.of(
          Entity.TABLE,
          Entity.DASHBOARD_DATA_MODEL,
          Entity.PIPELINE,
          Entity.TOPIC,
          Entity.CONTAINER,
          Entity.SEARCH_INDEX,
          Entity.MLMODEL,
          Entity.API_ENDPOINT);

  private static final Map<String, Map<Attribute, Availability>> TABLE = buildTable();

  private DataInsightSnapshotFields() {}

  /** The snapshot entity types, in {@code DataAssetType} order. */
  public static Set<String> snapshotTypes() {
    return TABLE.keySet();
  }

  /** How {@code entityType}'s snapshot documents hold {@code attribute}. */
  public static Availability availability(String entityType, Attribute attribute) {
    Map<Attribute, Availability> row = TABLE.get(entityType);
    if (row == null) {
      throw new IllegalArgumentException("Not a Data Insights snapshot type: " + entityType);
    }
    return row.get(attribute);
  }

  private static Map<String, Map<Attribute, Availability>> buildTable() {
    Set<Attribute> noReviewers = EnumSet.of(Attribute.REVIEWERS);
    Set<Attribute> noService = EnumSet.of(Attribute.SERVICE, Attribute.SERVICE_TYPE);
    Set<Attribute> none = EnumSet.noneOf(Attribute.class);
    Set<Attribute> childTags = EnumSet.of(Attribute.TAGS);
    Map<String, Map<Attribute, Availability>> table = new LinkedHashMap<>();
    put(table, Entity.TABLE, noReviewers, childTags);
    put(table, Entity.STORED_PROCEDURE, noReviewers, none);
    put(table, Entity.DATABASE_SCHEMA, noReviewers, none);
    put(table, Entity.DATABASE, noReviewers, none);
    put(table, Entity.CHART, noReviewers, none);
    put(table, Entity.DASHBOARD, noReviewers, none);
    put(table, Entity.DASHBOARD_DATA_MODEL, noReviewers, childTags);
    put(table, Entity.PIPELINE, noReviewers, childTags);
    put(table, Entity.TOPIC, noReviewers, childTags);
    put(table, Entity.CONTAINER, noReviewers, childTags);
    put(table, Entity.SEARCH_INDEX, noReviewers, childTags);
    put(table, Entity.MLMODEL, noReviewers, childTags);
    put(table, Entity.LLM_MODEL, EnumSet.of(Attribute.SERVICE_TYPE), noReviewers);
    put(
        table,
        Entity.MCP_SERVER,
        EnumSet.of(Attribute.SERVICE_TYPE),
        EnumSet.of(Attribute.REVIEWERS, Attribute.SERVICE));
    put(table, Entity.AI_APPLICATION, noService, noReviewers);
    put(table, Entity.DATA_PRODUCT, noService, noReviewers);
    put(
        table,
        Entity.GLOSSARY_TERM,
        EnumSet.of(Attribute.CERTIFICATION, Attribute.SERVICE, Attribute.SERVICE_TYPE),
        none);
    put(
        table,
        Entity.TAG,
        EnumSet.of(
            Attribute.TAGS, Attribute.CERTIFICATION, Attribute.SERVICE, Attribute.SERVICE_TYPE),
        noReviewers);
    put(table, Entity.METRIC, noService, noReviewers);
    put(table, Entity.API_ENDPOINT, noReviewers, childTags);
    // A test case is authorized as the entity it tests, whose attributes its snapshot does not
    // hold.
    put(table, Entity.TEST_CASE, none, EnumSet.allOf(Attribute.class));
    return Collections.unmodifiableMap(table);
  }

  private static void put(
      Map<String, Map<Attribute, Availability>> table,
      String entityType,
      Set<Attribute> absent,
      Set<Attribute> unknown) {
    Map<Attribute, Availability> row = new EnumMap<>(Attribute.class);
    for (Attribute attribute : Attribute.values()) {
      Availability availability = Availability.SAME;
      if (absent.contains(attribute)) {
        availability = Availability.ABSENT;
      } else if (unknown.contains(attribute)) {
        availability = Availability.UNKNOWN;
      }
      row.put(attribute, availability);
    }
    table.put(entityType, Collections.unmodifiableMap(row));
  }
}
