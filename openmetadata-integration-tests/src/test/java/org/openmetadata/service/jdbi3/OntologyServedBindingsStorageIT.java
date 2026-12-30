package org.openmetadata.service.jdbi3;

import static java.util.Comparator.comparing;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.it.tests.ontology.OntologyCaptureFixture.withCapture;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.tests.ontology.OntologyCaptureFixture.Fixture;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyConceptType;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BoundAsset;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.StoredBinding;
import org.openmetadata.service.rdf.translator.ConceptBindingLookup.ServedBinding;
import org.openmetadata.service.rdf.translator.ConceptBindingLookup.ServedColumn;
import org.openmetadata.service.rdf.translator.DatabaseConceptBindingLookup;

/** The SQL that decides which bindings the serving graph states, on both databases. */
@ExtendWith(TestNamespaceExtension.class)
class OntologyServedBindingsStorageIT {
  @Test
  void onlyConceptsAndPropertiesOfALiveOntologysActiveReleaseAreServed(TestNamespace ns) {
    final UUID table = UUID.randomUUID();
    final UUID topic = UUID.randomUUID();
    final UUID unbound = UUID.randomUUID();
    withCapture(
        ns,
        fixture -> {
          final OntologyConcept customer = concept(fixture, "Customer");
          final OntologyProperty email = property(fixture, "email");
          fixture.activate(fixture.capture(ignored -> {}), 0);
          final OntologyConcept prospect = concept(fixture, "Prospect");
          final OntologyProperty phone = property(fixture, "phone");
          bind(
              customer,
              table,
              OntologyBindingAssetType.TABLE,
              List.of(assignment(email, "cust_email"), assignment(phone, "cust_phone")));
          bind(prospect, table, OntologyBindingAssetType.TABLE, List.of());
          bind(customer, topic, OntologyBindingAssetType.TOPIC, List.of());
          final var lookup = new DatabaseConceptBindingLookup(Entity.getCollectionDAO());

          assertEquals(
              Map.of(
                  table,
                  List.of(
                      new ServedBinding(
                          customer.getIri().toString(),
                          List.of(
                              new ServedColumn(email.getIri().toString(), List.of("cust_email"))))),
                  topic,
                  List.of(new ServedBinding(customer.getIri().toString(), List.of()))),
              lookup.servedBindings(List.of(table, topic, unbound)));

          fixture.ontologies.delete("admin", fixture.ontology.getId(), true, false);
          assertEquals(Map.of(), lookup.servedBindings(List.of(table, topic)));
        });
  }

  @Test
  void theAssetsBoundToAnOntologysConceptsArePagedOnceEachInIdOrder(TestNamespace ns) {
    // The SQL orders asset ids as text; UUID.compareTo compares signed halves and disagrees.
    final List<UUID> assets =
        Stream.generate(UUID::randomUUID).limit(4).sorted(comparing(UUID::toString)).toList();
    withCapture(
        ns,
        fixture -> {
          final OntologyConcept customer = concept(fixture, "Customer");
          final OntologyConcept order = concept(fixture, "Order");
          bind(customer, assets.get(2), OntologyBindingAssetType.TABLE, List.of());
          bind(customer, assets.get(0), OntologyBindingAssetType.TOPIC, List.of());
          bind(customer, assets.get(1), OntologyBindingAssetType.TABLE, List.of());
          bind(order, assets.get(1), OntologyBindingAssetType.TABLE, List.of());
          bind(order, assets.get(3), OntologyBindingAssetType.DASHBOARD, List.of());
          final var dao = Entity.getCollectionDAO().ontologyConceptBindingDAO();
          final String ontology = fixture.ontology.getId().toString();

          final List<BoundAsset> first = dao.listBoundAssets(ontology, "", 2);
          final List<BoundAsset> rest = dao.listBoundAssets(ontology, first.getLast().assetId(), 2);

          assertEquals(
              List.of(
                  new BoundAsset("topic", assets.get(0).toString()),
                  new BoundAsset("table", assets.get(1).toString())),
              first);
          assertEquals(
              List.of(
                  new BoundAsset("table", assets.get(2).toString()),
                  new BoundAsset("dashboard", assets.get(3).toString())),
              rest);
          assertEquals(List.of(), dao.listBoundAssets(UUID.randomUUID().toString(), "", 2));
        });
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

  private static OntologyProperty property(final Fixture fixture, final String name) {
    return fixture.properties.create(
        null,
        new OntologyProperty()
            .withId(UUID.randomUUID())
            .withName(name)
            .withOntology(fixture.ontology.getEntityReference())
            .withKind(OntologyPropertyKind.DATA)
            .withVersion(0.1)
            .withUpdatedAt(1L)
            .withUpdatedBy("admin"));
  }

  private static OntologyColumnBinding assignment(
      final OntologyProperty property, final String column) {
    return new OntologyColumnBinding()
        .withPropertyId(property.getId())
        .withColumnPath(List.of(column));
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
}
