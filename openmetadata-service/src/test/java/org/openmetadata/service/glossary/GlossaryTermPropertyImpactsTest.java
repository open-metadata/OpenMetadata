package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.term;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.GlossaryTermPropertyImpact;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EntityReference;

class GlossaryTermPropertyImpactsTest {
  private static GlossaryTermPropertyImpact below(int withValues, int missing) {
    return new GlossaryTermPropertyImpact()
        .withTermsWithValues(withValues)
        .withTermsWithValuesSample(references("G.Below", withValues))
        .withTermsMissingValue(missing)
        .withTermsMissingValueSample(references("G.Missing", missing));
  }

  private static List<EntityReference> references(String prefix, int count) {
    return IntStream.range(0, Math.min(count, 20))
        .mapToObj(index -> term(prefix + index, null, null).getEntityReference())
        .toList();
  }

  @Test
  void anOwnerHoldingAValueCountsAmongTheTermsWithValuesAndLeadsTheSample() {
    GlossaryTerm owner = term("G.Owner", null, Map.of("tier", List.of("Gold")));

    GlossaryTermPropertyImpact impact =
        GlossaryTermPropertyImpacts.withOwner(below(2, 1), owner, "tier");

    assertEquals(3, impact.getTermsWithValues());
    assertEquals(1, impact.getTermsMissingValue());
    assertEquals("G.Owner", impact.getTermsWithValuesSample().getFirst().getFullyQualifiedName());
    assertEquals(3, impact.getTermsWithValuesSample().size());
  }

  @Test
  void anOwnerWithoutAValueCountsAsMissingAndLeadsTheSample() {
    GlossaryTerm owner = term("G.Owner", null, Map.of("other", List.of("x")));

    GlossaryTermPropertyImpact impact =
        GlossaryTermPropertyImpacts.withOwner(below(2, 1), owner, "tier");

    assertEquals(2, impact.getTermsWithValues());
    assertEquals(2, impact.getTermsMissingValue());
    assertEquals("G.Owner", impact.getTermsMissingValueSample().getFirst().getFullyQualifiedName());
  }

  @Test
  void theSampleStaysCappedWhenTheOwnerJoinsAFullSample() {
    GlossaryTerm owner = term("G.Owner", null, null);

    GlossaryTermPropertyImpact impact =
        GlossaryTermPropertyImpacts.withOwner(below(0, 25), owner, "tier");

    assertEquals(26, impact.getTermsMissingValue());
    assertEquals(20, impact.getTermsMissingValueSample().size());
    assertEquals("G.Owner", impact.getTermsMissingValueSample().getFirst().getFullyQualifiedName());
  }

  @Test
  void aSoftDeletedOwnerIsNotCounted() {
    GlossaryTerm owner = term("G.Owner", null, null).withDeleted(true);

    GlossaryTermPropertyImpact impact =
        GlossaryTermPropertyImpacts.withOwner(below(1, 1), owner, "tier");

    assertEquals(1, impact.getTermsWithValues());
    assertEquals(1, impact.getTermsMissingValue());
  }
}
