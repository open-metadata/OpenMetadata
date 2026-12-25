package org.openmetadata.service.lineage.model;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.openmetadata.schema.type.LineageDetails;

/**
 * What said that an edge exists, with the number it is stored as. The numbers are the stored format
 * and never change (ADR:2026-12-24-lineage-is-stored-as-edge-facts-beside-the-relationship-row).
 *
 * <p>There is none for {@code ChildAssets}: that marks a count of other edges, not an edge.
 */
public enum LineageSource {
  /** Shown as Manual, although a bot sent it or no source was given: no person drew the edge. */
  UNATTRIBUTED(0, LineageDetails.Source.MANUAL),
  MANUAL(1, LineageDetails.Source.MANUAL),
  VIEW(2, LineageDetails.Source.VIEW_LINEAGE),
  QUERY(3, LineageDetails.Source.QUERY_LINEAGE),
  PIPELINE(4, LineageDetails.Source.PIPELINE_LINEAGE),
  DASHBOARD(5, LineageDetails.Source.DASHBOARD_LINEAGE),
  DBT(6, LineageDetails.Source.DBT_LINEAGE),
  SPARK(7, LineageDetails.Source.SPARK_LINEAGE),
  OPEN_LINEAGE(8, LineageDetails.Source.OPEN_LINEAGE),
  EXTERNAL_TABLE(9, LineageDetails.Source.EXTERNAL_TABLE_LINEAGE),
  CROSS_DATABASE(10, LineageDetails.Source.CROSS_DATABASE_LINEAGE),
  DASHBOARD_CHART(11, LineageDetails.Source.DASHBOARD_CHART_LINEAGE);

  private static final Map<Integer, LineageSource> BY_CODE =
      Arrays.stream(values()).collect(Collectors.toMap(LineageSource::code, Function.identity()));

  private static final Map<LineageDetails.Source, LineageSource> BY_NAME =
      Arrays.stream(values())
          .filter(source -> source != UNATTRIBUTED)
          .collect(Collectors.toMap(source -> source.shownAs, Function.identity()));

  private final int code;
  private final LineageDetails.Source shownAs;

  LineageSource(final int code, final LineageDetails.Source shownAs) {
    this.code = code;
    this.shownAs = shownAs;
  }

  public static LineageSource ofCode(final int code) {
    return BY_CODE.get(code);
  }

  /** {@code source} is null when the writer gave none. */
  public static LineageSource of(final LineageDetails.Source source, final boolean drawnByAPerson) {
    final boolean manual = source == null || source == LineageDetails.Source.MANUAL;
    return manual && !drawnByAPerson
        ? UNATTRIBUTED
        : BY_NAME.get(manual ? LineageDetails.Source.MANUAL : source);
  }

  public int code() {
    return code;
  }

  /** What a reader is told said so. */
  public LineageDetails.Source shownAs() {
    return shownAs;
  }

  /** Whether a reader is told the same source for both. */
  public boolean isShownLike(final LineageSource other) {
    return shownAs == other.shownAs;
  }

  /** Whether metadata read from a system said so, rather than a person. */
  public boolean isConnector() {
    return this != UNATTRIBUTED && this != MANUAL;
  }
}
