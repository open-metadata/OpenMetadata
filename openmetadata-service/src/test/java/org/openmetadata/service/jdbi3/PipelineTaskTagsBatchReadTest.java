/*
 *  Copyright 2026 Collate.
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
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.LabelType;
import org.openmetadata.schema.type.TagLabel.State;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.type.Task;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;

class PipelineTaskTagsBatchReadTest {
  private static final String PIPELINE_FQN = "airflow.daily_etl";
  private static final String PII_TAG = "PII.Sensitive";

  private CollectionDAO collectionDAO;
  private CollectionDAO.TagUsageDAO tagUsageDAO;
  private PipelineRepository repository;

  @BeforeEach
  void setUp() throws Exception {
    collectionDAO = mock(CollectionDAO.class);
    tagUsageDAO = mock(CollectionDAO.TagUsageDAO.class, CALLS_REAL_METHODS);
    when(collectionDAO.tagUsageDAO()).thenReturn(tagUsageDAO);
    EntityDAO<Pipeline> pipelineDAO = mock(CollectionDAO.PipelineDAO.class);
    setEntityRepositoryField(
        repository = RealMethodRepositories.of(PipelineRepository.class, Pipeline.class),
        "dao",
        pipelineDAO);

    setEntityRepositoryField(repository, "daoCollection", collectionDAO);
    setEntityRepositoryField(repository, "entityType", Entity.PIPELINE);
    setEntityRepositoryField(repository, "supportsTags", true);

    EntityReference serviceRef =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.PIPELINE_SERVICE);
    doReturn(serviceRef).when(repository).getContainer(any(UUID.class));

    Entity.setCollectionDAO(collectionDAO);
    Entity.setSystemRepository(mock(SystemRepository.class));
    Entity.registerEntity(Pipeline.class, Entity.PIPELINE, repository);
  }

  @AfterEach
  void tearDown() {
    Entity.cleanup();
  }

  @Test
  void singleReadWithTagsFetchesAllTaskTagsInOnePrefixQuery() {
    Pipeline pipeline = pipelineWithTasks(PIPELINE_FQN, 5);
    String secondTaskFqn = pipeline.getTasks().get(1).getFullyQualifiedName();
    TagLabel piiLabel =
        new TagLabel()
            .withTagFQN(PII_TAG)
            .withSource(TagSource.CLASSIFICATION)
            .withLabelType(LabelType.MANUAL)
            .withState(State.CONFIRMED);
    doReturn(List.of(Pair.of(FullyQualifiedName.buildHash(secondTaskFqn), piiLabel)))
        .when(tagUsageDAO)
        .getTagsInternalByPrefix(FullyQualifiedName.buildHash(PIPELINE_FQN), "%");
    doReturn(List.of()).when(tagUsageDAO).getTags(PIPELINE_FQN);

    repository.setFields(
        pipeline,
        new Fields(Set.of(Entity.FIELD_TAGS, "tasks")),
        RelationIncludes.fromInclude(null));

    verify(tagUsageDAO, times(1))
        .getTagsInternalByPrefix(FullyQualifiedName.buildHash(PIPELINE_FQN), "%");
    verify(tagUsageDAO, never()).getTags(secondTaskFqn);
    assertTrue(pipeline.getTasks().getFirst().getTags().isEmpty());
    assertEquals(1, pipeline.getTasks().get(1).getTags().size());
    assertEquals(PII_TAG, pipeline.getTasks().get(1).getTags().getFirst().getTagFQN());
  }

  @Test
  void singleReadWithoutTagsFieldSkipsTagQueries() {
    Pipeline pipeline = pipelineWithTasks(PIPELINE_FQN, 5);

    repository.setFields(pipeline, new Fields(Set.of("tasks")), RelationIncludes.fromInclude(null));

    verify(tagUsageDAO, never()).getTagsInternalByPrefix(anyString(), anyString());
    verify(tagUsageDAO, never()).getTagsByPrefix(anyString(), anyString(), anyBoolean());
    verify(tagUsageDAO, never()).getTags(anyString());
  }

  @Test
  void bulkReadWithTagsAndTasksBatchesTaskTagLookup() {
    Pipeline p1 = pipelineWithTasks("airflow.etl_1", 3);
    Pipeline p2 = pipelineWithTasks("airflow.etl_2", 3);
    List<Pipeline> pipelines = List.of(p1, p2);

    CollectionDAO.EntityRelationshipDAO relationshipDAO =
        mock(CollectionDAO.EntityRelationshipDAO.class);
    when(collectionDAO.relationshipDAO()).thenReturn(relationshipDAO);
    when(relationshipDAO.findFromBatch(anyList(), any(Integer.class))).thenReturn(List.of());
    doNothing().when(repository).fetchAndSetFields(anyList(), any(Fields.class));
    doNothing().when(repository).setInheritedFields(anyList(), any(Fields.class));
    doReturn(Map.of()).when(repository).batchFetchTags(anyList());

    String taggedTaskFqn = p2.getTasks().get(1).getFullyQualifiedName();
    CollectionDAO.TagUsageDAO.TagLabelWithFQNHash taggedTask =
        new CollectionDAO.TagUsageDAO.TagLabelWithFQNHash();
    taggedTask.setTargetFQNHash(FullyQualifiedName.buildHash(taggedTaskFqn));
    taggedTask.setTagFQN(PII_TAG);
    taggedTask.setSource(TagSource.CLASSIFICATION.ordinal());
    taggedTask.setLabelType(LabelType.MANUAL.ordinal());
    taggedTask.setState(State.CONFIRMED.ordinal());
    doReturn(List.of(taggedTask)).when(tagUsageDAO).getTagsInternalBatch(anyList());

    repository.setFieldsInBulk(new Fields(Set.of(Entity.FIELD_TAGS, "tasks")), pipelines);

    verify(tagUsageDAO, times(1)).getTagsInternalBatch(anyList());
    verify(tagUsageDAO, never()).getTags(anyString());
    assertEquals(1, p2.getTasks().get(1).getTags().size());
    assertEquals(PII_TAG, p2.getTasks().get(1).getTags().getFirst().getTagFQN());
  }

  private static Pipeline pipelineWithTasks(String pipelineFqn, int count) {
    List<Task> tasks =
        IntStream.range(0, count)
            .mapToObj(
                i ->
                    new Task()
                        .withName("task_" + i)
                        .withFullyQualifiedName(pipelineFqn + ".task_" + i))
            .toList();
    return new Pipeline()
        .withId(UUID.randomUUID())
        .withName("daily_etl")
        .withFullyQualifiedName(pipelineFqn)
        .withTasks(tasks);
  }

  private static void setEntityRepositoryField(Object target, String name, Object value)
      throws Exception {
    Field field = EntityRepository.class.getDeclaredField(name);
    field.setAccessible(true);
    field.set(target, value);
  }
}
