package org.openmetadata.it.tests.ontology;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmetadata.it.tests.ontology.OntologyCaptureFixture.withScratchCapture;

import jakarta.ws.rs.ClientErrorException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.tests.ontology.OntologyCaptureFixture.Fixture;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.schema.api.data.UpdateOntologyConceptBinding;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.OntologyAssetBinding;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyConceptType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.StoredBinding;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.jdbi3.OntologyConceptRepository;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.ontology.OntologyConceptBindingService;
import org.openmetadata.service.rdf.RdfLiveWrite;
import org.openmetadata.service.rdf.RdfUpdater;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * A committed binding change, and the hard-delete cleanup of a bound concept, queue a refresh of
 * the assets they touch.
 *
 * <p>The tests observe the queue through {@link RdfUpdater#captureWrites}, which replaces the
 * server's single process-wide RDF write queue: while it is in place, every concurrent write on the
 * server goes to the test instead of the RDF store. The queue cannot be scoped to one test, so the
 * class runs alone, on a scratch database with the static entity registry swapped to it.
 */
@Tag(TestLane.SERIAL)
class OntologyBindingAssetRefreshIT {
  private static final UUID TABLE = new UUID(0, 1);
  private static final UUID TOPIC = new UUID(0, 2);
  private static final String ASSET_TABLE = "rdf_binding_test_asset";

  @Test
  void onlyCommittedBindingChangesQueueAnAssetRefresh() {
    ConnectionType dialect = ScratchDatabase.dialect();
    withScratchCapture(
        dialect,
        fixture -> {
          final OntologyConcept customer = concept(fixture, "Customer");
          final Table table =
              new Table()
                  .withId(UUID.randomUUID())
                  .withFullyQualifiedName("svc.db.sales.customers");
          fixture.handle.execute(
              "CREATE TABLE IF NOT EXISTS "
                  + ASSET_TABLE
                  + " (id VARCHAR(36) PRIMARY KEY, deleted BOOLEAN NOT NULL, json JSON NOT NULL)");
          fixture.handle.execute(
              "INSERT INTO " + ASSET_TABLE + " (id, deleted, json) VALUES (?, FALSE, '{}')",
              table.getId().toString());
          final OntologyConceptBindingStore store =
              new OntologyConceptBindingStore(Entity.getCollectionDAO(), type -> ASSET_TABLE);
          final TableRepository tables = mock(TableRepository.class);
          when(tables.getEntityType()).thenReturn(Entity.TABLE);
          when(tables.getFields(anyString())).thenReturn(new Fields(Set.of()));
          when(tables.get(any(), eq(table.getId()), any(), eq(Include.NON_DELETED), anyBoolean()))
              .thenReturn(table);
          final OntologyConceptBindingService service =
              new OntologyConceptBindingService(
                  store,
                  mock(Authorizer.class),
                  type -> Entity.TABLE.equals(type) ? tables : fixture.concepts);
          final var access = new OntologyConceptBindingService.Access(null, null);
          final UUID conceptId = customer.getId();
          final UUID tableId = table.getId();
          final List<RdfLiveWrite> queued = new ArrayList<>();
          final List<Boolean> rowPresentAtEnqueue = new ArrayList<>();
          final var request =
              new UpdateOntologyConceptBinding()
                  .withExpectedRevision(0L)
                  .withAsset(
                      new OntologyAssetBinding()
                          .withAssetType(OntologyBindingAssetType.TABLE)
                          .withAssetId(tableId));

          assertDoesNotThrow(
              () -> {
                try (final var ignored =
                    RdfUpdater.captureWrites(
                        writes -> {
                          queued.addAll(writes);
                          rowPresentAtEnqueue.add(store.find(conceptId, tableId) != null);
                        })) {
                  request.setExpectedRevision(1L);
                  assertEquals(
                      409,
                      assertThrows(
                              ClientErrorException.class,
                              () -> service.put(access, conceptId, request))
                          .getResponse()
                          .getStatus());
                  assertNull(store.find(conceptId, tableId));

                  request.setExpectedRevision(0L);
                  service.put(access, conceptId, request);
                  assertNotNull(store.find(conceptId, tableId));
                  final var conflict =
                      assertThrows(
                          ClientErrorException.class,
                          () -> service.remove(access, conceptId, Entity.TABLE, tableId, 0L));
                  assertEquals(409, conflict.getResponse().getStatus());
                  assertNotNull(store.find(conceptId, tableId));
                  service.remove(access, conceptId, Entity.TABLE, tableId, 1L);
                  assertNull(store.find(conceptId, tableId));
                }
              });
          final var update = new RdfLiveWrite.EntityUpdate(Entity.TABLE, tableId);
          assertEquals(List.of(update, update), queued);
          assertEquals(List.of(true, false), rowPresentAtEnqueue);
        });
  }

  @Test
  void theHardDeleteCleanupOfAConceptReprojectsTheAssetsItWasBoundTo() throws Exception {
    final ConnectionType dialect = ScratchDatabase.dialect();
    final List<RdfLiveWrite> submitted = new ArrayList<>();
    try (final var ignored = RdfUpdater.captureWrites(submitted::addAll)) {
      withScratchCapture(
          dialect,
          fixture -> {
            final OntologyConcept customer = concept(fixture, "Customer");
            bind(customer, TABLE, OntologyBindingAssetType.TABLE, List.of());
            bind(customer, TOPIC, OntologyBindingAssetType.TOPIC, List.of());
            submitted.clear();

            new ConceptCleanup().run(customer);

            assertEquals(
                List.of(
                    new RdfLiveWrite.EntityUpdate(Entity.TABLE, TABLE),
                    new RdfLiveWrite.EntityUpdate(Entity.TOPIC, TOPIC)),
                submitted.stream().filter(RdfLiveWrite.EntityUpdate.class::isInstance).toList());
            assertEquals(
                List.of(),
                Entity.getCollectionDAO()
                    .ontologyConceptBindingDAO()
                    .listForAssets(List.of(TABLE.toString(), TOPIC.toString())));
          });
    }
  }

  private static OntologyConcept concept(final Fixture fixture, final String name) {
    return fixture.concepts.create(
        null,
        new OntologyConcept()
            .withId(UUID.randomUUID())
            .withName(name)
            .withOntology(fixture.ontology.getEntityReference())
            .withConceptType(OntologyConceptType.OWL_CLASS)
            .withVersion(0.1)
            .withUpdatedAt(1L)
            .withUpdatedBy("admin"));
  }

  private static void bind(
      final OntologyConcept concept,
      final UUID asset,
      final OntologyBindingAssetType type,
      final List<OntologyColumnBinding> columns) {
    Entity.getCollectionDAO()
        .ontologyConceptBindingDAO()
        .upsert(
            new StoredBinding(
                concept.getId().toString(),
                asset.toString(),
                type.value(),
                "hash" + asset,
                JsonUtils.pojoToJson(columns),
                null,
                null,
                null));
  }

  /**
   * The concept repository's hard-delete cleanup hook, run on its own without the rest of a delete.
   * Built inside the scratch registry, it reads and writes the scratch database.
   */
  private static final class ConceptCleanup extends OntologyConceptRepository {
    void run(OntologyConcept concept) {
      entitySpecificCleanup(concept);
    }
  }
}
