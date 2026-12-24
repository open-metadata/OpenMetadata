package org.openmetadata.service.lineage.write;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.lineage.model.ColumnMapping;
import org.openmetadata.service.lineage.model.ColumnName;
import org.openmetadata.service.lineage.model.EdgeFact;
import org.openmetadata.service.lineage.model.LineageSource;
import org.openmetadata.service.lineage.model.StoredFact;
import org.openmetadata.service.lineage.write.FactDifference.Change;

/** Which facts of a pair of assets a write replaces, keeps and removes. */
class FactDifferenceTest {
  private static final long NOW = TimeUnit.DAYS.toMillis(20_000);
  private static final ColumnMapping ID = mapping("id");
  private static final ColumnMapping AMOUNT = mapping("amount");

  @Test
  void aReport_replacesWhatItsSourceSaid_andKeepsTheOthers() {
    final StoredFact view = stored(1, fact(LineageSource.VIEW, "v1"));
    final StoredFact query = stored(2, fact(LineageSource.QUERY, "q1"));

    final FactDifference difference =
        FactDifference.ofReport(List.of(view, query), fact(LineageSource.VIEW, "v2"));

    assertEquals(
        new FactDifference(
            Set.of(), List.of(new Change(view, fact(LineageSource.VIEW, "v2"))), Optional.empty()),
        difference);
  }

  @Test
  void aReport_withAnotherPipeline_replacesItsSourcesEarlierOne() {
    final StoredFact before = stored(1, runBy(UUID.randomUUID()));
    final EdgeFact now = runBy(UUID.randomUUID());

    assertEquals(
        new FactDifference(Set.of(1L), List.of(), Optional.of(now)),
        FactDifference.ofReport(List.of(before), now));
  }

  @Test
  void aBatchedReport_keepsItsSourcesOtherPipeline() {
    final StoredFact other = stored(1, runBy(UUID.randomUUID()));
    final EdgeFact now = runBy(UUID.randomUUID());

    assertEquals(
        new FactDifference(Set.of(), List.of(), Optional.of(now)),
        FactDifference.ofBatchedReport(List.of(other), now));
  }

  @Test
  void aConnector_alsoReplacesAFactNobodyNamedTheSourceOf_butNotAPersons() {
    final StoredFact bots = stored(1, fact(LineageSource.UNATTRIBUTED, "bot"));
    final StoredFact persons = stored(2, fact(LineageSource.MANUAL, "person"));
    final EdgeFact dbt = fact(LineageSource.DBT, "dbt");

    assertEquals(
        new FactDifference(Set.of(1L), List.of(), Optional.of(dbt)),
        FactDifference.ofReport(List.of(bots, persons), dbt));
  }

  @Test
  void aPerson_replacesNothingABotReported() {
    final StoredFact bots = stored(1, fact(LineageSource.UNATTRIBUTED, "bot"));
    final EdgeFact drawn = fact(LineageSource.MANUAL, "drawn");

    assertEquals(
        new FactDifference(Set.of(), List.of(), Optional.of(drawn)),
        FactDifference.ofReport(List.of(bots), drawn));
  }

  @Test
  void theSameReport_isWrittenAgainOnlyAfterAnHour() {
    final StoredFact held = stored(1, seenAt(NOW));

    final FactDifference soon =
        FactDifference.ofReport(List.of(held), seenAt(NOW + TimeUnit.MINUTES.toMillis(59)));
    final FactDifference later =
        FactDifference.ofReport(List.of(held), seenAt(NOW + TimeUnit.HOURS.toMillis(1)));

    assertEquals(List.of(), soon.changed());
    assertEquals(1, later.changed().size());
    assertFalse(later.changesTheEdge(), "seen again is not a different edge");
  }

  @Test
  void aReport_keepsTheEarliestCreationTime() {
    final StoredFact held = stored(1, fact(LineageSource.VIEW, "v1", NOW - 5, NOW));

    final FactDifference difference =
        FactDifference.ofReport(List.of(held), fact(LineageSource.VIEW, "v2", NOW, NOW));

    assertEquals(NOW - 5, difference.changed().getFirst().now().times().createdAt());
    assertTrue(difference.changesTheEdge());
  }

  @Test
  void anEdit_removesADroppedMappingFromEveryFact() {
    final StoredFact dbt = stored(1, fact(LineageSource.DBT, null, ID, AMOUNT));
    final StoredFact query = stored(2, fact(LineageSource.QUERY, null, ID));
    final EdgeFact edited = fact(LineageSource.DBT, null, AMOUNT);

    final FactDifference difference =
        FactDifference.ofEdit(List.of(dbt, query), Optional.of(dbt.fact()), edited);

    assertEquals(
        Set.of(new Change(dbt, edited), new Change(query, fact(LineageSource.QUERY, null))),
        Set.copyOf(difference.changed()));
  }

  @Test
  void anEdit_changesTheManualFactThePersonWasShown() {
    final StoredFact bots = stored(1, fact(LineageSource.UNATTRIBUTED, "bot"));
    final StoredFact persons = stored(2, fact(LineageSource.MANUAL, "person"));
    final EdgeFact shown = fact(LineageSource.MANUAL, "bot");
    final EdgeFact edited = fact(LineageSource.MANUAL, "checked");

    final FactDifference difference =
        FactDifference.ofEdit(List.of(bots, persons), Optional.of(shown), edited);

    assertEquals(
        new FactDifference(Set.of(1L), List.of(new Change(persons, edited)), Optional.empty()),
        difference,
        "the bot's edge a person has edited is a person's from then on");
  }

  private static StoredFact stored(final long key, final EdgeFact fact) {
    return new StoredFact(key, fact);
  }

  private static EdgeFact seenAt(final long time) {
    return fact(LineageSource.VIEW, "same", NOW, time);
  }

  private static EdgeFact runBy(final UUID pipeline) {
    return new EdgeFact(
        new EdgeFact.Key(pipeline, LineageSource.PIPELINE),
        new EdgeFact.Times(NOW, NOW),
        new EdgeFact.Payload(null, null, null, null, null),
        Set.of());
  }

  private static EdgeFact fact(
      final LineageSource source, final String sql, final ColumnMapping... mappings) {
    return new EdgeFact(
        new EdgeFact.Key(null, source),
        new EdgeFact.Times(NOW, NOW),
        new EdgeFact.Payload(sql, null, null, null, null),
        Set.of(mappings));
  }

  private static EdgeFact fact(
      final LineageSource source, final String sql, final long createdAt, final long lastSeenAt) {
    return new EdgeFact(
        new EdgeFact.Key(null, source),
        new EdgeFact.Times(createdAt, lastSeenAt),
        new EdgeFact.Payload(sql, null, null, null, null),
        Set.of());
  }

  private static ColumnMapping mapping(final String column) {
    final ColumnName name = new ColumnName(column, false);
    return new ColumnMapping(name, null, Set.of(name));
  }
}
