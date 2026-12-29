package org.openmetadata.service.security.policyevaluator;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.Entity;

/**
 * Comprehensive test suite for Domain-based access control using DomainOnlyAccessRole.
 * Tests all scenarios mentioned in GitHub issues #22637 and #22276.
 */
public class DomainAccessTest {

  private final User user = new User();
  private final SubjectContext subjectContext = new SubjectContext(user, null);
  private final Table table = new Table().withId(UUID.randomUUID());

  private record DomainResource(Table table, List<EntityReference> domains)
      implements ResourceContextInterface {
    @Override
    public String getResource() {
      return Entity.TABLE;
    }

    @Override
    public Table getEntity() {
      return table;
    }

    @Override
    public List<EntityReference> getDomains() {
      return domains;
    }

    @Override
    public List<EntityReference> getOwners() {
      return List.of();
    }

    @Override
    public List<TagLabel> getTags() {
      return List.of();
    }
  }

  private boolean hasDomain(List<EntityReference> domains) {
    return new RuleEvaluator(null, subjectContext, new DomainResource(table, domains)).hasDomain();
  }

  @Test
  @DisplayName("User with matching domain should access resource with same domain")
  void testUserWithMatchingDomain() {
    EntityReference userDomain =
        createDomain("team1-domain", "12345678-1234-1234-1234-123456789012");
    user.setDomains(List.of(userDomain));

    EntityReference resourceDomain =
        createDomain("team1-domain", "12345678-1234-1234-1234-123456789012");
    boolean hasAccess = hasDomain(List.of(resourceDomain));

    assertTrue(hasAccess, "User with matching domain should have access to resource");
  }

  @Test
  @DisplayName("User with different domain should NOT access resource with another domain")
  void testUserWithDifferentDomain() {
    EntityReference userDomain =
        createDomain("team1-domain", "12345678-1234-1234-1234-123456789012");
    user.setDomains(List.of(userDomain));

    EntityReference resourceDomain =
        createDomain("team2-domain", "87654321-4321-4321-4321-210987654321");
    boolean hasAccess = hasDomain(List.of(resourceDomain));

    assertFalse(hasAccess, "User with different domain should NOT have access");
  }

  @Test
  @DisplayName("User with multiple domains should access resource if at least one domain matches")
  void testUserWithMultipleDomains() {
    EntityReference domain1 = createDomain("team1-domain", "12345678-1234-1234-1234-123456789012");
    EntityReference domain2 = createDomain("team2-domain", "87654321-4321-4321-4321-210987654321");
    user.setDomains(Arrays.asList(domain1, domain2));

    EntityReference resourceDomain =
        createDomain("team2-domain", "87654321-4321-4321-4321-210987654321");
    boolean hasAccess = hasDomain(List.of(resourceDomain));

    assertTrue(hasAccess, "User with multiple domains should have access if one matches");
  }

  @Test
  @DisplayName("User without domain should ONLY access resources without domain")
  void testUserWithoutDomainAccessingNonDomainResource() {
    user.setDomains(null);

    boolean hasAccess = hasDomain(null);

    assertTrue(hasAccess, "User without domain should access resources without domain");
  }

  @Test
  @DisplayName("User without domain should NOT access resources with domain")
  void testUserWithoutDomainAccessingDomainResource() {
    user.setDomains(null);

    EntityReference resourceDomain =
        createDomain("team1-domain", "12345678-1234-1234-1234-123456789012");
    boolean hasAccess = hasDomain(List.of(resourceDomain));

    assertFalse(hasAccess, "User without domain should NOT access resources with domain");
  }

  @Test
  @DisplayName("User with domain should access resources without domain")
  void testUserWithDomainAccessingNonDomainResource() {
    EntityReference userDomain =
        createDomain("team1-domain", "12345678-1234-1234-1234-123456789012");
    user.setDomains(List.of(userDomain));

    boolean hasAccess = hasDomain(null);

    assertTrue(hasAccess, "User with domain should be able to access resources without domain");
  }

  @Test
  @DisplayName("Empty domain lists should be treated as no domain")
  void testEmptyDomainLists() {
    user.setDomains(Collections.emptyList());

    boolean hasAccess = hasDomain(Collections.emptyList());

    assertTrue(hasAccess, "Empty domain lists should be treated as no domain");
  }

  @Test
  @DisplayName(
      "Resource with multiple domains should be accessible if user has any matching domain")
  void testResourceWithMultipleDomains() {
    EntityReference userDomain =
        createDomain("team1-domain", "12345678-1234-1234-1234-123456789012");
    user.setDomains(List.of(userDomain));

    EntityReference resourceDomain1 =
        createDomain("team1-domain", "12345678-1234-1234-1234-123456789012");
    EntityReference resourceDomain2 =
        createDomain("team2-domain", "87654321-4321-4321-4321-210987654321");
    boolean hasAccess = hasDomain(Arrays.asList(resourceDomain1, resourceDomain2));

    assertTrue(hasAccess, "User should access resource if any domain matches");
  }

  @Test
  @DisplayName("Null contexts should deny access")
  void testNullContexts() {
    RuleEvaluator evaluatorWithNullSubject =
        new RuleEvaluator(null, null, new DomainResource(table, null));

    assertFalse(evaluatorWithNullSubject.hasDomain(), "Null subject context should deny access");

    RuleEvaluator evaluatorWithNullResource = new RuleEvaluator(null, subjectContext, null);

    assertFalse(evaluatorWithNullResource.hasDomain(), "Null resource context should deny access");
  }

  @Test
  @DisplayName("List operations should return true for post-filtering")
  void testListOperations() {
    List<EntityReference> restricted =
        List.of(new EntityReference().withFullyQualifiedName("Finance"));
    RuleEvaluator withoutEntity =
        new RuleEvaluator(null, subjectContext, new DomainResource(null, restricted));
    RuleEvaluator withoutId =
        new RuleEvaluator(null, subjectContext, new DomainResource(new Table(), restricted));

    assertTrue(withoutEntity.hasDomain(), "List operations should return true for post-filtering");
    assertTrue(
        withoutId.hasDomain(),
        "List operations with entity but no ID should return true for post-filtering");
  }

  @Test
  @DisplayName("User should access resource with inherited domain")
  void testInheritedDomainAccess() {
    EntityReference userDomain =
        createDomain("team1-domain", "12345678-1234-1234-1234-123456789012");
    user.setDomains(List.of(userDomain));

    EntityReference inheritedDomain =
        createDomain("team1-domain", "12345678-1234-1234-1234-123456789012");
    inheritedDomain.setInherited(true);
    boolean hasAccess = hasDomain(List.of(inheritedDomain));

    assertTrue(hasAccess, "User should access resource with matching inherited domain");
  }

  @Test
  @DisplayName("User with inherited domain restriction should match inherited resource domains")
  void testBothInheritedDomains() {
    EntityReference userDomain =
        createDomain("parent-domain", "12345678-1234-1234-1234-123456789012");
    user.setDomains(List.of(userDomain));

    EntityReference inheritedDomain =
        createDomain("parent-domain", "12345678-1234-1234-1234-123456789012");
    inheritedDomain.setInherited(true);
    boolean hasAccess = hasDomain(List.of(inheritedDomain));

    assertTrue(
        hasAccess, "Inherited domains should be treated as regular domains for access control");
  }

  @Test
  @DisplayName(
      "User with multiple domains should match resource with multiple domains if any overlap")
  void testBothWithMultipleDomains() {
    EntityReference userDomain1 =
        createDomain("finance-domain", "11111111-1111-1111-1111-111111111111");
    EntityReference userDomain2 =
        createDomain("marketing-domain", "22222222-2222-2222-2222-222222222222");
    EntityReference userDomain3 =
        createDomain("engineering-domain", "33333333-3333-3333-3333-333333333333");
    user.setDomains(Arrays.asList(userDomain1, userDomain2, userDomain3));

    EntityReference resourceDomain1 =
        createDomain("hr-domain", "44444444-4444-4444-4444-444444444444");
    EntityReference resourceDomain2 =
        createDomain("marketing-domain", "22222222-2222-2222-2222-222222222222");
    EntityReference resourceDomain3 =
        createDomain("sales-domain", "55555555-5555-5555-5555-555555555555");
    boolean hasAccess = hasDomain(Arrays.asList(resourceDomain1, resourceDomain2, resourceDomain3));

    assertTrue(
        hasAccess,
        "User should access resource when at least one domain matches between multiple domains");
  }

  @Test
  @DisplayName(
      "User with multiple domains should NOT access resource with multiple non-matching domains")
  void testBothWithMultipleDomainsNoMatch() {
    EntityReference userDomain1 =
        createDomain("finance-domain", "11111111-1111-1111-1111-111111111111");
    EntityReference userDomain2 =
        createDomain("marketing-domain", "22222222-2222-2222-2222-222222222222");
    user.setDomains(Arrays.asList(userDomain1, userDomain2));

    EntityReference resourceDomain1 =
        createDomain("hr-domain", "44444444-4444-4444-4444-444444444444");
    EntityReference resourceDomain2 =
        createDomain("engineering-domain", "33333333-3333-3333-3333-333333333333");
    EntityReference resourceDomain3 =
        createDomain("sales-domain", "55555555-5555-5555-5555-555555555555");
    boolean hasAccess = hasDomain(Arrays.asList(resourceDomain1, resourceDomain2, resourceDomain3));

    assertFalse(
        hasAccess,
        "User should NOT access resource when no domains match between multiple domains");
  }

  /**
   * Helper method to create an EntityReference for a domain
   */
  private EntityReference createDomain(String name, String id) {
    EntityReference domain = new EntityReference();
    domain.setName(name);
    domain.setId(UUID.fromString(id));
    domain.setType("domain");
    domain.setFullyQualifiedName(name);
    return domain;
  }
}
