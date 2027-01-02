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

import java.io.StringWriter;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.riot.out.NodeFmtLib;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.service.rdf.RdfUtils;
import org.openmetadata.service.security.mask.PIIMasker;
import org.openmetadata.service.util.EntityUtil;

/**
 * Projects deterministic, bounded OKF (Ontology Knowledge Fabric) column- and table-level signals
 * from OpenMetadata {@link Table} metadata, profiles, and PII-masked sample data into the dedicated
 * named graph {@code <baseUri>graph/okf-signals}
 * (ADR:2027-01-01-rdf-okf-signals-live-in-a-dedicated-named-graph).
 */
public final class RdfOkfSignalProjector {
  public static final String OKF_SIGNALS_GRAPH_SUFFIX = "graph/okf-signals";
  private static final String XSD_NS = "http://www.w3.org/2001/XMLSchema#";

  /** Predicates managed by this projector; external SQL-parity predicates remain untouched. */
  public static final Set<String> OWNED_PREDICATES =
      Set.of(
          OM_NS + "fullyQualifiedName",
          OM_NS + "profileTopValues",
          OM_NS + "isExhaustiveValues",
          OM_NS + "profileSampleValues",
          OM_NS + "sentinelValues",
          OM_NS + "delimitedSeparator",
          OM_NS + "delimitedExample",
          OM_NS + "profileZeroRisk",
          OM_NS + "nonPositiveAnomaly",
          OM_NS + "isUnique",
          OM_NS + "validDomainValues",
          OM_NS + "noisyTailValues",
          OM_NS + "pairedDisplayColumn",
          OM_NS + "splitTokenCaseDrift",
          OM_NS + "docEnumDrift",
          OM_NS + "mixedNumericTextOrder",
          OM_NS + "structuredMapColumn",
          OM_NS + "rowCount",
          OM_NS + "dualGrainEntity",
          OM_NS + "temporalDateColumn",
          OM_NS + "temporalMin",
          OM_NS + "temporalMax");

  private final String baseUri;
  private final String okfSignalsGraphUri;
  private final OkfColumnSignalExtractor columnExtractor = new OkfColumnSignalExtractor();
  private final OkfNumericSignalExtractor numericExtractor = new OkfNumericSignalExtractor();
  private final OkfPairedDisplayExtractor pairedDisplayExtractor = new OkfPairedDisplayExtractor();
  private final OkfTableSignalExtractor tableExtractor = new OkfTableSignalExtractor();

  public RdfOkfSignalProjector(final String baseUri) {
    this.baseUri = normalizeBaseUri(Objects.requireNonNull(baseUri, "baseUri"));
    this.okfSignalsGraphUri = okfSignalsGraphUri(this.baseUri);
  }

  public static String okfSignalsGraphUri(final String baseUri) {
    return normalizeBaseUri(Objects.requireNonNull(baseUri, "baseUri")) + OKF_SIGNALS_GRAPH_SUFFIX;
  }

  public String getOkfSignalsGraphUri() {
    return okfSignalsGraphUri;
  }

  public Model project(final Table table) {
    return project(table, table == null ? null : table.getSampleData());
  }

  public Model project(final Table table, final TableData maskedSampleData) {
    final Model model = newModel();
    if (table != null && !nullOrEmpty(table.getFullyQualifiedName())) {
      final String tableFqn = table.getFullyQualifiedName();
      final Resource tableResource = model.createResource(tableUri(table));
      final TableData safeSampleData =
          PIIMasker.hasPiiSensitiveTag(table) ? null : maskedSampleData;
      final Map<String, List<Object>> samplesByColumn =
          OkfSignalSupport.samplesByColumn(safeSampleData);
      final Set<String> fkColumns = OkfSignalSupport.foreignKeyColumns(table);
      tableExtractor.emitTableSignals(table, tableResource, samplesByColumn);
      projectColumns(table, samplesByColumn, fkColumns, safeSampleData, model);
      if (!model.isEmpty()) {
        tableResource.addProperty(model.createProperty(OM_NS, "fullyQualifiedName"), tableFqn);
      }
    }
    return model;
  }

  /**
   * Builds a single atomic SPARQL UPDATE with one WHERE-bearing DELETE (clearing only this
   * projector's owned predicates for the table and its column prefix) followed by INSERT DATA.
   */
  public String buildUpsertUpdate(final Table table, final Model okfModel) {
    final String tableFqn = table == null ? null : table.getFullyQualifiedName();
    final String update;
    if (table == null || nullOrEmpty(tableFqn)) {
      update = "";
    } else {
      final String graphRef = uriTerm(okfSignalsGraphUri);
      final String deleteClause = buildScopedDelete(table, tableFqn, graphRef);
      final String ntriples = serializeNTriples(okfModel);
      update =
          ntriples.isBlank()
              ? deleteClause
              : deleteClause + ";\nINSERT DATA { GRAPH " + graphRef + " {\n" + ntriples + "} }";
    }
    return update;
  }

  /** Builds a single SPARQL UPDATE removing all OKF triples for a deleted table and its columns. */
  public String buildDeleteUpdate(final UUID tableId, final String tableFqn) {
    final String update;
    if (tableId == null) {
      update = "";
    } else {
      final String graphRef = uriTerm(okfSignalsGraphUri);
      final String tableRef = uriTerm(baseUri + "entity/table/" + tableId);
      final String whereBody = buildDeleteWhereBody(tableRef, tableFqn);
      update =
          "DELETE { GRAPH "
              + graphRef
              + " { ?s ?p ?o } } WHERE { GRAPH "
              + graphRef
              + " { "
              + whereBody
              + " } }";
    }
    return update;
  }

  private void projectColumns(
      final Table table,
      final Map<String, List<Object>> samplesByColumn,
      final Set<String> fkColumns,
      final TableData maskedSampleData,
      final Model model) {
    final String tableFqn = table.getFullyQualifiedName();
    final Set<String> unmaskedFqns =
        PIIMasker.columnsWithUnmaskedProfiles(listOrEmpty(table.getColumns())).stream()
            .map(col -> OkfSignalSupport.columnFqn(tableFqn, col))
            .collect(Collectors.toSet());
    final List<Column> flattened =
        EntityUtil.getFlattenedEntityField(listOrEmpty(table.getColumns()));
    for (final Column column : flattened) {
      if (!nullOrEmpty(column.getName())) {
        final String colFqn = OkfSignalSupport.columnFqn(tableFqn, column);
        if (unmaskedFqns.contains(colFqn)) {
          final String colUri = RdfUtils.columnUri(baseUri, colFqn);
          if (!nullOrEmpty(colUri)) {
            final Resource columnResource = model.createResource(colUri);
            final List<Object> samples =
                samplesByColumn.getOrDefault(column.getName().toLowerCase(Locale.ROOT), List.of());
            columnExtractor.emitColumnSignals(table, column, columnResource, samples, fkColumns);
            numericExtractor.emitNumericSignals(column, columnResource, samples, fkColumns);
            if (OkfSignalSupport.isNumericType(column.getDataType())) {
              pairedDisplayExtractor.emitPairedDisplayColumn(
                  table, column, maskedSampleData, columnResource);
            }
          }
        }
      }
    }
  }

  private String buildScopedDelete(
      final Table table, final String tableFqn, final String graphRef) {
    final String tableRef = uriTerm(tableUri(table));
    final String columnPrefix = RdfUtils.columnUri(baseUri, tableFqn + ".");
    final String predicates =
        OWNED_PREDICATES.stream()
            .sorted()
            .map(RdfOkfSignalProjector::uriTerm)
            .collect(Collectors.joining(" "));
    return "DELETE { GRAPH "
        + graphRef
        + " { ?s ?p ?o } } WHERE { GRAPH "
        + graphRef
        + " { VALUES ?p { "
        + predicates
        + " } ?s ?p ?o . FILTER(?s = "
        + tableRef
        + " || STRSTARTS(STR(?s), "
        + stringLiteral(columnPrefix)
        + ")) } }";
  }

  private String buildDeleteWhereBody(final String tableRef, final String tableFqn) {
    final String body;
    if (!nullOrEmpty(tableFqn)) {
      final String columnPrefix = RdfUtils.columnUri(baseUri, tableFqn + ".");
      body =
          "?s ?p ?o . FILTER(?s = "
              + tableRef
              + " || STRSTARTS(STR(?s), "
              + stringLiteral(columnPrefix)
              + "))";
    } else {
      final String colBase = stringLiteral(baseUri + "entity/column/");
      body =
          "{ BIND("
              + tableRef
              + " AS ?s) ?s ?p ?o } UNION { "
              + tableRef
              + " "
              + uriTerm(OM_NS + "fullyQualifiedName")
              + " ?fqn . ?s ?p ?o . FILTER(STRSTARTS(STR(?s), CONCAT("
              + colBase
              + ", REPLACE(ENCODE_FOR_URI(?fqn), \"%20\", \"+\"), \".\")) "
              + "|| STRSTARTS(STR(?s), CONCAT("
              + colBase
              + ", ENCODE_FOR_URI(?fqn), \".\"))) }";
    }
    return body;
  }

  String tableUri(final Table table) {
    return table.getId() != null
        ? baseUri + "entity/table/" + table.getId()
        : baseUri
            + "entity/table/"
            + URLEncoder.encode(table.getFullyQualifiedName(), StandardCharsets.UTF_8);
  }

  private static Model newModel() {
    final Model model = ModelFactory.createDefaultModel();
    model.setNsPrefix("om", OM_NS);
    model.setNsPrefix("xsd", XSD_NS);
    return model;
  }

  private static String serializeNTriples(final Model model) {
    final String result;
    if (model == null || model.isEmpty()) {
      result = "";
    } else {
      final StringWriter writer = new StringWriter();
      model.write(writer, "N-TRIPLES");
      result = writer.toString();
    }
    return result;
  }

  private static String normalizeBaseUri(final String baseUri) {
    return baseUri.endsWith("/") ? baseUri : baseUri + "/";
  }

  private static String uriTerm(final String iri) {
    return NodeFmtLib.strNT(NodeFactory.createURI(iri));
  }

  private static String stringLiteral(final String value) {
    return NodeFmtLib.strNT(NodeFactory.createLiteralString(value));
  }
}
