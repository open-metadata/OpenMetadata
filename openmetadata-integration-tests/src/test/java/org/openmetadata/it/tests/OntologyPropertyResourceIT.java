package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateOntology;
import org.openmetadata.schema.api.data.CreateOntologyProperty;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.OntologyLiteral;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyReleaseMember;
import org.openmetadata.schema.type.RelationshipCharacteristic;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.services.ontology.OntologyPropertyService;
import org.openmetadata.service.ontology.OntologyReleaseContent;
import org.openmetadata.service.ontology.OntologyReleaseManifest;

@Execution(ExecutionMode.CONCURRENT)
public class OntologyPropertyResourceIT
    extends BaseOntologyIT<OntologyProperty, CreateOntologyProperty> {
  private void assertPropertyFieldRejected(OntologyProperty property, String field, Object value) {
    final var patch = JsonUtils.getObjectMapper().createArrayNode();
    patch
        .addObject()
        .put("op", "replace")
        .put("path", "/" + field)
        .set("value", JsonUtils.valueToTree(value));
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class, () -> entityService().patch(property.getId(), patch))
            .getStatusCode());
  }

  @Test
  void dataValuesRoundTripAndEditsCreateANewVersion(TestNamespace ns) {
    final List<OntologyLiteral> values =
        List.of(
            new OntologyLiteral()
                .withValue("01")
                .withDatatypeIri(URI.create("http://www.w3.org/2001/XMLSchema#integer")),
            new OntologyLiteral()
                .withValue("2")
                .withDatatypeIri(URI.create("http://www.w3.org/2001/XMLSchema#integer")));
    final OntologyProperty created =
        createEntity(
            createMinimalRequest(ns)
                .withKind(OntologyPropertyKind.DATA)
                .withEnumValues(values)
                .withUnit("kg")
                .withIsIdentifier(true));
    final OntologyProperty stored = getEntity(created.getId().toString());
    assertEquals(values, stored.getEnumValues());
    assertEquals("kg", stored.getUnit());
    assertEquals(true, stored.getIsIdentifier());
    final List<OntologyLiteral> revised =
        List.of(
            values.getLast(),
            new OntologyLiteral()
                .withValue("3")
                .withDatatypeIri(URI.create("http://www.w3.org/2001/XMLSchema#integer")));
    stored.setEnumValues(revised);
    stored.setUnit("g");
    final OntologyProperty updated = entityService().update(stored.getId().toString(), stored);
    assertEquals(revised, updated.getEnumValues());
    assertEquals("g", updated.getUnit());
    assertTrue(updated.getVersion() > created.getVersion());
  }

  @Test
  void aDataPropertyCanBeItsClassDisplayNameAndEachClassHasOne(TestNamespace ns) {
    final var request = createMinimalRequest(ns).withKind(OntologyPropertyKind.DATA);
    final var ontology = SdkClients.adminClient().ontologies().getByName(request.getOntology());
    final URI customer =
        URI.create("https://example.org/display/" + ns.shortPrefix() + "/Customer");
    final URI order = URI.create("https://example.org/display/" + ns.shortPrefix() + "/Order");
    BaseOntologyApprovalIT.declareClass(ontology, "Customer", customer);
    BaseOntologyApprovalIT.declareClass(ontology, "Order", order);

    final OntologyProperty first =
        createEntity(request.withDomain(List.of(customer)).withIsDisplayName(true));
    assertEquals(true, getEntity(first.getId().toString()).getIsDisplayName());

    final CreateOntologyProperty second =
        createRequest(ns.prefix("secondName"), ns)
            .withKind(OntologyPropertyKind.DATA)
            .withDomain(List.of(customer))
            .withIsDisplayName(true);
    final OpenMetadataException rejected =
        assertThrows(OpenMetadataException.class, () -> createEntity(second));
    assertEquals(400, rejected.getStatusCode());
    assertTrue(rejected.getMessage().contains("at most one display-name property"));

    final OntologyProperty other = createEntity(second.withDomain(List.of(order)));
    assertEquals(true, getEntity(other.getId().toString()).getIsDisplayName());
    other.setDomain(List.of(customer));
    assertPropertyFieldRejected(other, "domain", List.of(customer));
    assertEquals(List.of(order), getEntity(other.getId().toString()).getDomain());

    final OntologyProperty cleared = getEntity(first.getId().toString());
    cleared.setIsDisplayName(null);
    final OntologyProperty updated = entityService().update(cleared.getId().toString(), cleared);
    assertEquals(null, updated.getIsDisplayName());
    final var move = JsonUtils.getObjectMapper().createArrayNode();
    move.addObject()
        .put("op", "replace")
        .put("path", "/domain/0")
        .put("value", customer.toString());
    assertEquals(
        customer.toString(),
        entityService().patch(other.getId(), move).getDomain().getFirst().toString());
  }

  @Test
  void theFlagCanBeSetOnAnExistingPropertyAndASecondOneIsRefusedByPutAndPatch(TestNamespace ns) {
    final var request = createMinimalRequest(ns).withKind(OntologyPropertyKind.DATA);
    final var ontology = SdkClients.adminClient().ontologies().getByName(request.getOntology());
    final URI customer = URI.create("https://example.org/display/" + ns.shortPrefix() + "/Buyer");
    BaseOntologyApprovalIT.declareClass(ontology, "Buyer", customer);
    final OntologyProperty first = createEntity(request.withDomain(List.of(customer)));
    final OntologyProperty second =
        createEntity(
            createRequest(ns.prefix("buyerCode"), ns)
                .withKind(OntologyPropertyKind.DATA)
                .withDomain(List.of(customer)));
    assertEquals(null, getEntity(first.getId().toString()).getIsDisplayName());

    final var flag = JsonUtils.getObjectMapper().createArrayNode();
    flag.addObject().put("op", "add").put("path", "/isDisplayName").put("value", true);
    assertEquals(true, entityService().patch(first.getId(), flag).getIsDisplayName());
    assertEquals(true, getEntity(first.getId().toString()).getIsDisplayName());

    final CreateOntologyProperty flagSecond =
        createRequest(second.getName(), ns)
            .withKind(OntologyPropertyKind.DATA)
            .withDomain(List.of(customer))
            .withIsDisplayName(true);
    final OpenMetadataException put =
        assertThrows(
            OpenMetadataException.class,
            () -> SdkClients.adminClient().ontologyProperties().upsert(flagSecond));
    assertEquals(400, put.getStatusCode());
    assertEquals(
        "Ontology validation failed: A class has at most one display-name property, but "
            + flagSecond.getIri()
            + " and "
            + first.getIri()
            + " both name the same class",
        put.getMessage());
    assertEquals(null, getEntity(second.getId().toString()).getIsDisplayName());
    final OpenMetadataException patch =
        assertThrows(
            OpenMetadataException.class, () -> entityService().patch(second.getId(), flag));
    assertEquals(400, patch.getStatusCode());
    assertEquals(null, getEntity(second.getId().toString()).getIsDisplayName());
  }

  @Test
  void restoringAFlaggedPropertyIntoAClassThatAlreadyHasOneIsRefused(TestNamespace ns) {
    final var request = createMinimalRequest(ns).withKind(OntologyPropertyKind.DATA);
    final var ontology = SdkClients.adminClient().ontologies().getByName(request.getOntology());
    final URI shop = URI.create("https://example.org/display/" + ns.shortPrefix() + "/Shop");
    BaseOntologyApprovalIT.declareClass(ontology, "Shop", shop);
    final OntologyProperty original =
        createEntity(request.withDomain(List.of(shop)).withIsDisplayName(true));
    deleteEntity(original.getId().toString());
    final OntologyProperty replacement =
        createEntity(
            createRequest(ns.prefix("shopName"), ns)
                .withKind(OntologyPropertyKind.DATA)
                .withDomain(List.of(shop))
                .withIsDisplayName(true));

    final OpenMetadataException refused =
        assertThrows(OpenMetadataException.class, () -> restoreEntity(original.getId().toString()));
    assertEquals(400, refused.getStatusCode());
    assertTrue(refused.getMessage().contains("at most one display-name property"));
    assertEquals(true, getEntity(replacement.getId().toString()).getIsDisplayName());
  }

  @Test
  void aFalseFlagIsStoredAsAnAbsentFlagAndProjectsLikeOne(TestNamespace ns) {
    final OntologyProperty explicit =
        createEntity(
            createMinimalRequest(ns).withKind(OntologyPropertyKind.DATA).withIsDisplayName(false));
    final OntologyProperty absent =
        createEntity(
            createRequest(ns.prefix("absentFlag"), ns).withKind(OntologyPropertyKind.DATA));
    final OntologyProperty storedExplicit = getEntity(explicit.getId().toString());
    final OntologyProperty storedAbsent = getEntity(absent.getId().toString());

    assertEquals(null, storedExplicit.getIsDisplayName());
    assertFalse(JsonUtils.valueToTree(storedExplicit).has("isDisplayName"));
    assertEquals(sealedDigest(storedAbsent), sealedDigest(storedExplicit));

    final OntologyProperty flagged = storedExplicit.withIsDisplayName(true);
    assertEquals(
        true, entityService().update(flagged.getId().toString(), flagged).getIsDisplayName());
    final OntologyProperty cleared = getEntity(flagged.getId().toString()).withIsDisplayName(false);
    assertEquals(
        null, entityService().update(cleared.getId().toString(), cleared).getIsDisplayName());
  }

  /** The digest of the sealed content of a property, with the identity fields made equal. */
  private static String sealedDigest(OntologyProperty property) {
    final ObjectNode content = OntologyReleaseContent.project(property);
    content.put("id", "00000000-0000-0000-0000-0000000000b1");
    content.put("name", "sealed");
    content.put("fullyQualifiedName", "sealed");
    content.put("iri", "https://example.org/sealed");
    content.with("ontology").put("id", "00000000-0000-0000-0000-0000000000c1");
    return OntologyReleaseManifest.digest(
        List.of(
            OntologyReleaseManifest.member(
                UUID.fromString("00000000-0000-0000-0000-0000000000a1"),
                OntologyReleaseMember.MemberKind.PROPERTY,
                UUID.fromString("00000000-0000-0000-0000-0000000000b1"),
                content)));
  }

  @Test
  void onlyADataPropertyMayBeADisplayName(TestNamespace ns) {
    final var request = createMinimalRequest(ns).withIsDisplayName(true);
    for (final OntologyPropertyKind kind :
        List.of(OntologyPropertyKind.OBJECT, OntologyPropertyKind.ANNOTATION)) {
      assertEquals(
          400,
          assertThrows(OpenMetadataException.class, () -> createEntity(request.withKind(kind)))
              .getStatusCode());
    }
  }

  @Test
  void aPropertyWithoutTheFlagReadsBackWithoutIt(TestNamespace ns) {
    final OntologyProperty created =
        createEntity(createMinimalRequest(ns).withKind(OntologyPropertyKind.DATA));
    assertEquals(null, getEntity(created.getId().toString()).getIsDisplayName());
  }

  @Test
  void enumerationMetadataIsValidatedOnEveryWrite(TestNamespace ns) {
    final CreateOntologyProperty request =
        createMinimalRequest(ns).withEnumValues(List.of(new OntologyLiteral().withValue("Gold")));
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> createEntity(request)).getStatusCode());
    request.withEnumValues(List.of()).withUnit("kg");
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> createEntity(request)).getStatusCode());
    request.withUnit(null).withIsIdentifier(true);
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> createEntity(request)).getStatusCode());
    final OntologyProperty created = createEntity(request.withKind(OntologyPropertyKind.DATA));
    created.setEnumValues(
        List.of(
            new OntologyLiteral()
                .withValue("one")
                .withDatatypeIri(URI.create("http://www.w3.org/2001/XMLSchema#integer")),
            new OntologyLiteral()
                .withValue("2")
                .withDatatypeIri(URI.create("http://www.w3.org/2001/XMLSchema#integer"))));
    assertPropertyFieldRejected(created, "enumValues", created.getEnumValues());
    created.setEnumValues(
        List.of(new OntologyLiteral().withValue("Gold"), new OntologyLiteral().withValue("Gold")));
    assertPropertyFieldRejected(created, "enumValues", created.getEnumValues());
    assertEquals(List.of(), getEntity(created.getId().toString()).getEnumValues());
  }

  @Test
  void propertyReferencesPreserveTheirExactIriSpelling(TestNamespace ns) {
    List<String> spellings =
        List.of("HTTPS://EXAMPLE.org/客户%2fOriginal", "https://example.org/客户%2fOriginal");
    List<URI> references = spellings.stream().map(URI::create).toList();
    final var request = createMinimalRequest(ns);
    declareProperties(request, references);
    final var ontology = SdkClients.adminClient().ontologies().getByName(request.getOntology());
    for (int index = 0; index < references.size(); index++) {
      BaseOntologyApprovalIT.declareClass(ontology, "Class" + index, references.get(index));
    }
    OntologyProperty created =
        createEntity(
            request
                .withDomain(references)
                .withRange(references)
                .withDisjointWith(references)
                .withInverse(references.getFirst()));
    final var chain =
        createEntity(
            new CreateOntologyProperty()
                .withName("Chain")
                .withOntology(request.getOntology())
                .withKind(OntologyPropertyKind.OBJECT)
                .withPropertyChain(references));
    OntologyProperty stored = getEntity(created.getId().toString());
    assertEquals(spellings, stored.getDomain().stream().map(URI::toString).toList());
    assertEquals(spellings, stored.getRange().stream().map(URI::toString).toList());
    assertEquals(spellings, stored.getDisjointWith().stream().map(URI::toString).toList());
    assertEquals(
        spellings,
        getEntity(chain.getId().toString()).getPropertyChain().stream()
            .map(URI::toString)
            .toList());
    assertEquals(spellings.getFirst(), stored.getInverse().toString());

    stored.setDomain(List.of(references.getLast()));
    entityService().update(stored.getId().toString(), stored);
    assertEquals(
        List.of(spellings.getLast()),
        getEntity(stored.getId().toString()).getDomain().stream().map(URI::toString).toList());
  }

  @Test
  void dateDataPropertiesRangeOverTheOwl2DateDatatype(TestNamespace ns) {
    final CreateOntologyProperty request =
        createMinimalRequest(ns)
            .withKind(OntologyPropertyKind.DATA)
            .withRange(List.of(URI.create("http://www.w3.org/2001/XMLSchema#date")));
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> createEntity(request)).getStatusCode());
    final URI date = URI.create("https://open-metadata.org/ontology/date");
    final OntologyProperty created = createEntity(request.withRange(List.of(date)));
    assertEquals(List.of(date), getEntity(created.getId().toString()).getRange());
  }

  @Test
  void propertySetsRejectDuplicateIrisButChainsAllowRepetition(TestNamespace ns) {
    URI iri = URI.create("https://example.org/Customer");
    List<URI> duplicates = List.of(iri, iri);
    CreateOntologyProperty request = createMinimalRequest(ns).withDomain(duplicates);
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> createEntity(request)).getStatusCode());
    request.withDomain(null).withRange(duplicates);
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> createEntity(request)).getStatusCode());
    request.withRange(null).withDisjointWith(duplicates);
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> createEntity(request)).getStatusCode());
    declareProperties(request, List.of(iri));
    OntologyProperty property =
        createEntity(request.withDisjointWith(null).withPropertyChain(duplicates));
    assertEquals(duplicates, getEntity(property.getId().toString()).getPropertyChain());
  }

  @Test
  void propertyKindConstrainsItsCharacteristics(TestNamespace ns) {
    CreateOntologyProperty request =
        createMinimalRequest(ns)
            .withKind(OntologyPropertyKind.ANNOTATION)
            .withCharacteristics(Set.of(RelationshipCharacteristic.FUNCTIONAL));
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> createEntity(request)).getStatusCode());
    OntologyProperty property = createEntity(request.withKind(OntologyPropertyKind.DATA));

    property.setCharacteristics(Set.of(RelationshipCharacteristic.TRANSITIVE));
    assertPropertyFieldRejected(property, "characteristics", property.getCharacteristics());
    assertEquals(
        Set.of(RelationshipCharacteristic.FUNCTIONAL),
        getEntity(property.getId().toString()).getCharacteristics());
  }

  @Test
  void propertyChainsRequireAtLeastTwoObjectProperties(TestNamespace ns) {
    CreateOntologyProperty request =
        createMinimalRequest(ns)
            .withPropertyChain(List.of(URI.create("https://example.org/first")));
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> createEntity(request)).getStatusCode());
    List<URI> chain =
        List.of(URI.create("https://example.org/first"), URI.create("https://example.org/second"));
    declareProperties(request, chain);
    OntologyProperty property = createEntity(request.withPropertyChain(chain));
    assertEquals(chain, getEntity(property.getId().toString()).getPropertyChain());
  }

  private static void declareProperties(CreateOntologyProperty owner, List<URI> iris) {
    for (int index = 0; index < iris.size(); index++) {
      SdkClients.adminClient()
          .ontologyProperties()
          .create(
              new CreateOntologyProperty()
                  .withOntology(owner.getOntology())
                  .withName("Reference" + index)
                  .withIri(iris.get(index))
                  .withKind(OntologyPropertyKind.OBJECT));
    }
  }

  @Override
  protected OntologyPropertyService entityService() {
    return SdkClients.adminClient().ontologyProperties();
  }

  @Override
  protected CreateOntologyProperty createMinimalRequest(TestNamespace ns) {
    return createRequest(ns.prefix("ontologyProperty"), ns);
  }

  @Override
  protected CreateOntologyProperty createRequest(String name, TestNamespace ns) {
    return new CreateOntologyProperty()
        .withName(name)
        .withDescription("Ontology definition")
        .withIri(definitionIri(name, ns))
        .withOntology(parent(ns).getFullyQualifiedName())
        .withKind(OntologyPropertyKind.OBJECT);
  }

  private static Ontology parent(TestNamespace ns) {
    Ontology ontology =
        SdkClients.adminClient()
            .ontologies()
            .upsert(
                new CreateOntology()
                    .withName(ns.prefix("ontology"))
                    .withIri(URI.create("https://example.org/ontology/" + ns.shortPrefix()))
                    .withNamespace(URI.create("https://example.org/ontology/")));
    return ns.trackRoot("ontology", ontology);
  }

  @Override
  protected OntologyProperty createEntity(CreateOntologyProperty request) {
    return SdkClients.adminClient().ontologyProperties().create(request);
  }

  @Override
  protected OntologyProperty getEntity(String id) {
    return SdkClients.adminClient().ontologyProperties().get(id);
  }

  @Override
  protected OntologyProperty getEntityByName(String name) {
    return SdkClients.adminClient().ontologyProperties().getByName(name);
  }

  @Override
  protected ListResponse<OntologyProperty> listEntities(ListParams params) {
    return SdkClients.adminClient().ontologyProperties().list(params);
  }

  @Override
  protected OntologyProperty patchEntity(String id, OntologyProperty entity) {
    return SdkClients.adminClient().ontologyProperties().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().ontologyProperties().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().ontologyProperties().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    SdkClients.adminClient()
        .ontologyProperties()
        .delete(id, Map.of("hardDelete", "true", "recursive", "true"));
  }

  @Override
  protected String getEntityType() {
    return "ontologyProperty";
  }

  @Override
  protected String getResourcePath() {
    return "/v1/ontologyProperties/";
  }

  @Override
  protected void validateCreatedEntity(OntologyProperty entity, CreateOntologyProperty request) {
    assertEquals(request.getIri(), entity.getIri());
  }
}
