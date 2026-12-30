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
package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMappingLoader;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jobs.JobDAO;
import org.openmetadata.service.search.indexes.SearchIndex;

@Isolated
class TierRemovalPropagationScriptTest {

  private CollectionDAO previousDao;
  private SearchRepository previousSearchRepository;
  private SearchClient searchClient;
  private SearchIndexFactory searchIndexFactory;
  private SearchRepository searchRepository;

  @BeforeEach
  void setUp() throws Exception {
    previousDao = Entity.getCollectionDAO();
    previousSearchRepository = Entity.getSearchRepository();
    Entity.setCollectionDAO(mock(CollectionDAO.class, RETURNS_DEEP_STUBS));
    Entity.setJobDAO(mock(JobDAO.class));
    searchClient = mock(SearchClient.class);
    when(searchClient.isClientAvailable()).thenReturn(true);
    when(searchClient.searchEngine()).thenReturn(mock(SearchEngine.class));
    when(searchClient.updateChildrenInBackground(anyList(), any(Pair.class), any(Pair.class)))
        .thenReturn("task-1");
    searchIndexFactory = mock(SearchIndexFactory.class);

    @SuppressWarnings("unchecked")
    EntityRepository<Database> databaseRepo = mock(EntityRepository.class);
    when(databaseRepo.getSearchPropagationDescriptors())
        .thenReturn(
            List.of(
                new PropagationDescriptor(
                    Entity.FIELD_TAGS,
                    PropagationDescriptor.PropagationType.TAG_LABEL_LIST,
                    null)));
    when(databaseRepo.isSearchIndexable(any())).thenReturn(true);
    @SuppressWarnings("unchecked")
    EntityRepository<Tag> tagRepo = mock(EntityRepository.class);
    when(tagRepo.isSearchIndexable(any())).thenReturn(true);
    Entity.registerEntity(Database.class, Entity.DATABASE, databaseRepo);
    Entity.registerEntity(Tag.class, Entity.TAG, tagRepo);

    ElasticSearchConfiguration config = new ElasticSearchConfiguration();
    config.setClusterAlias("cluster");
    config.setSearchType(ElasticSearchConfiguration.SearchType.ELASTICSEARCH);
    IndexMappingLoader.init(config);
    searchRepository =
        new TestSearchRepository(
            config,
            type -> Entity.DATABASE.equals(type) ? databaseRepo : null,
            searchClient,
            searchIndexFactory);
    Entity.setSearchRepository(searchRepository);
  }

  @AfterEach
  void tearDown() {
    Entity.cleanup();
    Entity.setSearchRepository(previousSearchRepository);
    Entity.setCollectionDAO(previousDao);
  }

  @Test
  void removeTagsChildrenScriptNullGuardsTagsAndClearsMatchingTier() {
    String script = SearchClient.REMOVE_TAGS_CHILDREN_SCRIPT;
    assertTrue(
        script.contains("if (ctx._source.tags != null)"),
        "REMOVE_TAGS_CHILDREN_SCRIPT must guard ctx._source.tags != null before calling removeIf");
    assertTrue(
        script.contains("ctx._source.tier") && script.contains("ctx._source.remove('tier')"),
        "REMOVE_TAGS_CHILDREN_SCRIPT must clear ctx._source.tier when its tagFQN matches params.fqn");
    assertTrue(
        script.endsWith(SearchClient.TAG_RESEPARATION_SCRIPT),
        "REMOVE_TAGS_CHILDREN_SCRIPT must still end with TAG_RESEPARATION_SCRIPT");
  }

  @Test
  void deleteTierTagEntityQueriesBothTagsFqnAndTierFqn() throws Exception {
    Tag customTier =
        new Tag()
            .withId(UUID.randomUUID())
            .withName("CustomTier")
            .withFullyQualifiedName("Tier.CustomTier");

    searchRepository.deleteEntityIndex(customTier);

    verify(searchClient)
        .updateChildren(
            anyList(),
            eq(Pair.of(SearchConstants.TAGS_FQN, "Tier.CustomTier")),
            eq(
                Pair.of(
                    SearchClient.REMOVE_TAGS_CHILDREN_SCRIPT, Map.of("fqn", "Tier.CustomTier"))));
    verify(searchClient)
        .updateChildren(
            anyList(),
            eq(Pair.of(SearchConstants.TIER_FQN, "Tier.CustomTier")),
            eq(
                Pair.of(
                    SearchClient.REMOVE_TAGS_CHILDREN_SCRIPT, Map.of("fqn", "Tier.CustomTier"))));
  }

  @Test
  void updateClassificationTagFqnScriptRewritesTierAndPreservesClassificationTags() {
    String renameScript = SearchClient.UPDATE_CLASSIFICATION_TAG_FQN_BY_PREFIX_SCRIPT;
    assertTrue(
        renameScript.contains("ctx._source.tier.tagFQN = params.newParentFQN"),
        "UPDATE_CLASSIFICATION_TAG_FQN_BY_PREFIX_SCRIPT must update ctx._source.tier.tagFQN");
    assertTrue(
        SearchClient.TAG_RESEPARATION_SCRIPT.contains("classTags.add(ctx._source.tier.tagFQN)"),
        "TAG_RESEPARATION_SCRIPT must keep lifted tier.tagFQN inside classificationTags");
  }

  @Test
  @SuppressWarnings("unchecked")
  void deletingTierTagFromParentEmitsDerivedTierRemovalScriptForChildren() throws Exception {
    TagLabel removedTier =
        new TagLabel()
            .withTagFQN("Tier.Tier3")
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL);
    Database database =
        databaseWithTagChange(
            List.of(),
            List.of(),
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_TAGS)
                    .withOldValue(JsonUtils.pojoToJson(List.of(removedTier)))));

    searchRepository.updateEntityIndex(database);

    ArgumentCaptor<Pair<String, Map<String, Object>>> updateCaptor =
        ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildrenInBackground(anyList(), any(Pair.class), updateCaptor.capture());
    String script = updateCaptor.getValue().getKey();
    assertTrue(
        script.contains("ctx._source.tier")
            && script.contains("ctx._source.remove('tier')")
            && script.contains(TagLabel.LabelType.DERIVED.value()),
        "Deleting parent Tier must clear DERIVED ctx._source.tier on child search documents: "
            + script);
    List<TagLabel> tagDeleted =
        (List<TagLabel>) updateCaptor.getValue().getValue().get("tagDeleted");
    assertEquals(List.of("Tier.Tier3"), tagDeleted.stream().map(TagLabel::getTagFQN).toList());
  }

  @Test
  @SuppressWarnings("unchecked")
  void updatingTierTagOnParentEmitsDerivedTierRemovalBeforeAddingNewTags() throws Exception {
    TagLabel removedTier =
        new TagLabel()
            .withTagFQN("Tier.Tier3")
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL);
    TagLabel addedTag =
        new TagLabel()
            .withTagFQN("PII.Sensitive")
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL);
    FieldChange updatedTags =
        new FieldChange()
            .withName(Entity.FIELD_TAGS)
            .withOldValue(JsonUtils.pojoToJson(List.of(removedTier)))
            .withNewValue(JsonUtils.pojoToJson(List.of(addedTag)));
    Database database = databaseWithTagChange(List.of(), List.of(updatedTags), List.of());

    searchRepository.updateEntityIndex(database);

    ArgumentCaptor<Pair<String, Map<String, Object>>> updateCaptor =
        ArgumentCaptor.forClass(Pair.class);
    verify(searchClient)
        .updateChildrenInBackground(anyList(), any(Pair.class), updateCaptor.capture());
    String script = updateCaptor.getValue().getKey();
    int clearIdx = script.indexOf("ctx._source.remove('tier')");
    int reseparateIdx = script.indexOf("ctx._source.tier = tier;");
    assertTrue(clearIdx >= 0, "Expected derived tier clear block in update script: " + script);
    assertTrue(reseparateIdx > clearIdx, "Tier removal must run before TAG_RESEPARATION_SCRIPT");
  }

  private Database databaseWithTagChange(
      List<FieldChange> added, List<FieldChange> updated, List<FieldChange> deleted) {
    UUID id = UUID.randomUUID();
    Database database =
        new Database()
            .withId(id)
            .withName("test_db")
            .withFullyQualifiedName("sample_data.test_db")
            .withVersion(0.2)
            .withService(
                new EntityReference().withId(UUID.randomUUID()).withType(Entity.DATABASE_SERVICE))
            .withChangeDescription(
                new ChangeDescription()
                    .withPreviousVersion(0.1)
                    .withFieldsAdded(added)
                    .withFieldsUpdated(updated)
                    .withFieldsDeleted(deleted));
    SearchIndex index = mock(SearchIndex.class);
    when(index.buildSearchIndexDoc()).thenReturn(Map.of("id", id.toString(), "name", "test_db"));
    when(searchIndexFactory.buildIndex(Entity.DATABASE, database)).thenReturn(index);
    return database;
  }

  private static final class TestSearchRepository extends SearchRepository {
    private static final ThreadLocal<SearchClient> CLIENT = new ThreadLocal<>();
    private static final ThreadLocal<SearchIndexFactory> FACTORY = new ThreadLocal<>();

    private TestSearchRepository(
        ElasticSearchConfiguration config,
        Function<String, EntityRepository<?>> repositories,
        SearchClient searchClient,
        SearchIndexFactory searchIndexFactory) {
      super(initThreadLocals(config, searchClient, searchIndexFactory), 1, repositories);
      CLIENT.remove();
      FACTORY.remove();
    }

    private static ElasticSearchConfiguration initThreadLocals(
        ElasticSearchConfiguration config,
        SearchClient searchClient,
        SearchIndexFactory searchIndexFactory) {
      CLIENT.set(searchClient);
      FACTORY.set(searchIndexFactory);
      return config;
    }

    @Override
    public SearchClient buildSearchClient(ElasticSearchConfiguration config) {
      return CLIENT.get();
    }

    @Override
    public SearchIndexFactory buildIndexFactory() {
      return FACTORY.get();
    }
  }
}
