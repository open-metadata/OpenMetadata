package org.openmetadata.service.util;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.service.jdbi3.RoleRepository.DOMAIN_ONLY_ACCESS_ROLE;
import static org.openmetadata.service.util.EntityUtil.encodeEntityFqn;
import static org.openmetadata.service.util.EntityUtil.encodeEntityFqnSafe;

import jakarta.ws.rs.core.SecurityContext;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.TermReference;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.type.CustomProperty;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.SearchIndexField;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.Task;
import org.openmetadata.schema.type.UsageDetails;
import org.openmetadata.schema.type.UsageStats;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.AccessControlDAOs.UsageDAO;
import org.openmetadata.service.jdbi3.AccessControlDAOs.UsageDAO.UsageDetailsWithId;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.GovernanceDAOs;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.security.ActiveDomainContext;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class EntityUtilTest {
  @Test
  void recordWriterNamesTheBotOfTheCurrentRequestOverTheStoredOne() {
    Table stored = new Table().withUpdatedBy("alice").withImpersonatedBy("previous-bot");
    ImpersonationContext.setImpersonatedBy("caip-bot");
    try {
      EntityUtil.recordWriter(stored, "bob");
    } finally {
      ImpersonationContext.clear();
    }

    assertEquals("bob", stored.getUpdatedBy());
    assertEquals("caip-bot", stored.getImpersonatedBy());
  }

  @Test
  void recordWriterClearsTheStoredBotForADirectWrite() {
    Table stored = new Table().withUpdatedBy("alice").withImpersonatedBy("previous-bot");

    EntityUtil.recordWriter(stored, "bob");

    assertEquals("bob", stored.getUpdatedBy());
    assertNull(stored.getImpersonatedBy());
  }

  @Test
  void testTableConstraintMatch_nullReferredColumns() {
    final TableConstraint missing = constraintWithReferences(null);
    final TableConstraint populated = constraintWithReferences(List.of("schema.parent.id"));
    final TableConstraint empty = constraintWithReferences(List.of());

    assertTrue(EntityUtil.tableConstraintMatch.test(missing, constraintWithReferences(null)));
    assertFalse(EntityUtil.tableConstraintMatch.test(missing, populated));
    assertFalse(EntityUtil.tableConstraintMatch.test(populated, missing));
    assertFalse(EntityUtil.tableConstraintMatch.test(missing, empty));
    assertFalse(EntityUtil.tableConstraintMatch.test(empty, missing));
  }

  @Test
  void testTableConstraintStateMatch_relationshipType() {
    final TableConstraint manyToOne =
        constraintWithReferences(List.of("schema.parent.id"))
            .withRelationshipType(TableConstraint.RelationshipType.MANY_TO_ONE);
    final TableConstraint sameManyToOne =
        constraintWithReferences(List.of("schema.parent.id"))
            .withRelationshipType(TableConstraint.RelationshipType.MANY_TO_ONE);
    final TableConstraint oneToOne =
        constraintWithReferences(List.of("schema.parent.id"))
            .withRelationshipType(TableConstraint.RelationshipType.ONE_TO_ONE);

    assertTrue(EntityUtil.tableConstraintStateMatch.test(manyToOne, sameManyToOne));
    assertFalse(EntityUtil.tableConstraintStateMatch.test(manyToOne, oneToOne));
    assertTrue(EntityUtil.tableConstraintMatch.test(manyToOne, oneToOne));
  }

  private static TableConstraint constraintWithReferences(List<String> references) {
    return new TableConstraint()
        .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
        .withColumns(List.of("parent_id"))
        .withReferredColumns(references);
  }

  @Test
  void test_isDescriptionRequired() {
    assertFalse(
        EntityUtil.isDescriptionRequired(Table.class)); // Table entity does not require description
    assertTrue(
        EntityUtil.isDescriptionRequired(
            GlossaryTerm.class)); // GlossaryTerm entity requires description
  }

  @Test
  void test_entityLinkParser() {

    // Valid entity links
    Map<String, String> expected = new HashMap<>();
    expected.put("entityLink", "<#E::table::users>");
    expected.put("arrayFieldName", null);
    expected.put("arrayFieldValue", null);
    expected.put("fieldName", null);
    expected.put("entityFQN", "users");
    expected.put("entityType", "table");
    expected.put("linkType", "ENTITY");
    expected.put("fullyQualifiedFieldType", "table");
    expected.put("fullyQualifiedFieldValue", "users");
    verifyEntityLinkParser(expected);

    expected.clear();
    expected.put("entityLink", "<#E::table::users.foo.\"bar.baz\">");
    expected.put("arrayFieldName", null);
    expected.put("arrayFieldValue", null);
    expected.put("fieldName", null);
    expected.put("entityFQN", "users.foo.\"bar.baz\"");
    expected.put("entityType", "table");
    expected.put("linkType", "ENTITY");
    expected.put("fullyQualifiedFieldType", "table");
    expected.put("fullyQualifiedFieldValue", "users.foo.\"bar.baz\"");
    verifyEntityLinkParser(expected);

    expected.clear();
    expected.put("entityLink", "<#E::db::customers>");
    expected.put("arrayFieldName", null);
    expected.put("arrayFieldValue", null);
    expected.put("fieldName", null);
    expected.put("entityFQN", "customers");
    expected.put("entityType", "db");
    expected.put("linkType", "ENTITY");
    expected.put("fullyQualifiedFieldType", "db");
    expected.put("fullyQualifiedFieldValue", "customers");
    verifyEntityLinkParser(expected);

    expected.clear();
    expected.put("entityLink", "<#E::table::users::column::id>");
    expected.put("arrayFieldName", "id");
    expected.put("arrayFieldValue", null);
    expected.put("fieldName", "column");
    expected.put("entityFQN", "users");
    expected.put("entityType", "table");
    expected.put("linkType", "ENTITY_ARRAY_FIELD");
    expected.put("fullyQualifiedFieldType", "table.column.member");
    expected.put("fullyQualifiedFieldValue", "users.id");
    verifyEntityLinkParser(expected);

    expected.clear();
    expected.put("entityLink", "<#E::table::orders::column::status::type::enum>");
    expected.put("arrayFieldName", "status");
    expected.put("arrayFieldValue", "type::enum");
    expected.put("fieldName", "column");
    expected.put("entityFQN", "orders");
    expected.put("entityType", "table");
    expected.put("linkType", "ENTITY_ARRAY_FIELD");
    expected.put("fullyQualifiedFieldType", "table.column.member");
    expected.put("fullyQualifiedFieldValue", "orders.status.type::enum");
    verifyEntityLinkParser(expected);

    expected.clear();
    expected.put("entityLink", "<#E::db::schema::table::view::column>");
    expected.put("arrayFieldName", "view");
    expected.put("arrayFieldValue", "column");
    expected.put("fieldName", "table");
    expected.put("entityFQN", "schema");
    expected.put("entityType", "db");
    expected.put("linkType", "ENTITY_ARRAY_FIELD");
    expected.put("fullyQualifiedFieldType", "db.table.member");
    expected.put("fullyQualifiedFieldValue", "schema.view.column");
    verifyEntityLinkParser(expected);

    expected.clear();
    expected.put("entityLink", "<#E::table::foo@bar>");
    expected.put("arrayFieldName", null);
    expected.put("arrayFieldValue", null);
    expected.put("fieldName", null);
    expected.put("entityFQN", "foo@bar");
    expected.put("entityType", "table");
    expected.put("linkType", "ENTITY");
    expected.put("fullyQualifiedFieldType", "table");
    expected.put("fullyQualifiedFieldValue", "foo@bar");
    verifyEntityLinkParser(expected);

    expected.clear();
    expected.put("entityLink", "<#E::table::foo[bar]>");
    expected.put("arrayFieldName", null);
    expected.put("arrayFieldValue", null);
    expected.put("fieldName", null);
    expected.put("entityFQN", "foo[bar]");
    expected.put("entityType", "table");
    expected.put("linkType", "ENTITY");
    expected.put("fullyQualifiedFieldType", "table");
    expected.put("fullyQualifiedFieldValue", "foo[bar]");
    verifyEntityLinkParser(expected);

    expected.clear();
    expected.put("entityLink", "<#E::table::special!@#$%^&*()_+[]{};:\\'\",./?>");
    expected.put("arrayFieldName", null);
    expected.put("arrayFieldValue", null);
    expected.put("fieldName", null);
    expected.put("entityFQN", "special!@#$%^&*()_+[]{};:\\'\",./?");
    expected.put("entityType", "table");
    expected.put("linkType", "ENTITY");
    expected.put("fullyQualifiedFieldType", "table");
    expected.put("fullyQualifiedFieldValue", "special!@#$%^&*()_+[]{};:\\'\",./?");
    verifyEntityLinkParser(expected);

    expected.clear();
    expected.put("entityLink", "<#E::table::special!@#$%^&*()_+[]{}|;\\'\",./?>");
    expected.put("entityType", "table");
    expected.put("entityFQN", "special!@#$%^&*()_+[]{}|;\\'\",./?");
    expected.put("linkType", "ENTITY");
    expected.put("fullyQualifiedFieldType", "table");
    expected.put("fullyQualifiedFieldValue", "special!@#$%^&*()_+[]{}|;\\'\",./?");
    verifyEntityLinkParser(expected);

    expected.clear();
    expected.put("entityLink", "<#E::table::special!@:#$%^&*()_+[]{}|;\\'\",./?>");
    expected.put("entityType", "table");
    expected.put("entityFQN", "special!@:#$%^&*()_+[]{}|;\\'\",./?");
    expected.put("linkType", "ENTITY");
    expected.put("fullyQualifiedFieldType", "table");
    expected.put("fullyQualifiedFieldValue", "special!@:#$%^&*()_+[]{}|;\\'\",./?");
    verifyEntityLinkParser(expected);
    expected.clear();

    expected.put("entityLink", "<#E::table::spec::>ial!@:#$%^&*()_+[]{}|;\\'\",./?>");

    org.opentest4j.AssertionFailedError exception =
        assertThrows(
            org.opentest4j.AssertionFailedError.class, () -> verifyEntityLinkParser(expected));
    assertEquals(
        "expected: <<#E::table::spec::>ial!@:#$%^&*()_+[]{}|;\\'\",./?>> but was: <<#E::table::spec::>>",
        exception.getMessage());

    expected.clear();
    expected.put("entityLink", "<#E::table::user<name>::column>");
    IllegalArgumentException argException =
        assertThrows(IllegalArgumentException.class, () -> verifyEntityLinkParser(expected));
    assertEquals(
        "Entity link was not found in <#E::table::user<name>::column>", argException.getMessage());

    expected.clear();
    expected.put("entityLink", "<#E::table::user>name::column>");
    exception =
        assertThrows(
            org.opentest4j.AssertionFailedError.class, () -> verifyEntityLinkParser(expected));
    assertEquals(
        "expected: <<#E::table::user>name::column>> but was: <<#E::table::user>>",
        exception.getMessage());

    expected.clear();
    expected.put("entityLink", "<#E::table::foo<>bar::baz>");
    argException =
        assertThrows(IllegalArgumentException.class, () -> verifyEntityLinkParser(expected));
    assertEquals(
        "Entity link was not found in <#E::table::foo<>bar::baz>", argException.getMessage());
  }

  void verifyEntityLinkParser(Map<String, String> expected) {
    MessageParser.EntityLink entityLink =
        MessageParser.EntityLink.parse(expected.get("entityLink"));
    assertEquals(expected.get("entityLink"), entityLink.getLinkString());
    assertEquals(expected.get("arrayFieldName"), entityLink.getArrayFieldName());
    assertEquals(expected.get("arrayFieldValue"), entityLink.getArrayFieldValue());
    assertEquals(expected.get("entityType"), entityLink.getEntityType());
    assertEquals(expected.get("fieldName"), entityLink.getFieldName());
    assertEquals(expected.get("entityFQN"), entityLink.getEntityFQN());
    assertEquals(expected.get("linkType"), entityLink.getLinkType().toString());
    assertEquals(expected.get("fullyQualifiedFieldType"), entityLink.getFullyQualifiedFieldType());
    assertEquals(
        expected.get("fullyQualifiedFieldValue"), entityLink.getFullyQualifiedFieldValue());
  }

  @Test
  void testFieldsAndRelationIncludesHelpers() {
    Set<String> allowedFields = Set.of("owners", "tags", "domains");

    EntityUtil.Fields fields = new EntityUtil.Fields(allowedFields, "owners, tags");
    assertTrue(fields.contains("owners"));
    assertTrue(fields.contains("tags"));
    assertFalse(fields.contains("domains"));

    fields.addField(allowedFields, "domains");
    assertTrue(fields.contains("domains"));

    EntityUtil.Fields excluded = EntityUtil.Fields.createWithExcludedFields(allowedFields, "tags");
    assertTrue(excluded.contains("owners"));
    assertFalse(excluded.contains("tags"));

    assertThrows(
        IllegalArgumentException.class,
        () -> new EntityUtil.Fields(allowedFields, "owners,missing"));

    EntityUtil.RelationIncludes relationIncludes =
        new EntityUtil.RelationIncludes(
            Include.NON_DELETED, "owners:all,followers:deleted,reviewers:non-deleted");
    assertEquals(Include.ALL, relationIncludes.getIncludeFor("owners"));
    assertEquals(Include.DELETED, relationIncludes.getIncludeFor("followers"));
    assertEquals(Include.NON_DELETED, relationIncludes.getIncludeFor("reviewers"));
    assertEquals(Include.NON_DELETED, relationIncludes.getIncludeFor("unknown"));
    assertTrue(relationIncludes.hasFieldSpecificInclude("owners"));
    assertFalse(relationIncludes.hasFieldSpecificInclude("unknown"));
    assertEquals(
        Include.DELETED,
        EntityUtil.RelationIncludes.fromInclude(Include.DELETED).getDefaultInclude());

    IllegalArgumentException exception =
        assertThrows(
            IllegalArgumentException.class,
            () -> new EntityUtil.RelationIncludes(Include.ALL, "owners:not-valid"));
    assertTrue(exception.getMessage().contains("Invalid include value"));
  }

  @Test
  void testVersionAndFieldNameHelpers() {
    Rule rule = new Rule().withName("maskPII");
    CustomProperty property = new CustomProperty().withName("retention");

    assertEquals("table.version", EntityUtil.getVersionExtensionPrefix("table"));
    assertEquals("table.version.1.2", EntityUtil.getVersionExtension("table", 1.2));
    assertEquals(1.2, EntityUtil.getVersion("table.version.1.2"));
    assertEquals(
        "address.city",
        EntityUtil.getLocalColumnName("service.db.table", "service.db.table.address.city"));
    assertEquals("owners.tags", EntityUtil.getFieldName("owners", "tags"));
    assertEquals("rules.maskPII.effect", EntityUtil.getRuleField(rule, "effect"));
    assertEquals("customProperties.retention", EntityUtil.getCustomField(property, null));
    assertEquals("extension.\"config.timeout\"", EntityUtil.getExtensionField("config.timeout"));
    assertEquals(1.1, EntityUtil.previousVersion(1.2));
    assertEquals(1.3, EntityUtil.nextVersion(1.2));
    assertEquals(2.2, EntityUtil.nextMajorVersion(1.2));
  }

  @Test
  void testTagLabelChangeDescriptionAndOperationHelpers() {
    GlossaryTerm term =
        new GlossaryTerm()
            .withName("PII")
            .withDisplayName("Sensitive")
            .withDescription("Personal data")
            .withFullyQualifiedName("Glossary.PII");
    Tag tag =
        new Tag()
            .withName("Tier1")
            .withDisplayName("Tier 1")
            .withDescription("High priority")
            .withFullyQualifiedName("Tier.Tier1");
    ChangeDescription change =
        new ChangeDescription()
            .withFieldsAdded(new ArrayList<>())
            .withFieldsDeleted(new ArrayList<>())
            .withFieldsUpdated(new ArrayList<>());
    @SuppressWarnings("unchecked")
    ResourceContext<Table> createContext = mock(ResourceContext.class);
    @SuppressWarnings("unchecked")
    ResourceContext<Table> updateContext = mock(ResourceContext.class);

    List<TagLabel> termLabels = EntityUtil.toTagLabels(term);
    List<TagLabel> tagLabels = EntityUtil.toTagLabels(tag);
    assertEquals(TagLabel.TagSource.GLOSSARY, termLabels.get(0).getSource());
    assertEquals("Glossary.PII", termLabels.get(0).getTagFQN());
    assertEquals(TagLabel.TagSource.CLASSIFICATION, tagLabels.get(0).getSource());
    assertEquals("Tier.Tier1", tagLabels.get(0).getTagFQN());

    assertEquals("owners", EntityUtil.addField(null, "owners"));
    assertEquals("owners, tags", EntityUtil.addField("owners", "tags"));

    EntityUtil.fieldAdded(change, "owners", "alice");
    EntityUtil.fieldDeleted(change, "reviewers", "bob");
    EntityUtil.fieldUpdated(change, "description", "before", "after");
    EntityUtil.fieldAdded(null, "ignored", "value");

    assertEquals("owners", change.getFieldsAdded().get(0).getName());
    assertEquals("alice", change.getFieldsAdded().get(0).getNewValue());
    assertEquals("reviewers", change.getFieldsDeleted().get(0).getName());
    assertEquals("bob", change.getFieldsDeleted().get(0).getOldValue());
    assertEquals("description", change.getFieldsUpdated().get(0).getName());
    assertEquals("after", change.getFieldsUpdated().get(0).getNewValue());

    when(createContext.getEntity()).thenReturn(null);
    Mockito.<EntityInterface<?>>when(updateContext.getEntity()).thenReturn(new Table());
    assertEquals(MetadataOperation.CREATE, EntityUtil.createOrUpdateOperation(createContext));
    assertEquals(MetadataOperation.EDIT_ALL, EntityUtil.createOrUpdateOperation(updateContext));

    assertFalse(EntityUtil.isNullOrEmptyChangeDescription(change));
    assertTrue(
        EntityUtil.isNullOrEmptyChangeDescription(
            new ChangeDescription()
                .withFieldsAdded(new ArrayList<>())
                .withFieldsDeleted(new ArrayList<>())
                .withFieldsUpdated(new ArrayList<>())));
  }

  @Test
  void testReferenceAndCollectionHelpers() {
    UUID id1 = UUID.randomUUID();
    UUID id2 = UUID.randomUUID();
    EntityReference ref1 =
        new EntityReference().withId(id1).withType("table").withFullyQualifiedName("service.a");
    EntityReference ref2 =
        new EntityReference().withId(id2).withType("table").withFullyQualifiedName("service.b");
    EntityReference duplicateRef1 =
        new EntityReference().withId(id1).withType("table").withFullyQualifiedName("service.a");
    Table tableA = new Table().withId(id1).withName("a").withFullyQualifiedName("service.a");
    Table tableB = new Table().withId(id2).withName("b").withFullyQualifiedName("service.b");
    List<Table> tables = new ArrayList<>(List.of(tableB, tableA));

    assertEquals(id1, EntityUtil.getId(ref1));
    assertNull(EntityUtil.getId(null));
    assertEquals("service.a", EntityUtil.getFqn(ref1));
    assertEquals("service.a", EntityUtil.getFqn(tableA));
    assertNull(EntityUtil.getFqn((EntityReference) null));
    assertEquals("service.a", EntityUtil.getEntityReference(tableA).getFullyQualifiedName());
    assertEquals("table", EntityUtil.getEntityReference("table", "service.a").getType());
    assertEquals("<#E::table::service.a>", EntityUtil.buildEntityLink("table", "service.a"));

    EntityUtil.sortByFQN(tables);
    assertEquals(List.of("service.a", "service.b"), EntityUtil.toFQNs(tables));
    assertEquals(List.of(id1, id2), EntityUtil.strToIds(List.of(id1.toString(), id2.toString())));

    List<EntityReference> references = EntityUtil.toEntityReferences(List.of(id1, id2), "table");
    assertEquals(List.of(id1, id2), EntityUtil.refToIds(references));
    assertEquals(List.of("service.a", "service.b"), EntityUtil.getFqns(List.of(ref1, ref2)));

    EntityReference copied = new EntityReference();
    EntityUtil.copy(ref1, copied);
    assertEquals(ref1.getFullyQualifiedName(), copied.getFullyQualifiedName());

    List<EntityReference> merged =
        EntityUtil.mergedInheritedEntityRefs(List.of(ref1), List.of(duplicateRef1, ref2));
    assertEquals(2, merged.size());
    assertTrue(
        merged.stream()
            .filter(ref -> id2.equals(ref.getId()))
            .findFirst()
            .orElseThrow()
            .getInherited());
    assertEquals(
        "'" + id1 + "','" + id2 + "'",
        EntityUtil.getCommaSeparatedIdsFromRefs(List.of(ref1, ref2)));
  }

  @Test
  void testMatcherHelpers() {
    UUID refId = UUID.randomUUID();
    EntityReference ref1 = new EntityReference().withId(refId).withType("table");
    EntityReference ref2 = new EntityReference().withId(refId).withType("table");
    EntityReference differentRef =
        new EntityReference().withId(UUID.randomUUID()).withType("topic");
    Column column = new Column().withName("amount");
    Column sameColumn = new Column().withName("AMOUNT");
    Column differentColumn = new Column().withName("count");
    TableConstraint constraint =
        new TableConstraint().withColumns(List.of("id")).withReferredColumns(List.of("pk"));
    TableConstraint sameConstraint =
        new TableConstraint().withColumns(List.of("id")).withReferredColumns(List.of("pk"));
    GlossaryTerm term = new GlossaryTerm().withFullyQualifiedName("Glossary.PII");
    TermReference termReference =
        new TermReference().withName("PII").withEndpoint(URI.create("https://example.com"));
    EntityReference propertyType = new EntityReference().withId(UUID.randomUUID()).withType("type");
    CustomProperty customProperty =
        new CustomProperty().withName("retention").withPropertyType(propertyType);
    Field schemaField = new Field().withName("user.id");
    SearchIndexField searchField = new SearchIndexField().withName("keyword.raw");
    List<EntityReference> refsWithNull = new ArrayList<>();
    refsWithNull.add(ref1);
    refsWithNull.add(null);

    assertTrue(EntityUtil.entityReferenceMatch.test(ref1, ref2));
    assertFalse(EntityUtil.entityReferenceMatch.test(ref1, differentRef));
    assertTrue(EntityUtil.entityReferenceListMatch.test(null, null));
    assertTrue(EntityUtil.entityReferenceListMatch.test(List.of(ref1), List.of(ref2)));
    assertFalse(
        EntityUtil.entityReferenceListMatch.test(List.of(ref1), List.of(ref2, differentRef)));
    assertFalse(EntityUtil.entityReferenceListMatch.test(refsWithNull, List.of(ref2, ref1)));
    assertTrue(
        EntityUtil.taskMatch.test(new Task().withName("approve"), new Task().withName("approve")));
    assertTrue(EntityUtil.columnMatch.test(column, sameColumn));
    assertFalse(EntityUtil.columnMatch.test(column, differentColumn));
    assertTrue(EntityUtil.columnNameMatch.test(column, sameColumn));
    assertTrue(EntityUtil.tableConstraintMatch.test(constraint, sameConstraint));
    assertFalse(
        EntityUtil.tableConstraintMatch.test(
            constraint, new TableConstraint().withColumns(List.of("other"))));
    assertTrue(
        EntityUtil.glossaryTermMatch.test(
            term, new GlossaryTerm().withFullyQualifiedName("Glossary.PII")));
    assertTrue(
        EntityUtil.termReferenceMatch.test(
            termReference,
            new TermReference().withName("PII").withEndpoint(URI.create("https://example.com"))));
    assertTrue(
        EntityUtil.customFieldMatch.test(
            customProperty,
            new CustomProperty().withName("retention").withPropertyType(propertyType)));
    assertTrue(
        EntityUtil.ruleMatch.test(new Rule().withName("maskPII"), new Rule().withName("maskPII")));
    assertTrue(EntityUtil.schemaFieldMatch.test(schemaField, new Field().withName("USER.ID")));
    assertTrue(
        EntityUtil.searchIndexFieldMatch.test(
            searchField, new SearchIndexField().withName("KEYWORD.RAW")));
  }

  @Test
  void testEntityReferencePopulationAndValidationHelpers() {
    UUID tableId = UUID.randomUUID();
    UUID teamId = UUID.randomUUID();
    EntityReference unresolvedById = new EntityReference().withId(tableId).withType("table");
    EntityReference validationRef = new EntityReference().withId(tableId).withType("table");
    EntityReference unresolvedByName =
        new EntityReference().withType("team").withFullyQualifiedName("analytics");
    EntityReference resolvedTable =
        new EntityReference()
            .withId(tableId)
            .withType("table")
            .withName("orders")
            .withFullyQualifiedName("service.orders");
    EntityReference resolvedTeam =
        new EntityReference()
            .withId(teamId)
            .withType("team")
            .withName("analytics")
            .withFullyQualifiedName("analytics");
    MessageParser.EntityLink entityLink =
        MessageParser.EntityLink.parse("<#E::table::service.orders>");

    try (MockedStatic<Entity> entity = org.mockito.Mockito.mockStatic(Entity.class)) {
      entity
          .when(() -> Entity.getEntityReferencesByIds("table", List.of(tableId), Include.ALL))
          .thenReturn(List.of(resolvedTable));
      entity
          .when(() -> Entity.getEntityReferenceByName("team", "analytics", Include.ALL))
          .thenReturn(resolvedTeam);
      entity
          .when(() -> Entity.getEntityReference(unresolvedById, Include.ALL))
          .thenReturn(resolvedTable);
      entity
          .when(() -> Entity.getEntityReference(validationRef, Include.ALL))
          .thenReturn(resolvedTable);
      entity
          .when(() -> Entity.getEntityReferenceById("table", tableId, Include.ALL))
          .thenReturn(resolvedTable);
      entity
          .when(() -> Entity.getEntityReferenceByName("table", "service.orders", Include.ALL))
          .thenReturn(resolvedTable);

      List<EntityReference> populated =
          EntityUtil.populateEntityReferences(List.of(unresolvedByName, unresolvedById));
      assertEquals(
          List.of("analytics", "orders"),
          populated.stream().map(EntityReference::getName).toList());

      List<EntityReference> validated =
          EntityUtil.validateAndPopulateEntityReferences(new ArrayList<>(List.of(validationRef)));
      assertEquals("orders", validated.get(0).getName());
      assertEquals(
          "orders",
          EntityUtil.populateEntityReferencesById(List.of(tableId), "table").get(0).getName());
      assertEquals("orders", EntityUtil.validateEntityLink(entityLink).getName());
      assertEquals(
          "orders",
          EntityUtil.validateToEntityReferences(List.of(tableId), "table").get(0).getName());
    }
  }

  @Test
  void testEntityReferenceFallbackUsageAndFilteringHelpers() {
    UUID validId = UUID.randomUUID();
    UUID missingId = UUID.randomUUID();
    EntityReference validRef = new EntityReference().withId(validId).withType("table");
    EntityReference missingRef = new EntityReference().withId(missingId).withType("table");
    EntityReference resolvedValidRef =
        new EntityReference()
            .withId(validId)
            .withType("table")
            .withName("orders")
            .withFullyQualifiedName("service.orders");
    CollectionDAO.EntityRelationshipRecord validRecord =
        CollectionDAO.EntityRelationshipRecord.builder().id(validId).type("table").build();
    CollectionDAO.EntityRelationshipRecord missingRecord =
        CollectionDAO.EntityRelationshipRecord.builder().id(missingId).type("table").build();
    UsageDAO usageDAO = mock(UsageDAO.class);
    @SuppressWarnings("unchecked")
    EntityRepository<Table> repository = mock(EntityRepository.class);
    UsageDetails storedUsage =
        new UsageDetails()
            .withDate("2026-03-09")
            .withDailyStats(new UsageStats().withCount(5).withPercentileRank(0.5))
            .withWeeklyStats(new UsageStats().withCount(8).withPercentileRank(0.6))
            .withMonthlyStats(new UsageStats().withCount(13).withPercentileRank(0.7));

    when(usageDAO.getLatestUsage(validId.toString())).thenReturn(storedUsage);
    when(usageDAO.getLatestUsage(missingId.toString())).thenReturn(null);
    when(usageDAO.getLatestUsageBatch(List.of(validId.toString(), missingId.toString())))
        .thenReturn(List.of(new UsageDetailsWithId(validId.toString(), storedUsage)));
    when(repository.getAllowedFields()).thenReturn(Set.of("description", "displayName"));

    try (MockedStatic<Entity> entity = org.mockito.Mockito.mockStatic(Entity.class)) {
      entity
          .when(
              () ->
                  Entity.getEntityReferencesByIds(
                      "table", List.of(validId, missingId), Include.ALL))
          .thenThrow(new RuntimeException("batch failed"));
      entity
          .when(
              () ->
                  Entity.getEntityReferencesByIds(
                      "table", List.of(missingId, validId), Include.ALL))
          .thenThrow(new RuntimeException("batch failed"));
      entity
          .when(() -> Entity.getEntityReference(validRef, Include.ALL))
          .thenReturn(resolvedValidRef);
      entity
          .when(() -> Entity.getEntityReference(missingRef, Include.ALL))
          .thenThrow(EntityNotFoundException.byMessage("missing"));
      entity
          .when(() -> Entity.getEntityReferenceById("table", validId, Include.ALL))
          .thenReturn(resolvedValidRef);
      entity
          .when(() -> Entity.getEntityReferenceById("table", missingId, Include.ALL))
          .thenThrow(EntityNotFoundException.byMessage("missing"));
      entity.when(() -> Entity.getEntityRepository("table")).thenReturn(repository);

      List<EntityReference> populated =
          EntityUtil.populateEntityReferences(List.of(missingRef, validRef));
      assertEquals(List.of("orders"), populated.stream().map(EntityReference::getName).toList());

      List<EntityReference> relationshipRefs =
          EntityUtil.getEntityReferences(List.of(validRecord, missingRecord));
      assertEquals(
          List.of("orders"), relationshipRefs.stream().map(EntityReference::getName).toList());

      UsageDetails latestUsage = EntityUtil.getLatestUsage(usageDAO, validId);
      assertSame(storedUsage, latestUsage);
      assertEquals(0, EntityUtil.getLatestUsage(usageDAO, missingId).getDailyStats().getCount());
      assertTrue(EntityUtil.getLatestUsageForEntities(usageDAO, List.of()).isEmpty());

      Map<UUID, UsageDetails> usageMap =
          EntityUtil.getLatestUsageForEntities(usageDAO, List.of(validId, missingId));
      assertSame(storedUsage, usageMap.get(validId));
      assertEquals(0, usageMap.get(missingId).getDailyStats().getCount());

      List<TagLabel> tags =
          new ArrayList<>(
              List.of(
                  new TagLabel()
                      .withTagFQN("Tier.Tier1")
                      .withSource(TagLabel.TagSource.CLASSIFICATION)));
      EntityUtil.mergeTags(
          tags,
          List.of(
              new TagLabel().withTagFQN("Tier.Tier1").withSource(TagLabel.TagSource.CLASSIFICATION),
              new TagLabel().withTagFQN("PII.Sensitive").withSource(TagLabel.TagSource.GLOSSARY)));
      assertEquals(2, tags.size());

      assertEquals(
          "description,owners,domains",
          EntityUtil.getFilteredFields("table", "description,owners,domains,missing"));
    }
  }

  @Test
  void testValidationReferenceLookupAndResourceHelpers() {
    UUID id = UUID.randomUUID();
    EntityReference resolved =
        new EntityReference().withId(id).withType("table").withName("orders");
    List<EntityReference> refs = List.of(new EntityReference().withId(id).withType("table"));

    EntityReference validated =
        EntityUtil.validate(
            id, "{\"id\":\"" + id + "\",\"type\":\"table\"}", EntityReference.class);
    assertEquals(id, validated.getId());
    assertThrows(
        EntityNotFoundException.class, () -> EntityUtil.validate(id, null, EntityReference.class));
    assertTrue(
        assertDoesNotThrow(() -> EntityUtil.getJsonDataResources(".*logback\\.xml")).stream()
            .anyMatch(resource -> resource.endsWith("logback.xml")));
    assertEquals(List.of(), EntityUtil.toFQNs(null));
    assertNull(EntityUtil.toEntityReferences(null, "table"));
    assertNull(EntityUtil.refToIds(null));
    assertNull(EntityUtil.getFqns(null));
    assertNull(EntityUtil.getEntityReference(null));
    assertNull(EntityUtil.getEntityReference("table", null));
    assertNull(EntityUtil.getEntityReferenceByName("table", null));
    assertNull(EntityUtil.getEntityReferences("table", null));
    assertNull(EntityUtil.getEntityReferencesById("table", null));
    assertNull(EntityUtil.validateToEntityReferences(null, "table"));
    assertNull(EntityUtil.getFqn((Table) null));
    assertFalse(EntityUtil.isDescriptionRequired(NoDescriptionEntity.class));
    assertTrue(EntityUtil.isNullOrEmptyChangeDescription(null));

    try (MockedStatic<Entity> entity = org.mockito.Mockito.mockStatic(Entity.class)) {
      entity
          .when(() -> Entity.getEntityReferenceByName("table", "service.orders", Include.ALL))
          .thenReturn(resolved);
      entity
          .when(
              () -> Entity.getEntityReferenceByName("table", "service.orders", Include.NON_DELETED))
          .thenReturn(resolved);
      entity
          .when(() -> Entity.getEntityReferenceById("table", id, Include.NON_DELETED))
          .thenReturn(resolved);
      entity
          .when(() -> Entity.getEntityReference(refs.get(0), Include.NON_DELETED))
          .thenReturn(resolved);

      assertEquals(
          "orders", EntityUtil.getEntityReferenceByName("table", "service.orders").getName());
      assertEquals(
          "orders",
          EntityUtil.getEntityReferences("table", List.of("service.orders")).get(0).getName());
      assertEquals(
          "orders", EntityUtil.getEntityReferencesById("table", List.of(id)).get(0).getName());
      assertEquals(
          "orders", EntityUtil.getEntityReferences(refs, Include.NON_DELETED).get(0).getName());
      assertEquals(List.of(), EntityUtil.getEntityReferences(List.of(), Include.ALL));
    }
  }

  @Test
  void testEntityReferencePopulationKeepsFirstDuplicateBatchMatch() {
    UUID id = UUID.randomUUID();
    EntityReference unresolved = new EntityReference().withId(id).withType("table");
    EntityReference firstResolved =
        new EntityReference().withId(id).withType("table").withName("orders");
    EntityReference duplicateResolved =
        new EntityReference().withId(id).withType("table").withName("orders-duplicate");

    try (MockedStatic<Entity> entity = org.mockito.Mockito.mockStatic(Entity.class)) {
      entity
          .when(() -> Entity.getEntityReferencesByIds("table", List.of(id), Include.ALL))
          .thenReturn(List.of(firstResolved, duplicateResolved));

      List<EntityReference> populated = EntityUtil.populateEntityReferences(List.of(unresolved));
      assertEquals("orders", populated.get(0).getName());
    }
  }

  @Test
  void testColumnFlattenHashAndTaskHelpers() {
    Column nestedColumn =
        new Column().withName("city").withFullyQualifiedName("service.db.table.address.city");
    Column parentColumn =
        new Column()
            .withName("address")
            .withFullyQualifiedName("service.db.table.address")
            .withChildren(List.of(nestedColumn));
    Column leafColumn =
        new Column().withName("amount").withFullyQualifiedName("service.db.table.amount");
    Table table =
        new Table()
            .withColumns(List.of(parentColumn, leafColumn))
            .withFullyQualifiedName("service.db.table");

    assertEquals(leafColumn, EntityUtil.getColumn(table, "amount"));
    assertNull(EntityUtil.getColumn(table, "missing"));
    assertEquals(leafColumn, EntityUtil.findColumn(table.getColumns(), "amount"));
    assertThrows(
        IllegalArgumentException.class, () -> EntityUtil.findColumn(table.getColumns(), "missing"));
    assertEquals(
        nestedColumn,
        EntityUtil.findColumnWithChildren(table.getColumns(), "service.db.table.address.city"));
    assertThrows(
        IllegalArgumentException.class,
        () -> EntityUtil.findColumnWithChildren(table.getColumns(), "service.db.table.unknown"));
    assertEquals(
        List.of(parentColumn, nestedColumn, leafColumn),
        EntityUtil.getFlattenedEntityField(table.getColumns()));

    assertDoesNotThrow(() -> EntityUtil.validateProfileSample("ROWS", 1000.0));
    assertDoesNotThrow(() -> EntityUtil.validateProfileSample("PERCENTAGE", 50.0));
    assertThrows(
        IllegalArgumentException.class,
        () -> EntityUtil.validateProfileSample("PERCENTAGE", 150.0));
    assertEquals("900150983cd24fb0d6963f7d28e17f72", EntityUtil.hash("abc"));
    assertNull(EntityUtil.hash(null));
    assertEquals("service.db.table", EntityUtil.getEntityField(table, "fullyQualifiedName"));
    assertNull(EntityUtil.getEntityField(table, "missingField"));
    assertNull(EntityUtil.getEntityField(null, "fullyQualifiedName"));
    assertNull(EntityUtil.getEntityField(table, ""));
    assertNull(EntityUtil.getEntityField(new ThrowingFieldTable(), "brokenField"));
  }

  @Test
  void testFieldBuilderAndDomainQueryHelpers() {
    Rule rule = new Rule().withName("maskPII");
    CustomProperty property = new CustomProperty().withName("retention");
    EntityReference domainRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("domain")
            .withFullyQualifiedName("Finance");
    EntityReference domainRole =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("role")
            .withName(DOMAIN_ONLY_ACCESS_ROLE);
    SecurityContext securityContext = mock(SecurityContext.class);

    assertEquals("rules.maskPII", EntityUtil.getRuleField(rule, null));
    assertEquals("customProperties.retention.value", EntityUtil.getCustomField(property, "value"));

    try (MockedStatic<DefaultAuthorizer> authorizer =
            org.mockito.Mockito.mockStatic(DefaultAuthorizer.class);
        MockedStatic<Entity> entity =
            org.mockito.Mockito.mockStatic(Entity.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
      stubSubDomainIds(entity, List.of());
      ListFilter unrestrictedFilter = new ListFilter();
      ListFilter domainFilter = new ListFilter();
      ListFilter noDomainFilter = new ListFilter();

      authorizer
          .when(() -> DefaultAuthorizer.getSubjectContext(securityContext))
          .thenReturn(
              new SubjectContext(
                  new org.openmetadata.schema.entity.teams.User()
                      .withName("admin")
                      .withIsAdmin(true),
                  null))
          .thenReturn(
              new SubjectContext(
                  new org.openmetadata.schema.entity.teams.User()
                      .withName("analyst")
                      .withRoles(List.of(domainRole))
                      .withDomains(List.of(domainRef)),
                  null))
          .thenReturn(
              new SubjectContext(
                  new org.openmetadata.schema.entity.teams.User()
                      .withName("analyst-no-domain")
                      .withRoles(List.of(domainRole)),
                  null));

      EntityUtil.addDomainQueryParam(securityContext, unrestrictedFilter, "table");
      EntityUtil.addDomainQueryParam(securityContext, domainFilter, "table");
      EntityUtil.addDomainQueryParam(securityContext, noDomainFilter, "table");

      assertTrue(unrestrictedFilter.getQueryParams().isEmpty());
      assertEquals(domainRef.getId().toString(), domainFilter.getQueryParam("domainId"));
      assertEquals("true", domainFilter.getQueryParam("domainAccessControl"));
      assertEquals("null", noDomainFilter.getQueryParam("domainId"));
      assertEquals("table", noDomainFilter.getQueryParam("entityType"));
    }
  }

  @AfterEach
  void clearActiveDomain() {
    ActiveDomainContext.clear();
  }

  @Test
  void addDomainQueryParam_appliesNavbarDomainAsViewFilter() {
    String subDomainId = UUID.randomUUID().toString();
    EntityReference selected =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("domain")
            .withFullyQualifiedName("Sales");
    EntityReference domainRole =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("role")
            .withName(DOMAIN_ONLY_ACCESS_ROLE);
    SecurityContext securityContext = mock(SecurityContext.class);
    // Raw type: the repository lookup is only consulted for supportsDomains.
    EntityRepository domainAwareRepository = mock(EntityRepository.class);
    when(domainAwareRepository.isSupportsDomains()).thenReturn(true);

    org.openmetadata.schema.entity.teams.User plain =
        new org.openmetadata.schema.entity.teams.User()
            .withName("viewer")
            .withDefaultDomain(selected);
    org.openmetadata.schema.entity.teams.User admin =
        new org.openmetadata.schema.entity.teams.User()
            .withName("admin")
            .withIsAdmin(true)
            .withDefaultDomain(selected);
    org.openmetadata.schema.entity.teams.User bot =
        new org.openmetadata.schema.entity.teams.User()
            .withName("ingestion-bot")
            .withIsBot(true)
            .withDefaultDomain(selected);
    org.openmetadata.schema.entity.teams.User restricted =
        new org.openmetadata.schema.entity.teams.User()
            .withName("analyst")
            .withRoles(List.of(domainRole))
            .withDomains(List.of(selected))
            .withDefaultDomain(selected);

    try (MockedStatic<DefaultAuthorizer> authorizer =
            org.mockito.Mockito.mockStatic(DefaultAuthorizer.class);
        MockedStatic<Entity> entity =
            org.mockito.Mockito.mockStatic(Entity.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
      // Other test classes leave a SearchRepository set statically; pin the no-search fallback.
      entity.when(Entity::getSearchRepository).thenReturn(null);
      stubSubDomainIds(entity, List.of(selected.getId().toString(), subDomainId));
      // Unit tests register no repositories; stand in for the intrinsic supportsDomains lookup.
      entity.when(() -> Entity.hasEntityRepository("table")).thenReturn(true);
      entity.when(() -> Entity.getEntityRepository("table")).thenReturn(domainAwareRepository);
      entity.when(() -> Entity.hasEntityRepository("user")).thenReturn(true);
      entity.when(() -> Entity.getEntityRepository("user")).thenReturn(domainAwareRepository);
      // The hook re-resolves the persisted ref (a deleted domain must fall back to no selection).
      entity
          .when(() -> Entity.getEntityReferenceById("domain", selected.getId(), NON_DELETED))
          .thenReturn(selected);

      ListFilter viewFilter = new ListFilter(); // plain user with a selected domain -> narrowed
      ListFilter adminFilter = new ListFilter(); // view preference applies to admins too
      ListFilter excludedFilter = new ListFilter(); // excluded type stays untouched
      ListFilter explicitFilter = new ListFilter(); // explicit ?domain= keeps control
      explicitFilter.addQueryParam("domainId", "'explicit'");
      ListFilter botFilter = new ListFilter(); // bots are never scoped
      ListFilter restrictedFilter =
          new ListFilter(); // domain-only role -> narrowed within RBAC scope

      authorizer
          .when(() -> DefaultAuthorizer.getSubjectContext(securityContext))
          .thenReturn(new SubjectContext(plain, null))
          .thenReturn(new SubjectContext(admin, null))
          .thenReturn(new SubjectContext(plain, null))
          .thenReturn(new SubjectContext(plain, null))
          .thenReturn(new SubjectContext(bot, null))
          .thenReturn(new SubjectContext(restricted, null));

      // The auth filter resolved the persisted pick onto the request context.
      ActiveDomainContext.setActiveDomain(selected);
      EntityUtil.addDomainQueryParam(securityContext, viewFilter, "table");
      EntityUtil.addDomainQueryParam(securityContext, adminFilter, "table");
      EntityUtil.addDomainQueryParam(securityContext, excludedFilter, "user");
      EntityUtil.addDomainQueryParam(securityContext, explicitFilter, "table");
      EntityUtil.addDomainQueryParam(securityContext, botFilter, "table");
      EntityUtil.addDomainQueryParam(securityContext, restrictedFilter, "table");

      String id = selected.getId().toString();
      // the selected domain and its sub-domains
      assertEquals(id + "," + subDomainId, viewFilter.getQueryParam("domainId"));
      assertNull(viewFilter.getQueryParam("domainAccessControl")); // a filter, never enforcement
      assertEquals(id + "," + subDomainId, adminFilter.getQueryParam("domainId"));
      assertTrue(excludedFilter.getQueryParams().isEmpty());
      assertEquals("'explicit'", explicitFilter.getQueryParam("domainId"));
      assertTrue(botFilter.getQueryParams().isEmpty());
      // the role's scope covers the domain's sub-domains too
      assertEquals(id + "," + subDomainId, restrictedFilter.getQueryParam("domainId"));
      assertEquals("true", restrictedFilter.getQueryParam("domainAccessControl"));
    }
  }

  @Test
  void addDomainQueryParam_restrictedUserNarrowsToSelectedAllowedDomain() {
    EntityReference finance =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("domain")
            .withFullyQualifiedName("Finance");
    EntityReference sales =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("domain")
            .withFullyQualifiedName("Sales");
    EntityReference other =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("domain")
            .withFullyQualifiedName("Other");
    EntityReference salesEmea =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("domain")
            .withFullyQualifiedName("Sales.EMEA");
    EntityReference domainRole =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("role")
            .withName(DOMAIN_ONLY_ACCESS_ROLE);
    SecurityContext securityContext = mock(SecurityContext.class);

    org.openmetadata.schema.entity.teams.User withinScope =
        new org.openmetadata.schema.entity.teams.User()
            .withName("analyst")
            .withRoles(List.of(domainRole))
            .withDomains(List.of(finance, sales))
            .withDefaultDomain(sales);
    // Only reachable by setting defaultDomain through the API: the navbar never lists it.
    org.openmetadata.schema.entity.teams.User outsideScope =
        new org.openmetadata.schema.entity.teams.User()
            .withName("analyst-tampered")
            .withRoles(List.of(domainRole))
            .withDomains(List.of(finance))
            .withDefaultDomain(other);
    org.openmetadata.schema.entity.teams.User noSelection =
        new org.openmetadata.schema.entity.teams.User()
            .withName("analyst-none")
            .withRoles(List.of(domainRole))
            .withDomains(List.of(finance, sales));
    org.openmetadata.schema.entity.teams.User subDomainPick =
        new org.openmetadata.schema.entity.teams.User()
            .withName("analyst-subdomain")
            .withRoles(List.of(domainRole))
            .withDomains(List.of(finance, sales))
            .withDefaultDomain(salesEmea);

    try (MockedStatic<DefaultAuthorizer> authorizer =
            org.mockito.Mockito.mockStatic(DefaultAuthorizer.class);
        MockedStatic<Entity> entity =
            org.mockito.Mockito.mockStatic(Entity.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
      stubSubDomainIds(entity, List.of());
      for (EntityReference domain : List.of(finance, sales, other, salesEmea)) {
        entity
            .when(() -> Entity.getEntityReferenceById("domain", domain.getId(), NON_DELETED))
            .thenReturn(domain);
      }
      ListFilter narrowed = new ListFilter();
      ListFilter guarded = new ListFilter();
      ListFilter full = new ListFilter();
      ListFilter subNarrowed = new ListFilter();
      authorizer
          .when(() -> DefaultAuthorizer.getSubjectContext(securityContext))
          .thenReturn(new SubjectContext(withinScope, null))
          .thenReturn(new SubjectContext(outsideScope, null))
          .thenReturn(new SubjectContext(noSelection, null))
          .thenReturn(new SubjectContext(subDomainPick, null));

      ActiveDomainContext.setActiveDomain(sales);
      EntityUtil.addDomainQueryParam(securityContext, narrowed, "table");
      ActiveDomainContext.setActiveDomain(other);
      EntityUtil.addDomainQueryParam(securityContext, guarded, "table");
      ActiveDomainContext.clear();
      EntityUtil.addDomainQueryParam(securityContext, full, "table");
      ActiveDomainContext.setActiveDomain(salesEmea);
      EntityUtil.addDomainQueryParam(securityContext, subNarrowed, "table");

      // The pick narrows the list within the role's scope.
      assertEquals(sales.getId().toString(), narrowed.getQueryParam("domainId"));
      assertEquals("true", narrowed.getQueryParam("domainAccessControl"));
      // A pick outside the role's scope never widens it.
      assertEquals(finance.getId().toString(), guarded.getQueryParam("domainId"));
      assertEquals("true", guarded.getQueryParam("domainAccessControl"));
      // No pick keeps the full scope.
      String fullScope = full.getQueryParam("domainId");
      assertTrue(fullScope.contains(finance.getId().toString()));
      assertTrue(fullScope.contains(sales.getId().toString()));
      assertEquals("true", full.getQueryParam("domainAccessControl"));
      // A sub-domain of an allowed domain is within scope too.
      assertEquals(salesEmea.getId().toString(), subNarrowed.getQueryParam("domainId"));
      assertEquals("true", subNarrowed.getQueryParam("domainAccessControl"));
    }
  }

  @Test
  void addDomainQueryParam_restrictedUserKeepsTheFullScopeForTypesThePickNeverNarrows() {
    // A task list about an asset shows every task on it; for a domain-only user the role still
    // limits it to their domains, but the pick must not (e.g. count and list would disagree).
    EntityReference finance =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("domain")
            .withFullyQualifiedName("Finance");
    EntityReference sales =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("domain")
            .withFullyQualifiedName("Sales");
    EntityReference domainRole =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("role")
            .withName(DOMAIN_ONLY_ACCESS_ROLE);
    SecurityContext securityContext = mock(SecurityContext.class);
    org.openmetadata.schema.entity.teams.User analyst =
        new org.openmetadata.schema.entity.teams.User()
            .withName("analyst")
            .withRoles(List.of(domainRole))
            .withDomains(List.of(finance, sales))
            .withDefaultDomain(sales);

    try (MockedStatic<DefaultAuthorizer> authorizer =
            org.mockito.Mockito.mockStatic(DefaultAuthorizer.class);
        MockedStatic<Entity> entity =
            org.mockito.Mockito.mockStatic(Entity.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
      stubSubDomainIds(entity, List.of());
      for (EntityReference domain : List.of(finance, sales)) {
        entity
            .when(() -> Entity.getEntityReferenceById("domain", domain.getId(), NON_DELETED))
            .thenReturn(domain);
      }
      authorizer
          .when(() -> DefaultAuthorizer.getSubjectContext(securityContext))
          .thenReturn(new SubjectContext(analyst, null));
      ListFilter tables = new ListFilter();
      ListFilter tasks = new ListFilter();

      ActiveDomainContext.setActiveDomain(sales);
      EntityUtil.addDomainQueryParam(securityContext, tables, "table");
      EntityUtil.addDomainQueryParam(securityContext, tasks, Entity.TASK);
      ActiveDomainContext.clear();

      assertEquals(sales.getId().toString(), tables.getQueryParam("domainId"));
      String taskScope = tasks.getQueryParam("domainId");
      assertTrue(taskScope.contains(finance.getId().toString()), taskScope);
      assertTrue(taskScope.contains(sales.getId().toString()), taskScope);
      assertEquals("true", tasks.getQueryParam("domainAccessControl"));
    }
  }

  @Test
  void addNavbarDomainFilter_skipsTheDomainOnlyAccessCondition() {
    // Glossary terms never enforced domain access on their list; adding the navbar filter must not
    // bring the domain-only role's exact-id condition with it.
    EntityReference sales =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("domain")
            .withFullyQualifiedName("Sales");
    EntityReference domainRole =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("role")
            .withName(DOMAIN_ONLY_ACCESS_ROLE);
    org.openmetadata.schema.entity.teams.User restricted =
        new org.openmetadata.schema.entity.teams.User()
            .withName("analyst")
            .withRoles(List.of(domainRole))
            .withDomains(List.of(sales));
    CatalogSecurityContext context =
        new CatalogSecurityContext(
            () -> "analyst", "https", "digest", null, false, null, null, sales);
    EntityRepository domainAwareRepository = mock(EntityRepository.class);
    when(domainAwareRepository.isSupportsDomains()).thenReturn(true);

    try (MockedStatic<DefaultAuthorizer> authorizer =
            org.mockito.Mockito.mockStatic(DefaultAuthorizer.class);
        MockedStatic<Entity> entity =
            org.mockito.Mockito.mockStatic(Entity.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
      entity.when(() -> Entity.hasEntityRepository("glossaryTerm")).thenReturn(true);
      entity
          .when(() -> Entity.getEntityRepository("glossaryTerm"))
          .thenReturn(domainAwareRepository);
      entity.when(Entity::getSearchRepository).thenReturn(null);
      stubSubDomainIds(entity, List.of());
      entity
          .when(() -> Entity.getEntityReferenceById("domain", sales.getId(), NON_DELETED))
          .thenReturn(sales);
      authorizer
          .when(() -> DefaultAuthorizer.getSubjectContext(context))
          .thenReturn(new SubjectContext(restricted, null));

      ListFilter filter = new ListFilter();
      EntityUtil.addNavbarDomainFilter(context, filter, "glossaryTerm", () -> null);

      assertEquals(sales.getId().toString(), filter.getQueryParam("domainId"));
      assertNull(filter.getQueryParam("domainAccessControl"));
    }
  }

  @Test
  void addNavbarDomainFilter_unresolvableParentListsChildrenInFull() {
    // A parent that no longer resolves (ResourceContext returns no entity) can't vouch for its
    // children's inherited domain, so the list is left unfiltered rather than strictly narrowed.
    EntityReference sales =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("domain")
            .withFullyQualifiedName("Sales");
    CatalogSecurityContext context =
        new CatalogSecurityContext(
            () -> "viewer", "https", "digest", null, false, null, null, sales);
    ResourceContextInterface missingParent = mock(ResourceContextInterface.class);
    when(missingParent.getEntity()).thenReturn(null);
    EntityRepository domainAwareRepository = mock(EntityRepository.class);
    when(domainAwareRepository.isSupportsDomains()).thenReturn(true);

    try (MockedStatic<DefaultAuthorizer> authorizer =
            org.mockito.Mockito.mockStatic(DefaultAuthorizer.class);
        MockedStatic<Entity> entity =
            org.mockito.Mockito.mockStatic(Entity.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
      entity.when(() -> Entity.hasEntityRepository("table")).thenReturn(true);
      entity.when(() -> Entity.getEntityRepository("table")).thenReturn(domainAwareRepository);
      entity.when(Entity::getSearchRepository).thenReturn(null);
      entity
          .when(() -> Entity.getEntityReferenceById("domain", sales.getId(), NON_DELETED))
          .thenReturn(sales);
      authorizer
          .when(() -> DefaultAuthorizer.getSubjectContext(context))
          .thenReturn(
              new SubjectContext(
                  new org.openmetadata.schema.entity.teams.User().withName("viewer"), null));

      ListFilter filter = new ListFilter();
      EntityUtil.addNavbarDomainFilter(context, filter, "table", () -> missingParent);

      assertNull(filter.getQueryParam("domainId"));
    }
  }

  @Test
  void addDomainQueryParam_securityContextSelectionWinsOverThreadLocal() {
    // A context built for another user on the same request carries that user's (empty) selection;
    // the caller's thread-local must not leak into it.
    EntityReference leftover =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("domain")
            .withFullyQualifiedName("Sales");
    CatalogSecurityContext otherUser =
        new CatalogSecurityContext(() -> "other", "https", "digest", null, false, null, null, null);
    org.openmetadata.schema.entity.teams.User user =
        new org.openmetadata.schema.entity.teams.User().withName("other");

    EntityRepository domainAwareRepository = mock(EntityRepository.class);
    when(domainAwareRepository.isSupportsDomains()).thenReturn(true);

    try (MockedStatic<DefaultAuthorizer> authorizer =
            org.mockito.Mockito.mockStatic(DefaultAuthorizer.class);
        MockedStatic<Entity> entity =
            org.mockito.Mockito.mockStatic(Entity.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
      entity.when(() -> Entity.hasEntityRepository("table")).thenReturn(true);
      entity.when(() -> Entity.getEntityRepository("table")).thenReturn(domainAwareRepository);
      entity.when(Entity::getSearchRepository).thenReturn(null);
      entity
          .when(() -> Entity.getEntityReferenceById("domain", leftover.getId(), NON_DELETED))
          .thenReturn(leftover);
      authorizer
          .when(() -> DefaultAuthorizer.getSubjectContext(otherUser))
          .thenReturn(new SubjectContext(user, null));
      ActiveDomainContext.setActiveDomain(leftover);
      ListFilter filter = new ListFilter();
      EntityUtil.addDomainQueryParam(otherUser, filter, "table");

      assertNull(filter.getQueryParam("domainId"));
    }
  }

  @Test
  void addDomainQueryParam_staleSelectionFallsBackToUnfiltered() {
    // The persisted pick may outlive its domain (deleted after selection). Scoping to a domain
    // that no longer exists would return nothing, so a stale ref must mean "no selection".
    EntityReference gone =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("domain")
            .withFullyQualifiedName("Gone");
    SecurityContext securityContext = mock(SecurityContext.class);
    EntityRepository domainAwareRepository = mock(EntityRepository.class);
    when(domainAwareRepository.isSupportsDomains()).thenReturn(true);
    org.openmetadata.schema.entity.teams.User user =
        new org.openmetadata.schema.entity.teams.User().withName("viewer").withDefaultDomain(gone);

    try (MockedStatic<DefaultAuthorizer> authorizer =
            org.mockito.Mockito.mockStatic(DefaultAuthorizer.class);
        MockedStatic<Entity> entity =
            org.mockito.Mockito.mockStatic(Entity.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
      // Other test classes leave a SearchRepository set statically; pin the no-search fallback.
      entity.when(Entity::getSearchRepository).thenReturn(null);
      entity.when(() -> Entity.hasEntityRepository("table")).thenReturn(true);
      entity.when(() -> Entity.getEntityRepository("table")).thenReturn(domainAwareRepository);
      entity
          .when(() -> Entity.getEntityReferenceById("domain", gone.getId(), NON_DELETED))
          .thenThrow(new EntityNotFoundException("domain not found"));
      authorizer
          .when(() -> DefaultAuthorizer.getSubjectContext(securityContext))
          .thenReturn(new SubjectContext(user, null));

      ListFilter filter = new ListFilter();
      ActiveDomainContext.setActiveDomain(gone);
      EntityUtil.addDomainQueryParam(securityContext, filter, "table");

      assertTrue(filter.getQueryParams().isEmpty(), "a stale selection must not scope the list");
    }
  }

  @Test
  void addDomainQueryParam_readsTheSelectionCarriedByTheRequest() {
    // The auth filter resolves the persisted pick once per request; the list hook consumes only
    // that, so a subject with a defaultDomain but no request-carried selection stays unfiltered.
    EntityReference selected =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("domain")
            .withFullyQualifiedName("Sales");
    SecurityContext securityContext = mock(SecurityContext.class);
    EntityRepository domainAwareRepository = mock(EntityRepository.class);
    when(domainAwareRepository.isSupportsDomains()).thenReturn(true);
    org.openmetadata.schema.entity.teams.User user =
        new org.openmetadata.schema.entity.teams.User()
            .withName("viewer")
            .withDefaultDomain(selected);

    try (MockedStatic<DefaultAuthorizer> authorizer =
            org.mockito.Mockito.mockStatic(DefaultAuthorizer.class);
        MockedStatic<Entity> entity =
            org.mockito.Mockito.mockStatic(Entity.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
      // Other test classes leave a SearchRepository set statically; pin the no-search fallback.
      entity.when(Entity::getSearchRepository).thenReturn(null);
      stubSubDomainIds(entity, List.of());
      entity.when(() -> Entity.hasEntityRepository("table")).thenReturn(true);
      entity.when(() -> Entity.getEntityRepository("table")).thenReturn(domainAwareRepository);
      entity
          .when(() -> Entity.getEntityReferenceById("domain", selected.getId(), NON_DELETED))
          .thenReturn(selected);
      authorizer
          .when(() -> DefaultAuthorizer.getSubjectContext(securityContext))
          .thenReturn(new SubjectContext(user, null));

      ListFilter withoutRequestSelection = new ListFilter();
      EntityUtil.addDomainQueryParam(securityContext, withoutRequestSelection, "table");
      assertTrue(withoutRequestSelection.getQueryParams().isEmpty());

      ListFilter fromSecurityContext = new ListFilter();
      CatalogSecurityContext carried =
          new CatalogSecurityContext(
              () -> "viewer", "https", "digest", null, false, null, null, selected);
      authorizer
          .when(() -> DefaultAuthorizer.getSubjectContext(carried))
          .thenReturn(new SubjectContext(user, null));
      EntityUtil.addDomainQueryParam(carried, fromSecurityContext, "table");
      assertEquals(selected.getId().toString(), fromSecurityContext.getQueryParam("domainId"));
    }
  }

  @Test
  void addDomainQueryParam_listKeyedBySeveralEntityIdsIsNotOneParent() {
    // Some resources put a quoted id list in entityId (e.g. lists related to several users):
    // there is no single parent, so the list is narrowed like any unscoped list. Uses a type
    // with the strict rule, since pages also keep items with no domain.
    EntityReference selected =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("domain")
            .withFullyQualifiedName("Sales");
    EntityRepository domainAwareRepository = mock(EntityRepository.class);
    when(domainAwareRepository.isSupportsDomains()).thenReturn(true);
    CatalogSecurityContext carried =
        new CatalogSecurityContext(
            () -> "viewer", "https", "digest", null, false, null, null, selected);
    org.openmetadata.schema.entity.teams.User user =
        new org.openmetadata.schema.entity.teams.User().withName("viewer");

    try (MockedStatic<DefaultAuthorizer> authorizer =
            org.mockito.Mockito.mockStatic(DefaultAuthorizer.class);
        MockedStatic<Entity> entity =
            org.mockito.Mockito.mockStatic(Entity.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
      // Other test classes leave a SearchRepository set statically; pin the no-search fallback.
      entity.when(Entity::getSearchRepository).thenReturn(null);
      stubSubDomainIds(entity, List.of());
      entity.when(() -> Entity.hasEntityRepository("dashboard")).thenReturn(true);
      entity.when(() -> Entity.getEntityRepository("dashboard")).thenReturn(domainAwareRepository);
      entity
          .when(() -> Entity.getEntityReferenceById("domain", selected.getId(), NON_DELETED))
          .thenReturn(selected);
      authorizer
          .when(() -> DefaultAuthorizer.getSubjectContext(carried))
          .thenReturn(new SubjectContext(user, null));

      ListFilter filter = new ListFilter();
      filter.addQueryParam("entityId", "'" + UUID.randomUUID() + "','" + UUID.randomUUID() + "'");
      filter.addQueryParam("entityType", "user");
      EntityUtil.addDomainQueryParam(carried, filter, "dashboard");

      assertEquals(selected.getId().toString(), filter.getQueryParam("domainId"));
      assertNull(filter.getQueryParam("domainAccessControl"));
    }
  }

  @Test
  void addDomainQueryParam_skipsPlatformConfigurationLists() {
    // Settings and reference lists (custom property types, alerts, apps, bots, policies...) support
    // domains but aren't user-facing data: they're not part of the "all" search alias, so a navbar
    // pick must not empty them.
    EntityReference selected =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("domain")
            .withFullyQualifiedName("Sales");
    EntityRepository domainAwareRepository = mock(EntityRepository.class);
    when(domainAwareRepository.isSupportsDomains()).thenReturn(true);
    org.openmetadata.service.search.SearchRepository searchRepository =
        mock(org.openmetadata.service.search.SearchRepository.class);
    when(searchRepository.getIndexMapping("table"))
        .thenReturn(
            org.openmetadata.search.IndexMapping.builder()
                .parentAliases(List.of("all", "dataAsset"))
                .build());
    when(searchRepository.getIndexMapping("type")).thenReturn(null);
    when(searchRepository.getIndexMapping("user"))
        .thenReturn(
            org.openmetadata.search.IndexMapping.builder().parentAliases(List.of()).build());
    CatalogSecurityContext carried =
        new CatalogSecurityContext(
            () -> "viewer", "https", "digest", null, false, null, null, selected);
    org.openmetadata.schema.entity.teams.User user =
        new org.openmetadata.schema.entity.teams.User().withName("viewer");

    try (MockedStatic<DefaultAuthorizer> authorizer =
            org.mockito.Mockito.mockStatic(DefaultAuthorizer.class);
        MockedStatic<Entity> entity =
            org.mockito.Mockito.mockStatic(Entity.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
      for (String type : List.of("table", "type", "user")) {
        entity.when(() -> Entity.hasEntityRepository(type)).thenReturn(true);
        entity.when(() -> Entity.getEntityRepository(type)).thenReturn(domainAwareRepository);
      }
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      stubSubDomainIds(entity, List.of());
      entity
          .when(() -> Entity.getEntityReferenceById("domain", selected.getId(), NON_DELETED))
          .thenReturn(selected);
      authorizer
          .when(() -> DefaultAuthorizer.getSubjectContext(carried))
          .thenReturn(new SubjectContext(user, null));

      ListFilter config = new ListFilter();
      EntityUtil.addDomainQueryParam(carried, config, "type");
      assertNull(config.getQueryParam("domainId"));

      ListFilter people = new ListFilter();
      EntityUtil.addDomainQueryParam(carried, people, "user");
      assertNull(people.getQueryParam("domainId"));

      ListFilter data = new ListFilter();
      EntityUtil.addDomainQueryParam(carried, data, "table");
      assertEquals(selected.getId().toString(), data.getQueryParam("domainId"));
    }
  }

  private static class NoDescriptionEntity {}

  private static class ThrowingFieldTable extends Table {
    public String getBrokenField() {
      throw new IllegalStateException("boom");
    }
  }

  // URL Encoding Tests for Slack Event Fix

  @Test
  void testEncodeEntityFqnSafe_NullAndEmpty() {
    // Test null input
    assertEquals("", encodeEntityFqnSafe(null));

    // Test empty input
    assertEquals("", encodeEntityFqnSafe(""));

    // Test whitespace only
    assertEquals("", encodeEntityFqnSafe("   "));
  }

  @Test
  void testEncodeEntityFqnSafe_SimpleNames() {
    // Test simple names without special characters
    assertEquals("simple", encodeEntityFqnSafe("simple"));
    assertEquals("database.table", encodeEntityFqnSafe("database.table"));
    assertEquals(
        "service.database.schema.table", encodeEntityFqnSafe("service.database.schema.table"));
  }

  @ParameterizedTest
  @CsvSource({
    "'hello world', 'hello%20world'",
    "'test#hash', 'test%23hash'",
    "'query?param', 'query%3Fparam'",
    "'data&info', 'data%26info'",
    "'value+plus', 'value%2Bplus'",
    "'key=value', 'key%3Dvalue'",
    "'path/to/resource', 'path%2Fto%2Fresource'",
    "'back\\slash', 'back%5Cslash'",
    "'pipe|separated', 'pipe%7Cseparated'",
    "'\"quoted\"', '%22quoted%22'",
    "'''single''', '%27single%27'",
    "'<tag>', '%3Ctag%3E'",
    "'[bracket]', '%5Bbracket%5D'",
    "'{brace}', '%7Bbrace%7D'"
  })
  void testEncodeEntityFqnSafe_SpecialCharacters(String input, String expected) {
    assertEquals(expected, encodeEntityFqnSafe(input));
  }

  @Test
  void testEncodeEntityFqnSafe_ComplexFqn() {
    // Test complex FQN with spaces and special characters (similar to Databricks example)
    String complexFqn = "Random.pro.silver.l0_purchase_order.TOs con curr INR tery dd ser INR";
    String encoded = encodeEntityFqnSafe(complexFqn);

    // Verify spaces are encoded
    assertTrue(encoded.contains("%20"));

    // Verify the encoded string doesn't contain unencoded spaces
    assertFalse(encoded.contains(" "));

    // Verify the result
    assertEquals(
        "Random.pro.silver.l0_purchase_order.TOs%20con%20curr%20INR%20tery%20dd%20ser%20INR",
        encoded);
  }

  @Test
  void testEncodeEntityFqnSafe_AvoidDoubleEncoding() {
    // Test that already encoded percent signs are handled correctly
    String inputWithPercent = "test%already%encoded";
    String encoded = encodeEntityFqnSafe(inputWithPercent);

    // The percent signs should be encoded to %25
    assertEquals("test%25already%25encoded", encoded);
  }

  @Test
  void testEncodeEntityFqnSafe_PreservesRegularCharacters() {
    // Test that alphanumeric characters and dots are preserved
    String regularFqn = "service123.database_name.schema-name.table.column";
    assertEquals(regularFqn, encodeEntityFqnSafe(regularFqn));
  }

  @Test
  void testEncodeEntityFqnSafe_MixedContent() {
    // Test mixed content with various special characters
    String mixed = "Test Table & Data #1 with (special) chars?";
    String encoded = encodeEntityFqnSafe(mixed);
    String expected = "Test%20Table%20%26%20Data%20%231%20with%20(special)%20chars%3F";
    assertEquals(expected, encoded);
  }

  @Test
  void testEncodeEntityFqnSafe_CompareWithOriginal() {
    // Compare the new safe encoding with the original encoding method
    String testFqn = "Databricks.pro.silver.table with spaces";

    String originalEncoding = encodeEntityFqn(testFqn);
    String safeEncoding = encodeEntityFqnSafe(testFqn);

    // Both should handle spaces, but safe encoding should be more conservative
    assertTrue(originalEncoding.contains("%20"));
    assertTrue(safeEncoding.contains("%20"));

    // Safe encoding should not contain plus signs (which can cause issues)
    assertFalse(safeEncoding.contains("+"));
  }

  @Test
  void testValidateEntityReference_nullReference() {
    assertThrows(
        IllegalArgumentException.class, () -> EntityUtil.validateEntityReference(null, "table"));
    assertThrows(IllegalArgumentException.class, () -> EntityUtil.validateEntityReference(null));
  }

  @Test
  void testValidateEntityReference_nullId() {
    EntityReference ref = new EntityReference().withType("table");
    assertThrows(
        IllegalArgumentException.class, () -> EntityUtil.validateEntityReference(ref, "table"));
    assertThrows(IllegalArgumentException.class, () -> EntityUtil.validateEntityReference(ref));
  }

  @Test
  void testValidateEntityReference_nullType() {
    UUID id = UUID.randomUUID();
    EntityReference ref = new EntityReference().withId(id);
    assertThrows(
        IllegalArgumentException.class, () -> EntityUtil.validateEntityReference(ref, "table"));
    assertThrows(IllegalArgumentException.class, () -> EntityUtil.validateEntityReference(ref));
  }

  @Test
  void testValidateEntityReference_emptyType() {
    UUID id = UUID.randomUUID();
    EntityReference ref = new EntityReference().withId(id).withType("");
    assertThrows(
        IllegalArgumentException.class, () -> EntityUtil.validateEntityReference(ref, "table"));
    assertThrows(IllegalArgumentException.class, () -> EntityUtil.validateEntityReference(ref));
  }

  @Test
  void testValidateEntityReference_typeMismatch() {
    UUID id = UUID.randomUUID();
    EntityReference ref = new EntityReference().withId(id).withType("dashboard");
    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class, () -> EntityUtil.validateEntityReference(ref, "table"));
    assertTrue(ex.getMessage().contains("dashboard"));
    assertTrue(ex.getMessage().contains("table"));
  }

  @Test
  void testValidateEntityReference_success() {
    UUID id = UUID.randomUUID();
    EntityReference ref = new EntityReference().withId(id).withType("table");
    EntityReference resolved =
        new EntityReference()
            .withId(id)
            .withType("table")
            .withName("orders")
            .withFullyQualifiedName("service.orders");

    try (MockedStatic<Entity> entity = org.mockito.Mockito.mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityReference(ref, Include.NON_DELETED)).thenReturn(resolved);

      EntityReference result = EntityUtil.validateEntityReference(ref, "table");
      assertEquals("orders", result.getName());
      assertEquals("service.orders", result.getFullyQualifiedName());
    }
  }

  @Test
  void testValidateEntityReference_withoutExpectedType() {
    UUID id = UUID.randomUUID();
    EntityReference ref = new EntityReference().withId(id).withType("user");
    EntityReference resolved =
        new EntityReference()
            .withId(id)
            .withType("user")
            .withName("john")
            .withFullyQualifiedName("john");

    try (MockedStatic<Entity> entity = org.mockito.Mockito.mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityReference(ref, Include.NON_DELETED)).thenReturn(resolved);

      EntityReference result = EntityUtil.validateEntityReference(ref);
      assertEquals("john", result.getName());
    }
  }

  @Test
  void testValidateEntityReference_entityNotFound() {
    UUID id = UUID.randomUUID();
    EntityReference ref = new EntityReference().withId(id).withType("table");

    try (MockedStatic<Entity> entity = org.mockito.Mockito.mockStatic(Entity.class)) {
      entity
          .when(() -> Entity.getEntityReference(ref, Include.NON_DELETED))
          .thenThrow(new EntityNotFoundException("table not found"));

      assertThrows(
          EntityNotFoundException.class, () -> EntityUtil.validateEntityReference(ref, "table"));
    }
  }

  @Test
  void testEncodeEntityFqnSafe_EmailSecurityCompatibility() {
    // Test FQNs that would be problematic with email security systems
    String problematicFqn = "Table Name & Data #1 + Test?param=value";
    String encoded = encodeEntityFqnSafe(problematicFqn);

    // Verify all problematic characters are encoded
    assertFalse(encoded.contains(" ")); // spaces
    assertFalse(encoded.contains("&")); // ampersand
    assertFalse(encoded.contains("#")); // hash
    assertFalse(encoded.contains("?")); // question mark
    assertFalse(encoded.contains("=")); // equals
    assertFalse(encoded.contains("+")); // plus

    String expected = "Table%20Name%20%26%20Data%20%231%20%2B%20Test%3Fparam%3Dvalue";
    assertEquals(expected, encoded);
  }

  @Test
  void testEncodeEntityFqnSafe_WhitespaceHandling() {
    // Test various whitespace scenarios
    assertEquals("test%20name", encodeEntityFqnSafe("test name"));
    assertEquals("test%20%20double", encodeEntityFqnSafe("test  double"));
    assertEquals("leading%20space", encodeEntityFqnSafe(" leading space"));
    assertEquals("trailing%20space", encodeEntityFqnSafe("trailing space "));
  }

  @Test
  void testEncodeEntityFqnSafe_UnicodeCharacters() {
    // Test that regular Unicode characters are preserved
    String unicodeFqn = "测试.データ.тест";
    assertEquals(unicodeFqn, encodeEntityFqnSafe(unicodeFqn));
  }

  @Test
  void domainsAndSubDomainIds_resolvesEveryDomainInOneQueryPerRequest() {
    EntityReference sales =
        new EntityReference().withId(UUID.randomUUID()).withFullyQualifiedName("Sales");
    EntityReference salesEmea =
        new EntityReference().withId(UUID.randomUUID()).withFullyQualifiedName("Sales.EMEA");
    EntityReference finance =
        new EntityReference().withId(UUID.randomUUID()).withFullyQualifiedName("Finance");
    String financeChild = UUID.randomUUID().toString();
    List<EntityReference> domains = List.of(sales, salesEmea, finance);

    try (MockedStatic<Entity> entity =
        org.mockito.Mockito.mockStatic(Entity.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
      CollectionDAO collectionDAO = mock(CollectionDAO.class);
      GovernanceDAOs.DomainDAO domainDAO = mock(GovernanceDAOs.DomainDAO.class);
      when(collectionDAO.domainDAO()).thenReturn(domainDAO);
      when(domainDAO.listSubtreesIds(
              org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyMap()))
          .thenReturn(List.of(financeChild));
      entity.when(Entity::getCollectionDAO).thenReturn(collectionDAO);

      String first = EntityUtil.domainsAndSubDomainIds(domains);
      String again = EntityUtil.domainsAndSubDomainIds(domains);

      @SuppressWarnings("unchecked")
      org.mockito.ArgumentCaptor<Map<String, String>> bindings =
          org.mockito.ArgumentCaptor.forClass(Map.class);
      org.mockito.Mockito.verify(domainDAO, org.mockito.Mockito.times(1))
          .listSubtreesIds(org.mockito.ArgumentMatchers.anyString(), bindings.capture());
      // Sales.EMEA is inside Sales' subtree, so only Sales and Finance are looked up.
      assertEquals(
          Set.of(FullyQualifiedName.buildHash("Sales"), FullyQualifiedName.buildHash("Finance")),
          bindings.getValue().entrySet().stream()
              .filter(e -> e.getKey().startsWith("h"))
              .map(Map.Entry::getValue)
              .collect(java.util.stream.Collectors.toSet()));
      for (String id :
          List.of(
              sales.getId().toString(),
              salesEmea.getId().toString(),
              finance.getId().toString(),
              financeChild)) {
        assertTrue(first.contains(id), first);
      }
      assertEquals(first, again);
    } finally {
      EntityUtil.clearRequestDomainSubtrees();
    }
  }

  // Stands in for the sub-domain lookup; an empty result leaves just the selected domain.
  private static void stubSubDomainIds(MockedStatic<Entity> entity, List<String> ids) {
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    GovernanceDAOs.DomainDAO domainDAO = mock(GovernanceDAOs.DomainDAO.class);
    when(collectionDAO.domainDAO()).thenReturn(domainDAO);
    when(domainDAO.listSubtreesIds(
            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyMap()))
        .thenReturn(ids);
    entity.when(Entity::getCollectionDAO).thenReturn(collectionDAO);
  }

  @Test
  void testSortConstraintPairs_preservesFkColumnMapping() {
    // FK: (country, alt_type) → (parent.country, parent.type)
    // Independent sorting would produce columns=[alt_type,country] refs=[country,type] —
    // pairing broken. sortConstraintPairs must keep alt_type→type and country→country.
    List<String> cols = new ArrayList<>(List.of("country", "alt_type"));
    List<String> refs = new ArrayList<>(List.of("schema.parent.country", "schema.parent.type"));
    TableConstraint fk =
        new TableConstraint()
            .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
            .withColumns(cols)
            .withReferredColumns(refs);

    EntityUtil.sortConstraintPairs(fk);

    // After sorting by local column name: alt_type first, country second.
    assertEquals(List.of("alt_type", "country"), fk.getColumns());
    // referredColumns must track the same permutation: alt_type→parent.type, country→parent.country
    assertEquals(List.of("schema.parent.type", "schema.parent.country"), fk.getReferredColumns());
  }

  @Test
  void testSortConstraintPairs_nonFkSortsColumnsOnly() {
    List<String> cols = new ArrayList<>(List.of("z_col", "a_col", "m_col"));
    TableConstraint unique =
        new TableConstraint()
            .withConstraintType(TableConstraint.ConstraintType.UNIQUE)
            .withColumns(cols);

    EntityUtil.sortConstraintPairs(unique);

    assertEquals(List.of("a_col", "m_col", "z_col"), unique.getColumns());
    assertNull(unique.getReferredColumns());
  }

  @Test
  void testSortConstraintPairs_singleColumnIsNoOp() {
    List<String> cols = new ArrayList<>(List.of("only_col"));
    List<String> refs = new ArrayList<>(List.of("parent.pk"));
    TableConstraint fk =
        new TableConstraint()
            .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
            .withColumns(cols)
            .withReferredColumns(refs);

    EntityUtil.sortConstraintPairs(fk);

    assertEquals(List.of("only_col"), fk.getColumns());
    assertEquals(List.of("parent.pk"), fk.getReferredColumns());
  }

  @Test
  void testSortConstraintPairs_fewerReferredColumnsSortsEachListIndependently() {
    List<String> cols = new ArrayList<>(List.of("b_col", "a_col"));
    List<String> refs = new ArrayList<>(List.of("parent.pk"));
    TableConstraint fk =
        new TableConstraint()
            .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
            .withColumns(cols)
            .withReferredColumns(refs);

    EntityUtil.sortConstraintPairs(fk);

    assertEquals(List.of("a_col", "b_col"), fk.getColumns());
    assertEquals(List.of("parent.pk"), fk.getReferredColumns());
  }

  @Test
  void testSortConstraintPairs_moreReferredColumnsKeepsEveryReferredColumn() {
    List<String> cols = new ArrayList<>(List.of("b_col", "a_col"));
    List<String> refs = new ArrayList<>(List.of("parent.z", "parent.y", "parent.x"));
    TableConstraint fk =
        new TableConstraint()
            .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
            .withColumns(cols)
            .withReferredColumns(refs);

    EntityUtil.sortConstraintPairs(fk);

    assertEquals(List.of("a_col", "b_col"), fk.getColumns());
    assertEquals(List.of("parent.x", "parent.y", "parent.z"), fk.getReferredColumns());
  }

  private static final String DOTTED_TABLE_FQN = "\"dot.svc\".db.schema.\"orders.v2\"";

  private static MockedStatic<Entity> withExistingDottedTable() {
    MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
    entity
        .when(() -> Entity.findByNameOrNull(Entity.TABLE, DOTTED_TABLE_FQN, Include.ALL))
        .thenReturn(new Table().withFullyQualifiedName(DOTTED_TABLE_FQN));
    return entity;
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "order_id",
        "address.city",
        "\"order.no\"",
        // Not a column of the table: rejected the same way, so the answer never tells whether a
        // column exists on a table the caller may not be allowed to view.
        "no_such_column"
      })
  void dotNotationLinkUnderAnExistingTableIsRejectedWithTheColumnLink(String columnPart) {
    MessageParser.EntityLink link =
        new MessageParser.EntityLink(Entity.TABLE, DOTTED_TABLE_FQN + "." + columnPart);

    try (MockedStatic<Entity> entity = withExistingDottedTable()) {
      IllegalArgumentException error =
          assertThrows(
              IllegalArgumentException.class,
              () -> EntityUtil.rejectColumnInTableFqn(link, Include.ALL));

      String expectedLink = "<#E::table::%s::columns::%s>".formatted(DOTTED_TABLE_FQN, columnPart);
      assertTrue(error.getMessage().contains(expectedLink), error.getMessage());
    }
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "table | \"dot.svc\".db.schema.\"orders.v2\"",
        "table | dot.svc.db.schema.orders.v2",
        "table | \"dot.svc\".db.schema.missing_table.order_id",
        "glossaryTerm | glossary.parent.child.grandchild.leaf"
      })
  void linksThatAreNotUnderAnExistingTableFallThroughToTheLookup(String entityType, String fqn) {
    MessageParser.EntityLink link = new MessageParser.EntityLink(entityType, fqn);

    try (MockedStatic<Entity> entity = withExistingDottedTable()) {
      assertDoesNotThrow(() -> EntityUtil.rejectColumnInTableFqn(link, Include.ALL));
    }
  }

  @Test
  void aTableTheCallerWouldNotFindIsLeftToItsLookup() {
    MessageParser.EntityLink link =
        new MessageParser.EntityLink(Entity.TABLE, DOTTED_TABLE_FQN + ".order_id");

    // Soft-deleted: found with ALL, not with the NON_DELETED a task create resolves with.
    try (MockedStatic<Entity> entity = withExistingDottedTable()) {
      assertDoesNotThrow(() -> EntityUtil.rejectColumnInTableFqn(link, Include.NON_DELETED));
    }
  }
}
