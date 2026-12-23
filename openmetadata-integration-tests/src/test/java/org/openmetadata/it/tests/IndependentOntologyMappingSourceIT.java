package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ORDER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.binding;
import static org.openmetadata.it.tests.OntologyMappingFixtures.bindings;
import static org.openmetadata.it.tests.OntologyMappingFixtures.clearMappingSource;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.mappingSource;
import static org.openmetadata.it.tests.OntologyMappingFixtures.put;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.setMappingSource;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyReleaseMember;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/** An ontology names one database as the place its classes' tables live. */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class IndependentOntologyMappingSourceIT extends BaseOntologyApprovalIT {
  @Test
  void anOntologyNamesChangesAndClearsItsMappingSource(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var sales = schema(ns).getDatabase();
    final var marketing = schema(ns).getDatabase();
    assertNull(mappingSource(admin(), ontology));

    final Ontology patched = setMappingSource(admin(), ontology, sales);

    assertEquals(sales.getId(), patched.getMappingSource().getId());
    final EntityReference stored = mappingSource(admin(), ontology);
    assertEquals(sales.getId(), stored.getId());
    assertEquals(Entity.DATABASE, stored.getType());
    assertEquals(sales.getFullyQualifiedName(), stored.getFullyQualifiedName());
    assertNull(admin().ontologies().get(ontology.getId()).getMappingSource());

    setMappingSource(admin(), ontology, marketing);
    assertEquals(marketing.getId(), mappingSource(admin(), ontology).getId());

    assertNull(clearMappingSource(admin(), ontology).getMappingSource());
    assertNull(mappingSource(admin(), ontology));
  }

  @Test
  void aCreateRequestCanNameTheMappingSourceAndAPutThatNamesNoneKeepsIt(final TestNamespace ns) {
    final var sales = schema(ns).getDatabase();
    final var marketing = schema(ns).getDatabase();
    final var request = request(ns).withName(ns.prefix("mapped")).withMappingSource(sales);

    final Ontology created = admin().ontologies().create(request);
    ns.trackRoot("ontology", created);

    assertEquals(sales.getId(), mappingSource(admin(), created).getId());
    admin().ontologies().upsert(request.withMappingSource(null).withDescription("Described"));
    assertEquals(sales.getId(), mappingSource(admin(), created).getId());
    admin().ontologies().upsert(request.withMappingSource(marketing));
    assertEquals(marketing.getId(), mappingSource(admin(), created).getId());
  }

  @Test
  void aMappingSourceMustBeADatabaseThatExists(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var schema = schema(ns);
    final var orders = table(schema, "orders", column("order_id", ColumnDataType.BIGINT));

    final var notADatabase =
        assertThrows(
            OpenMetadataException.class,
            () -> setMappingSource(admin(), ontology, orders.getEntityReference()));
    assertEquals(400, notADatabase.getStatusCode());
    assertTrue(
        notADatabase.getMessage().contains("An ontology's mapping source must be a database"),
        notADatabase.getMessage());
    assertStatus(
        404,
        () ->
            setMappingSource(
                admin(),
                ontology,
                new EntityReference().withId(UUID.randomUUID()).withType(Entity.DATABASE)));
    assertNull(mappingSource(admin(), ontology));
  }

  @Test
  void aMappingSourceThatNamesNoIdIsRefusedAsABadRequestOnEveryWrite(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var noId = new EntityReference().withType(Entity.DATABASE);
    final var unsaved =
        request(ns)
            .withName(ns.prefix("noid"))
            .withIri(URI.create("https://example.org/model/" + ns.shortPrefix() + "noid"));

    assertRefused(400, "mappingSource.id", () -> setMappingSource(admin(), ontology, noId));
    assertRefused(
        400,
        "id must not be null",
        () -> admin().ontologies().create(unsaved.withMappingSource(noId)));
    assertRefused(
        400,
        "id must not be null",
        () -> admin().ontologies().upsert(request(ns).withMappingSource(noId)));

    assertStatus(404, () -> admin().ontologies().getByName(unsaved.getName()));
    assertNull(mappingSource(admin(), ontology));
    assertEquals(ontology.getVersion(), admin().ontologies().get(ontology.getId()).getVersion());
  }

  @Test
  void aCreateAndAPutRefuseAMappingSourceThatIsNotALiveDatabase(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var orders = table(schema(ns), "orders", column("order_id", ColumnDataType.BIGINT));
    final var retired = schema(ns).getDatabase();
    admin().databases().delete(retired.getId().toString(), Map.of("recursive", "true"));
    final var missing = new EntityReference().withId(UUID.randomUUID()).withType(Entity.DATABASE);
    final var unsaved =
        request(ns)
            .withName(ns.prefix("unsaved"))
            .withIri(URI.create("https://example.org/model/" + ns.shortPrefix() + "unsaved"));
    final List<Consumer<EntityReference>> writes =
        List.of(
            source -> admin().ontologies().create(unsaved.withMappingSource(source)),
            source -> admin().ontologies().upsert(request(ns).withMappingSource(source)));

    for (final var write : writes) {
      assertRefused(
          400,
          "An ontology's mapping source must be a database",
          () -> write.accept(orders.getEntityReference()));
      assertRefused(404, missing.getId().toString(), () -> write.accept(missing));
      assertRefused(400, "must not be a deleted database", () -> write.accept(retired));
    }

    assertStatus(404, () -> admin().ontologies().getByName(unsaved.getName()));
    assertNull(mappingSource(admin(), ontology));
    assertEquals(ontology.getVersion(), admin().ontologies().get(ontology.getId()).getVersion());
  }

  @Test
  void aDeletedDatabaseCannotBecomeTheMappingSourceAndNeverBlocksAnotherEdit(
      final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var sales = schema(ns).getDatabase();
    final var retired = schema(ns).getDatabase();
    setMappingSource(admin(), ontology, sales);
    admin().databases().delete(sales.getId().toString(), Map.of("recursive", "true"));
    admin().databases().delete(retired.getId().toString(), Map.of("recursive", "true"));

    final var refused =
        assertThrows(
            OpenMetadataException.class, () -> setMappingSource(admin(), ontology, retired));
    assertEquals(400, refused.getStatusCode());
    assertTrue(
        refused.getMessage().contains("must not be a deleted database"), refused.getMessage());

    final var patch = JsonUtils.getObjectMapper().createArrayNode();
    patch.addObject().put("op", "add").put("path", "/description").put("value", "Still editable");
    final Ontology edited =
        admin()
            .getHttpClient()
            .execute(HttpMethod.PATCH, "/v1/ontologies/" + ontology.getId(), patch, Ontology.class);
    assertEquals("Still editable", edited.getDescription());
    final EntityReference kept = mappingSource(admin(), ontology);
    assertEquals(sales.getId(), kept.getId());
    assertEquals(Boolean.TRUE, kept.getDeleted());
  }

  @Test
  void changingTheMappingSourceNeedsEditAllOnTheOntology(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var sales = schema(ns).getDatabase();
    final var marketing = schema(ns).getDatabase();
    setMappingSource(admin(), ontology, sales);
    try (var fixtures = new RdfAccessFixtures("mappingSource" + ns.shortPrefix())) {
      final var reader = OntologyBindingFixtures.client(fixtures.userToken("reader", List.of()));

      assertStatus(403, () -> setMappingSource(reader, ontology, marketing));
      assertStatus(403, () -> clearMappingSource(reader, ontology));

      assertEquals(sales.getId(), mappingSource(reader, ontology).getId());
    }
    try (var fixtures = new RdfAccessFixtures("mappingEditor" + ns.shortPrefix())) {
      final var editor = fixtures.allowRole(MetadataOperation.EDIT_ALL, Entity.ONTOLOGY);
      final var client =
          OntologyBindingFixtures.client(fixtures.userToken("editor", List.of(editor.getId())));

      setMappingSource(client, ontology, marketing);

      assertEquals(marketing.getId(), mappingSource(admin(), ontology).getId());
    }
  }

  @Test
  void namingAMappingSourceLeavesEarlierBindingsElsewhereAsTheyAre(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final var sales = schema(ns);
    final var marketing = schema(ns);
    final var orders = table(marketing, "orders", column("order_id", ColumnDataType.BIGINT));
    put(admin(), order, binding(orders), 0L);
    final var before = bindings(admin(), order);

    setMappingSource(admin(), ontology, sales.getDatabase());

    assertEquals(before, bindings(admin(), order));
    assertEquals(sales.getDatabase().getId(), mappingSource(admin(), ontology).getId());
  }

  @Test
  void theMappingSourceStaysOutOfReleasesAndTheirDigests(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    declareClass(ontology, "Order", ORDER);
    final var sales = schema(ns).getDatabase();
    final var before = capture(ontology);
    final long workingRevision = workingRevision(ontology);

    setMappingSource(admin(), ontology, sales);

    assertEquals(workingRevision, workingRevision(ontology));
    assertEquals(ontology.getVersion(), admin().ontologies().get(ontology.getId()).getVersion());
    final var after = capture(ontology);
    assertEquals(before.getContentDigest(), after.getContentDigest());
    final OntologyReleaseMember frozen = ontologyMember(after, ontology);
    assertEquals(ontology.getName(), frozen.getPayload().path("name").asText());
    assertTrue(frozen.getPayload().path("mappingSource").isMissingNode());
    assertEquals(ontologyMember(before, ontology).getPayloadDigest(), frozen.getPayloadDigest());
    assertEquals(sales.getId(), mappingSource(admin(), ontology).getId());
  }

  private static long workingRevision(final Ontology ontology) {
    return admin().ontologies().state(ontology.getId()).getWorkingRevision();
  }

  private static OntologyReleaseMember ontologyMember(
      final OntologyRelease release, final Ontology ontology) {
    return admin()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/ontologyReleases/" + release.getId() + "/members/ONTOLOGY/" + ontology.getId(),
            null,
            OntologyReleaseMember.class);
  }

  private static void assertStatus(final int status, final Runnable request) {
    assertEquals(status, assertThrows(OpenMetadataException.class, request::run).getStatusCode());
  }

  private static void assertRefused(
      final int status, final String message, final Runnable request) {
    final var failure = assertThrows(OpenMetadataException.class, request::run);
    assertEquals(status, failure.getStatusCode());
    assertTrue(failure.getMessage().contains(message), failure.getMessage());
  }
}
