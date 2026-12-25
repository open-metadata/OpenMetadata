package org.openmetadata.service.lineage.write;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Collectors;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.lineage.model.ColumnMapping;
import org.openmetadata.service.lineage.model.ColumnName;
import org.openmetadata.service.lineage.model.EdgeFact;
import org.openmetadata.service.lineage.write.ColumnLines.Line;

/** What an edge says once a source that sees part of it at a time has added to it. */
public final class LineageAdditions {
  private LineageAdditions() {}

  /** {@code reported} where it says something, and {@code stored} for the rest. */
  public static LineageDetails to(final LineageDetails stored, final LineageDetails reported) {
    final LineageDetails joined = JsonUtils.deepCopy(stored, LineageDetails.class);
    joined.setSqlQuery(textOf(reported.getSqlQuery(), stored.getSqlQuery()));
    joined.setPipeline(
        reported.getPipeline() == null ? stored.getPipeline() : reported.getPipeline());
    joined.setUpdatedAt(reported.getUpdatedAt());
    joined.setUpdatedBy(reported.getUpdatedBy());
    joined.setColumnsLineage(
        ColumnLines.join(lines(stored), lines(reported)).stream()
            .map(
                line ->
                    new ColumnLineage()
                        .withToColumn(line.to())
                        .withFromColumns(List.copyOf(line.from()))
                        .withFunction(line.function()))
            .collect(Collectors.toList()));
    return joined;
  }

  private static List<Line<String>> lines(final LineageDetails details) {
    return listOrEmpty(details.getColumnsLineage()).stream()
        .filter(line -> line.getToColumn() != null && !nullOrEmpty(line.getFromColumns()))
        .map(
            line ->
                new Line<>(
                    line.getToColumn(),
                    new LinkedHashSet<>(line.getFromColumns()),
                    textOf(line.getFunction(), null)))
        .toList();
  }

  /** As above, for what one source said. */
  static EdgeFact to(final EdgeFact stored, final EdgeFact reported) {
    final EdgeFact.Payload before = stored.payload();
    final EdgeFact.Payload now = reported.payload();
    return new EdgeFact(
        reported.key(),
        reported.times(),
        new EdgeFact.Payload(
            textOf(now.sql(), before.sql()),
            textOf(now.description(), before.description()),
            textOf(now.tempTables(), before.tempTables()),
            now.createdBy(),
            now.updatedBy()),
        ColumnLines.join(lines(stored), lines(reported)).stream()
            .map(line -> new ColumnMapping(line.to(), line.function(), line.from()))
            .collect(Collectors.toUnmodifiableSet()));
  }

  private static List<Line<ColumnName>> lines(final EdgeFact fact) {
    return fact.mappings().stream()
        .map(mapping -> new Line<>(mapping.to(), mapping.from(), mapping.function()))
        .toList();
  }

  private static String textOf(final String reported, final String stored) {
    return nullOrEmpty(reported) ? stored : reported;
  }
}
