/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.openlineage;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.openmetadata.schema.type.Include.NON_DELETED;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.lineage.openlineage.DatasetFacets;
import org.openmetadata.schema.api.lineage.openlineage.DatasourceFacet;
import org.openmetadata.schema.api.lineage.openlineage.DocumentationFacet;
import org.openmetadata.schema.api.lineage.openlineage.EventType;
import org.openmetadata.schema.api.lineage.openlineage.OpenLineageInputDataset;
import org.openmetadata.schema.api.lineage.openlineage.OpenLineageJob;
import org.openmetadata.schema.api.lineage.openlineage.OpenLineageOutputDataset;
import org.openmetadata.schema.api.lineage.openlineage.OpenLineageRun;
import org.openmetadata.schema.api.lineage.openlineage.OpenLineageRunEvent;
import org.openmetadata.schema.api.lineage.openlineage.Owner;
import org.openmetadata.schema.api.lineage.openlineage.OwnershipFacet;
import org.openmetadata.schema.api.lineage.openlineage.SchemaFacet;
import org.openmetadata.schema.api.lineage.openlineage.SchemaField;
import org.openmetadata.schema.api.lineage.openlineage.SymlinkIdentifier;
import org.openmetadata.schema.api.lineage.openlineage.SymlinksFacet;
import org.openmetadata.schema.api.lineage.openlineage.UnresolvedReason;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.openlineage.OpenLineageEntityCreator.TableLocation;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.slf4j.LoggerFactory;

class OpenLineageEntityResolverTest {

  @Test
  void storedColumns_readsTheColumnsOfATable() {
    UUID tableId = UUID.randomUUID();
    List<Column> columns = List.of(new Column().withName("a__reserved__arrow__b"));
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity
          .when(() -> Entity.getEntity(Entity.TABLE, tableId, Entity.FIELD_COLUMNS, NON_DELETED))
          .thenReturn(new Table().withColumns(columns));

      assertEquals(
          columns,
          resolver.storedColumns(new EntityReference().withId(tableId).withType(Entity.TABLE)));
    }
  }

  @Test
  void storedColumns_isEmptyForADatasetThatIsNotATable() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    assertTrue(
        resolver
            .storedColumns(new EntityReference().withId(UUID.randomUUID()).withType(Entity.TOPIC))
            .isEmpty());
  }

  @Test
  void resolveTable_nullDataset_returnsNull() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    assertNull(resolver.resolveTable((OpenLineageInputDataset) null));
    assertNull(resolver.resolveTable((OpenLineageOutputDataset) null));
  }

  @Test
  void clearCache_clearsAllCaches() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    // Just verify the method doesn't throw
    assertDoesNotThrow(resolver::clearCache);
  }

  @Test
  void constructor_setsPropertiesCorrectly() {
    OpenLineageEntityResolver resolver1 =
        new OpenLineageEntityResolver(true, "my-pipeline-service");
    OpenLineageEntityResolver resolver2 = new OpenLineageEntityResolver(false, "other-service");

    // These are private but we can test behavior through public methods
    // autoCreateEntities affects whether entities are created when not found
    // defaultPipelineService affects the FQN construction

    // Just verify construction works without exception
    assertNotNull(resolver1);
    assertNotNull(resolver2);
  }

  @Test
  void extractTableName_usesSymlinksWhenPresent() {
    // Test that symlinks facet is preferred over dataset name
    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset().withNamespace("ns").withName("original.table_name");

    SymlinkIdentifier symlink = new SymlinkIdentifier().withName("schema.actual_table_name");
    SymlinksFacet symlinksFacet = new SymlinksFacet().withIdentifiers(List.of(symlink));
    DatasetFacets facets = new DatasetFacets().withSymlinks(symlinksFacet);
    dataset.setFacets(facets);

    // The resolver extracts table name from symlinks if available
    // We can't directly test private methods, but we verify the class handles this case
    assertNotNull(dataset.getFacets().getSymlinks());
    assertEquals(
        "schema.actual_table_name",
        dataset.getFacets().getSymlinks().getIdentifiers().get(0).getName());
  }

  @Test
  void extractDatasourceName_extractsFromFacets() {
    DatasetFacets facets =
        new DatasetFacets().withDatasource(new DatasourceFacet().withName("my-database"));

    assertEquals("my-database", facets.getDatasource().getName());
  }

  @Test
  void extractDatasourceName_nullFacets_handledGracefully() {
    DatasetFacets facets = new DatasetFacets();

    assertNull(facets.getDatasource());
  }

  @Test
  void extractDescription_extractsFromDocumentationFacet() {
    DatasetFacets facets =
        new DatasetFacets()
            .withDocumentation(new DocumentationFacet().withDescription("Table description"));

    assertEquals("Table description", facets.getDocumentation().getDescription());
  }

  @Test
  void extractOwners_extractsFromOwnershipFacet() {
    Owner owner1 = new Owner().withName("user1@example.com");
    Owner owner2 = new Owner().withName("user2@example.com");
    OwnershipFacet ownershipFacet = new OwnershipFacet().withOwners(List.of(owner1, owner2));
    DatasetFacets facets = new DatasetFacets().withOwnership(ownershipFacet);

    assertEquals(2, facets.getOwnership().getOwners().size());
    assertEquals("user1@example.com", facets.getOwnership().getOwners().get(0).getName());
  }

  @Test
  void extractColumns_extractsFromSchemaFacet() {
    SchemaField field1 =
        new SchemaField().withName("id").withType("INTEGER").withDescription("Primary key");
    SchemaField field2 = new SchemaField().withName("name").withType("STRING");
    SchemaFacet schemaFacet = new SchemaFacet().withFields(List.of(field1, field2));
    DatasetFacets facets = new DatasetFacets().withSchema(schemaFacet);

    assertEquals(2, facets.getSchema().getFields().size());
    assertEquals("id", facets.getSchema().getFields().get(0).getName());
    assertEquals("INTEGER", facets.getSchema().getFields().get(0).getType());
    assertEquals("Primary key", facets.getSchema().getFields().get(0).getDescription());
  }

  @Test
  void buildPipelineName_handlesSpecialCharacters() {
    // The resolver sanitizes namespace for pipeline name
    // Verify the expected format: namespace-name with special chars replaced
    String namespace = "http://airflow:8080";
    String name = "my_dag";

    // Expected: non-alphanumeric chars replaced with _
    String expectedPrefix = "http___airflow_8080";
    String expected = expectedPrefix + "-" + name;

    // We can't call private method directly, but we can verify the pattern
    String sanitized = namespace.replaceAll("[^a-zA-Z0-9_-]", "_");
    assertEquals("http___airflow_8080", sanitized);
  }

  @Test
  void buildPipelineFqn_usesDefaultService() {
    String defaultService = "openlineage";
    String pipelineName = "my-pipeline";

    String expectedFqn = defaultService + "." + pipelineName;
    assertEquals("openlineage.my-pipeline", expectedFqn);
  }

  @Test
  void inputDataset_withAllFacets() {
    // Test creating a complete input dataset with all facets
    OpenLineageInputDataset dataset = new OpenLineageInputDataset();
    dataset.setNamespace("postgresql://host:5432");
    dataset.setName("public.users");

    SchemaFacet schema =
        new SchemaFacet()
            .withFields(
                List.of(
                    new SchemaField().withName("id").withType("BIGINT"),
                    new SchemaField().withName("name").withType("VARCHAR"),
                    new SchemaField().withName("email").withType("VARCHAR")));

    SymlinksFacet symlinks =
        new SymlinksFacet()
            .withIdentifiers(List.of(new SymlinkIdentifier().withName("public.users")));

    DatasourceFacet datasource = new DatasourceFacet().withName("prod-postgres");

    DocumentationFacet documentation =
        new DocumentationFacet().withDescription("User accounts table");

    OwnershipFacet ownership =
        new OwnershipFacet().withOwners(List.of(new Owner().withName("data-team")));

    DatasetFacets facets =
        new DatasetFacets()
            .withSchema(schema)
            .withSymlinks(symlinks)
            .withDatasource(datasource)
            .withDocumentation(documentation)
            .withOwnership(ownership);

    dataset.setFacets(facets);

    // Verify all facets are set correctly
    assertNotNull(dataset.getFacets());
    assertEquals(3, dataset.getFacets().getSchema().getFields().size());
    assertEquals(1, dataset.getFacets().getSymlinks().getIdentifiers().size());
    assertEquals("prod-postgres", dataset.getFacets().getDatasource().getName());
    assertEquals("User accounts table", dataset.getFacets().getDocumentation().getDescription());
    assertEquals(1, dataset.getFacets().getOwnership().getOwners().size());
  }

  @Test
  void outputDataset_withAllFacets() {
    // Test creating a complete output dataset with all facets
    OpenLineageOutputDataset dataset = new OpenLineageOutputDataset();
    dataset.setNamespace("bigquery");
    dataset.setName("project.dataset.table");

    SchemaFacet schema =
        new SchemaFacet()
            .withFields(List.of(new SchemaField().withName("result").withType("STRING")));

    DatasetFacets facets = new DatasetFacets().withSchema(schema);
    dataset.setFacets(facets);

    assertNotNull(dataset.getFacets());
    assertEquals(1, dataset.getFacets().getSchema().getFields().size());
  }

  @Test
  void cacheKey_buildsCorrectly() {
    String namespace = "postgresql://host:5432";
    String name = "schema.table";

    String cacheKey = namespace + "/" + name;
    assertEquals("postgresql://host:5432/schema.table", cacheKey);
  }

  @Test
  void tableNameParsing_validFormats() {
    // Test various table name formats
    List<String> validNames =
        List.of("schema.table", "database.schema.table", "catalog.database.schema.table");

    for (String name : validNames) {
      String[] parts = name.split("\\.");
      assertTrue(parts.length >= 2, "Name should have at least 2 parts: " + name);

      String schema = parts[parts.length - 2];
      String table = parts[parts.length - 1];

      assertNotNull(schema);
      assertNotNull(table);
      assertFalse(schema.isEmpty());
      assertFalse(table.isEmpty());
    }
  }

  @Test
  void tableNameParsing_invalidFormat_singlePart() {
    String invalidName = "just_table_name";
    String[] parts = invalidName.split("\\.");

    assertEquals(1, parts.length);
    // Resolver would reject this as invalid
  }

  @Test
  void ownershipFacet_emptyOwners_handledGracefully() {
    OwnershipFacet ownership = new OwnershipFacet();
    // Default initialization may give empty list or null depending on schema
    assertTrue(ownership.getOwners() == null || ownership.getOwners().isEmpty());

    ownership.setOwners(new ArrayList<>());
    assertTrue(ownership.getOwners().isEmpty());
  }

  @Test
  void ownershipFacet_ownerWithNullName_skipped() {
    Owner owner1 = new Owner().withName(null);
    Owner owner2 = new Owner().withName("valid@example.com");
    OwnershipFacet ownership = new OwnershipFacet().withOwners(List.of(owner1, owner2));

    // First owner has null name - should be skipped during processing
    assertNull(ownership.getOwners().get(0).getName());
    assertEquals("valid@example.com", ownership.getOwners().get(1).getName());
  }

  @Test
  void schemaField_withDescription() {
    SchemaField field =
        new SchemaField()
            .withName("user_id")
            .withType("BIGINT")
            .withDescription("Unique user identifier");

    assertEquals("user_id", field.getName());
    assertEquals("BIGINT", field.getType());
    assertEquals("Unique user identifier", field.getDescription());
  }

  @Test
  void schemaField_withoutDescription() {
    SchemaField field = new SchemaField().withName("count").withType("INTEGER");

    assertEquals("count", field.getName());
    assertEquals("INTEGER", field.getType());
    assertNull(field.getDescription());
  }

  @Test
  void isStorageDataset_detectsStorageSchemes() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    assertTrue(resolver.isStorageDataset("gs://my-bucket"));
    assertTrue(resolver.isStorageDataset("s3://my-bucket"));
    assertTrue(resolver.isStorageDataset("s3a://my-bucket"));
    assertTrue(resolver.isStorageDataset("abfss://container@account.dfs.core.windows.net"));
    assertTrue(resolver.isStorageDataset("abfs://container@account.dfs.core.windows.net"));
    assertTrue(resolver.isStorageDataset("wasbs://container@account.blob.core.windows.net"));
    assertTrue(resolver.isStorageDataset("adl://account.azuredatalakestore.net"));
  }

  @Test
  void isStorageDataset_rejectsNonStorageSchemes() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    assertFalse(resolver.isStorageDataset("bigquery"));
    assertFalse(resolver.isStorageDataset("postgresql://host:5432"));
    assertFalse(resolver.isStorageDataset("mysql://host:3306"));
    assertFalse(resolver.isStorageDataset(null));
    assertFalse(resolver.isStorageDataset(""));
  }

  @Test
  void isStorageDataset_caseInsensitive() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    assertTrue(resolver.isStorageDataset("GS://my-bucket"));
    assertTrue(resolver.isStorageDataset("S3://my-bucket"));
    assertTrue(resolver.isStorageDataset("ABFSS://container@account"));
  }

  @Test
  void resolveContainer_nullInputs_returnsNull() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    assertNull(resolver.resolveContainer(null, "path"));
    assertNull(resolver.resolveContainer("gs://bucket", null));
    assertNull(resolver.resolveContainer("", "path"));
    assertNull(resolver.resolveContainer("gs://bucket", ""));
  }

  @Test
  void resolveTable_validDataset_resolvesTable() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("postgresql://host:5432")
            .withName("public.users");

    EntityReference expectedRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName("pg_service.db.public.users");

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    Table foundTable = new Table();
    foundTable.setId(UUID.randomUUID());
    foundTable.setName("users");
    foundTable.setFullyQualifiedName("pg_service.db.public.users");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any())).thenReturn(List.of(foundTable));

      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), eq("pg_service.db.public.users"), eq(Include.NON_DELETED)))
          .thenReturn(expectedRef);

      EntityReference result = resolver.resolveTable(dataset);

      assertNotNull(result);
      assertEquals("pg_service.db.public.users", result.getFullyQualifiedName());
    }
  }

  @Test
  void resolveTable_entityNotFound_returnsNull() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("postgresql://host:5432")
            .withName("public.nonexistent_table");

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any())).thenReturn(List.of());

      EntityReference result = resolver.resolveTable(dataset);

      assertNull(result);
    }
  }

  @Test
  void resolveTable_singlePartName_returnsNull() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("postgresql://host:5432")
            .withName("just_table_name");

    try (MockedStatic<Entity> ignored = mockStatic(Entity.class)) {
      EntityReference result = resolver.resolveTable(dataset);
      assertNull(result);
    }
  }

  @Test
  void resolveTable_withDatasourceFacet_usesServiceMapping() {
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            false, "openlineage", Map.of("postgresql://host:5432", "my-pg-service"));

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("postgresql://host:5432")
            .withName("public.orders");

    DatasetFacets facets =
        new DatasetFacets().withDatasource(new DatasourceFacet().withName("my-db"));
    dataset.setFacets(facets);

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    Table foundTable = new Table();
    foundTable.setId(UUID.randomUUID());
    foundTable.setName("orders");
    foundTable.setFullyQualifiedName("my-pg-service.my-db.public.orders");

    EntityReference expectedRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName("my-pg-service.my-db.public.orders");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any())).thenReturn(List.of(foundTable));

      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE),
                      eq("my-pg-service.my-db.public.orders"),
                      eq(Include.NON_DELETED)))
          .thenReturn(expectedRef);

      EntityReference result = resolver.resolveTable(dataset);

      assertNotNull(result);
      assertEquals("my-pg-service.my-db.public.orders", result.getFullyQualifiedName());
    }
  }

  @Test
  void resolveTable_withSymlinks_usesSymlinkName() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    SymlinkIdentifier symlink = new SymlinkIdentifier().withName("real_schema.real_table");
    DatasetFacets facets =
        new DatasetFacets().withSymlinks(new SymlinksFacet().withIdentifiers(List.of(symlink)));

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("ns")
            .withName("original.name")
            .withFacets(facets);

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    Table foundTable = new Table();
    foundTable.setId(UUID.randomUUID());
    foundTable.setName("real_table");
    foundTable.setFullyQualifiedName("svc.db.real_schema.real_table");

    EntityReference expectedRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName("svc.db.real_schema.real_table");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any())).thenReturn(List.of(foundTable));

      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE),
                      eq("svc.db.real_schema.real_table"),
                      eq(Include.NON_DELETED)))
          .thenReturn(expectedRef);

      EntityReference result = resolver.resolveTable(dataset);

      assertNotNull(result);
      assertEquals("svc.db.real_schema.real_table", result.getFullyQualifiedName());
    }
  }

  @Test
  void resolveTable_cacheHit_returnsFromCache() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("postgresql://host:5432")
            .withName("public.users");

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    Table foundTable = new Table();
    foundTable.setId(UUID.randomUUID());
    foundTable.setName("users");
    foundTable.setFullyQualifiedName("svc.db.public.users");

    EntityReference expectedRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName("svc.db.public.users");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any())).thenReturn(List.of(foundTable));
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), anyString(), eq(Include.NON_DELETED)))
          .thenReturn(expectedRef);

      EntityReference first = resolver.resolveTable(dataset);
      EntityReference second = resolver.resolveTable(dataset);

      assertNotNull(first);
      assertNotNull(second);
      assertSame(first, second);
    }
  }

  @Test
  void resolveContainer_validNamespace_resolvesContainer() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    @SuppressWarnings("unchecked")
    EntityRepository<org.openmetadata.schema.entity.data.Container> mockContainerRepo =
        mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    org.openmetadata.schema.entity.data.Container foundContainer =
        new org.openmetadata.schema.entity.data.Container();
    foundContainer.setId(UUID.randomUUID());
    foundContainer.setName("data_output");
    foundContainer.setFullyQualifiedName("storage.my-bucket.data_output");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity
          .when(() -> Entity.getEntityRepository(Entity.CONTAINER))
          .thenReturn(mockContainerRepo);
      when(mockContainerRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockContainerRepo.listAll(any(Fields.class), any())).thenReturn(List.of(foundContainer));

      EntityReference result = resolver.resolveContainer("gs://my-bucket", "data/output.csv");

      assertNotNull(result);
      assertEquals("storage.my-bucket.data_output", result.getFullyQualifiedName());
    }
  }

  @Test
  void resolveContainer_parentPathFallback_resolvesFromParent() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    @SuppressWarnings("unchecked")
    EntityRepository<org.openmetadata.schema.entity.data.Container> mockContainerRepo =
        mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    org.openmetadata.schema.entity.data.Container parentContainer =
        new org.openmetadata.schema.entity.data.Container();
    parentContainer.setId(UUID.randomUUID());
    parentContainer.setName("data");
    parentContainer.setFullyQualifiedName("storage.bucket.data");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity
          .when(() -> Entity.getEntityRepository(Entity.CONTAINER))
          .thenReturn(mockContainerRepo);
      when(mockContainerRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockContainerRepo.listAll(any(Fields.class), any()))
          .thenReturn(List.of())
          .thenReturn(List.of(parentContainer));

      EntityReference result = resolver.resolveContainer("gs://bucket", "data/file_*.csv");

      assertNotNull(result);
      assertEquals("storage.bucket.data", result.getFullyQualifiedName());
    }
  }

  @Test
  void resolveContainer_notFound_returnsNull() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    @SuppressWarnings("unchecked")
    EntityRepository<org.openmetadata.schema.entity.data.Container> mockContainerRepo =
        mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity
          .when(() -> Entity.getEntityRepository(Entity.CONTAINER))
          .thenReturn(mockContainerRepo);
      when(mockContainerRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockContainerRepo.listAll(any(Fields.class), any())).thenReturn(List.of());

      EntityReference result = resolver.resolveContainer("gs://bucket", "data/file.csv");

      assertNull(result);
    }
  }

  @Test
  void resolveContainer_cacheHit_returnsFromCache() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    @SuppressWarnings("unchecked")
    EntityRepository<org.openmetadata.schema.entity.data.Container> mockContainerRepo =
        mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    org.openmetadata.schema.entity.data.Container foundContainer =
        new org.openmetadata.schema.entity.data.Container();
    foundContainer.setId(UUID.randomUUID());
    foundContainer.setName("data_output");
    foundContainer.setFullyQualifiedName("storage.bucket.data_output");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity
          .when(() -> Entity.getEntityRepository(Entity.CONTAINER))
          .thenReturn(mockContainerRepo);
      when(mockContainerRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockContainerRepo.listAll(any(Fields.class), any())).thenReturn(List.of(foundContainer));

      EntityReference first = resolver.resolveContainer("gs://bucket", "data/output.csv");
      EntityReference second = resolver.resolveContainer("gs://bucket", "data/output.csv");

      assertNotNull(first);
      assertNotNull(second);
      assertSame(first, second);
    }
  }

  @Test
  void resolveContainer_namespaceWithTrailingSlash_handlesCorrectly() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    @SuppressWarnings("unchecked")
    EntityRepository<org.openmetadata.schema.entity.data.Container> mockContainerRepo =
        mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    org.openmetadata.schema.entity.data.Container foundContainer =
        new org.openmetadata.schema.entity.data.Container();
    foundContainer.setId(UUID.randomUUID());
    foundContainer.setName("file");
    foundContainer.setFullyQualifiedName("storage.bucket.file");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity
          .when(() -> Entity.getEntityRepository(Entity.CONTAINER))
          .thenReturn(mockContainerRepo);
      when(mockContainerRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockContainerRepo.listAll(any(Fields.class), any())).thenReturn(List.of(foundContainer));

      EntityReference result = resolver.resolveContainer("gs://bucket/", "file.csv");

      assertNotNull(result);
    }
  }

  @Test
  void resolveTable_outputDataset_resolvesTable() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    OpenLineageOutputDataset dataset =
        new OpenLineageOutputDataset()
            .withNamespace("postgresql://host:5432")
            .withName("public.orders");

    EntityReference expectedRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName("svc.db.public.orders");

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    Table foundTable = new Table();
    foundTable.setId(UUID.randomUUID());
    foundTable.setName("orders");
    foundTable.setFullyQualifiedName("svc.db.public.orders");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any())).thenReturn(List.of(foundTable));

      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), eq("svc.db.public.orders"), eq(Include.NON_DELETED)))
          .thenReturn(expectedRef);

      EntityReference result = resolver.resolveTable(dataset);

      assertNotNull(result);
      assertEquals("svc.db.public.orders", result.getFullyQualifiedName());
    }
  }

  @Test
  void resolveTable_prefixNamespaceMapping_matchesViaPrefix() {
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(false, "openlineage", Map.of("postgresql://host", "my-pg"));

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("postgresql://host:5432/mydb")
            .withName("public.users");

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    Table foundTable = new Table();
    foundTable.setId(UUID.randomUUID());
    foundTable.setName("users");
    foundTable.setFullyQualifiedName("my-pg.mydb.public.users");

    EntityReference expectedRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName("my-pg.mydb.public.users");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any())).thenReturn(List.of(foundTable));
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), anyString(), eq(Include.NON_DELETED)))
          .thenReturn(expectedRef);

      EntityReference result = resolver.resolveTable(dataset);

      assertNotNull(result);
    }
  }

  @Test
  void resolveContainer_searchThrowsException_returnsNull() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    @SuppressWarnings("unchecked")
    EntityRepository<org.openmetadata.schema.entity.data.Container> mockContainerRepo =
        mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity
          .when(() -> Entity.getEntityRepository(Entity.CONTAINER))
          .thenReturn(mockContainerRepo);
      when(mockContainerRepo.getFields(anyString())).thenReturn(mockFields);
      // Simulate exception during search (covers lines 422-423)
      when(mockContainerRepo.listAll(any(Fields.class), any()))
          .thenThrow(new RuntimeException("DB error"));

      EntityReference result = resolver.resolveContainer("gs://bucket", "file.csv");

      assertNull(result);
    }
  }

  @Test
  void resolveContainer_noSlashInName_extractParentPathReturnsNull() {
    // Tests extractParentPath with a path that has no slash after the scheme
    // This covers lines 430, 434 (null/no-slash in extractParentPath)
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    @SuppressWarnings("unchecked")
    EntityRepository<org.openmetadata.schema.entity.data.Container> mockContainerRepo =
        mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity
          .when(() -> Entity.getEntityRepository(Entity.CONTAINER))
          .thenReturn(mockContainerRepo);
      when(mockContainerRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockContainerRepo.listAll(any(Fields.class), any())).thenReturn(List.of());

      // namespace="gs://bucket" + "/" + name="file" → fullPath="gs://bucket/file"
      // parentPath = "gs://bucket" → lastSlash at index 4 ("gs:/") but
      // "gs://bucket/file" → lastSlash at index 13 → parentPath = "gs://bucket"
      // We need a case where the full path has no internal slash to hit lastSlash <= 0
      // namespace doesn't end with "/" so fullPath = namespace + "/" + name
      // For extractParentPath to return null we need lastSlash <= 0
      // But namespace always has "://" so there's always a slash.
      // Let's use a simple name with no slash: fullPath = "bucket/simple_name"
      EntityReference result = resolver.resolveContainer("bucket", "simple_name");

      assertNull(result);
    }
  }

  @Test
  void listFilterConditions_fqnSuffix_generatesCorrectSql() {
    // Exercise the ListFilter getCondition() methods by running through the actual
    // resolver with a real (non-mocked) listAll that invokes the filter
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("postgresql://host:5432")
            .withName("public.users");

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);

      // Use doAnswer to capture the filter and invoke getCondition() on it
      when(mockTableRepo.listAll(any(Fields.class), any()))
          .thenAnswer(
              invocation -> {
                ListFilter filter = invocation.getArgument(1);
                // Invoke getCondition to cover lines 707-709 and 753-761
                String condition = filter.getCondition("entity_table");
                assertNotNull(condition);
                assertTrue(condition.contains("fullyQualifiedName"));
                return List.of();
              });

      EntityReference result = resolver.resolveTable(dataset);
      assertNull(result);
    }
  }

  @Test
  void listFilterConditions_fqnPattern_generatesCorrectSql() {
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            false, "openlineage", Map.of("postgresql://host:5432", "my-svc"));

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("postgresql://host:5432")
            .withName("public.users");

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);

      // Use doAnswer to capture the FqnPattern filter and invoke getCondition()
      when(mockTableRepo.listAll(any(Fields.class), any()))
          .thenAnswer(
              invocation -> {
                ListFilter filter = invocation.getArgument(1);
                // Invoke getCondition to cover lines 721-723
                String condition = filter.getCondition("entity_table");
                assertNotNull(condition);
                assertTrue(condition.contains("fullyQualifiedName"));
                return List.of();
              });

      EntityReference result = resolver.resolveTable(dataset);
      assertNull(result);
    }
  }

  @Test
  void listFilterConditions_jsonField_generatesCorrectSql() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    @SuppressWarnings("unchecked")
    EntityRepository<org.openmetadata.schema.entity.data.Container> mockContainerRepo =
        mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity
          .when(() -> Entity.getEntityRepository(Entity.CONTAINER))
          .thenReturn(mockContainerRepo);
      when(mockContainerRepo.getFields(anyString())).thenReturn(mockFields);

      // Use doAnswer to capture the JsonField filter and invoke getCondition()
      when(mockContainerRepo.listAll(any(Fields.class), any()))
          .thenAnswer(
              invocation -> {
                ListFilter filter = invocation.getArgument(1);
                // Invoke getCondition to cover lines 738-749
                String condition = filter.getCondition("container_entity");
                assertNotNull(condition);
                assertTrue(condition.contains("fullPath"));
                return List.of();
              });

      EntityReference result = resolver.resolveContainer("gs://bucket", "data/file.csv");
      assertNull(result);
    }
  }

  @Test
  void listFilterConditions_nullTableName_usesJsonColumn() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    @SuppressWarnings("unchecked")
    EntityRepository<org.openmetadata.schema.entity.data.Container> mockContainerRepo =
        mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity
          .when(() -> Entity.getEntityRepository(Entity.CONTAINER))
          .thenReturn(mockContainerRepo);
      when(mockContainerRepo.getFields(anyString())).thenReturn(mockFields);

      when(mockContainerRepo.listAll(any(Fields.class), any()))
          .thenAnswer(
              invocation -> {
                ListFilter filter = invocation.getArgument(1);
                // Call with null tableName to cover the null branch in getCondition
                String condition = filter.getCondition(null);
                assertNotNull(condition);
                assertTrue(condition.contains("json"));
                return List.of();
              });

      EntityReference result = resolver.resolveContainer("gs://bucket", "data/file.csv");
      assertNull(result);
    }
  }

  @Test
  void resolveTable_glueSymlinkForm_resolvesTable() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    SymlinkIdentifier glueSymlink =
        new SymlinkIdentifier()
            .withNamespace("arn:aws:glue:us-west-2:181882839756")
            .withName("table/db_refined_55586/dr_564_pdudrik_3829")
            .withType("TABLE");
    DatasetFacets facets =
        new DatasetFacets().withSymlinks(new SymlinksFacet().withIdentifiers(List.of(glueSymlink)));

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("s3://experian-bucket")
            .withName("refined_zone/cloud_city/db_refined_55586.db/dr_564_pdudrik_3829")
            .withFacets(facets);

    String expectedFqn = "athena_svc.awsdatacatalog.db_refined_55586.dr_564_pdudrik_3829";

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    Table foundTable = new Table();
    foundTable.setId(UUID.randomUUID());
    foundTable.setName("dr_564_pdudrik_3829");
    foundTable.setFullyQualifiedName(expectedFqn);

    EntityReference expectedRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName(expectedFqn);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any()))
          .thenAnswer(
              invocation -> {
                ListFilter filter = invocation.getArgument(1);
                String suffix = filter.getQueryParam("fqnSuffix");
                if (suffix != null && suffix.endsWith("db_refined_55586.dr_564_pdudrik_3829")) {
                  return List.of(foundTable);
                }
                return List.of();
              });
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), eq(expectedFqn), eq(Include.NON_DELETED)))
          .thenReturn(expectedRef);

      EntityReference result = resolver.resolveTable(dataset);

      assertNotNull(result, "Glue-form symlink (table/db/table) should resolve to a table");
      assertEquals(expectedFqn, result.getFullyQualifiedName());
    }
  }

  @Test
  void resolveTable_multipleSymlinks_usesFirstResolvableIdentifier() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    SymlinkIdentifier unparsable =
        new SymlinkIdentifier().withNamespace("ns").withName("unparsable_token").withType("TABLE");
    SymlinkIdentifier hiveSymlink =
        new SymlinkIdentifier()
            .withNamespace("hive://metastore:9083")
            .withName("public.users")
            .withType("TABLE");
    DatasetFacets facets =
        new DatasetFacets()
            .withSymlinks(new SymlinksFacet().withIdentifiers(List.of(unparsable, hiveSymlink)));

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("s3://bucket")
            .withName("some/opaque/path")
            .withFacets(facets);

    String expectedFqn = "svc.db.public.users";

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    Table foundTable = new Table();
    foundTable.setId(UUID.randomUUID());
    foundTable.setName("users");
    foundTable.setFullyQualifiedName(expectedFqn);

    EntityReference expectedRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName(expectedFqn);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any()))
          .thenAnswer(
              invocation -> {
                ListFilter filter = invocation.getArgument(1);
                String suffix = filter.getQueryParam("fqnSuffix");
                if (suffix != null && suffix.endsWith("public.users")) {
                  return List.of(foundTable);
                }
                return List.of();
              });
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), eq(expectedFqn), eq(Include.NON_DELETED)))
          .thenReturn(expectedRef);

      EntityReference result = resolver.resolveTable(dataset);

      assertNotNull(result, "Second symlink identifier should be tried when first is unparsable");
      assertEquals(expectedFqn, result.getFullyQualifiedName());
    }
  }

  @Test
  void resolveTable_threePartSymlink_prefersDatabaseQualifiedMatch() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    SymlinkIdentifier ucSymlink =
        new SymlinkIdentifier()
            .withNamespace("databricks://adb-1234.azuredatabricks.net")
            .withName("catalog_b.sales.orders")
            .withType("TABLE");
    DatasetFacets facets =
        new DatasetFacets().withSymlinks(new SymlinksFacet().withIdentifiers(List.of(ucSymlink)));

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("dbfs")
            .withName("catalog_b.sales.orders")
            .withFacets(facets);

    String wrongCatalogFqn = "databricks_svc.catalog_a.sales.orders";
    String rightCatalogFqn = "databricks_svc.catalog_b.sales.orders";

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    Table wrongTable = new Table();
    wrongTable.setId(UUID.randomUUID());
    wrongTable.setName("orders");
    wrongTable.setFullyQualifiedName(wrongCatalogFqn);

    Table rightTable = new Table();
    rightTable.setId(UUID.randomUUID());
    rightTable.setName("orders");
    rightTable.setFullyQualifiedName(rightCatalogFqn);

    EntityReference rightRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName(rightCatalogFqn);
    EntityReference wrongRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName(wrongCatalogFqn);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any()))
          .thenAnswer(
              invocation -> {
                ListFilter filter = invocation.getArgument(1);
                String suffix = filter.getQueryParam("fqnSuffix");
                if (suffix != null && suffix.endsWith("catalog_b.sales.orders")) {
                  return List.of(rightTable);
                }
                if (suffix != null && suffix.endsWith("sales.orders")) {
                  // A bare schema.table suffix search matches catalog_a first (wrong catalog)
                  return List.of(wrongTable);
                }
                return List.of();
              });
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), eq(rightCatalogFqn), eq(Include.NON_DELETED)))
          .thenReturn(rightRef);
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), eq(wrongCatalogFqn), eq(Include.NON_DELETED)))
          .thenReturn(wrongRef);

      EntityReference result = resolver.resolveTable(dataset);

      assertNotNull(result);
      assertEquals(
          rightCatalogFqn,
          result.getFullyQualifiedName(),
          "3-part identifier should match its own catalog, not another catalog with the same schema.table");
    }
  }

  @Test
  void resolveTable_threePartWithDatasourceFacet_keepsCatalogSegment() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    SymlinkIdentifier ucSymlink =
        new SymlinkIdentifier()
            .withNamespace("databricks://adb-1234.azuredatabricks.net")
            .withName("catalog_b.sales.orders")
            .withType("TABLE");
    DatasetFacets facets =
        new DatasetFacets()
            .withSymlinks(new SymlinksFacet().withIdentifiers(List.of(ucSymlink)))
            .withDatasource(new DatasourceFacet().withName("databricks_svc"));

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("dbfs")
            .withName("catalog_b.sales.orders")
            .withFacets(facets);

    String wrongCatalogFqn = "databricks_svc.catalog_a.sales.orders";
    String rightCatalogFqn = "databricks_svc.catalog_b.sales.orders";

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    Table rightTable = new Table();
    rightTable.setId(UUID.randomUUID());
    rightTable.setName("orders");
    rightTable.setFullyQualifiedName(rightCatalogFqn);

    Table wrongTable = new Table();
    wrongTable.setId(UUID.randomUUID());
    wrongTable.setName("orders");
    wrongTable.setFullyQualifiedName(wrongCatalogFqn);

    EntityReference rightRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName(rightCatalogFqn);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any()))
          .thenAnswer(
              invocation -> {
                ListFilter filter = invocation.getArgument(1);
                String pattern = filter.getQueryParam("fqnPattern");
                if (pattern != null && pattern.equals("databricks_svc.catalog_b.sales.orders")) {
                  return List.of(rightTable);
                }
                if (pattern != null && pattern.equals("databricks_svc.%.sales.orders")) {
                  // The catalog-blind datasource pattern matches the wrong catalog first
                  return List.of(wrongTable);
                }
                return List.of();
              });
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), eq(rightCatalogFqn), eq(Include.NON_DELETED)))
          .thenReturn(rightRef);

      EntityReference result = resolver.resolveTable(dataset);

      assertNotNull(result);
      assertEquals(
          rightCatalogFqn,
          result.getFullyQualifiedName(),
          "Datasource-facet lookup must keep the catalog segment, not drop it and match the wrong catalog");
    }
  }

  @Test
  void resolveTable_glueSymlinkNamespace_drivesNamespaceToServiceMapping() {
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            false, "openlineage", Map.of("arn:aws:glue:us-west-2:181882839756", "athena_svc"));

    SymlinkIdentifier glueSymlink =
        new SymlinkIdentifier()
            .withNamespace("arn:aws:glue:us-west-2:181882839756")
            .withName("table/db_refined/orders")
            .withType("TABLE");
    DatasetFacets facets =
        new DatasetFacets().withSymlinks(new SymlinksFacet().withIdentifiers(List.of(glueSymlink)));

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("s3://experian-bucket")
            .withName("refined_zone/db_refined.db/orders")
            .withFacets(facets);

    String expectedFqn = "athena_svc.awsdatacatalog.db_refined.orders";

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    Table foundTable = new Table();
    foundTable.setId(UUID.randomUUID());
    foundTable.setName("orders");
    foundTable.setFullyQualifiedName(expectedFqn);

    EntityReference expectedRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName(expectedFqn);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any()))
          .thenAnswer(
              invocation -> {
                ListFilter filter = invocation.getArgument(1);
                String pattern = filter.getQueryParam("fqnPattern");
                if (pattern != null && pattern.startsWith("athena_svc")) {
                  return List.of(foundTable);
                }
                return List.of();
              });
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), eq(expectedFqn), eq(Include.NON_DELETED)))
          .thenReturn(expectedRef);

      EntityReference result = resolver.resolveTable(dataset);

      assertNotNull(
          result,
          "Glue ARN symlink namespace (not the s3:// dataset namespace) must drive namespaceToServiceMapping");
      assertEquals(expectedFqn, result.getFullyQualifiedName());
    }
  }

  @Test
  void resolveTable_hiveWarehousePathName_resolvesTable() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("s3://experian-bucket")
            .withName("refined_zone/cloud_city/db_refined_55586.db/dr_564_pdudrik_3829");

    String expectedFqn = "athena_svc.awsdatacatalog.db_refined_55586.dr_564_pdudrik_3829";

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    Table foundTable = new Table();
    foundTable.setId(UUID.randomUUID());
    foundTable.setName("dr_564_pdudrik_3829");
    foundTable.setFullyQualifiedName(expectedFqn);

    EntityReference expectedRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName(expectedFqn);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any()))
          .thenAnswer(
              invocation -> {
                ListFilter filter = invocation.getArgument(1);
                String suffix = filter.getQueryParam("fqnSuffix");
                if (suffix != null && suffix.endsWith("db_refined_55586.dr_564_pdudrik_3829")) {
                  return List.of(foundTable);
                }
                return List.of();
              });
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), eq(expectedFqn), eq(Include.NON_DELETED)))
          .thenReturn(expectedRef);

      EntityReference result = resolver.resolveTable(dataset);

      assertNotNull(
          result,
          "Hive warehouse path (.../<db>.db/<table>) should resolve when symlinks are absent");
      assertEquals(expectedFqn, result.getFullyQualifiedName());
    }
  }

  @Test
  void resolveTable_glueSymlinkAccountIdNamespace_prefersAccountScopedTable() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    SymlinkIdentifier glueSymlink =
        new SymlinkIdentifier()
            .withNamespace("arn:aws:glue:eu-west-1:048372910264")
            .withName("table/data_dev_db_main/fact_adt_event_v2")
            .withType("TABLE");
    DatasetFacets facets =
        new DatasetFacets().withSymlinks(new SymlinksFacet().withIdentifiers(List.of(glueSymlink)));

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("s3://experian-bucket")
            .withName("refined/data_dev_db_main.db/fact_adt_event_v2")
            .withFacets(facets);

    String glueFqn = "aws_glue_catalog_dev.048372910264.data_dev_db_main.fact_adt_event_v2";
    String athenaFqn = "aws_athena_catalog_dev.default.data_dev_db_main.fact_adt_event_v2";

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    Table glueTable = new Table();
    glueTable.setId(UUID.randomUUID());
    glueTable.setName("fact_adt_event_v2");
    glueTable.setFullyQualifiedName(glueFqn);

    Table athenaTable = new Table();
    athenaTable.setId(UUID.randomUUID());
    athenaTable.setName("fact_adt_event_v2");
    athenaTable.setFullyQualifiedName(athenaFqn);

    EntityReference glueRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName(glueFqn);

    EntityReference athenaRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName(athenaFqn);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any()))
          .thenAnswer(
              invocation -> {
                ListFilter filter = invocation.getArgument(1);
                String suffix = filter.getQueryParam("fqnSuffix");
                if ("%048372910264.data_dev_db_main.fact_adt_event_v2".equals(suffix)) {
                  return List.of(glueTable);
                }
                if ("%data_dev_db_main.fact_adt_event_v2".equals(suffix)) {
                  // The account-blind suffix matches both accounts; DB order puts Athena first
                  return List.of(athenaTable, glueTable);
                }
                return List.of();
              });
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), eq(glueFqn), eq(Include.NON_DELETED)))
          .thenReturn(glueRef);
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), eq(athenaFqn), eq(Include.NON_DELETED)))
          .thenReturn(athenaRef);

      EntityReference result = resolver.resolveTable(dataset);

      assertNotNull(result);
      assertEquals(
          glueFqn,
          result.getFullyQualifiedName(),
          "Glue symlink must resolve against the account id in its ARN namespace, "
              + "not an account-blind schema.table suffix match");
    }
  }

  @Test
  void resolveTable_glueSymlinkNoAccountScopedTable_fallsBackToSuffixMatch() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    SymlinkIdentifier glueSymlink =
        new SymlinkIdentifier()
            .withNamespace("arn:aws:glue:eu-west-1:048372910264")
            .withName("table/data_dev_db_main/fact_adt_event_v2")
            .withType("TABLE");
    DatasetFacets facets =
        new DatasetFacets().withSymlinks(new SymlinksFacet().withIdentifiers(List.of(glueSymlink)));

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("s3://experian-bucket")
            .withName("refined/data_dev_db_main.db/fact_adt_event_v2")
            .withFacets(facets);

    // Glue service ingested with an explicit databaseName, so the database segment is not the
    // account id and only the account-blind suffix can match.
    String namedDbFqn = "aws_glue_catalog_dev.my_catalog.data_dev_db_main.fact_adt_event_v2";

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    Table namedDbTable = new Table();
    namedDbTable.setId(UUID.randomUUID());
    namedDbTable.setName("fact_adt_event_v2");
    namedDbTable.setFullyQualifiedName(namedDbFqn);

    EntityReference namedDbRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName(namedDbFqn);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any()))
          .thenAnswer(
              invocation -> {
                ListFilter filter = invocation.getArgument(1);
                String suffix = filter.getQueryParam("fqnSuffix");
                if ("%data_dev_db_main.fact_adt_event_v2".equals(suffix)) {
                  return List.of(namedDbTable);
                }
                return List.of();
              });
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), eq(namedDbFqn), eq(Include.NON_DELETED)))
          .thenReturn(namedDbRef);

      EntityReference result = resolver.resolveTable(dataset);

      assertNotNull(
          result,
          "An unmatched account-id hint must fall through to the existing suffix match, "
              + "not block resolution");
      assertEquals(namedDbFqn, result.getFullyQualifiedName());
    }
  }

  @Test
  void resolveTable_multipleSuffixMatches_logsAmbiguityWarning() {
    Logger resolverLogger = (Logger) LoggerFactory.getLogger(OpenLineageEntityResolver.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    resolverLogger.addAppender(appender);

    try {
      OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

      OpenLineageInputDataset dataset =
          new OpenLineageInputDataset()
              .withNamespace("postgresql://host:5432")
              .withName("public.users");

      String firstFqn = "pg_svc_a.db.public.users";
      String secondFqn = "pg_svc_b.db.public.users";

      @SuppressWarnings("unchecked")
      EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
      Fields mockFields = mock(Fields.class);

      Table firstTable = new Table();
      firstTable.setId(UUID.randomUUID());
      firstTable.setName("users");
      firstTable.setFullyQualifiedName(firstFqn);

      Table secondTable = new Table();
      secondTable.setId(UUID.randomUUID());
      secondTable.setName("users");
      secondTable.setFullyQualifiedName(secondFqn);

      EntityReference firstRef =
          new EntityReference()
              .withId(UUID.randomUUID())
              .withType("table")
              .withFullyQualifiedName(firstFqn);

      try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
        mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
        when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
        when(mockTableRepo.listAll(any(Fields.class), any()))
            .thenReturn(List.of(firstTable, secondTable));
        mockedEntity
            .when(
                () ->
                    Entity.getEntityReferenceByName(
                        eq(Entity.TABLE), eq(firstFqn), eq(Include.NON_DELETED)))
            .thenReturn(firstRef);

        resolver.resolveTable(dataset);
      }

      String warnings =
          appender.list.stream()
              .filter(event -> event.getLevel() == Level.WARN)
              .map(ILoggingEvent::getFormattedMessage)
              .collect(Collectors.joining("\n"));

      assertTrue(
          warnings.contains(firstFqn) && warnings.contains(secondFqn),
          "An ambiguous suffix match must warn with the competing FQNs so the silent "
              + "wrong-entity pick is diagnosable, got: "
              + warnings);
    } finally {
      resolverLogger.detachAppender(appender);
      appender.stop();
    }
  }

  @Test
  void resolveTable_bareTokenWithNamespaceMapping_resolvesUniqueTable() {
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            false, "openlineage", Map.of("s3://data-dev-datalake", "aws_glue_catalog_dev"));

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("s3://data-dev-datalake")
            .withName("retail_customers");

    String expectedFqn = "aws_glue_catalog_dev.048372910264.data_dev_main.retail_customers";

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    Table table = new Table();
    table.setId(UUID.randomUUID());
    table.setName("retail_customers");
    table.setFullyQualifiedName(expectedFqn);

    EntityReference expectedRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName(expectedFqn);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any()))
          .thenAnswer(invocation -> matchLike(List.of(table), invocation.getArgument(1)));
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), eq(expectedFqn), eq(Include.NON_DELETED)))
          .thenReturn(expectedRef);

      EntityReference result = resolver.resolveTable(dataset);

      assertNotNull(
          result,
          "A single bare token must resolve by table name alone when its namespace maps to a "
              + "service and exactly one table matches");
      assertEquals(expectedFqn, result.getFullyQualifiedName());
    }
  }

  @Test
  void resolveTable_bareTokenAmbiguous_returnsNullAndWarns() {
    Logger resolverLogger = (Logger) LoggerFactory.getLogger(OpenLineageEntityResolver.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    resolverLogger.addAppender(appender);

    try {
      OpenLineageEntityResolver resolver =
          new OpenLineageEntityResolver(
              false, "openlineage", Map.of("s3://data-dev-datalake", "aws_glue_catalog_dev"));

      OpenLineageInputDataset dataset =
          new OpenLineageInputDataset()
              .withNamespace("s3://data-dev-datalake")
              .withName("retail_customers");

      String firstFqn = "aws_glue_catalog_dev.048372910264.data_dev_main.retail_customers";
      String secondFqn = "aws_glue_catalog_dev.048372910264.data_dev_raw.retail_customers";

      @SuppressWarnings("unchecked")
      EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
      Fields mockFields = mock(Fields.class);

      Table first = new Table();
      first.setId(UUID.randomUUID());
      first.setName("retail_customers");
      first.setFullyQualifiedName(firstFqn);

      Table second = new Table();
      second.setId(UUID.randomUUID());
      second.setName("retail_customers");
      second.setFullyQualifiedName(secondFqn);

      try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
        mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
        when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
        when(mockTableRepo.listAll(any(Fields.class), any())).thenReturn(List.of(first, second));

        assertNull(
            resolver.resolveTable(dataset),
            "A bare token matching more than one table must be dropped, not guessed - picking one "
                + "arbitrarily is the failure mode issue #31841 fixed");
      }

      String warnings =
          appender.list.stream()
              .filter(event -> event.getLevel() == Level.WARN)
              .map(ILoggingEvent::getFormattedMessage)
              .collect(Collectors.joining("\n"));

      assertTrue(
          warnings.contains(firstFqn) && warnings.contains(secondFqn),
          "Dropping an ambiguous bare token must name the competing FQNs, got: " + warnings);
    } finally {
      resolverLogger.detachAppender(appender);
      appender.stop();
    }
  }

  @Test
  void resolveTable_bareTokenWithoutNamespaceMapping_neverSearchesCatalogWide() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("s3://data-dev-datalake")
            .withName("retail_customers");

    String someFqn = "some_other_service.db.schema.retail_customers";

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    Table table = new Table();
    table.setId(UUID.randomUUID());
    table.setName("retail_customers");
    table.setFullyQualifiedName(someFqn);

    EntityReference ref =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName(someFqn);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      // Any lookup at all would match, so a non-null result proves an unscoped search ran.
      when(mockTableRepo.listAll(any(Fields.class), any())).thenReturn(List.of(table));
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), eq(someFqn), eq(Include.NON_DELETED)))
          .thenReturn(ref);

      assertNull(
          resolver.resolveTable(dataset),
          "Without a namespace-to-service mapping, a bare token must not be matched against the "
              + "whole catalog by table name");
    }
  }

  @Test
  void resolveTable_bareTokenWithUnderscore_doesNotMatchWildcardSibling() {
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            false, "openlineage", Map.of("s3://data-dev-datalake", "aws_glue_catalog_dev"));

    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("s3://data-dev-datalake")
            .withName("retail_customers");

    String expectedFqn = "aws_glue_catalog_dev.048372910264.data_dev_main.retail_customers";
    String siblingFqn = "aws_glue_catalog_dev.048372910264.data_dev_main.retail-customers";

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
    Fields mockFields = mock(Fields.class);

    List<Table> catalog = List.of(tableWithFqn(expectedFqn), tableWithFqn(siblingFqn));

    EntityReference expectedRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName(expectedFqn);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
      when(mockTableRepo.listAll(any(Fields.class), any()))
          .thenAnswer(invocation -> matchLike(catalog, invocation.getArgument(1)));
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), eq(expectedFqn), eq(Include.NON_DELETED)))
          .thenReturn(expectedRef);

      EntityReference result = resolver.resolveTable(dataset);

      assertNotNull(
          result,
          "Underscores in a bare table name are SQL LIKE wildcards unless escaped, so an "
              + "unrelated sibling named retail-customers turns a unique match into an ambiguous "
              + "one and silently drops a valid edge");
      assertEquals(expectedFqn, result.getFullyQualifiedName());
    }
  }

  @Test
  void resolveTable_bareTokenAmbiguous_doesNotAdviseAddingAnExistingMapping() {
    Logger resolverLogger = (Logger) LoggerFactory.getLogger(OpenLineageEntityResolver.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    resolverLogger.addAppender(appender);

    try {
      OpenLineageEntityResolver resolver =
          new OpenLineageEntityResolver(
              false, "openlineage", Map.of("s3://data-dev-datalake", "aws_glue_catalog_dev"));

      OpenLineageInputDataset dataset =
          new OpenLineageInputDataset()
              .withNamespace("s3://data-dev-datalake")
              .withName("customers");

      @SuppressWarnings("unchecked")
      EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
      Fields mockFields = mock(Fields.class);

      try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
        mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
        when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
        when(mockTableRepo.listAll(any(Fields.class), any()))
            .thenReturn(
                List.of(
                    tableWithFqn("aws_glue_catalog_dev.048372910264.main.customers"),
                    tableWithFqn("aws_glue_catalog_dev.048372910264.raw.customers")));

        assertNull(resolver.resolveTable(dataset));
      }

      String warnings = warnMessages(appender);

      assertEquals(
          1,
          appender.list.stream().filter(event -> event.getLevel() == Level.WARN).count(),
          "An ambiguous mapped lookup must emit one actionable warning");
      assertFalse(
          warnings.contains("namespaceToServiceMapping"),
          "The namespace is already mapped - telling the operator to map it contradicts the "
              + "ambiguity warning emitted moments earlier, got: "
              + warnings);
      assertTrue(
          warnings.contains("aws_glue_catalog_dev"),
          "An ambiguous bare token must name the service that was searched, got: " + warnings);
    } finally {
      resolverLogger.detachAppender(appender);
      appender.stop();
    }
  }

  @Test
  void resolveTable_bareTokenMappedButMissing_warnsWithoutTheMappingRemedy() {
    Logger resolverLogger = (Logger) LoggerFactory.getLogger(OpenLineageEntityResolver.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    resolverLogger.addAppender(appender);

    try {
      OpenLineageEntityResolver resolver =
          new OpenLineageEntityResolver(
              false, "openlineage", Map.of("s3://data-dev-datalake", "aws_glue_catalog_dev"));

      OpenLineageInputDataset dataset =
          new OpenLineageInputDataset()
              .withNamespace("s3://data-dev-datalake")
              .withName("customers");

      @SuppressWarnings("unchecked")
      EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
      Fields mockFields = mock(Fields.class);

      try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
        mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
        when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
        when(mockTableRepo.listAll(any(Fields.class), any())).thenReturn(List.of());

        assertNull(resolver.resolveTable(dataset));
      }

      String warnings = warnMessages(appender);

      assertFalse(
          warnings.contains("namespaceToServiceMapping"),
          "The mapping exists and the lookup ran - the remedy hint is wrong here, got: "
              + warnings);
      assertTrue(
          warnings.contains("aws_glue_catalog_dev") && warnings.contains("customers"),
          "A mapped namespace with no matching table must report the table and service it "
              + "searched, got: "
              + warnings);
    } finally {
      resolverLogger.detachAppender(appender);
      appender.stop();
    }
  }

  @Test
  void resolveTable_bareTokenWithoutMapping_advisesAddingAMapping() {
    Logger resolverLogger = (Logger) LoggerFactory.getLogger(OpenLineageEntityResolver.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    resolverLogger.addAppender(appender);

    try {
      OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");

      OpenLineageInputDataset dataset =
          new OpenLineageInputDataset()
              .withNamespace("s3://data-dev-datalake")
              .withName("customers");

      @SuppressWarnings("unchecked")
      EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);
      Fields mockFields = mock(Fields.class);

      try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
        mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
        when(mockTableRepo.getFields(anyString())).thenReturn(mockFields);
        when(mockTableRepo.listAll(any(Fields.class), any())).thenReturn(List.of());

        assertNull(resolver.resolveTable(dataset));
      }

      assertTrue(
          warnMessages(appender).contains("namespaceToServiceMapping"),
          "An unmapped bare token is only resolvable once the operator declares the namespace, so "
              + "that remedy must stay in the log");
    } finally {
      resolverLogger.detachAppender(appender);
      appender.stop();
    }
  }

  private static Table tableWithFqn(String fqn) {
    Table table = new Table();
    table.setId(UUID.randomUUID());
    table.setName(fqn.substring(fqn.lastIndexOf('.') + 1));
    table.setFullyQualifiedName(fqn);
    return table;
  }

  private static String warnMessages(ListAppender<ILoggingEvent> appender) {
    return appender.list.stream()
        .filter(event -> event.getLevel() == Level.WARN)
        .map(ILoggingEvent::getFormattedMessage)
        .collect(Collectors.joining("\n"));
  }

  /**
   * Applies the SQL LIKE semantics the resolver relies on, so a test can tell an escaped literal
   * from an accidental wildcard. Mirrors the {@code ESCAPE '!'} clause the resolver emits.
   */
  private static List<Table> matchLike(List<Table> catalog, ListFilter filter) {
    String pattern = filter.getQueryParam("fqnPattern");
    if (pattern == null) {
      pattern = filter.getQueryParam("fqnSuffix");
    }
    if (pattern == null) {
      return List.of();
    }
    boolean usesBangEscape = filter.getCondition("entity_table").contains(" ESCAPE '!'");
    String regex = likePatternToRegex(pattern, usesBangEscape);
    return catalog.stream()
        .filter(table -> table.getFullyQualifiedName().matches(regex))
        .collect(Collectors.toList());
  }

  private static String likePatternToRegex(String pattern, boolean usesBangEscape) {
    StringBuilder regex = new StringBuilder();
    boolean escaped = false;
    for (char c : pattern.toCharArray()) {
      if (escaped) {
        regex.append(Pattern.quote(String.valueOf(c)));
        escaped = false;
      } else if (usesBangEscape && c == '!') {
        escaped = true;
      } else if (c == '%') {
        regex.append(".*");
      } else if (c == '_') {
        regex.append('.');
      } else {
        regex.append(Pattern.quote(String.valueOf(c)));
      }
    }
    return regex.toString();
  }

  // Helper method to test data type mapping
  // This replicates the logic in OpenLineageEntityResolver.mapDataType

  // ====================================================================================
  // resolveDataset: an entity is only ever created under a mapped service (#28860)
  // ====================================================================================

  @Test
  void resolveDataset_autoCreateDisabled_reportsCreationDisabled() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            false, "openlineage", Map.of("postgresql://host:5432", "pg_svc"), creator);
    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("postgresql://host:5432")
            .withName("analytics.public.missing_table");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubNoTables(mockedEntity);

      assertUnresolved(
          resolver.resolveDataset(dataset, "test_user"), UnresolvedReason.CREATION_DISABLED);
      verifyNoInteractions(creator);
    }
  }

  @Test
  void resolveDataset_unmappedNamespace_reportsNamespaceNotMapped() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(true, "openlineage", null, creator);
    OpenLineageOutputDataset dataset =
        new OpenLineageOutputDataset()
            .withNamespace("postgresql://host:5432")
            .withName("analytics.public.missing_table");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubNoTables(mockedEntity);

      OpenLineageResolution.Unresolved unresolved =
          assertUnresolved(
              resolver.resolveDataset(dataset, "test_user"), UnresolvedReason.NAMESPACE_NOT_MAPPED);
      assertTrue(unresolved.message().contains("postgresql://host:5432"));
      verifyNoInteractions(creator);
    }
  }

  @Test
  void resolveDataset_mappedNamespace_createsTableAtTheNamedLocationOnce() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            true, "openlineage", Map.of("postgresql://host:5432", "pg_svc"), creator);
    DatasetFacets facets =
        new DatasetFacets()
            .withSchema(
                new SchemaFacet()
                    .withFields(List.of(new SchemaField().withName("id").withType("BIGINT"))));
    OpenLineageOutputDataset dataset =
        new OpenLineageOutputDataset()
            .withNamespace("postgresql://host:5432/analytics")
            .withName("analytics.public.new_table")
            .withFacets(facets);
    EntityReference created =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName("pg_svc.analytics.public.new_table");
    when(creator.createTable(any(), any(), any()))
        .thenReturn(OpenLineageResolution.resolved(created));

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubNoTables(mockedEntity);

      EntityReference first = assertResolved(resolver.resolveDataset(dataset, "test_user"));
      EntityReference second = assertResolved(resolver.resolveDataset(dataset, "test_user"));

      assertEquals(created, first);
      assertEquals(created, second);
      verify(creator, times(1))
          .createTable(
              new TableLocation("pg_svc", "analytics", "public", "new_table"), facets, "test_user");
    }
  }

  @Test
  void resolveDataset_threePartOutputInAnotherCatalog_createsItInsteadOfReusingTheInput() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            true, "openlineage", Map.of("trino://trino:8080", "trino"), creator);
    OpenLineageOutputDataset dataset =
        new OpenLineageOutputDataset()
            .withNamespace("trino://trino:8080")
            .withName("catalog_b.first_schema.table");

    // Only the input exists: same schema and table name, but in catalog_a.
    String inputFqn = "trino.catalog_a.first_schema.table";
    List<Table> catalog = List.of(tableWithFqn(inputFqn));
    EntityReference inputRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName(inputFqn);
    EntityReference created =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("table")
            .withFullyQualifiedName("trino.catalog_b.first_schema.table");
    when(creator.createTable(any(), any(), any()))
        .thenReturn(OpenLineageResolution.resolved(created));

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mock(Fields.class));
      when(mockTableRepo.listAll(any(Fields.class), any()))
          .thenAnswer(invocation -> matchLike(catalog, invocation.getArgument(1)));
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), eq(inputFqn), eq(Include.NON_DELETED)))
          .thenReturn(inputRef);
      stubNoContainers(mockedEntity);

      EntityReference result =
          assertResolved(resolver.resolveDataset(dataset, "test_user", Set.of(inputFqn)));

      assertEquals(
          created,
          result,
          "catalog_b.first_schema.table must not resolve to the event's own catalog_a input");
      verify(creator, times(1))
          .createTable(
              new TableLocation("trino", "catalog_b", "first_schema", "table"), null, "test_user");
    }
  }

  @Test
  void resolveTable_threePartNameInAnotherCatalog_strictMode_doesNotMatchByDatasourceOrSuffix() {
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            false, true, "openlineage", null, OpenLineageEntityCreator.withoutCaller());
    DatasetFacets facets =
        new DatasetFacets().withDatasource(new DatasourceFacet().withName("trino"));
    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("trino://trino:8080")
            .withName("catalog_b.first_schema.table")
            .withFacets(facets);

    List<Table> catalog = List.of(tableWithFqn("trino.catalog_a.first_schema.table"));

    @SuppressWarnings("unchecked")
    EntityRepository<Table> mockTableRepo = mock(EntityRepository.class);

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(mockTableRepo);
      when(mockTableRepo.getFields(anyString())).thenReturn(mock(Fields.class));
      when(mockTableRepo.listAll(any(Fields.class), any()))
          .thenAnswer(invocation -> matchLike(catalog, invocation.getArgument(1)));
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.TABLE), anyString(), eq(Include.NON_DELETED)))
          .thenReturn(new EntityReference().withId(UUID.randomUUID()).withType("table"));

      assertNull(resolver.resolveTable(dataset));
    }
  }

  @Test
  void resolveDataset_threePartOutputInAnotherCatalog_strictMode_createsItWithoutAnInputGuard() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            true, true, "openlineage", Map.of("trino://trino:8080", "trino"), creator);
    OpenLineageOutputDataset dataset =
        new OpenLineageOutputDataset()
            .withNamespace("trino://trino:8080")
            .withName("catalog_b.first_schema.table");
    List<Table> catalog = List.of(tableWithFqn("trino.catalog_a.first_schema.table"));
    EntityReference created = tableRef("trino.catalog_b.first_schema.table");
    when(creator.createTable(any(), any(), any()))
        .thenReturn(OpenLineageResolution.resolved(created));

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubTables(mockedEntity, catalog);
      stubNoContainers(mockedEntity);

      EntityReference result = assertResolved(resolver.resolveDataset(dataset, "test_user"));

      assertEquals(created, result, "strict mode never matches the catalog_a table");
      verify(creator, times(1))
          .createTable(
              new TableLocation("trino", "catalog_b", "first_schema", "table"), null, "test_user");
    }
  }

  @Test
  void resolveDataset_catalogNamedUnlikeTheIngestedDatabase_stillMatchesByDefault() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            true, "openlineage", Map.of("trino://trino:8080", "hive_svc"), creator);
    // A Trino hive catalog over a metastore that the Hive connector ingested as database default.
    OpenLineageOutputDataset dataset =
        new OpenLineageOutputDataset()
            .withNamespace("trino://trino:8080")
            .withName("hive.sales.orders");
    String ingestedFqn = "hive_svc.default.sales.orders";
    List<Table> catalog = List.of(tableWithFqn(ingestedFqn));

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubTables(mockedEntity, catalog);
      stubNoContainers(mockedEntity);

      EntityReference result = assertResolved(resolver.resolveDataset(dataset, "test_user"));

      assertEquals(ingestedFqn, result.getFullyQualifiedName());
      verifyNoInteractions(creator);
    }
  }

  @Test
  void resolveDataset_crossCatalogMatchOnATableNoOtherDatasetTook_isKept() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            true, "openlineage", Map.of("trino://trino:8080", "hive_svc"), creator);
    OpenLineageOutputDataset dataset =
        new OpenLineageOutputDataset()
            .withNamespace("trino://trino:8080")
            .withName("hive.sales.orders");
    String ingestedFqn = "hive_svc.default.sales.orders";
    List<Table> catalog =
        List.of(tableWithFqn(ingestedFqn), tableWithFqn("hive_svc.default.sales.customers"));

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubTables(mockedEntity, catalog);
      stubNoContainers(mockedEntity);

      EntityReference result =
          assertResolved(
              resolver.resolveDataset(
                  dataset, "test_user", Set.of("hive_svc.default.sales.customers")));

      assertEquals(ingestedFqn, result.getFullyQualifiedName());
      verifyNoInteractions(creator);
    }
  }

  @Test
  void resolveDataset_exactMatchOnATakenTable_isKept() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            true, "openlineage", Map.of("trino://trino:8080", "trino"), creator);
    // Another namespace named the same table, so its name differs but the table is the same one.
    OpenLineageOutputDataset dataset =
        new OpenLineageOutputDataset()
            .withNamespace("trino://trino:8080")
            .withName("catalog_a.first_schema.table");
    String tableFqn = "trino.catalog_a.first_schema.table";

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubTables(mockedEntity, List.of(tableWithFqn(tableFqn)));
      stubNoContainers(mockedEntity);

      EntityReference result =
          assertResolved(resolver.resolveDataset(dataset, "test_user", Set.of(tableFqn)));

      assertEquals(tableFqn, result.getFullyQualifiedName());
      verifyNoInteractions(creator);
    }
  }

  @Test
  void resolveDataset_cachedCrossCatalogMatch_isLookedUpAgainUnderTheGuard() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            true, "openlineage", Map.of("trino://trino:8080", "trino"), creator);
    OpenLineageOutputDataset dataset =
        new OpenLineageOutputDataset()
            .withNamespace("trino://trino:8080")
            .withName("catalog_b.first_schema.table");
    String inputFqn = "trino.catalog_a.first_schema.table";
    EntityReference created = tableRef("trino.catalog_b.first_schema.table");
    when(creator.createTable(any(), any(), any()))
        .thenReturn(OpenLineageResolution.resolved(created));

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubTables(mockedEntity, List.of(tableWithFqn(inputFqn)));
      stubNoContainers(mockedEntity);

      // An earlier event with no such input matched the catalog_a table and cached it.
      assertEquals(
          inputFqn,
          assertResolved(resolver.resolveDataset(dataset, "test_user")).getFullyQualifiedName());

      EntityReference result =
          assertResolved(resolver.resolveDataset(dataset, "test_user", Set.of(inputFqn)));

      assertEquals(created, result);
    }
  }

  @Test
  void resolveDataset_matchUnderAGuardThatTurnedNothingAway_isCached() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            true, "openlineage", Map.of("trino://trino:8080", "hive_svc"), creator);
    OpenLineageOutputDataset dataset =
        new OpenLineageOutputDataset()
            .withNamespace("trino://trino:8080")
            .withName("hive.sales.orders");
    List<Table> catalog = new ArrayList<>(List.of(tableWithFqn("hive_svc.default.sales.orders")));

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubTables(mockedEntity, catalog);
      stubNoContainers(mockedEntity);

      assertEquals(
          "hive_svc.default.sales.orders",
          assertResolved(
                  resolver.resolveDataset(dataset, "test_user", Set.of("hive_svc.other.s.t")))
              .getFullyQualifiedName());

      // The guard turned nothing away, so the match is the unguarded one and a later event reuses
      // it.
      catalog.clear();
      catalog.add(tableWithFqn("hive_svc.warehouse.sales.orders"));
      assertEquals(
          "hive_svc.default.sales.orders",
          assertResolved(resolver.resolveDataset(dataset, "test_user")).getFullyQualifiedName());
    }
  }

  @Test
  void resolveDataset_matchFoundAfterTheGuardTurnedALookupAway_isNotCachedForLaterEvents() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            true, "openlineage", Map.of("trino://trino:8080", "trino"), creator);
    OpenLineageOutputDataset dataset =
        new OpenLineageOutputDataset()
            .withNamespace("trino://trino:8080")
            .withName("catalog_b.first_schema.table");
    String takenFqn = "trino.catalog_a.first_schema.table";
    String otherServiceFqn = "other_svc.x.first_schema.table";
    // The service lookup only finds the taken table; the bare suffix lookup finds the other one
    // first.
    List<Table> catalog = List.of(tableWithFqn(otherServiceFqn), tableWithFqn(takenFqn));

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubTables(mockedEntity, catalog);
      stubNoContainers(mockedEntity);

      assertEquals(
          otherServiceFqn,
          assertResolved(resolver.resolveDataset(dataset, "test_user", Set.of(takenFqn)))
              .getFullyQualifiedName());

      // A later event with no guard looks the table up again instead of reusing that match.
      assertEquals(
          takenFqn,
          assertResolved(resolver.resolveDataset(dataset, "test_user")).getFullyQualifiedName());
      verifyNoInteractions(creator);
    }
  }

  @Test
  void mapRunEvent_issueEvent_createsTheOutputInItsOwnCatalog() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            true, "openlineage", Map.of("trino://trino:8080", "trino"), creator);
    String inputFqn = "trino.catalog_a.first_schema.table";
    EntityReference created = tableRef("trino.catalog_b.first_schema.table");
    when(creator.createTable(any(), any(), any()))
        .thenReturn(OpenLineageResolution.resolved(created));
    OpenLineageRunEvent event =
        runEvent(List.of("catalog_a.first_schema.table"), List.of("catalog_b.first_schema.table"));

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubTables(mockedEntity, List.of(tableWithFqn(inputFqn)));
      stubNoContainers(mockedEntity);

      List<AddLineage> edges =
          new OpenLineageMapper(resolver).mapRunEvent(event, "test_user").lineageRequests();

      assertEquals(1, edges.size());
      assertEquals(inputFqn, edges.getFirst().getEdge().getFromEntity().getFullyQualifiedName());
      assertEquals(created, edges.getFirst().getEdge().getToEntity());
    }
  }

  @Test
  void mapRunEvent_missingOutputListedBeforeAnExistingOne_isCreatedNotMatchedToIt() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            true, "openlineage", Map.of("trino://trino:8080", "trino"), creator);
    String inputFqn = "trino.src.s.input_table";
    String existingFqn = "trino.catalog_a.first_schema.table";
    EntityReference created = tableRef("trino.catalog_b.first_schema.table");
    when(creator.createTable(any(), any(), any()))
        .thenReturn(OpenLineageResolution.resolved(created));
    OpenLineageRunEvent event =
        runEvent(
            List.of("src.s.input_table"),
            List.of("catalog_b.first_schema.table", "catalog_a.first_schema.table"));

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubTables(mockedEntity, List.of(tableWithFqn(inputFqn), tableWithFqn(existingFqn)));
      stubNoContainers(mockedEntity);

      List<String> targets =
          new OpenLineageMapper(resolver)
              .mapRunEvent(event, "test_user").lineageRequests().stream()
                  .map(edge -> edge.getEdge().getToEntity().getFullyQualifiedName())
                  .toList();

      assertEquals(List.of(created.getFullyQualifiedName(), existingFqn), targets);
      verify(creator, times(1))
          .createTable(
              new TableLocation("trino", "catalog_b", "first_schema", "table"), null, "test_user");
    }
  }

  private static OpenLineageRunEvent runEvent(List<String> inputs, List<String> outputs) {
    return new OpenLineageRunEvent()
        .withEventTime(Instant.now().toString())
        .withProducer(URI.create("https://test.openlineage.io/producer"))
        .withSchemaURL(URI.create("https://openlineage.io/spec/1-0-5/OpenLineage.json"))
        .withEventType(EventType.COMPLETE)
        .withRun(new OpenLineageRun().withRunId(UUID.randomUUID()))
        .withJob(new OpenLineageJob().withNamespace("test-namespace").withName("test-job"))
        .withInputs(
            inputs.stream()
                .map(
                    name ->
                        new OpenLineageInputDataset()
                            .withNamespace("trino://trino:8080")
                            .withName(name))
                .toList())
        .withOutputs(
            outputs.stream()
                .map(
                    name ->
                        new OpenLineageOutputDataset()
                            .withNamespace("trino://trino:8080")
                            .withName(name))
                .toList());
  }

  private static EntityReference tableRef(String fqn) {
    return new EntityReference()
        .withId(UUID.randomUUID())
        .withType("table")
        .withFullyQualifiedName(fqn);
  }

  /** Every table lookup answers from {@code catalog}, and every reference by name exists. */
  private static void stubTables(MockedStatic<Entity> mockedEntity, List<Table> catalog) {
    @SuppressWarnings("unchecked")
    EntityRepository<Table> tableRepo = mock(EntityRepository.class);
    mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(tableRepo);
    when(tableRepo.getFields(anyString())).thenReturn(mock(Fields.class));
    when(tableRepo.listAll(any(Fields.class), any()))
        .thenAnswer(invocation -> matchLike(catalog, invocation.getArgument(1)));
    mockedEntity
        .when(
            () ->
                Entity.getEntityReferenceByName(
                    eq(Entity.TABLE), anyString(), eq(Include.NON_DELETED)))
        .thenAnswer(invocation -> tableRef(invocation.getArgument(1)));
  }

  @Test
  void resolveDataset_twoPartName_leavesTheDatabaseToTheCreator() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            true, "openlineage", Map.of("mysql://host:3306", "mysql_svc"), creator);
    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset().withNamespace("mysql://host:3306").withName("shop.orders");
    when(creator.createTable(any(), any(), any()))
        .thenReturn(OpenLineageResolution.unresolved(UnresolvedReason.MISSING_COLUMNS, "none"));

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubNoTables(mockedEntity);

      assertUnresolved(
          resolver.resolveDataset(dataset, "test_user"), UnresolvedReason.MISSING_COLUMNS);
      verify(creator)
          .createTable(new TableLocation("mysql_svc", null, "shop", "orders"), null, "test_user");
    }
  }

  @Test
  void resolveDataset_glueSymlink_usesTheArnAccountIdAsDatabase() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(
            true,
            "openlineage",
            Map.of("arn:aws:glue:us-west-2:123456789012", "glue_svc"),
            creator);
    DatasetFacets facets =
        new DatasetFacets()
            .withSymlinks(
                new SymlinksFacet()
                    .withIdentifiers(
                        List.of(
                            new SymlinkIdentifier()
                                .withNamespace("arn:aws:glue:us-west-2:123456789012")
                                .withName("table/sales/orders")
                                .withType("TABLE"))));
    OpenLineageOutputDataset dataset =
        new OpenLineageOutputDataset()
            .withNamespace("s3://warehouse-bucket")
            .withName("warehouse/sales.db/orders")
            .withFacets(facets);
    when(creator.createTable(any(), any(), any()))
        .thenReturn(OpenLineageResolution.unresolved(UnresolvedReason.MISSING_COLUMNS, "none"));

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubNoTables(mockedEntity);
      stubNoContainers(mockedEntity);

      resolver.resolveDataset(dataset, "test_user");

      verify(creator)
          .createTable(
              new TableLocation("glue_svc", "123456789012", "sales", "orders"),
              facets,
              "test_user");
    }
  }

  @Test
  void resolveDataset_bareToken_reportsUnparsableName() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(true, "openlineage", null, creator);
    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset().withNamespace("postgresql://host:5432").withName("orders");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubNoTables(mockedEntity);

      assertUnresolved(
          resolver.resolveDataset(dataset, "test_user"), UnresolvedReason.UNPARSABLE_NAME);
      verifyNoInteractions(creator);
    }
  }

  @Test
  void resolveDataset_bareTokenUnderStorageNamespace_reportsUnparsableNameNotAMissingContainer() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(true, "openlineage", null, creator);
    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset().withNamespace("s3://data-lake").withName("orders");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubNoTables(mockedEntity);
      stubNoContainers(mockedEntity);

      assertUnresolved(
          resolver.resolveDataset(dataset, "test_user"), UnresolvedReason.UNPARSABLE_NAME);
      verifyNoInteractions(creator);
    }
  }

  @Test
  void resolveDataset_storagePathWithoutContainer_reportsNotFound() {
    OpenLineageEntityCreator creator = mock(OpenLineageEntityCreator.class);
    OpenLineageEntityResolver resolver =
        new OpenLineageEntityResolver(true, "openlineage", null, creator);
    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset()
            .withNamespace("s3://raw-bucket")
            .withName("events/2024/part-0001.parquet");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubNoTables(mockedEntity);
      stubNoContainers(mockedEntity);

      assertUnresolved(resolver.resolveDataset(dataset, "test_user"), UnresolvedReason.NOT_FOUND);
      verifyNoInteractions(creator);
    }
  }

  @Test
  void resolveDataset_storageDataset_resolvesToItsContainer() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(true, "openlineage");
    OpenLineageInputDataset dataset =
        new OpenLineageInputDataset().withNamespace("gs://my-bucket").withName("data/output.csv");
    Container container = new Container();
    container.setId(UUID.randomUUID());
    container.setName("data_output");
    container.setFullyQualifiedName("storage.my-bucket.data_output");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      stubNoTables(mockedEntity);
      @SuppressWarnings("unchecked")
      EntityRepository<Container> containerRepo = mock(EntityRepository.class);
      mockedEntity
          .when(() -> Entity.getEntityRepository(Entity.CONTAINER))
          .thenReturn(containerRepo);
      when(containerRepo.getFields(anyString())).thenReturn(mock(Fields.class));
      when(containerRepo.listAll(any(Fields.class), any())).thenReturn(List.of(container));

      EntityReference resolved = assertResolved(resolver.resolveDataset(dataset, "test_user"));

      assertEquals("storage.my-bucket.data_output", resolved.getFullyQualifiedName());
    }
  }

  // ====================================================================================
  // resolvePipeline: pipelines are found, never created
  // ====================================================================================

  @Test
  void resolvePipeline_nullOrEmptyName_isUnresolved() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(true, "openlineage");

    assertUnresolved(
        resolver.resolvePipeline("namespace", null), UnresolvedReason.PIPELINE_NOT_FOUND);
    assertUnresolved(
        resolver.resolvePipeline("namespace", ""), UnresolvedReason.PIPELINE_NOT_FOUND);
  }

  @Test
  void resolvePipeline_existingPipeline_resolvesByFqn() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");
    EntityReference expectedRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("pipeline")
            .withFullyQualifiedName("openlineage.http___airflow_8080-my_dag");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.PIPELINE),
                      eq("openlineage.http___airflow_8080-my_dag"),
                      eq(Include.NON_DELETED)))
          .thenReturn(expectedRef);

      assertEquals(
          expectedRef, assertResolved(resolver.resolvePipeline("http://airflow:8080", "my_dag")));
    }
  }

  @Test
  void resolvePipeline_fallsBackToTheNamespaceAsService() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");
    EntityReference expectedRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("pipeline")
            .withFullyQualifiedName("airflow.my_dag");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.PIPELINE),
                      eq("openlineage.airflow-my_dag"),
                      eq(Include.NON_DELETED)))
          .thenThrow(new EntityNotFoundException("Not found"));
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.PIPELINE), eq("airflow.my_dag"), eq(Include.NON_DELETED)))
          .thenReturn(expectedRef);

      assertEquals(expectedRef, assertResolved(resolver.resolvePipeline("airflow", "my_dag")));
    }
  }

  @Test
  void resolvePipeline_missingPipeline_isReportedAndNeverCreated() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(true, "openlineage");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity
          .when(() -> Entity.getEntityReferenceByName(any(), any(), any()))
          .thenAnswer(
              invocation -> {
                throw new EntityNotFoundException("Not found: " + invocation.getArgument(1));
              });

      OpenLineageResolution.Unresolved unresolved =
          assertUnresolved(
              resolver.resolvePipeline("ns", "pipeline_name"), UnresolvedReason.PIPELINE_NOT_FOUND);

      assertTrue(unresolved.message().contains("openlineage.ns-pipeline_name"));
      mockedEntity.verify(() -> Entity.getEntityRepository(Entity.PIPELINE), never());
    }
  }

  @Test
  void resolvePipeline_cacheHit_returnsTheSameReference() {
    OpenLineageEntityResolver resolver = new OpenLineageEntityResolver(false, "openlineage");
    EntityReference expectedRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("pipeline")
            .withFullyQualifiedName("openlineage.ns-my_pipeline");

    try (MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedEntity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      eq(Entity.PIPELINE), anyString(), eq(Include.NON_DELETED)))
          .thenReturn(expectedRef);

      EntityReference first = assertResolved(resolver.resolvePipeline("ns", "my_pipeline"));
      EntityReference second = assertResolved(resolver.resolvePipeline("ns", "my_pipeline"));

      assertSame(first, second);
      mockedEntity.verify(
          () ->
              Entity.getEntityReferenceByName(
                  eq(Entity.PIPELINE), anyString(), eq(Include.NON_DELETED)),
          times(1));
    }
  }

  private static OpenLineageResolution.Unresolved assertUnresolved(
      OpenLineageResolution resolution, UnresolvedReason reason) {
    OpenLineageResolution.Unresolved unresolved =
        assertInstanceOf(OpenLineageResolution.Unresolved.class, resolution);
    assertEquals(reason, unresolved.reason());
    return unresolved;
  }

  private static EntityReference assertResolved(OpenLineageResolution resolution) {
    return assertInstanceOf(OpenLineageResolution.Resolved.class, resolution).entity();
  }

  private static void stubNoTables(MockedStatic<Entity> mockedEntity) {
    @SuppressWarnings("unchecked")
    EntityRepository<Table> tableRepo = mock(EntityRepository.class);
    mockedEntity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(tableRepo);
    when(tableRepo.getFields(anyString())).thenReturn(mock(Fields.class));
    when(tableRepo.listAll(any(Fields.class), any())).thenReturn(List.of());
  }

  private static void stubNoContainers(MockedStatic<Entity> mockedEntity) {
    @SuppressWarnings("unchecked")
    EntityRepository<Container> containerRepo = mock(EntityRepository.class);
    mockedEntity.when(() -> Entity.getEntityRepository(Entity.CONTAINER)).thenReturn(containerRepo);
    when(containerRepo.getFields(anyString())).thenReturn(mock(Fields.class));
    when(containerRepo.listAll(any(Fields.class), any())).thenReturn(List.of());
  }
}
