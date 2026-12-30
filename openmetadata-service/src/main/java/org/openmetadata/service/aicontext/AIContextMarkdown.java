/*
 *  Copyright 2024 Collate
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
package org.openmetadata.service.aicontext;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.type.AIContext;
import org.openmetadata.schema.type.CardinalityDistribution;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.aicontext.AssetContext;
import org.openmetadata.schema.type.aicontext.ColumnProfileSummary;
import org.openmetadata.schema.type.aicontext.DataQuality;
import org.openmetadata.schema.type.aicontext.FieldContext;
import org.openmetadata.schema.type.aicontext.ForeignKey;
import org.openmetadata.schema.type.aicontext.GenericAssetContext;
import org.openmetadata.schema.type.aicontext.JoinHint;
import org.openmetadata.schema.type.aicontext.KnowledgeItem;
import org.openmetadata.schema.type.aicontext.LineageEdgeContext;
import org.openmetadata.schema.type.aicontext.Observability;
import org.openmetadata.schema.type.aicontext.TableContext;
import org.openmetadata.schema.type.aicontext.TableDataModel;
import org.openmetadata.schema.type.personaContext.ContextSection;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/**
 * Renders an {@link AIContext} as a self-describing markdown document for consumption by LLM agents,
 * following the Open Knowledge Format conventions: a YAML frontmatter block (type/title/tags/
 * timestamp) followed by structural sections (a {@code # Schema} table, foreign keys and frequent
 * joins as fully-qualified-name cross-links, business definitions, attached articles, and lineage).
 * Structural markdown is preferred over prose because it aids both human reading and agent retrieval.
 */
@Slf4j
public final class AIContextMarkdown {
  /**
   * Media type of the OKF-style markdown document produced by {@link #render}. The {@code
   * charset=UTF-8} parameter is required: the document embeds non-ASCII glyphs (em dashes, arrows,
   * the section sign) and, without an explicit charset, clients default {@code text/*} to
   * ISO-8859-1 (RFC 2616) and mojibake the UTF-8 bytes.
   */
  public static final String TEXT_MARKDOWN = "text/markdown; charset=UTF-8";

  /** {@code ?format=} value that selects the structured AIContext JSON over markdown. */
  public static final String FORMAT_JSON = "json";

  private static final int MAX_CONTENT_CHARS = 2000;
  private static final int MAX_SUMMARY_CHARS = 150;
  private static final int MAX_SAMPLE_CELL_CHARS = 120;
  private static final int MAX_PROFILE_ENUM_DISTINCT = 15;
  private static final int MAX_PROFILE_ENUM_CHARS = 160;
  private static final int MAX_JSON_KEYS_PER_COLUMN = 25;
  private static final int MAX_JSON_KEYS_CHARS = 300;
  private static final int MAX_JSON_KEY_DEPTH = 2;
  private static final String SYNTHETIC_OTHERS_BUCKET = "Others";
  private static final String JSON_DATA_TYPE = "JSON";
  private static final String JSON_DATA_TYPE_LOWER = "json";
  private static final String CODE_SEPARATOR = ", ";
  private static final String ELLIPSIS = "…";
  private static final String EMPTY_STRING_DISPLAY = "\"\"";
  private static final String CARDINALITY_ONE_TO_ONE = " [1:1]";
  private static final String CARDINALITY_OBSERVED_ONE_TO_ONE = " [1:1 observed in profile]";
  private static final String CARDINALITY_MANY_TO_ONE = " [N:1]";
  private static final Set<String> UNIQUE_CONSTRAINTS =
      Set.of("PRIMARY_KEY", "UNIQUE", "NOT_NULL_UNIQUE");
  private static final String ABSENT_CONSTRAINT_CELL = "--";
  private static final String SAMPLE_DATA_CAVEAT =
      "\n_Representative stored sample rows — not the full table; never count or aggregate over "
          + "them._\n";
  private static final String COLUMN_MAPPING_CAP_NOTE =
      "\n_Column mappings are capped at %d per edge — fetch the full lineage graph with "
          + "get_entity_lineage(entityType=`%s`, fqn=`%s`)._\n";
  private static final Set<ContextSection> LEGACY_RENDER_SECTIONS =
      EnumSet.complementOf(EnumSet.of(ContextSection.TAGS));

  private AIContextMarkdown() {}

  public static String render(AIContext context) {
    StringBuilder markdown = new StringBuilder();
    appendFrontmatter(markdown, context);
    appendEntitySections(markdown, context, LEGACY_RENDER_SECTIONS, "#");
    return markdown.toString().strip() + "\n";
  }

  static void appendEntitySections(
      StringBuilder markdown,
      AIContext context,
      Set<ContextSection> sections,
      String headingPrefix) {
    Set<ContextSection> selected =
        sections == null ? EnumSet.noneOf(ContextSection.class) : sections;
    if (selected.contains(ContextSection.DESCRIPTION)) {
      appendDescription(markdown, context);
    }
    appendAssetContext(
        markdown, context.getAssetContext(), context.getObservability(), selected, headingPrefix);
    if (selected.contains(ContextSection.TAGS)) {
      appendTags(markdown, context.getTags(), headingPrefix);
    }
    if (selected.contains(ContextSection.GLOSSARY_TERMS)) {
      appendKnowledgeSection(
          markdown, "Business Definitions", context.getGlossaryTerms(), headingPrefix, true);
    }
    if (selected.contains(ContextSection.METRICS)
        && (context.getAssetContext() == null
            || context.getAssetContext().getConceptContext() == null)) {
      appendKnowledgeSection(markdown, "Metrics", context.getMetrics(), headingPrefix, true);
    }
    if (selected.contains(ContextSection.ARTICLES)) {
      appendKnowledgeSection(
          markdown, "Knowledge Articles", context.getArticles(), headingPrefix, true);
    }
    if (selected.contains(ContextSection.LINEAGE)) {
      appendLineage(markdown, context, headingPrefix);
    }
    appendObservability(markdown, context.getObservability(), selected, headingPrefix);
  }

  private static void appendObservability(
      StringBuilder markdown,
      Observability observability,
      Set<ContextSection> sections,
      String headingPrefix) {
    if (observability != null) {
      if (sections.contains(ContextSection.PROFILE)) {
        appendProfile(markdown, observability, headingPrefix);
      }
      if (sections.contains(ContextSection.DATA_QUALITY)) {
        appendDataQuality(markdown, observability.getDataQuality(), headingPrefix);
      }
    }
  }

  private static void appendProfile(
      StringBuilder markdown, Observability observability, String headingPrefix) {
    boolean hasProfile =
        observability.getRowCount() != null || !nullOrEmpty(observability.getColumnProfiles());
    if (hasProfile) {
      appendHeading(markdown, headingPrefix, "Data Profile");
      if (observability.getRowCount() != null) {
        markdown
            .append("\n**Row count:** ")
            .append(number(observability.getRowCount()))
            .append('\n');
      }
      appendColumnProfiles(markdown, observability.getColumnProfiles());
    }
  }

  private static void appendColumnProfiles(
      final StringBuilder markdown, final List<ColumnProfileSummary> columns) {
    if (!nullOrEmpty(columns)) {
      final List<String> renderedValues =
          columns.stream().map(AIContextMarkdown::lowCardinalityValues).toList();
      final boolean hasValues = renderedValues.stream().anyMatch(value -> !nullOrEmpty(value));
      markdown
          .append("\n| Column | Null % | Distinct | Min | Max |")
          .append(hasValues ? " Values |\n" : "\n");
      markdown
          .append("|--------|--------|----------|-----|-----|")
          .append(hasValues ? "--------|\n" : "\n");
      for (int i = 0; i < columns.size(); i++) {
        appendColumnProfileRow(markdown, columns.get(i), hasValues, renderedValues.get(i));
      }
    }
  }

  private static void appendColumnProfileRow(
      final StringBuilder markdown,
      final ColumnProfileSummary column,
      final boolean hasValues,
      final String renderedValue) {
    markdown
        .append("| ")
        .append(cell(column.getName()))
        .append(" | ")
        .append(percent(column.getNullProportion()))
        .append(" | ")
        .append(number(column.getDistinctCount()))
        .append(" | ")
        .append(cell(column.getMin()))
        .append(" | ")
        .append(cell(column.getMax()))
        .append(" |");
    if (hasValues) {
      markdown.append(' ').append(cell(renderedValue)).append(" |");
    }
    markdown.append('\n');
  }

  private static String lowCardinalityValues(final ColumnProfileSummary column) {
    final String result;
    if (isLowCardinalityProfile(column)) {
      final List<String> spans =
          collectLowCardinalitySpans(
              column.getDistinctCount(), column.getCardinalityDistribution().getCategories());
      result = joinCodeSpansWithinBudget(spans, MAX_PROFILE_ENUM_CHARS);
    } else {
      result = "";
    }
    return result;
  }

  private static boolean isLowCardinalityProfile(final ColumnProfileSummary column) {
    final Double distinct = column.getDistinctCount();
    final CardinalityDistribution distribution = column.getCardinalityDistribution();
    return distinct != null
        && distinct > 0
        && distinct <= MAX_PROFILE_ENUM_DISTINCT
        && distribution != null
        && !nullOrEmpty(distribution.getCategories());
  }

  private static List<String> collectLowCardinalitySpans(
      final Double distinct, final List<String> categories) {
    final boolean hasExactCategories =
        distinct == Math.floor(distinct) && categories.size() == distinct.intValue();
    final List<String> spans = new ArrayList<>();
    for (final String category : categories) {
      final boolean skipSyntheticOthers =
          !hasExactCategories && SYNTHETIC_OTHERS_BUCKET.equals(category);
      if (category != null && !skipSyntheticOthers) {
        spans.add(category.isEmpty() ? EMPTY_STRING_DISPLAY : literalCodeSpan(category));
        if (spans.size() >= MAX_PROFILE_ENUM_DISTINCT) {
          break;
        }
      }
    }
    return spans;
  }

  private static String joinCodeSpansWithinBudget(
      final List<String> codeSpans, final int maxChars) {
    final StringBuilder joined = new StringBuilder();
    boolean elided = false;
    for (final String span : codeSpans) {
      final int separatorLength = joined.isEmpty() ? 0 : CODE_SEPARATOR.length();
      if (joined.length() + separatorLength + span.length() > maxChars) {
        elided = true;
        break;
      }
      if (!joined.isEmpty()) {
        joined.append(CODE_SEPARATOR);
      }
      joined.append(span);
    }
    final String result;
    if (!elided) {
      result = joined.toString();
    } else {
      result = joined.isEmpty() ? ELLIPSIS : joined + CODE_SEPARATOR + ELLIPSIS;
    }
    return result;
  }

  static String literalCodeSpan(final String value) {
    final String singleLine = value.replace("\r", "\\r").replace("\n", "\\n");
    final String fence = "`".repeat(maxBacktickRun(singleLine) + 1);
    final boolean needsPadding =
        singleLine.startsWith("`")
            || singleLine.endsWith("`")
            || (singleLine.startsWith(" ") && singleLine.endsWith(" ") && !singleLine.isBlank());
    return needsPadding ? fence + " " + singleLine + " " + fence : fence + singleLine + fence;
  }

  private static int maxBacktickRun(final String value) {
    int maxRun = 0;
    int currentRun = 0;
    for (int i = 0; i < value.length(); i++) {
      if (value.charAt(i) == '`') {
        currentRun++;
        if (currentRun > maxRun) {
          maxRun = currentRun;
        }
      } else {
        currentRun = 0;
      }
    }
    return maxRun;
  }

  /**
   * Says which of three states an all-zero test line means. They are identical in the counts above
   * and are opposite trust verdicts.
   *
   * <p>{@code total} is the discriminator and was ignored: gating only on passed+failed+aborted told
   * an asset with a suite but no test cases - a normal state, since the suite is created first -
   * that "no test has ever executed … treat quality here as unverified". This markdown is served
   * over REST and read by an LLM, so a wrong verdict propagates into answers.
   */
  private static void appendCoverageVerdict(
      StringBuilder markdown, DataQuality dataQuality, int executed) {
    int total = orZero(dataQuality.getTotal());
    if (total == 0) {
      markdown.append(
          "\n> No data-quality test is defined on this asset. Quality here is unmeasured - which is"
              + " neither good nor bad, and is not the same as tests passing.\n");
    } else if (executed == 0) {
      markdown
          .append("\n> None of the ")
          .append(total)
          .append(
              " data-quality tests defined on this asset has ever executed. This is NOT the same as"
                  + " passing: treat quality here as unverified.\n");
    }
  }

  private static void appendDataQuality(
      StringBuilder markdown, DataQuality dataQuality, String headingPrefix) {
    if (dataQuality != null) {
      appendHeading(markdown, headingPrefix, "Data Quality");
      markdown.append('\n');
      int executed =
          orZero(dataQuality.getPassed())
              + orZero(dataQuality.getFailed())
              + orZero(dataQuality.getAborted());
      markdown
          .append("Tests — passed: ")
          .append(orZero(dataQuality.getPassed()))
          .append(", failed: ")
          .append(orZero(dataQuality.getFailed()))
          .append(", aborted: ")
          .append(orZero(dataQuality.getAborted()))
          .append('\n');
      appendCoverageVerdict(markdown, dataQuality, executed);
      if (dataQuality.getFailed() != null && dataQuality.getFailed() > 0) {
        markdown
            .append("\n> ")
            .append(dataQuality.getFailed())
            .append(
                " data-quality test(s) are currently failing on this asset — qualify any answer accordingly.\n");
      }
    }
  }

  private static String number(Double value) {
    return value == null
        ? ""
        : (value == Math.floor(value) ? Long.toString(value.longValue()) : value.toString());
  }

  private static String percent(Double proportion) {
    return proportion == null ? "" : Math.round(proportion * 100) + "%";
  }

  private static int orZero(Integer value) {
    return value == null ? 0 : value;
  }

  public static String renderFound(AIContextFinder.FoundContext found) {
    StringBuilder markdown = new StringBuilder();
    markdown.append("# Relevant Knowledge\n");
    for (KnowledgeItem item : found.items()) {
      markdown
          .append("\n### ")
          .append(labelOf(item))
          .append(" (")
          .append(typeLabel(item))
          .append(")\n");
      appendYamlInline(markdown, item.getFullyQualifiedName());
      appendHierarchy(markdown, item);
      appendKnowledgeContent(markdown, item, true);
    }
    if (!found.candidateAssets().isEmpty()) {
      markdown.append("\n# Candidate Assets\n\n");
      for (AIContextFinder.CandidateAsset asset : found.candidateAssets()) {
        markdown
            .append("- `")
            .append(asset.fullyQualifiedName())
            .append("` (")
            .append(asset.entityType())
            .append(") — via `")
            .append(asset.via())
            .append("`\n");
      }
    }
    return markdown.toString().strip() + "\n";
  }

  /** A metric's place in its hierarchy; a count of 0 is left out, as most metrics have none. */
  private static void appendHierarchy(StringBuilder markdown, KnowledgeItem item) {
    if (item.getParent() != null) {
      appendYaml(markdown, "parent", item.getParent().getFullyQualifiedName());
    }
    if (orZero(item.getChildrenCount()) > 0) {
      markdown.append("childrenCount: ").append(item.getChildrenCount()).append('\n');
    }
  }

  private static String typeLabel(KnowledgeItem item) {
    return item.getType() == null
        ? ""
        : switch (item.getType()) {
          case GLOSSARY_TERM -> "Glossary Term";
          case METRIC -> "Metric";
          case PAGE -> "Article";
          case CONTEXT_MEMORY -> "Knowledge Pill";
        };
  }

  private static void appendFrontmatter(StringBuilder markdown, AIContext context) {
    markdown.append("---\n");
    appendYaml(markdown, "type", context.getEntityType());
    appendYaml(markdown, "title", titleOf(context));
    appendYaml(markdown, "description", summaryOf(context.getDescription()));
    appendYaml(markdown, "fullyQualifiedName", context.getFullyQualifiedName());
    if (context.getResource() != null) {
      appendYaml(markdown, "resource", context.getResource().toString());
    }
    if (!nullOrEmpty(context.getTags())) {
      markdown.append("tags: [");
      for (int i = 0; i < context.getTags().size(); i++) {
        if (i > 0) {
          markdown.append(", ");
        }
        markdown.append(yamlQuote(context.getTags().get(i)));
      }
      markdown.append("]\n");
    }
    if (context.getGeneratedAt() != null) {
      appendYaml(markdown, "timestamp", Instant.ofEpochMilli(context.getGeneratedAt()).toString());
    }
    markdown.append("---\n");
  }

  /**
   * The OKF {@code description} frontmatter key is a one-line summary; the full description stays
   * in the body. Takes the first line and bounds it so previews and index generators stay compact.
   */
  private static String summaryOf(String rawDescription) {
    String description = PromptText.forPrompt(rawDescription);
    String summary = null;
    if (!nullOrEmpty(description)) {
      String firstLine = description.strip().split("\n", 2)[0].strip();
      summary =
          firstLine.length() > MAX_SUMMARY_CHARS
              ? firstLine.substring(0, MAX_SUMMARY_CHARS) + "…"
              : firstLine;
    }
    return summary;
  }

  /**
   * Double-quotes a frontmatter scalar so YAML-significant characters in display names or FQNs
   * (quotes, colons, newlines) cannot break the document for downstream parsers.
   */
  private static String yamlQuote(String value) {
    return '"'
        + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")
        + '"';
  }

  private static String titleOf(AIContext context) {
    return !nullOrEmpty(context.getDisplayName())
        ? context.getDisplayName()
        : context.getFullyQualifiedName();
  }

  private static void appendYaml(StringBuilder markdown, String key, String value) {
    if (!nullOrEmpty(value)) {
      markdown.append(key).append(": ").append(yamlQuote(value)).append('\n');
    }
  }

  private static void appendDescription(StringBuilder markdown, AIContext context) {
    String description = PromptText.forPrompt(context.getDescription());
    if (!nullOrEmpty(description)) {
      markdown.append('\n').append(description.strip()).append('\n');
    }
  }

  private static void appendAssetContext(
      StringBuilder markdown,
      AssetContext assetContext,
      Observability observability,
      Set<ContextSection> sections,
      String headingPrefix) {
    if (assetContext != null && assetContext.getTable() != null) {
      appendTableContext(markdown, assetContext.getTable(), observability, sections, headingPrefix);
    }
    if (assetContext != null && assetContext.getConceptContext() != null) {
      ConceptContextMarkdown.append(
          markdown,
          assetContext.getConceptContext(),
          sections,
          headingPrefix,
          assetContext.getGeneric() == null ? null : assetContext.getGeneric().getDefinition());
    } else if (assetContext != null && assetContext.getGeneric() != null) {
      appendGenericContext(markdown, assetContext.getGeneric(), sections, headingPrefix);
    }
  }

  /**
   * The fallback sub-context: an asset's fields plus the definition backing it (a metric's
   * expression, a stored procedure's code, a query). Gated on SCHEMA like the table equivalent.
   */
  private static void appendGenericContext(
      StringBuilder markdown,
      GenericAssetContext generic,
      Set<ContextSection> sections,
      String headingPrefix) {
    if (sections.contains(ContextSection.SCHEMA)) {
      appendSchemaTable(markdown, generic.getFields(), headingPrefix);
      appendDefinition(markdown, generic.getDefinition(), headingPrefix);
    }
  }

  private static void appendDefinition(
      StringBuilder markdown, String definition, String headingPrefix) {
    if (!nullOrEmpty(definition)) {
      appendHeading(markdown, headingPrefix, "Definition");
      appendSqlBlock(markdown, definition);
    }
  }

  private static void appendTableContext(
      StringBuilder markdown,
      TableContext table,
      Observability observability,
      Set<ContextSection> sections,
      String headingPrefix) {
    if (sections.contains(ContextSection.SCHEMA)) {
      appendSchemaTable(markdown, table.getColumns(), headingPrefix);
      appendDataModel(markdown, table.getDataModel(), headingPrefix);
      appendSampleData(markdown, table.getColumns(), table.getSampleData(), headingPrefix);
    }
    if (sections.contains(ContextSection.GLOSSARY_TERMS)) {
      for (FieldContext column : listOrEmpty(table.getColumns())) {
        appendKnowledgeSection(
            markdown,
            "Column " + column.getName(),
            column.getGlossaryTerms(),
            headingPrefix + "#",
            true);
      }
    }
    if (sections.contains(ContextSection.CONSTRAINTS)) {
      appendPrimaryKey(markdown, table);
      appendForeignKeys(markdown, table, observability, headingPrefix);
    }
    if (sections.contains(ContextSection.JOINS)) {
      appendJoins(markdown, table.getFrequentJoins(), headingPrefix);
    }
    if (sections.contains(ContextSection.CONSTRAINTS)) {
      appendPartitions(markdown, table);
    }
  }

  private static void appendPrimaryKey(StringBuilder markdown, TableContext table) {
    if (!nullOrEmpty(table.getPrimaryKey())) {
      markdown
          .append("\n**Primary key:** ")
          .append(String.join(", ", table.getPrimaryKey()))
          .append('\n');
    }
  }

  private static void appendPartitions(StringBuilder markdown, TableContext table) {
    if (!nullOrEmpty(table.getPartitionColumns())) {
      markdown
          .append("\n**Partitioned by:** ")
          .append(String.join(", ", table.getPartitionColumns()))
          .append('\n');
    }
  }

  private static void appendSchemaTable(
      StringBuilder markdown, List<FieldContext> columns, String headingPrefix) {
    if (nullOrEmpty(columns)) {
      return;
    }
    appendHeading(markdown, headingPrefix, "Schema");
    markdown.append('\n');
    boolean hasTerms = columns.stream().anyMatch(column -> !nullOrEmpty(column.getGlossaryTerms()));
    markdown
        .append("| Column | Type | Constraint | Description |")
        .append(hasTerms ? " Glossary Terms |\n" : "\n");
    markdown
        .append("|--------|------|------------|-------------|")
        .append(hasTerms ? "---------------|\n" : "\n");
    for (FieldContext column : columns) {
      markdown
          .append("| ")
          .append(cell(column.getName()))
          .append(" | ")
          .append(cell(column.getDataType()))
          .append(" | ")
          .append(constraintCell(column.getConstraint()))
          .append(" | ")
          .append(cell(PromptText.forPrompt(column.getDescription())))
          .append(" |");
      if (hasTerms) {
        markdown
            .append(' ')
            .append(
                cell(
                    String.join(
                        ", ",
                        listOrEmpty(column.getGlossaryTerms()).stream()
                            .map(KnowledgeItem::getFullyQualifiedName)
                            .toList())))
            .append(" |");
      }
      markdown.append('\n');
    }
  }

  /**
   * Renders the permission-filtered, PII-masked sample rows the builder attached. Markdown — not the
   * structured JSON — is what the MCP {@code get_entity} tool and {@code /context} return by
   * default, so without this section the stored samples were only reachable through
   * {@code ?format=json}.
   */
  private static void appendSampleData(
      final StringBuilder markdown,
      final List<FieldContext> schemaColumns,
      final TableData sampleData,
      final String headingPrefix) {
    final List<String> columns = sampleData == null ? null : sampleData.getColumns();
    final List<List<Object>> rows = sampleData == null ? null : sampleData.getRows();
    if (!nullOrEmpty(columns) && !nullOrEmpty(rows)) {
      appendHeading(markdown, headingPrefix, "Sample Data");
      markdown.append(SAMPLE_DATA_CAVEAT).append('\n');
      appendSampleRow(markdown, columns, columns.size());
      markdown.append("|---".repeat(columns.size())).append("|\n");
      for (final List<Object> row : rows) {
        appendSampleRow(markdown, row, columns.size());
      }
      appendObservedJsonKeys(markdown, schemaColumns, sampleData);
    }
  }

  private static void appendObservedJsonKeys(
      final StringBuilder markdown,
      final List<FieldContext> schemaColumns,
      final TableData sampleData) {
    final Map<String, List<String>> jsonKeys =
        extractJsonKeysFromSampleData(schemaColumns, sampleData);
    if (!jsonKeys.isEmpty()) {
      markdown.append("\n**Observed JSON keys (non-exhaustive):**\n");
      for (final Map.Entry<String, List<String>> entry : jsonKeys.entrySet()) {
        final List<String> keySpans =
            entry.getValue().stream().map(AIContextMarkdown::literalCodeSpan).toList();
        markdown
            .append("- ")
            .append(literalCodeSpan(entry.getKey()))
            .append(": ")
            .append(joinCodeSpansWithinBudget(keySpans, MAX_JSON_KEYS_CHARS))
            .append('\n');
      }
    }
  }

  private static Map<String, List<String>> extractJsonKeysFromSampleData(
      final List<FieldContext> schemaColumns, final TableData sampleData) {
    final Map<String, List<String>> result = new LinkedHashMap<>();
    final List<String> sampleCols = sampleData == null ? null : sampleData.getColumns();
    final List<List<Object>> rows = sampleData == null ? null : sampleData.getRows();
    if (!nullOrEmpty(schemaColumns) && !nullOrEmpty(sampleCols) && !nullOrEmpty(rows)) {
      final ColumnIndex<Integer> sampleIndex = buildSampleColumnIndex(sampleCols);
      for (final FieldContext field : schemaColumns) {
        collectJsonKeysIfJsonField(field, sampleIndex, rows, result);
      }
    }
    return result;
  }

  private static ColumnIndex<Integer> buildSampleColumnIndex(final List<String> sampleCols) {
    final Map<String, Integer> entries = new LinkedHashMap<>();
    for (int i = 0; i < sampleCols.size(); i++) {
      final String col = sampleCols.get(i);
      if (!nullOrEmpty(col)) {
        entries.putIfAbsent(col, i);
      }
    }
    return ColumnIndex.build(entries);
  }

  private static void collectJsonKeysIfJsonField(
      final FieldContext field,
      final ColumnIndex<Integer> sampleIndex,
      final List<List<Object>> rows,
      final Map<String, List<String>> result) {
    if (field != null && !nullOrEmpty(field.getName()) && isJsonColumn(field)) {
      final Integer columnIndex = sampleIndex.resolve(field.getName());
      if (columnIndex != null) {
        final List<String> keys = collectJsonKeysForColumn(rows, columnIndex);
        if (!keys.isEmpty()) {
          result.put(field.getName(), keys);
        }
      }
    }
  }

  private static List<String> collectJsonKeysForColumn(
      final List<List<Object>> rows, final int columnIndex) {
    final Set<String> keys = new LinkedHashSet<>();
    for (final List<Object> row : rows) {
      if (row != null && columnIndex < row.size() && row.get(columnIndex) != null) {
        final JsonNode node = toJsonNode(row.get(columnIndex));
        if (node != null) {
          collectJsonObjectKeys(node, "", 1, keys);
        }
        if (keys.size() >= MAX_JSON_KEYS_PER_COLUMN) {
          break;
        }
      }
    }
    return List.copyOf(keys);
  }

  private static boolean isJsonColumn(final FieldContext field) {
    final String dataType = field.getDataType();
    return JSON_DATA_TYPE.equalsIgnoreCase(field.getDataTypeEnum())
        || (dataType != null && dataType.toLowerCase(Locale.ROOT).contains(JSON_DATA_TYPE_LOWER));
  }

  private static JsonNode toJsonNode(final Object raw) {
    JsonNode parsed = null;
    try {
      if (raw instanceof JsonNode node) {
        parsed = node;
      } else if (raw instanceof String text) {
        final String trimmed = text.strip();
        if (trimmed.startsWith("{")) {
          parsed = JsonUtils.readTree(trimmed);
        }
      } else if (raw instanceof Map<?, ?>) {
        parsed = JsonUtils.valueToTree(raw);
      }
    } catch (JsonParsingException | IllegalArgumentException ex) {
      LOG.debug("Skipping unparseable JSON sample value: {}", ex.getMessage());
    }
    return parsed;
  }

  private static void collectJsonObjectKeys(
      final JsonNode node, final String prefix, final int depth, final Set<String> out) {
    if (node.isObject() && depth <= MAX_JSON_KEY_DEPTH && out.size() < MAX_JSON_KEYS_PER_COLUMN) {
      final Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
      while (fields.hasNext() && out.size() < MAX_JSON_KEYS_PER_COLUMN) {
        final Map.Entry<String, JsonNode> entry = fields.next();
        final String path = prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey();
        out.add(path);
        if (entry.getValue().isObject() && depth < MAX_JSON_KEY_DEPTH) {
          collectJsonObjectKeys(entry.getValue(), path, depth + 1, out);
        }
      }
    }
  }

  /**
   * Pads every row out to the declared column count and drops anything beyond it: a stored payload
   * whose rows disagree with its header would otherwise render a misaligned table, and one ragged
   * row silently shifts every value under the wrong column name.
   */
  private static void appendSampleRow(StringBuilder markdown, List<?> row, int width) {
    List<?> values = listOrEmpty(row);
    for (int i = 0; i < width; i++) {
      markdown
          .append("| ")
          .append(sampleCell(i < values.size() ? values.get(i) : null))
          .append(' ');
    }
    markdown.append("|\n");
  }

  /**
   * A stored sample value can be a nested object, a long text blob, or carry the pipes and line
   * breaks that delimit a markdown table. Values are flattened to one line and capped so a single
   * blob column cannot crowd the rest of the context out of the model's window.
   */
  static String sampleCell(Object value) {
    String text = value == null ? "" : cell(Objects.toString(value).replaceAll("\\R+", " "));
    return text.length() > MAX_SAMPLE_CELL_CHARS
        ? text.substring(0, MAX_SAMPLE_CELL_CHARS) + "…"
        : text;
  }

  private static void appendDataModel(
      StringBuilder markdown, TableDataModel dataModel, String headingPrefix) {
    if (dataModel != null) {
      appendHeading(markdown, headingPrefix, "Data Model");
      appendDataModelMeta(markdown, dataModel);
      appendSqlBlock(markdown, dataModel.getSql());
    }
  }

  private static void appendDataModelMeta(StringBuilder markdown, TableDataModel dataModel) {
    StringBuilder meta = new StringBuilder();
    appendMetaPart(meta, "Type", dataModel.getModelType());
    appendMetaPart(meta, "Path", dataModel.getPath());
    appendMetaPart(meta, "Project", dataModel.getSourceProject());
    if (meta.length() > 0) {
      markdown.append('\n').append(meta).append('\n');
    }
  }

  private static void appendMetaPart(StringBuilder meta, String label, String value) {
    if (!nullOrEmpty(value)) {
      if (meta.length() > 0) {
        meta.append(" · ");
      }
      meta.append("**").append(label).append(":** `").append(inlineCodeValue(value)).append('`');
    }
  }

  static void appendSqlBlock(StringBuilder markdown, String sql) {
    if (!nullOrEmpty(sql)) {
      markdown.append("\n```sql\n").append(sql.strip()).append("\n```\n");
    }
  }

  private static void appendForeignKeys(
      final StringBuilder markdown,
      final TableContext table,
      final Observability observability,
      final String headingPrefix) {
    final List<ForeignKey> foreignKeys = table.getForeignKeys();
    if (!nullOrEmpty(foreignKeys)) {
      final ForeignKeyEvidence evidence = ForeignKeyEvidence.from(table, observability);
      appendHeading(markdown, headingPrefix, "Foreign Keys");
      markdown.append('\n');
      for (final ForeignKey foreignKey : foreignKeys) {
        markdown
            .append("- `")
            .append(joinNonBlank(foreignKey.getColumns()))
            .append("` → `")
            .append(joinNonBlank(foreignKey.getReferredColumns()))
            .append('`')
            .append(cardinalitySuffix(foreignKey, evidence))
            .append('\n');
      }
    }
  }

  /** Joins column names defensively: a malformed constraint with null/blank entries must not
   * render "null" into (or fail) the whole context response. */
  private static String joinNonBlank(final List<String> values) {
    final StringBuilder joined = new StringBuilder();
    for (final String value : values == null ? List.<String>of() : values) {
      if (!nullOrEmpty(value)) {
        if (joined.length() > 0) {
          joined.append(CODE_SEPARATOR);
        }
        joined.append(value);
      }
    }
    return joined.toString();
  }

  private static String cardinalitySuffix(
      final ForeignKey foreignKey, final ForeignKeyEvidence evidence) {
    final String declared = foreignKey.getRelationshipType();
    final List<String> fromCols = listOrEmpty(foreignKey.getColumns());
    final String suffix;
    if (!nullOrEmpty(declared)) {
      suffix = " (" + declared + ")";
    } else if (fromCols.isEmpty()) {
      suffix = "";
    } else {
      suffix = inferredCardinality(fromCols, evidence);
    }
    return suffix;
  }

  private static String inferredCardinality(
      final List<String> fromCols, final ForeignKeyEvidence evidence) {
    final String result;
    if (isUniqueByConstraint(fromCols, evidence)) {
      result = CARDINALITY_ONE_TO_ONE;
    } else if (isUniqueInFullProfile(fromCols, evidence)) {
      result = CARDINALITY_OBSERVED_ONE_TO_ONE;
    } else {
      result = CARDINALITY_MANY_TO_ONE;
    }
    return result;
  }

  private static boolean isUniqueByConstraint(
      final List<String> fromCols, final ForeignKeyEvidence evidence) {
    final boolean matchesSingleUnique =
        fromCols.size() == 1
            && !nullOrEmpty(fromCols.getFirst())
            && Boolean.TRUE.equals(evidence.uniqueByColumn().resolve(fromCols.getFirst()));
    return matchesPrimaryKey(fromCols, evidence) || matchesSingleUnique;
  }

  private static boolean matchesPrimaryKey(
      final List<String> fromCols, final ForeignKeyEvidence evidence) {
    final Set<String> fkExact = nonEmptySet(fromCols);
    final boolean result;
    if (evidence.pkExact().isEmpty() || fkExact.isEmpty()) {
      result = false;
    } else if (fkExact.equals(evidence.pkExact())) {
      result = true;
    } else {
      result =
          !evidence.hasAmbiguousName(fkExact)
              && !evidence.hasAmbiguousName(evidence.pkExact())
              && lowerSet(fkExact).equals(lowerSet(evidence.pkExact()));
    }
    return result;
  }

  private static boolean isUniqueInFullProfile(
      final List<String> fromCols, final ForeignKeyEvidence evidence) {
    boolean uniqueObserved = false;
    if (evidence.fullTableProfile() && fromCols.size() == 1 && !nullOrEmpty(fromCols.getFirst())) {
      final ColumnProfileSummary profile = evidence.profilesByColumn().resolve(fromCols.getFirst());
      uniqueObserved = profile != null && Double.valueOf(1.0).equals(profile.getUniqueProportion());
    }
    return uniqueObserved;
  }

  private static boolean isUniqueConstraint(final String constraint) {
    return !nullOrEmpty(constraint)
        && UNIQUE_CONSTRAINTS.contains(constraint.toUpperCase(Locale.ROOT));
  }

  private static Set<String> nonEmptySet(final List<String> values) {
    final Set<String> result = new HashSet<>();
    for (final String value : listOrEmpty(values)) {
      if (!nullOrEmpty(value)) {
        result.add(value);
      }
    }
    return result;
  }

  private static Set<String> lowerSet(final Set<String> values) {
    final Set<String> result = new HashSet<>();
    for (final String value : values) {
      result.add(value.toLowerCase(Locale.ROOT));
    }
    return result;
  }

  private record ColumnIndex<V>(
      Map<String, V> exact, Map<String, V> uniqueLower, Set<String> ambiguousLower) {

    static <V> ColumnIndex<V> build(final Map<String, V> entries) {
      final Map<String, V> exactMap = new HashMap<>();
      final Map<String, V> lowerMap = new HashMap<>();
      final Set<String> ambiguous = new HashSet<>();
      for (final Map.Entry<String, V> entry : entries.entrySet()) {
        final String key = entry.getKey();
        if (!nullOrEmpty(key)) {
          exactMap.putIfAbsent(key, entry.getValue());
          recordLowerEntry(key.toLowerCase(Locale.ROOT), entry.getValue(), lowerMap, ambiguous);
        }
      }
      return new ColumnIndex<>(exactMap, lowerMap, ambiguous);
    }

    private static <V> void recordLowerEntry(
        final String lower,
        final V value,
        final Map<String, V> lowerMap,
        final Set<String> ambiguous) {
      if (ambiguous.contains(lower)) {
        lowerMap.remove(lower);
      } else if (lowerMap.containsKey(lower)) {
        lowerMap.remove(lower);
        ambiguous.add(lower);
      } else {
        lowerMap.put(lower, value);
      }
    }

    V resolve(final String name) {
      final V result;
      if (nullOrEmpty(name)) {
        result = null;
      } else if (exact.containsKey(name)) {
        result = exact.get(name);
      } else {
        result = uniqueLower.get(name.toLowerCase(Locale.ROOT));
      }
      return result;
    }
  }

  private record ForeignKeyEvidence(
      Set<String> pkExact,
      ColumnIndex<Boolean> uniqueByColumn,
      ColumnIndex<ColumnProfileSummary> profilesByColumn,
      boolean fullTableProfile) {

    static ForeignKeyEvidence from(final TableContext table, final Observability observability) {
      final Map<String, Boolean> constraintEntries = new LinkedHashMap<>();
      for (final FieldContext column : listOrEmpty(table.getColumns())) {
        if (column != null && !nullOrEmpty(column.getName())) {
          constraintEntries.put(column.getName(), isUniqueConstraint(column.getConstraint()));
        }
      }
      final Map<String, ColumnProfileSummary> profileEntries = new LinkedHashMap<>();
      if (observability != null) {
        for (final ColumnProfileSummary profile : listOrEmpty(observability.getColumnProfiles())) {
          if (profile != null && !nullOrEmpty(profile.getName())) {
            profileEntries.put(profile.getName(), profile);
          }
        }
      }
      final boolean isFullTableProfile =
          observability != null && observability.getProfileSample() == null;
      return new ForeignKeyEvidence(
          nonEmptySet(table.getPrimaryKey()),
          ColumnIndex.build(constraintEntries),
          ColumnIndex.build(profileEntries),
          isFullTableProfile);
    }

    boolean hasAmbiguousName(final Set<String> names) {
      return names.stream()
          .anyMatch(
              name -> uniqueByColumn.ambiguousLower().contains(name.toLowerCase(Locale.ROOT)));
    }
  }

  private static void appendJoins(
      StringBuilder markdown, List<JoinHint> joins, String headingPrefix) {
    if (nullOrEmpty(joins)) {
      return;
    }
    appendHeading(markdown, headingPrefix, "Frequent Joins");
    markdown.append('\n');
    for (JoinHint join : joins) {
      markdown
          .append("- `")
          .append(cell(join.getColumn()))
          .append("` ↔ `")
          .append(cell(join.getJoinedWith()))
          .append('`')
          .append(join.getJoinCount() == null ? "" : " (" + join.getJoinCount() + "×)")
          .append('\n');
    }
  }

  static void appendKnowledgeSection(
      StringBuilder markdown,
      String heading,
      List<KnowledgeItem> items,
      String headingPrefix,
      boolean truncateContent) {
    if (nullOrEmpty(items)) {
      return;
    }
    appendHeading(markdown, headingPrefix, heading);
    for (KnowledgeItem item : items) {
      markdown.append('\n').append(headingPrefix).append("## ").append(labelOf(item)).append('\n');
      appendYamlInline(markdown, item.getFullyQualifiedName());
      appendKnowledgeContent(markdown, item, truncateContent);
    }
  }

  /**
   * Renders a knowledge item's body, appending a retrieval hint whenever the content was excerpted
   * or omitted to fit the context budget, so the agent knows the full text is a fetch away.
   */
  private static void appendKnowledgeContent(
      StringBuilder markdown, KnowledgeItem item, boolean truncateContent) {
    // Stripped before truncation: an excerpt cut out of an inline base64 image would be pure
    // padding, and would spend the whole excerpt budget saying nothing.
    String promptContent = PromptText.withoutImages(item.getContent());
    if (!nullOrEmpty(promptContent)) {
      String content = promptContent.strip();
      markdown.append('\n').append(truncateContent ? truncate(content) : content).append('\n');
      // The cue only rides alongside visible content (it is charged to the item's budget share in
      // fitItem); a reference-only item renders the fetch hint below instead.
      if (Boolean.TRUE.equals(item.getStale())) {
        markdown.append(staleCue(item));
      }
    }
    if (Boolean.TRUE.equals(item.getContentTruncated())) {
      markdown
          .append("\n_Excerpt — fetch the full content with get_entity_details(entityType=`")
          .append(item.getType() == null ? "" : item.getType().value())
          .append("`, fqn=`")
          .append(nullOrEmpty(item.getFullyQualifiedName()) ? "" : item.getFullyQualifiedName())
          .append("`, include=[\"content\"])._\n");
    }
  }

  private static void appendYamlInline(StringBuilder markdown, String fqn) {
    if (!nullOrEmpty(fqn)) {
      markdown.append('`').append(fqn).append("`\n");
    }
  }

  /**
   * The stale trust cue rendered for a knowledge item in Compact Markdown. Its exact length is
   * charged to the item's budget share in {@code AIContextBuilder.fitItem}, so cue + excerpt can
   * never push a bundle past the caller's knowledge budget.
   */
  static String staleCue(KnowledgeItem item) {
    List<String> reasons = listOrEmpty(item.getStaleReasons());
    return "\n_⚠ Stale"
        + (reasons.isEmpty() ? "" : " — " + String.join(", ", reasons))
        + ". Weigh this against the asset's current state before relying on it for decisions._\n";
  }

  private static String labelOf(KnowledgeItem item) {
    return !nullOrEmpty(item.getDisplayName()) ? item.getDisplayName() : item.getName();
  }

  private static void appendLineage(
      StringBuilder markdown, AIContext context, String headingPrefix) {
    boolean hasLineage =
        !nullOrEmpty(context.getUpstream())
            || !nullOrEmpty(context.getDownstream())
            || !nullOrEmpty(context.getUpstreamEdges())
            || !nullOrEmpty(context.getDownstreamEdges());
    if (hasLineage) {
      appendHeading(markdown, headingPrefix, "Lineage");
      markdown.append('\n');
      appendLineageDirection(
          markdown,
          "Upstream",
          context.getUpstream(),
          context.getUpstreamEdges(),
          context.getFullyQualifiedName(),
          true);
      appendLineageDirection(
          markdown,
          "Downstream",
          context.getDownstream(),
          context.getDownstreamEdges(),
          context.getFullyQualifiedName(),
          false);
      appendMappingCapNote(markdown, context);
    }
  }

  private static void appendLineageDirection(
      StringBuilder markdown,
      String label,
      List<String> fqns,
      List<LineageEdgeContext> edges,
      String assetFqn,
      boolean upstream) {
    if (hasColumnMappings(edges)) {
      markdown.append("**").append(label).append(":**\n");
      listOrEmpty(edges).forEach(edge -> appendLineageEdge(markdown, edge, assetFqn, upstream));
      markdown.append('\n');
    } else if (!nullOrEmpty(fqns)) {
      markdown.append("**").append(label).append(":** ").append(codeJoin(fqns)).append('\n');
    }
  }

  private static boolean hasColumnMappings(List<LineageEdgeContext> edges) {
    return listOrEmpty(edges).stream().anyMatch(edge -> !nullOrEmpty(edge.getColumns()));
  }

  private static void appendLineageEdge(
      StringBuilder markdown, LineageEdgeContext edge, String assetFqn, boolean upstream) {
    markdown.append("- `").append(inlineCodeValue(edge.getFullyQualifiedName())).append("`\n");
    String sourcePrefix = upstream ? edge.getFullyQualifiedName() : assetFqn;
    String targetPrefix = upstream ? assetFqn : edge.getFullyQualifiedName();
    listOrEmpty(edge.getColumns())
        .forEach(mapping -> appendColumnMapping(markdown, mapping, sourcePrefix, targetPrefix));
  }

  private static void appendColumnMapping(
      StringBuilder markdown, ColumnLineage mapping, String sourcePrefix, String targetPrefix) {
    String toColumn = mapping.getToColumn();
    if (!nullOrEmpty(toColumn) && !toColumn.isBlank()) {
      String sourceColumns = shortNames(mapping.getFromColumns(), sourcePrefix);
      markdown
          .append("  - `")
          .append(sourceColumns.isEmpty() ? "→ " : sourceColumns + " → ")
          .append(inlineCodeValue(shortName(toColumn, targetPrefix)))
          .append(functionSuffix(mapping.getFunction()))
          .append("`\n");
    }
  }

  private static String shortNames(List<String> fqns, String prefix) {
    return String.join(
        ", ",
        listOrEmpty(fqns).stream()
            .filter(fqn -> !nullOrEmpty(fqn) && !fqn.isBlank())
            .map(fqn -> inlineCodeValue(shortName(fqn, prefix)))
            .toList());
  }

  static String shortName(String fqn, String prefix) {
    String result = fqn == null ? "" : fqn;
    if (fqn != null && prefix != null && fqn.startsWith(prefix + Entity.SEPARATOR)) {
      result = fqn.substring(prefix.length() + Entity.SEPARATOR.length());
    }
    return result;
  }

  private static String functionSuffix(String function) {
    String safeFunction = inlineCodeValue(function);
    return safeFunction.isEmpty() ? "" : " (" + safeFunction + ")";
  }

  private static void appendMappingCapNote(StringBuilder markdown, AIContext context) {
    if (hasCappedMappings(context)) {
      markdown.append(
          COLUMN_MAPPING_CAP_NOTE.formatted(
              AIContextBuilder.MAX_COLUMN_MAPPINGS_PER_EDGE,
              inlineCodeValue(Objects.toString(context.getEntityType(), "")),
              inlineCodeValue(Objects.toString(context.getFullyQualifiedName(), ""))));
    }
  }

  private static boolean hasCappedMappings(AIContext context) {
    return Stream.concat(
            listOrEmpty(context.getUpstreamEdges()).stream(),
            listOrEmpty(context.getDownstreamEdges()).stream())
        .anyMatch(edge -> Boolean.TRUE.equals(edge.getColumnsTruncated()));
  }

  private static String codeJoin(List<String> values) {
    StringBuilder joined = new StringBuilder();
    for (int i = 0; i < values.size(); i++) {
      if (i > 0) {
        joined.append(", ");
      }
      joined.append('`').append(inlineCodeValue(values.get(i))).append('`');
    }
    return joined.toString();
  }

  static String inlineCodeValue(String value) {
    return nullOrEmpty(value) ? "" : value.replace("`", "").replaceAll("\\R+", " ").strip();
  }

  private static void appendTags(StringBuilder markdown, List<String> tags, String headingPrefix) {
    if (!nullOrEmpty(tags)) {
      appendHeading(markdown, headingPrefix, "Tags");
      markdown.append("\n").append(codeJoin(tags)).append('\n');
    }
  }

  static void appendHeading(StringBuilder markdown, String headingPrefix, String heading) {
    markdown.append('\n').append(headingPrefix).append(' ').append(heading).append('\n');
  }

  static String cell(String value) {
    return nullOrEmpty(value) ? "" : value.replace("|", "\\|").replace("\n", " ").strip();
  }

  private static String constraintCell(String constraint) {
    return nullOrEmpty(constraint) ? ABSENT_CONSTRAINT_CELL : cell(constraint);
  }

  private static String truncate(String value) {
    return value.length() > MAX_CONTENT_CHARS ? value.substring(0, MAX_CONTENT_CHARS) + "…" : value;
  }
}
