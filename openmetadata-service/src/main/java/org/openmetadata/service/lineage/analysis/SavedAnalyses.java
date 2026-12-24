package org.openmetadata.service.lineage.analysis;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import java.util.UUID;
import java.util.function.LongSupplier;
import org.openmetadata.schema.api.lineage.LineageQuery;
import org.openmetadata.schema.api.lineage.SaveLineageAnalysis;
import org.openmetadata.schema.api.lineage.SavedLineageAnalyses;
import org.openmetadata.schema.api.lineage.SavedLineageAnalysis;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.SavedAnalysisDAO;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.SavedAnalysisDAO.SavedRow;

/**
 * The analyses one person saved. Only the question is kept. What changed since they last looked is
 * worked out when they ask, so nothing has to watch lineage in between.
 */
public final class SavedAnalyses {
  private static final int MOST_PER_PERSON = 200;

  private final String ownerId;
  private final LongSupplier clock;

  public SavedAnalyses(final UUID ownerId, final LongSupplier clock) {
    this.ownerId = ownerId.toString();
    this.clock = clock;
  }

  public SavedLineageAnalyses all() {
    return new SavedLineageAnalyses()
        .withData(rows().of(ownerId, MOST_PER_PERSON).stream().map(SavedAnalyses::saved).toList());
  }

  public SavedLineageAnalysis save(final SaveLineageAnalysis analysis) {
    if (rows().count(ownerId) >= MOST_PER_PERSON) {
      throw new BadRequestException(
          "You have %d saved analyses, which is the most one person can have. Delete one first."
              .formatted(MOST_PER_PERSON));
    }
    final long now = clock.getAsLong();
    final SavedRow row =
        new SavedRow(
            UUID.randomUUID().toString(),
            ownerId,
            analysis.getName().trim(),
            JsonUtils.pojoToJson(analysis.getQuery()),
            now,
            now);
    rows().save(row);
    return saved(row);
  }

  /** Its owner looked at the answer, so what changes from now on is new to them. */
  public void see(final UUID id) {
    requireOne(rows().see(ownerId, id.toString(), clock.getAsLong()), id);
  }

  public void delete(final UUID id) {
    requireOne(rows().delete(ownerId, id.toString()), id);
  }

  private static void requireOne(final int found, final UUID id) {
    if (found == 0) {
      throw new NotFoundException("You have no saved analysis " + id);
    }
  }

  private static SavedLineageAnalysis saved(final SavedRow row) {
    return new SavedLineageAnalysis()
        .withId(UUID.fromString(row.id()))
        .withName(row.name())
        .withQuery(JsonUtils.readValue(row.query(), LineageQuery.class))
        .withSavedAt(row.savedAt())
        .withSeenAt(row.seenAt());
  }

  private static SavedAnalysisDAO rows() {
    return Entity.getCollectionDAO().lineageSavedAnalysisDAO();
  }
}
