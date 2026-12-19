package org.openmetadata.service.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.jamsesso.jsonlogic.JsonLogic;
import io.github.jamsesso.jsonlogic.JsonLogicException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/** Rules as the query builder saves "Has a parent", each parent an entity link. */
class RuleEngineHasParentRuleTest {

  private static String classification(String fqn) {
    return "<#E::classification::%s>".formatted(fqn);
  }

  private static String glossary(String fqn) {
    return "<#E::glossary::%s>".formatted(fqn);
  }

  private static String hasParent(String... parentLinks) {
    return "{\"hasParent\":[{\"var\":\"tagFQN\"},%s]}"
        .formatted(JsonUtils.pojoToJson(List.of(parentLinks)));
  }

  private static String anyTag(String condition) {
    return "{\"some\":[{\"var\":\"tags\"},%s]}".formatted(condition);
  }

  private static TagLabel tag(String tagFqn, TagSource source) {
    return new TagLabel()
        .withTagFQN(tagFqn)
        .withSource(source)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private static TagLabel classificationTag(String tagFqn) {
    return tag(tagFqn, TagSource.CLASSIFICATION);
  }

  private static TagLabel glossaryTerm(String termFqn) {
    return tag(termFqn, TagSource.GLOSSARY);
  }

  private static Map<String, Object> tableWith(TagLabel... tags) {
    Table table = new Table().withId(UUID.randomUUID()).withName("orders").withTags(List.of(tags));
    return JsonUtils.getMap(table);
  }

  private static Object apply(String rule, TagLabel... tags) {
    return RuleEngine.getInstance().apply(rule, tableWith(tags));
  }

  @Test
  void matchesATagOfTheClassification() {
    String rule = anyTag(hasParent(classification("PII")));

    assertEquals(true, apply(rule, classificationTag("PII.Sensitive")));
    assertEquals(true, apply(rule, classificationTag("Tier.Tier1"), classificationTag("PII.None")));
  }

  @Test
  void doesNotMatchTagsOfAnotherClassification() {
    assertEquals(
        false,
        apply(
            anyTag(hasParent(classification("PII"))), classificationTag("PersonalData.Personal")));
  }

  @Test
  void doesNotMatchAnEntityWithoutTags() {
    assertEquals(false, apply(anyTag(hasParent(classification("PII")))));
  }

  @Test
  void matchesWhenAnyOfSeveralParentsIsPresent() {
    String rule = anyTag(hasParent(classification("PII"), glossary("Business")));

    assertEquals(true, apply(rule, glossaryTerm("Business.Revenue")));
    assertEquals(true, apply(rule, classificationTag("PII.Sensitive")));
    assertEquals(false, apply(rule, classificationTag("PersonalData.Personal")));
  }

  @Test
  void comparesWholeSegmentsNotTextPrefixes() {
    String rule = anyTag(hasParent(classification("PII")));

    assertEquals(false, apply(rule, classificationTag("PIIx.Sensitive")));
    assertEquals(false, apply(rule, classificationTag("\"PII.v2\".Email")));
  }

  @Test
  void aTagIsNotItsOwnParent() {
    assertEquals(
        false,
        apply(anyTag(hasParent(glossary("Business.Revenue"))), glossaryTerm("Business.Revenue")));
  }

  @Test
  void matchesQuotedDottedNames() {
    TagLabel email = classificationTag("\"pii.v2\".\"email.address\"");

    assertEquals(true, apply(anyTag(hasParent(classification("\"pii.v2\""))), email));
    assertEquals(false, apply(anyTag(hasParent(classification("pii"))), email));
  }

  // A name may hold '<' (only '>', '"', '::' and control characters are barred), which the general
  // entity-link parser rejects, so a parent like Revenue<2026 must still read from its link.
  @Test
  void matchesParentNamesHoldingALessThanSign() {
    TagLabel quarter = classificationTag("Revenue<2026.Q1");

    assertEquals(true, apply(anyTag(hasParent(classification("Revenue<2026"))), quarter));
    assertEquals(false, apply(anyTag(hasParent(classification("Revenue"))), quarter));
  }

  @Test
  void matchesNestedGlossaryTermsAtAnyDepth() {
    TagLabel revenue = glossaryTerm("Business.Finance.Revenue");

    assertEquals(true, apply(anyTag(hasParent(glossary("Business"))), revenue));
    assertEquals(true, apply(anyTag(hasParent(glossary("Business.Finance"))), revenue));
    assertEquals(false, apply(anyTag(hasParent(glossary("Business.Sales"))), revenue));
  }

  @Test
  void theLinkTellsAClassificationFromAGlossaryOfTheSameName() {
    TagLabel classified = classificationTag("PII.Sensitive");
    TagLabel term = glossaryTerm("PII.Customer");

    assertEquals(true, apply(anyTag(hasParent(classification("PII"))), classified));
    assertEquals(false, apply(anyTag(hasParent(glossary("PII"))), classified));
    assertEquals(true, apply(anyTag(hasParent(glossary("PII"))), term));
    assertEquals(false, apply(anyTag(hasParent(classification("PII"))), term));
  }

  @Test
  void negatedRuleMatchesOnlyWhenNoTagHasTheParent() {
    String noneUnderPii = "{\"!\":%s}".formatted(anyTag(hasParent(classification("PII"))));

    assertEquals(true, apply(noneUnderPii, classificationTag("Tier.Tier1")));
    assertEquals(true, apply(noneUnderPii));
    assertEquals(false, apply(noneUnderPii, classificationTag("PII.Sensitive")));
  }

  private static String domain(String fqn) {
    return "<#E::domain::%s>".formatted(fqn);
  }

  private static String inDomainUnder(String... parentLinks) {
    return "{\"some\":[{\"var\":\"domains\"},{\"hasParent\":[{\"var\":\"fullyQualifiedName\"},%s]}]}"
        .formatted(JsonUtils.pojoToJson(List.of(parentLinks)));
  }

  private static Map<String, Object> tableInDomains(String... domainFqns) {
    List<EntityReference> domains =
        Arrays.stream(domainFqns)
            .map(
                fqn ->
                    new EntityReference()
                        .withId(UUID.randomUUID())
                        .withType(Entity.DOMAIN)
                        .withFullyQualifiedName(fqn))
            .toList();
    return JsonUtils.getMap(
        new Table().withId(UUID.randomUUID()).withName("orders").withDomains(domains));
  }

  @Test
  void aSubdomainIsUnderItsDomainAtAnyDepth() {
    String rule = inDomainUnder(domain("Engineering"));

    assertEquals(true, RuleEngine.getInstance().apply(rule, tableInDomains("Engineering.Backend")));
    assertEquals(
        true, RuleEngine.getInstance().apply(rule, tableInDomains("Engineering.Backend.Payments")));
    assertEquals(false, RuleEngine.getInstance().apply(rule, tableInDomains("Engineering")));
    assertEquals(false, RuleEngine.getInstance().apply(rule, tableInDomains("Sales.Backend")));
  }

  @Test
  void aParentOfOneKindDoesNotMatchAnElementOfAnother() {
    assertEquals(
        false,
        RuleEngine.getInstance()
            .apply(
                inDomainUnder(classification("Engineering")),
                tableInDomains("Engineering.Backend")));
    assertEquals(
        false, apply(anyTag(hasParent(domain("PII"))), classificationTag("PII.Sensitive")));
  }

  /**
   * Evaluates without {@link RuleEngine#apply}, which turns every exception into {@code false}:
   * rule validation calls the operator directly, so a throwing operator would fail entity writes.
   */
  private static Object applyUnguarded(String rule, TagLabel... tags) throws JsonLogicException {
    JsonLogic jsonLogic = new JsonLogic();
    LogicOps.addCustomOps(jsonLogic);
    return jsonLogic.apply(rule, tableWith(tags));
  }

  @Test
  void malformedOrMissingArgumentsDoNotMatch() throws JsonLogicException {
    TagLabel sensitive = classificationTag("PII.Sensitive");

    assertEquals(false, applyUnguarded(anyTag(hasParent(classification("\"PII"))), sensitive));
    assertEquals(false, applyUnguarded(anyTag(hasParent("PII")), sensitive));
    assertEquals(false, applyUnguarded(anyTag(hasParent("<#E::table::PII>")), sensitive));
    assertEquals(false, applyUnguarded(anyTag(hasParent()), sensitive));
    assertEquals(
        false, applyUnguarded(anyTag("{\"hasParent\":[{\"var\":\"tagFQN\"}]}"), sensitive));
    assertEquals(
        false,
        applyUnguarded(
            anyTag("{\"hasParent\":[{\"var\":\"tagFQN\"},\"<#E::classification::PII>\"]}"),
            sensitive));
    assertEquals(
        false,
        applyUnguarded(
            anyTag("{\"hasParent\":[{\"var\":\"missing\"},[\"<#E::classification::PII>\"]]}"),
            sensitive));
    // Outside a `some` over tags there is no tag label to read a source from.
    assertEquals(false, applyUnguarded(hasParent(classification("PII")), sensitive));
  }

  @Test
  void isListedForTheUi() {
    assertTrue(LogicOps.getCustomOpsKeys().contains("hasParent"));
  }
}
