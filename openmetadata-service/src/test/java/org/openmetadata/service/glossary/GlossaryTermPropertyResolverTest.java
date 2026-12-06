package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.enumProperty;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.glossary;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.property;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.term;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EffectiveGlossaryTermProperty;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;

class GlossaryTermPropertyResolverTest {
  private final Glossary base =
      glossary("G", List.of(property("owner", GlossaryTermPropertyDatatype.STRING)));
  private final GlossaryTerm customer =
      term(
          "G.Customer",
          List.of(
              enumProperty("regulatoryScope", true, true, "GDPR", "CCPA"),
              property("retentionDays", GlossaryTermPropertyDatatype.INTEGER)
                  .withInheritable(false)),
          Map.of("regulatoryScope", List.of("GDPR"), "retentionDays", List.of("365")));
  private final GlossaryTerm email = term("G.Customer.Email", null, null);

  private List<EffectiveGlossaryTermProperty> resolve(
      final GlossaryTerm term, final List<GlossaryTerm> ancestors) {
    return GlossaryTermPropertyResolver.resolve(term, ancestors, base, Map.of());
  }

  @Test
  void definitionIsInheritedButTheValueIsNot() {
    final EffectiveGlossaryTermProperty scope = resolve(email, List.of(customer)).getFirst();

    assertEquals("regulatoryScope", scope.getProperty().getName());
    assertTrue(scope.getInherited());
    assertEquals(List.of(), scope.getValues());
    assertEquals("G.Customer", scope.getDeclaredBy().getFullyQualifiedName());
  }

  @Test
  void termShowsOnlyItsOwnStoredValues() {
    final EffectiveGlossaryTermProperty scope = resolve(customer, List.of()).getFirst();

    assertEquals(List.of("GDPR"), scope.getValues());
    assertFalse(scope.getInherited());
  }

  @Test
  void nonInheritableTermPropertyStaysOnTheDeclaringTerm() {
    final List<String> onCustomer =
        resolve(customer, List.of()).stream().map(e -> e.getProperty().getName()).toList();
    final List<String> onEmail =
        resolve(email, List.of(customer)).stream().map(e -> e.getProperty().getName()).toList();

    assertEquals(List.of("regulatoryScope", "retentionDays", "owner"), onCustomer);
    assertEquals(List.of("regulatoryScope", "owner"), onEmail);
  }

  @Test
  void glossaryPropertyAppliesToEveryTermAndNamesTheGlossary() {
    final EffectiveGlossaryTermProperty owner = resolve(email, List.of(customer)).getLast();

    assertEquals("owner", owner.getProperty().getName());
    assertEquals("G", owner.getDeclaredBy().getFullyQualifiedName());
    assertTrue(owner.getInherited());
  }

  @Test
  void aTermOffersNoValueForAnInheritedPropertyThatAnAncestorStores() {
    final GlossaryTerm withOwnValue =
        term("G.Customer.Phone", null, Map.of("regulatoryScope", List.of("CCPA")));

    final EffectiveGlossaryTermProperty scope = resolve(withOwnValue, List.of(customer)).getFirst();

    assertEquals(List.of("CCPA"), scope.getValues());
  }

  @Test
  void nearestDefinitionWinsWhenTwoShareAName() {
    final GlossaryTerm farther =
        term("G.A", List.of(property("tier", GlossaryTermPropertyDatatype.STRING)), null);
    final GlossaryTerm nearer =
        term("G.A.B", List.of(property("Tier", GlossaryTermPropertyDatatype.INTEGER)), null);
    final GlossaryTerm leaf = term("G.A.B.C", null, null);

    final List<EffectiveGlossaryTermProperty> effective = resolve(leaf, List.of(nearer, farther));

    assertEquals("G.A.B", effective.getFirst().getDeclaredBy().getFullyQualifiedName());
    assertEquals(2, effective.size());
  }

  @Test
  void ownDefinitionsComeFirstThenAncestorsNearestFirstThenTheGlossary() {
    final GlossaryTerm top =
        term("G.T", List.of(property("fromTop", GlossaryTermPropertyDatatype.STRING)), null);
    final GlossaryTerm middle =
        term("G.T.M", List.of(property("fromMiddle", GlossaryTermPropertyDatatype.STRING)), null);
    final GlossaryTerm own =
        term(
            "G.T.M.L",
            List.of(
                property("z", GlossaryTermPropertyDatatype.STRING),
                property("a", GlossaryTermPropertyDatatype.STRING)),
            null);

    final List<String> names =
        resolve(own, List.of(middle, top)).stream().map(e -> e.getProperty().getName()).toList();

    assertEquals(List.of("z", "a", "fromMiddle", "fromTop", "owner"), names);
  }

  @Test
  void referenceValuesWithoutAStoredTargetAreDropped() {
    final UUID live = UUID.randomUUID();
    final UUID gone = UUID.randomUUID();
    final GlossaryTerm holder =
        term(
            "G.Holder",
            List.of(
                property("steward", GlossaryTermPropertyDatatype.ENTITY_REFERENCE)
                    .withEntityTypes(java.util.Set.of("user"))
                    .withMultiValued(true)),
            Map.of("steward", List.of(live.toString(), gone.toString())));
    final EntityReference user = new EntityReference().withId(live).withType("user");

    final EffectiveGlossaryTermProperty steward =
        GlossaryTermPropertyResolver.resolve(holder, List.of(), null, Map.of(live.toString(), user))
            .getFirst();

    assertEquals(List.of(live.toString()), steward.getValues());
    assertEquals(List.of(user), steward.getReferences());
  }

  @Test
  void plainPropertiesCarryNoReferences() {
    assertNull(resolve(customer, List.of()).getFirst().getReferences());
  }
}
