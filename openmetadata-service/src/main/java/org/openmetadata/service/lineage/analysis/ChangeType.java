package org.openmetadata.service.lineage.analysis;

import org.openmetadata.schema.api.lineage.ImpactConsequence;
import org.openmetadata.schema.api.lineage.LineageChange;

/**
 * What a kind of change does to the assets it reaches: first to those that read a changed asset
 * themselves, then to those further on. A new kind is one constant here and one test.
 */
public enum ChangeType {
  DELETE_ASSET(
      LineageChange.DELETE_ASSET, ImpactConsequence.BREAKS, ImpactConsequence.LOSES_SOURCE),
  DROP_COLUMN(LineageChange.DROP_COLUMN, ImpactConsequence.BREAKS, ImpactConsequence.AFFECTED),
  CHANGE_COLUMN_TYPE(
      LineageChange.CHANGE_COLUMN_TYPE,
      ImpactConsequence.NEEDS_CHECKING,
      ImpactConsequence.AFFECTED),
  CHANGE_CALCULATION(
      LineageChange.CHANGE_CALCULATION,
      ImpactConsequence.VALUES_CHANGE,
      ImpactConsequence.VALUES_CHANGE),
  BAD_LOAD(LineageChange.BAD_LOAD, ImpactConsequence.STALE, ImpactConsequence.STALE),
  UNSPECIFIED(LineageChange.UNSPECIFIED, ImpactConsequence.AFFECTED, ImpactConsequence.AFFECTED);

  private final LineageChange change;
  private final ImpactConsequence direct;
  private final ImpactConsequence further;

  ChangeType(
      final LineageChange change, final ImpactConsequence direct, final ImpactConsequence further) {
    this.change = change;
    this.direct = direct;
    this.further = further;
  }

  /** What it does {@code depth} hops from the changed asset. */
  public ImpactConsequence at(final int depth) {
    return depth <= 1 ? direct : further;
  }

  public static ChangeType of(final LineageChange change) {
    ChangeType type = UNSPECIFIED;
    for (final ChangeType known : values()) {
      if (known.change == change) {
        type = known;
      }
    }
    return type;
  }
}
