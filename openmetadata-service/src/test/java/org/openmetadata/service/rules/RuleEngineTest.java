package org.openmetadata.service.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.mockito.MockedStatic;
import org.openmetadata.schema.configuration.EntityRulesSettings;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.SemanticsRule;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.DataContractRepository;
import org.openmetadata.service.jdbi3.EntityRelationshipRepository;
import org.openmetadata.service.jdbi3.SystemRepository;
import org.openmetadata.service.resources.settings.SettingsCache;

class RuleEngineTest {

  @Test
  void applyRegistersIsReviewerForWorkflowJsonLogicRules() {
    String rule = "{\"and\":[{\"isReviewer\":{\"var\":\"updatedBy\"}}]}";
    Map<String, Object> context =
        Map.of(
            "updatedBy",
            "alice",
            "reviewers",
            List.of(new EntityReference().withType(Entity.USER).withName("alice")));

    assertEquals(true, RuleEngine.getInstance().apply(rule, context));
  }

  @Test
  void evaluateAndReturnSkipsPlatformRulesWhenSettingsAreUnavailable() {
    Table table = new Table().withId(UUID.randomUUID());
    SystemRepository systemRepository = mock(SystemRepository.class);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class);
        MockedStatic<SettingsCache> settingsCache = mockStatic(SettingsCache.class)) {
      entity.when(Entity::getSystemRepository).thenReturn(systemRepository);
      settingsCache
          .when(
              () ->
                  SettingsCache.getSetting(
                      SettingsType.ENTITY_RULES_SETTINGS, EntityRulesSettings.class))
          .thenThrow(EntityNotFoundException.byMessage("missing settings"));

      assertEquals(List.of(), RuleEngine.getInstance().evaluateAndReturn(table, null, true, false));
    }
  }

  @Test
  void evaluateAndReturnPropagatesUnexpectedSettingsFailures() {
    Table table = new Table().withId(UUID.randomUUID());
    SystemRepository systemRepository = mock(SystemRepository.class);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class);
        MockedStatic<SettingsCache> settingsCache = mockStatic(SettingsCache.class)) {
      entity.when(Entity::getSystemRepository).thenReturn(systemRepository);
      settingsCache
          .when(
              () ->
                  SettingsCache.getSetting(
                      SettingsType.ENTITY_RULES_SETTINGS, EntityRulesSettings.class))
          .thenThrow(new IllegalStateException("cache corrupted"));

      IllegalStateException exception =
          assertThrows(
              IllegalStateException.class,
              () -> RuleEngine.getInstance().evaluateAndReturn(table, null, true, false));
      assertEquals("cache corrupted", exception.getMessage());
    }
  }

  @Test
  void evaluateAndReturnReturnsEmptyWhenPlatformSettingsAreNull() {
    Table table = new Table().withId(UUID.randomUUID());
    SystemRepository systemRepository = mock(SystemRepository.class);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class);
        MockedStatic<SettingsCache> settingsCache = mockStatic(SettingsCache.class)) {
      entity.when(Entity::getSystemRepository).thenReturn(systemRepository);
      settingsCache
          .when(
              () ->
                  SettingsCache.getSetting(
                      SettingsType.ENTITY_RULES_SETTINGS, EntityRulesSettings.class))
          .thenReturn(null);

      assertEquals(List.of(), RuleEngine.getInstance().evaluateAndReturn(table, null, true, false));
    }
  }

  @Test
  void isOperationEnabledMatchesRuleLogicNotItsName() {
    String domainMatch = "{\"validateDataProductDomainMatch\":[{\"var\":\"dataProducts\"}]}";
    SemanticsRule renamed =
        new SemanticsRule().withName("Renamed by admin").withRule(domainMatch).withEnabled(true);
    SemanticsRule other =
        new SemanticsRule()
            .withName("Data Product Domain Validation")
            .withRule("{\"<=\":[{\"length\":{\"var\":\"domains\"}},1]}")
            .withEnabled(true);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class);
        MockedStatic<SettingsCache> settingsCache = mockStatic(SettingsCache.class)) {
      entity.when(Entity::getSystemRepository).thenReturn(mock(SystemRepository.class));
      settingsCache
          .when(
              () ->
                  SettingsCache.getSetting(
                      SettingsType.ENTITY_RULES_SETTINGS, EntityRulesSettings.class))
          .thenReturn(new EntityRulesSettings().withEntitySemantics(List.of(renamed, other)));
      assertTrue(RuleEngine.getInstance().isOperationEnabled("validateDataProductDomainMatch"));

      renamed.setEnabled(false);
      assertFalse(RuleEngine.getInstance().isOperationEnabled("validateDataProductDomainMatch"));
    }
  }

  @Test
  void evaluateAndReturnUsesOnlyEnabledPlatformSemantics() {
    Table table = new Table().withId(UUID.randomUUID());
    SystemRepository systemRepository = mock(SystemRepository.class);
    SemanticsRule enabledRule =
        new SemanticsRule().withName("enabled").withEnabled(true).withRule("{\"==\":[1,2]}");
    SemanticsRule disabledRule =
        new SemanticsRule().withName("disabled").withEnabled(false).withRule("{\"==\":[1,2]}");
    EntityRulesSettings settings =
        new EntityRulesSettings().withEntitySemantics(List.of(enabledRule, disabledRule));

    try (MockedStatic<Entity> entity = mockStatic(Entity.class);
        MockedStatic<SettingsCache> settingsCache = mockStatic(SettingsCache.class)) {
      entity.when(Entity::getSystemRepository).thenReturn(systemRepository);
      settingsCache
          .when(
              () ->
                  SettingsCache.getSetting(
                      SettingsType.ENTITY_RULES_SETTINGS, EntityRulesSettings.class))
          .thenReturn(settings);

      List<SemanticsRule> errors =
          RuleEngine.getInstance().evaluateAndReturn(table, null, true, false);

      assertEquals(List.of(enabledRule), errors);
    }
  }

  @Test
  void evaluateAndReturnIncludesApprovedContractSemantics() {
    Table table = new Table().withId(UUID.randomUUID());
    DataContractRepository repository = mock(DataContractRepository.class);
    SemanticsRule contractRule =
        new SemanticsRule().withName("contract").withEnabled(true).withRule("{\"==\":[1,2]}");
    DataContract contract =
        new DataContract()
            .withEntityStatus(EntityStatus.APPROVED)
            .withSemantics(List.of(contractRule));

    when(repository.getEffectiveDataContract(table)).thenReturn(contract);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.DATA_CONTRACT)).thenReturn(repository);

      List<SemanticsRule> errors =
          RuleEngine.getInstance().evaluateAndReturn(table, null, false, true);

      assertEquals(List.of(contractRule), errors);
    }
  }

  @Test
  void evaluateAndReturnIgnoresContractLookupFailures() {
    Table table = new Table().withId(UUID.randomUUID());
    DataContractRepository repository = mock(DataContractRepository.class);

    when(repository.getEffectiveDataContract(table)).thenThrow(new IllegalStateException("boom"));

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.DATA_CONTRACT)).thenReturn(repository);

      List<SemanticsRule> errors =
          RuleEngine.getInstance().evaluateAndReturn(table, null, false, true);

      assertTrue(errors.isEmpty());
    }
  }

  @Test
  void validateRuleWithEmptyStringRuleTreatsAsFailure() {
    Table table = new Table().withId(UUID.randomUUID());
    SemanticsRule emptyRule =
        new SemanticsRule().withName("empty_rule").withEnabled(true).withRule("\"\"");

    List<SemanticsRule> failed =
        RuleEngine.getInstance().evaluateAndReturn(table, List.of(emptyRule), false, false);

    assertEquals(List.of(emptyRule), failed, "Empty string rule should be treated as a failure");
  }

  @Test
  void validateRuleWithNonBooleanResultTreatsAsFailure() {
    Table table = new Table().withId(UUID.randomUUID());
    SemanticsRule numericRule =
        new SemanticsRule().withName("numeric_rule").withEnabled(true).withRule("42");

    List<SemanticsRule> failed =
        RuleEngine.getInstance().evaluateAndReturn(table, List.of(numericRule), false, false);

    assertEquals(
        List.of(numericRule), failed, "Non-boolean rule result should be treated as a failure");
  }

  @Test
  void validateRuleWithNullResultTreatsAsFailure() {
    Table table = new Table().withId(UUID.randomUUID());
    SemanticsRule nullRule =
        new SemanticsRule().withName("null_rule").withEnabled(true).withRule("null");

    List<SemanticsRule> failed =
        RuleEngine.getInstance().evaluateAndReturn(table, List.of(nullRule), false, false);

    assertEquals(List.of(nullRule), failed, "Null rule result should be treated as a failure");
  }

  @Test
  void validateRuleWithValidBooleanTruePassesThrough() {
    Table table = new Table().withId(UUID.randomUUID());
    SemanticsRule trueRule =
        new SemanticsRule().withName("true_rule").withEnabled(true).withRule("true");

    List<SemanticsRule> failed =
        RuleEngine.getInstance().evaluateAndReturn(table, List.of(trueRule), false, false);

    assertTrue(failed.isEmpty(), "Rule evaluating to true should pass");
  }

  private static final String DATA_PRODUCT_DOMAIN_RULE =
      "{\"validateDataProductDomainMatch\":[{\"var\":\"dataProducts\"},{\"var\":\"domains\"}]}";
  private static final String OWNERSHIP_RULE =
      "{\"multipleUsersOrSingleTeamOwnership\":{\"var\":\"owners\"}}";

  private static EntityReference ref(String type) {
    return new EntityReference().withId(UUID.randomUUID()).withType(type).withName(type);
  }

  @Test
  void dataProductWithoutAnyDomainFailsTheDomainRule() {
    Map<String, Object> facts =
        Map.of("dataProducts", List.of(ref(Entity.DATA_PRODUCT)), "domains", List.of());

    assertEquals(false, RuleEngine.getInstance().apply(DATA_PRODUCT_DOMAIN_RULE, facts));
  }

  @Test
  void inheritedDomainSatisfiesTheDataProductDomainRule() {
    EntityReference dataProduct = ref(Entity.DATA_PRODUCT);
    EntityReference domain = ref(Entity.DOMAIN).withInherited(true);
    Map<String, Object> facts =
        Map.of("dataProducts", List.of(dataProduct), "domains", List.of(domain));
    var relationshipRepository =
        mock(org.openmetadata.service.jdbi3.EntityRelationshipRepository.class);
    var collectionDao =
        mock(
            org.openmetadata.service.jdbi3.CollectionDAO.class,
            org.mockito.Answers.RETURNS_DEEP_STUBS);
    when(collectionDao
            .relationshipDAO()
            .findFrom(
                dataProduct.getId(),
                Entity.DATA_PRODUCT,
                org.openmetadata.schema.type.Relationship.CONTAINS.ordinal()))
        .thenReturn(List.of());
    when(relationshipRepository.getEntityReferences(
            org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.any()))
        .thenReturn(
            List.of(
                new EntityReference()
                    .withId(domain.getId())
                    .withType(Entity.DOMAIN)
                    .withName(domain.getName())));

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getEntityRelationshipRepository).thenReturn(relationshipRepository);
      entity.when(Entity::getCollectionDAO).thenReturn(collectionDao);

      assertEquals(true, RuleEngine.getInstance().apply(DATA_PRODUCT_DOMAIN_RULE, facts));
    }
  }

  @Test
  void assetInASubdomainOfTheDataProductDomainSatisfiesTheDomainRule() {
    EntityReference parent = domainRef("Sales");
    EntityReference grandchild = domainRef("Sales.Emea.Retail");
    EntityReference prefixSibling = domainRef("SalesOps");

    assertEquals(true, applyDomainRule(parent, grandchild, parent, grandchild, prefixSibling));
    assertEquals(false, applyDomainRule(parent, prefixSibling, parent, grandchild, prefixSibling));
    assertEquals(false, applyDomainRule(grandchild, parent, parent, grandchild, prefixSibling));

    EntityReference forgedSibling =
        domainRef("Sales.forged").withId(prefixSibling.getId()).withName(prefixSibling.getName());
    assertEquals(
        false,
        applyDomainRule(parent, forgedSibling, parent, grandchild, prefixSibling),
        "The asset's domain FQN from the request is not trusted; the stored one is used");
  }

  private static EntityReference domainRef(String fqn) {
    return ref(Entity.DOMAIN).withFullyQualifiedName(fqn);
  }

  /** Apply the rule to an asset in {@code assetDomain} holding a data product in {@code dpDomain}. */
  private static Object applyDomainRule(
      EntityReference dpDomain, EntityReference assetDomain, EntityReference... knownDomains) {
    EntityReference dataProduct = ref(Entity.DATA_PRODUCT);
    Map<UUID, EntityReference> domainsById = new HashMap<>();
    for (EntityReference domain : knownDomains) {
      domainsById.put(domain.getId(), domain);
    }
    EntityRelationshipRepository relationshipRepository = mock(EntityRelationshipRepository.class);
    CollectionDAO collectionDao = mock(CollectionDAO.class, Answers.RETURNS_DEEP_STUBS);
    when(relationshipRepository.getEntityReferences(anyList(), any()))
        .thenReturn(List.of(dpDomain));
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getEntityRelationshipRepository).thenReturn(relationshipRepository);
      entity.when(Entity::getCollectionDAO).thenReturn(collectionDao);
      entity
          .when(() -> Entity.getEntityReferencesByIds(eq(Entity.DOMAIN), anyList(), any()))
          .thenAnswer(
              call -> call.<List<UUID>>getArgument(1).stream().map(domainsById::get).toList());
      return RuleEngine.getInstance()
          .apply(
              DATA_PRODUCT_DOMAIN_RULE,
              Map.of("dataProducts", List.of(dataProduct), "domains", List.of(assetDomain)));
    }
  }

  @Test
  void inheritedOwnersAreCheckedByTheOwnershipRule() {
    EntityReference team = ref(Entity.TEAM).withInherited(true);
    EntityReference otherTeam = ref(Entity.TEAM).withInherited(true);

    assertEquals(
        true, RuleEngine.getInstance().apply(OWNERSHIP_RULE, Map.of("owners", List.of(team))));
    assertEquals(
        false,
        RuleEngine.getInstance().apply(OWNERSHIP_RULE, Map.of("owners", List.of(team, otherTeam))));
  }

  @Test
  void onlyDataProductsWithoutOwnDomainsWaitForInheritance() {
    EntityReference dataProduct = ref(Entity.DATA_PRODUCT);
    EntityReference ownDomain = ref(Entity.DOMAIN);
    EntityReference inheritedDomain = ref(Entity.DOMAIN).withInherited(true);

    assertTrue(
        RuleEngine.dependsOnInheritedDomains(new Table().withDataProducts(List.of(dataProduct))));
    assertTrue(
        RuleEngine.dependsOnInheritedDomains(
            new Table()
                .withDataProducts(List.of(dataProduct))
                .withDomains(List.of(inheritedDomain))));
    assertFalse(
        RuleEngine.dependsOnInheritedDomains(
            new Table().withDataProducts(List.of(dataProduct)).withDomains(List.of(ownDomain))));
    assertFalse(RuleEngine.dependsOnInheritedDomains(new Table()));
  }
}
