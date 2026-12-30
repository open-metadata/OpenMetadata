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
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.google.common.reflect.ClassPath;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.EntityReference;

/**
 * Every single {@link EntityReference} field an entity keeps in its stored JSON is either declared
 * in {@code getStoredParentReferences()}, so reads replace it with the current reference, or listed
 * here with the reason it is left as stored
 * (ADR:2026-11-27-stored-parent-references-are-resolved-on-read). A new stored reference fails
 * this test until someone decides which.
 */
class StoredReferenceDeclarationTest {

  private static final String REPOSITORY_PACKAGE = "org.openmetadata.service.jdbi3";

  private static final String READ_FRESH_BY_ITS_REPOSITORY =
      "the repository re-reads it from relationships on read, or clears it unless requested";
  private static final String ACTOR = "the user or bot that acted, recorded at write time";
  private static final String LINK_NOT_CONTAINER =
      "a configuration or link to a peer entity, not the entity's container";
  private static final String DEPRECATED_SINGLE_DOMAIN = "deprecated single domain, see domains";
  private static final String OWNED_OR_SNAPSHOT =
      "owned by this entity, or a point-in-time record of what it referred to";
  private static final String NOT_DECLARED_YET =
      "a parent kept as stored for now (ADR:2026-11-27-stored-parent-references-are-resolved-on-read)";

  private static final Map<String, String> LEFT_AS_STORED = new TreeMap<>();

  static {
    listed(
        READ_FRESH_BY_ITS_REPOSITORY,
        "APIEndpoint.service",
        "ContextFile.folder",
        "Directory.parent",
        "Directory.service",
        "Folder.parent",
        "Page.parent",
        "Report.service",
        "Spreadsheet.directory",
        "Spreadsheet.service",
        "StoredProcedure.database",
        "StoredProcedure.databaseSchema");
    listed(
        ACTOR,
        "AuditReport.requestedBy",
        "File.lastModifiedBy",
        "Query.triggeredBy",
        "Spreadsheet.lastModifiedBy",
        "Task.approvedBy");
    listed(
        LINK_NOT_CONTAINER,
        "AIApplication.primaryModel",
        "AIGovernanceFramework.forkedFrom",
        "ApiService.ingestionRunner",
        "App.ingestionRunner",
        "DashboardService.ingestionRunner",
        "DataInsightCustomChart.dashboard",
        "DataInsightCustomChart.owner",
        "Database.location",
        "DatabaseService.ingestionRunner",
        "DriveService.ingestionRunner",
        "EventSubscription.notificationTemplate",
        "IngestionPipeline.ingestionRunner",
        "LLMService.ingestionRunner",
        "McpService.ingestionRunner",
        "MessagingService.ingestionRunner",
        "MetadataService.ingestionRunner",
        "Metric.derivedFrom",
        "MlModelService.ingestionRunner",
        "OntologyChangeSet.reviewTask",
        "Persona.uiCustomization",
        "PipelineService.ingestionRunner",
        "Policy.location",
        "RelationshipType.inverse",
        "RelationshipType.replacedBy",
        "SearchService.ingestionRunner",
        "SecurityService.ingestionRunner",
        "StorageService.ingestionRunner",
        "Table.location",
        "TestSuite.ingestionRunner");
    listed(
        DEPRECATED_SINGLE_DOMAIN,
        "AIApplication.domain",
        "AIGovernancePolicy.domain",
        "LLMModel.domain",
        "McpServer.domain",
        "PromptTemplate.domain");
    listed(
        OWNED_OR_SNAPSHOT,
        "AuditReport.framework",
        "AuditReport.scopeTarget",
        "ContextMemory.parentMemory",
        "ContextMemory.primaryEntity",
        "ContextMemory.rootMemory",
        "ContextMemory.sourceEntity",
        "ContextMemory.sourceFile",
        "ContextMemory.supersededBy",
        "DataContract.testSuite",
        "Table.testSuite",
        "TestSuite.basicEntityReference",
        "TestSuite.executableEntityReference");
    listed(NOT_DECLARED_YET, "ContextFileContent.contextFile", "PromptTemplate.parentTemplate");
  }

  private static void listed(String reason, String... fields) {
    for (String field : fields) {
      LEFT_AS_STORED.put(field, reason);
    }
  }

  @Test
  void everyStoredReferenceIsDeclaredOrListed() throws IOException, ReflectiveOperationException {
    final Map<String, String> undecided = new TreeMap<>();
    for (Class<? extends EntityRepository<?>> repository : concreteRepositories()) {
      undecidedReferences(repository).forEach(field -> undecided.put(field, ""));
    }
    LEFT_AS_STORED.keySet().forEach(undecided::remove);
    assertEquals(
        Map.of(),
        undecided,
        "Declare these in getStoredParentReferences() or list them with a reason");
  }

  @Test
  void everyListedReferenceIsStillStored() throws IOException, ReflectiveOperationException {
    final Set<String> stored = new TreeSet<>();
    for (Class<? extends EntityRepository<?>> repository : concreteRepositories()) {
      stored.addAll(undecidedReferences(repository));
    }
    final Set<String> stale = new TreeSet<>(LEFT_AS_STORED.keySet());
    stale.removeAll(stored);
    assertEquals(Set.of(), stale, "These listed references are no longer stored or now declared");
  }

  @SuppressWarnings("unchecked")
  private static List<Class<? extends EntityRepository<?>>> concreteRepositories()
      throws IOException {
    final List<Class<? extends EntityRepository<?>>> repositories = new ArrayList<>();
    for (ClassPath.ClassInfo info :
        ClassPath.from(EntityRepository.class.getClassLoader())
            .getTopLevelClasses(REPOSITORY_PACKAGE)) {
      final Class<?> type = info.load();
      if (EntityRepository.class.isAssignableFrom(type)
          && type != EntityRepository.class
          && !Modifier.isAbstract(type.getModifiers())) {
        repositories.add((Class<? extends EntityRepository<?>>) type);
      }
    }
    return repositories;
  }

  /** Stored, undeclared references of one repository's entity, as {@code Entity.field}. */
  private static Set<String> undecidedReferences(Class<? extends EntityRepository<?>> repository)
      throws ReflectiveOperationException {
    final Class<?> entityClass = entityClassOf(repository);
    // Built without its constructor (no DAOs needed): only its declarations are read.
    final EntityRepository<?> instance = mock(repository, CALLS_REAL_METHODS);
    final Set<String> stripped = new HashSet<>(fieldsStoredAsRelationships());
    final List<String> extra = instance.getFieldsStrippedFromStorageJson();
    if (extra != null) {
      stripped.addAll(extra);
    }
    final Set<String> declared = declaredFields(instance, entityClass);
    final Set<String> undecided = new TreeSet<>();
    for (Field field : referenceFields(entityClass)) {
      final String name = jsonName(field);
      if (!stripped.contains(name) && !declared.contains(name)) {
        undecided.add("%s.%s".formatted(entityClass.getSimpleName(), name));
      }
    }
    return undecided;
  }

  /** Each declared getter is run on an entity whose reference fields hold distinct markers. */
  @SuppressWarnings({"unchecked", "rawtypes"})
  private static Set<String> declaredFields(EntityRepository<?> instance, Class<?> entityClass)
      throws ReflectiveOperationException {
    final Object probe = entityClass.getDeclaredConstructor().newInstance();
    final Map<UUID, String> markers = new TreeMap<>();
    for (Field field : referenceFields(entityClass)) {
      final UUID marker = UUID.randomUUID();
      field.setAccessible(true);
      field.set(probe, new EntityReference().withId(marker));
      markers.put(marker, jsonName(field));
    }
    final Set<String> declared = new TreeSet<>();
    for (EntityRepository.StoredParentReference parent :
        (List<EntityRepository.StoredParentReference>)
            (List) instance.getStoredParentReferences()) {
      final EntityReference returned = (EntityReference) parent.getter().apply(probe);
      if (returned != null) {
        declared.add(markers.get(returned.getId()));
      }
    }
    return declared;
  }

  private static List<Field> referenceFields(Class<?> entityClass) {
    final List<Field> fields = new ArrayList<>();
    for (Field field : entityClass.getDeclaredFields()) {
      if (field.getType() == EntityReference.class && !Modifier.isStatic(field.getModifiers())) {
        fields.add(field);
      }
    }
    return fields;
  }

  private static String jsonName(Field field) {
    final JsonProperty property = field.getAnnotation(JsonProperty.class);
    return property == null ? field.getName() : property.value();
  }

  private static Class<?> entityClassOf(Class<?> repository) {
    Type type = repository.getGenericSuperclass();
    while (!(type instanceof ParameterizedType parameterized
        && parameterized.getActualTypeArguments()[0] instanceof Class<?>)) {
      type =
          ((Class<?>) (type instanceof ParameterizedType p ? p.getRawType() : type))
              .getGenericSuperclass();
    }
    return (Class<?>) ((ParameterizedType) type).getActualTypeArguments()[0];
  }

  @SuppressWarnings("unchecked")
  private static List<String> fieldsStoredAsRelationships() throws ReflectiveOperationException {
    final Field field = EntityRepository.class.getDeclaredField("FIELDS_STORED_AS_RELATIONSHIPS");
    field.setAccessible(true);
    return (List<String>) field.get(null);
  }
}
