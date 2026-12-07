/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.TaskFormSchemaRepository;
import org.openmetadata.service.jdbi3.TaskRepository;

class SuggestionTypeRoutingTest {

  @ParameterizedTest
  @CsvSource({
    "Description,DescriptionSuggestion",
    "Tag,TagSuggestion",
    "TableConstraint,TableConstraintSuggestion",
    "tableconstraint,TableConstraintSuggestion"
  })
  void aSuggestionTypeMapsToItsSeededForm(String suggestionType, String expectedForm)
      throws Exception {
    TaskFormSchemaRepository repository = mock(TaskFormSchemaRepository.class, CALLS_REAL_METHODS);
    Method method =
        TaskFormSchemaRepository.class.getDeclaredMethod("getSuggestionSchemaName", Object.class);
    method.setAccessible(true);

    Object form = method.invoke(repository, Map.of("suggestionType", suggestionType));

    assertEquals(Optional.of(expectedForm), form);
  }

  @Test
  void theSeededTableConstraintFormIsASuggestionForm() throws Exception {
    try (InputStream stream =
        getClass()
            .getClassLoader()
            .getResourceAsStream("json/data/taskFormSchemas/TableConstraintSuggestion.json")) {
      Map<?, ?> form =
          JsonUtils.readValue(new String(stream.readAllBytes(), StandardCharsets.UTF_8), Map.class);

      assertEquals("TableConstraintSuggestion", form.get("name"));
      assertEquals("Suggestion", form.get("taskType"));
      assertEquals("MetadataUpdate", form.get("taskCategory"));
      assertTrue(form.toString().contains("suggestedValue"));
    }
  }

  @ParameterizedTest
  @CsvSource({
    "Description,EDIT_DESCRIPTION",
    "Tag,EDIT_TAGS",
    "Owner,EDIT_OWNERS",
    "Tier,EDIT_TIER",
    "Domain,EDIT_ALL",
    "CustomProperty,EDIT_CUSTOM_FIELDS",
    "TableConstraint,EDIT_ALL"
  })
  void approvingASuggestionNeedsTheOperationForItsType(
      String suggestionType, MetadataOperation expected) throws Exception {
    TaskRepository repository = mock(TaskRepository.class, CALLS_REAL_METHODS);
    Task task =
        new Task()
            .withId(UUID.randomUUID())
            .withType(TaskEntityType.Suggestion)
            .withPayload(
                Map.of("suggestionType", suggestionType, "fieldPath", "x", "suggestedValue", "y"));
    Method method = TaskRepository.class.getDeclaredMethod("getOperationForSuggestion", Task.class);
    method.setAccessible(true);

    assertEquals(expected, method.invoke(repository, task));
  }
}
