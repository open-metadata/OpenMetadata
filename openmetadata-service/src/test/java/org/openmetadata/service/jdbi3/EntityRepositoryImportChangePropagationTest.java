/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.jdbi.v3.sqlobject.transaction.TransactionalCallback;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;

@Isolated
class EntityRepositoryImportChangePropagationTest {

  private CollectionDAO previousDao;
  private SearchRepository previousSearchRepository;
  private CollectionDAO daoCollection;
  private CollectionDAO.DatabaseDAO databaseDAO;
  private TestDatabaseRepository repository;

  private static final class TestDatabaseRepository extends EntityRepository<Database> {
    TestDatabaseRepository(CollectionDAO.DatabaseDAO dao) {
      super(
          "/v1/databases",
          Entity.DATABASE,
          Database.class,
          dao,
          Entity.FIELD_OWNERS + "," + Entity.FIELD_TAGS + "," + Entity.FIELD_DOMAINS,
          Entity.FIELD_OWNERS + "," + Entity.FIELD_TAGS + "," + Entity.FIELD_DOMAINS);
    }

    @Override
    protected void setFields(Database entity, Fields fields, RelationIncludes relationIncludes) {}

    @Override
    protected void clearFields(Database entity, Fields fields) {}

    @Override
    protected void prepare(Database entity, boolean update) {}

    @Override
    protected void storeEntity(Database entity, boolean update) {}

    @Override
    protected void storeRelationships(Database entity) {}

    @Override
    public void setFieldsInBulk(Fields fields, List<Database> entities) {}
  }

  @BeforeEach
  void setUp() {
    previousDao = Entity.getCollectionDAO();
    previousSearchRepository = Entity.getSearchRepository();
    daoCollection = mock(CollectionDAO.class);
    databaseDAO = mock(CollectionDAO.DatabaseDAO.class);
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.getIndexMapping(anyString()))
        .thenAnswer(invocation -> IndexMapping.builder().alias(invocation.getArgument(0)).build());
    Entity.setSearchRepository(searchRepository);
    when(daoCollection.relationshipDAO())
        .thenReturn(mock(CollectionDAO.EntityRelationshipDAO.class));
    when(daoCollection.entityExtensionDAO())
        .thenReturn(mock(CollectionDAO.EntityExtensionDAO.class));
    when(daoCollection.fieldRelationshipDAO())
        .thenReturn(mock(CollectionDAO.FieldRelationshipDAO.class));
    when(daoCollection.tagUsageDAO()).thenReturn(mock(CollectionDAO.TagUsageDAO.class));
    when(daoCollection.customPropertyReferenceDAO())
        .thenReturn(mock(CoreRelationshipDAOs.CustomPropertyReferenceDAO.class));
    when(daoCollection.inTransaction(any()))
        .thenAnswer(
            invocation -> {
              TransactionalCallback<?, CollectionDAO, RuntimeException> callback =
                  invocation.getArgument(0);
              return callback.inTransaction(daoCollection);
            });
    when(databaseDAO.getEntityClass()).thenReturn(Database.class);
    when(databaseDAO.getTableName()).thenReturn("database_entity");
    when(databaseDAO.getNameHashColumn()).thenReturn("fqnHash");
    when(databaseDAO.lockEndpointIds(anyString(), anyList()))
        .thenAnswer(invocation -> invocation.getArgument(1));
    Entity.setCollectionDAO(daoCollection);
    Entity.setEntityRelationshipRepository(new EntityRelationshipRepository(daoCollection));
    repository = new TestDatabaseRepository(databaseDAO);
    Entity.registerEntity(Database.class, Entity.DATABASE, repository);
    registerEndpointRepo(User.class, Entity.USER, "user_entity");
    registerEndpointRepo(Domain.class, Entity.DOMAIN, "domain_entity");
  }

  @SuppressWarnings("unchecked")
  private static <E extends EntityInterface<?>> void registerEndpointRepo(
      Class<E> clazz, String entityType, String tableName) {
    EntityDAO<E> dao = mock(EntityDAO.class);
    when(dao.getTableName()).thenReturn(tableName);
    when(dao.lockEndpointIds(anyString(), anyList()))
        .thenAnswer(invocation -> invocation.getArgument(1));
    EntityRepository<E> repo = mock(EntityRepository.class);
    when(repo.getDao()).thenReturn(dao);
    Entity.registerEntity(clazz, entityType, repo);
  }

  @AfterEach
  void tearDown() {
    Entity.cleanup();
    Entity.setSearchRepository(previousSearchRepository);
    Entity.setCollectionDAO(previousDao);
  }

  @Test
  void importRecordsPropagatedFieldDiffsAfterFlushWhileKeepingStoredHistoryEmpty() {
    UUID dbId = UUID.randomUUID();
    EntityReference serviceRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.DATABASE_SERVICE)
            .withName("sample_data");
    EntityReference ownerBefore =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER).withName("alice");
    EntityReference inheritedOwner =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.TEAM)
            .withName("parentTeam")
            .withInherited(true);
    EntityReference ownerAfter =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER).withName("bob");
    EntityReference domainAdded =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.DOMAIN).withName("Finance");

    TagLabel tierRemoved = tag("Tier.Tier3", TagLabel.LabelType.MANUAL);
    TagLabel derivedTag = tag("PII.Sensitive", TagLabel.LabelType.DERIVED);
    TagLabel tierAdded = tag("Tier.Tier5", TagLabel.LabelType.MANUAL);

    Database original =
        new Database()
            .withId(dbId)
            .withName("test_db")
            .withFullyQualifiedName("sample_data.test_db")
            .withDisplayName("Old DB")
            .withVersion(0.1)
            .withService(serviceRef)
            .withOwners(List.of(ownerBefore, inheritedOwner))
            .withTags(List.of(tierRemoved, derivedTag));

    Database updated =
        new Database()
            .withId(dbId)
            .withName("test_db")
            .withFullyQualifiedName("sample_data.test_db")
            .withDisplayName("New DB")
            .withService(serviceRef)
            .withOwners(List.of(ownerAfter))
            .withDomains(List.of(domainAdded))
            .withTags(List.of(tierAdded));

    final AtomicReference<ChangeDescription> persistedChangeAtFlush = new AtomicReference<>();
    doAnswer(
            invocation -> {
              List<String> jsons = invocation.getArgument(4);
              assertEquals(1, jsons.size());
              persistedChangeAtFlush.set(
                  JsonUtils.readValue(jsons.getFirst(), Database.class).getChangeDescription());
              return null;
            })
        .when(databaseDAO)
        .updateMany(anyString(), anyString(), anyList(), anyList(), anyList());

    List<Database> result =
        repository.updateManyEntitiesForImport(List.of(original), List.of(updated), "admin", null);

    verify(daoCollection.entityExtensionDAO())
        .insertMany(anyList(), anyList(), eq(Entity.DATABASE), anyList());

    // Stored version row must keep empty field changes for ApprovalCycleHistory reconstruction.
    ChangeDescription flushedChange = persistedChangeAtFlush.get();
    assertTrue(flushedChange.getFieldsAdded().isEmpty());
    assertTrue(flushedChange.getFieldsUpdated().isEmpty());
    assertTrue(flushedChange.getFieldsDeleted().isEmpty());

    Database returned = result.getFirst();
    ChangeDescription change = returned.getChangeDescription();
    Map<String, FieldChange> addedByName = byFieldName(change.getFieldsAdded());
    Map<String, FieldChange> updatedByName = byFieldName(change.getFieldsUpdated());
    Map<String, FieldChange> deletedByName = byFieldName(change.getFieldsDeleted());

    assertTrue(addedByName.containsKey(Entity.FIELD_DOMAINS));
    assertTrue(updatedByName.containsKey(Entity.FIELD_DISPLAY_NAME));
    assertTrue(updatedByName.containsKey(Entity.FIELD_OWNERS));
    assertTrue(updatedByName.containsKey(Entity.FIELD_TAGS));

    assertEquals("Old DB", updatedByName.get(Entity.FIELD_DISPLAY_NAME).getOldValue());
    assertEquals("New DB", updatedByName.get(Entity.FIELD_DISPLAY_NAME).getNewValue());

    // Derived parent tags and inherited owners from original must not appear in the diff.
    Set<String> removedTagFqns =
        JsonUtils.readObjects(
                updatedByName.get(Entity.FIELD_TAGS).getOldValue().toString(), TagLabel.class)
            .stream()
            .map(TagLabel::getTagFQN)
            .collect(Collectors.toSet());
    assertEquals(Set.of("Tier.Tier3"), removedTagFqns);

    Set<String> removedOwnerIds =
        JsonUtils.readObjects(
                updatedByName.get(Entity.FIELD_OWNERS).getOldValue().toString(),
                EntityReference.class)
            .stream()
            .map(EntityReference::getId)
            .map(UUID::toString)
            .collect(Collectors.toSet());
    assertEquals(Set.of(ownerBefore.getId().toString()), removedOwnerIds);
    assertTrue(deletedByName.isEmpty());
  }

  private static TagLabel tag(String fqn, TagLabel.LabelType labelType) {
    return new TagLabel()
        .withTagFQN(fqn)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(labelType);
  }

  private static Map<String, FieldChange> byFieldName(List<FieldChange> changes) {
    return changes.stream().collect(Collectors.toMap(FieldChange::getName, fc -> fc));
  }
}
