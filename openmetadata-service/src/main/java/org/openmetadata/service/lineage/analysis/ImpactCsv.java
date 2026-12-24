package org.openmetadata.service.lineage.analysis;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.openmetadata.schema.api.lineage.ImpactedAsset;
import org.openmetadata.schema.api.lineage.ImpactedColumn;
import org.openmetadata.service.Entity;

/** Writes an analysis as CSV, reading the rows a page at a time as it goes. */
public final class ImpactCsv {
  static final int ROWS_PER_PAGE = 1_000;

  private static final String[] HEADERS = {
    "Depth",
    "Result",
    "Consequence",
    "Entity Type",
    "Name",
    "Fully Qualified Name",
    "Column",
    "From Columns",
    "Function",
    "Owners",
    "Domains",
    "Tier",
    "Service"
  };

  /** Reads the rows from this position on, none when there are no more. */
  @FunctionalInterface
  interface Rows {
    List<ImpactedAsset> from(int position) throws IOException;
  }

  private final Rows rows;

  ImpactCsv(final Rows rows) {
    this.rows = rows;
  }

  public void writeTo(final OutputStream out) throws IOException {
    final Writer text = new OutputStreamWriter(out, StandardCharsets.UTF_8);
    final CSVPrinter csv =
        new CSVPrinter(text, CSVFormat.DEFAULT.builder().setHeader(HEADERS).get());
    int position = 0;
    List<ImpactedAsset> page = rows.from(position);
    while (!page.isEmpty()) {
      for (final ImpactedAsset asset : page) {
        write(asset, csv);
      }
      position += page.size();
      page = rows.from(position);
    }
    csv.flush();
  }

  private static void write(final ImpactedAsset asset, final CSVPrinter csv) throws IOException {
    if (listOrEmpty(asset.getColumns()).isEmpty()) {
      write(asset, new ImpactedColumn().withDepth(asset.getDepth()).withFrom(List.of()), csv);
    } else {
      for (final ImpactedColumn column : asset.getColumns()) {
        write(asset, column, csv);
      }
    }
  }

  private static void write(
      final ImpactedAsset row, final ImpactedColumn column, final CSVPrinter csv)
      throws IOException {
    final Map<String, Object> asset = row.getAsset();
    csv.printRecord(
        column.getDepth(),
        row.getResult(),
        row.getConsequence(),
        asset.get(Entity.FIELD_ENTITY_TYPE),
        nameOf(asset),
        asset.get("fullyQualifiedName"),
        column.getName(),
        String.join("; ", column.getFrom()),
        column.getFunction(),
        names(asset.get("owners")),
        names(asset.get("domains")),
        asset.get("tier") instanceof Map<?, ?> tier ? tier.get("tagFQN") : null,
        nameOf(asset.get("service")));
  }

  private static String names(final Object references) {
    return references instanceof Collection<?> all
        ? all.stream()
            .map(ImpactCsv::nameOf)
            .filter(Objects::nonNull)
            .collect(Collectors.joining("; "))
        : null;
  }

  private static String nameOf(final Object reference) {
    final Object name =
        reference instanceof Map<?, ?> named
            ? named.get("displayName") == null ? named.get("name") : named.get("displayName")
            : null;
    return name == null ? null : name.toString();
  }
}
