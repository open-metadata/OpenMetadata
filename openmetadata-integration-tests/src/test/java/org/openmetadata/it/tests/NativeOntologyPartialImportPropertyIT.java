package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.OntologyChangeSetTestSupport;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.NativeOntologyImportFormat;
import org.openmetadata.schema.api.data.NativeOntologyImportItem;
import org.openmetadata.schema.api.data.NativeOntologyImportItemStatus;
import org.openmetadata.schema.api.data.NativeOntologyImportPreview;
import org.openmetadata.schema.api.data.PreviewNativeOntologyImport;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeSetState;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.service.ontology.NativeOntologyCsvCodec;
import org.openmetadata.service.rdf.NativeOntologyRdfImporter;

/** A partial import never leaves a property whose domain or range is a concept that was not kept. */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class NativeOntologyPartialImportPropertyIT extends BaseOntologyApprovalIT {
  private static final String MODEL =
      """
      @prefix owl: <http://www.w3.org/2002/07/owl#> .
      @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
      @prefix ex: <https://example.org/partialProperty/%s/> .
      ex:Account a owl:Class ; rdfs:label "Account" .
      ex:Ledger a owl:Class ; rdfs:label "Ledger" .
      ex:owns a owl:ObjectProperty ; rdfs:label "owns" ; rdfs:domain ex:Account ; rdfs:range ex:Ledger .
      """;

  private static final String NAMES =
      """
      @prefix owl: <http://www.w3.org/2002/07/owl#> .
      @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
      @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
      @prefix ex: <https://example.org/displayNames/%s/> .
      ex:Account a owl:Class ; rdfs:label "Account" .
      ex:%s a owl:DatatypeProperty ; rdfs:label "%<s" ; rdfs:domain ex:Account ;
        rdfs:range xsd:string ;
        <https://open-metadata.org/ontology/displayNameIntent> true .
      """;

  @Test
  void anAppliedPropertyWhoseDomainConceptWasLeftOutIsRefusedNamingTheOperationAndConcept(
      TestNamespace ns) {
    final var client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "propRefused");
    final NativeOntologyImportPreview preview =
        client.ontologies().previewImport(ontology.getId(), file(ns));
    final UUID property = operationOf(preview, "owns");

    final var chosen =
        preview.getChangeSet().getOperations().stream()
            .filter(operation -> !operation.getId().equals(operationOf(preview, "Account")))
            .toList();
    final OpenMetadataException refusal =
        assertThrows(OpenMetadataException.class, () -> apply(ns, ontology, preview, chosen, "r"));

    assertEquals(400, refusal.getStatusCode());
    assertTrue(refusal.getMessage().contains(property.toString()), refusal.getMessage());
    assertTrue(
        refusal
            .getMessage()
            .contains("https://example.org/partialProperty/" + ns.shortPrefix() + "/Account"),
        refusal.getMessage());
    assertEquals(Set.of(), conceptNames(ontology));
  }

  @Test
  void droppingThePropertyWithItsConceptOrKeepingEverythingApplies(TestNamespace ns) {
    final var client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "propAccepted");
    final NativeOntologyImportPreview preview =
        client.ontologies().previewImport(ontology.getId(), file(ns));
    final UUID account = operationOf(preview, "Account");
    final UUID property = operationOf(preview, "owns");

    final var chosen =
        preview.getChangeSet().getOperations().stream()
            .filter(
                operation ->
                    !operation.getId().equals(account) && !operation.getId().equals(property))
            .toList();
    apply(ns, ontology, preview, chosen, "dropBoth");
    assertEquals(Set.of("Ledger"), conceptNames(ontology));
    assertEquals(Set.of(), propertyNames(ontology));

    final Ontology whole = createOntology(ns, "propWhole");
    final NativeOntologyImportPreview all =
        client.ontologies().previewImport(whole.getId(), file(ns));
    apply(ns, whole, all, all.getChangeSet().getOperations(), "keepAll");
    assertEquals(Set.of("Account", "Ledger"), conceptNames(whole));
    assertEquals(Set.of("owns"), propertyNames(whole));
  }

  @Test
  void aSecondDisplayNamePropertyForAClassIsSkippedByPreviewAndRefusedOnApply(TestNamespace ns) {
    final var client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "displayNames");
    final NativeOntologyImportPreview first =
        client.ontologies().previewImport(ontology.getId(), names(ns, "accountName"));
    apply(ns, ontology, first, first.getChangeSet().getOperations(), "firstName");
    assertEquals(Set.of("accountName"), propertyNames(ontology));

    final NativeOntologyImportPreview second =
        client.ontologies().previewImport(ontology.getId(), names(ns, "accountLabel"));
    final NativeOntologyImportItem skipped =
        second.getSummary().getItems().stream()
            .filter(item -> item.getLabel().equals("accountLabel"))
            .findFirst()
            .orElseThrow();
    assertEquals(NativeOntologyImportItemStatus.SKIPPED, skipped.getStatus());
    assertTrue(skipped.getReason().contains("at most one display-name property"));
    assertEquals(0, second.getChangeSet().getOperations().size());

    final OntologyChangeOperation forged =
        JsonUtils.deepCopy(
            first.getChangeSet().getOperations().stream()
                .filter(operation -> operation.getProperty() != null)
                .findFirst()
                .orElseThrow(),
            OntologyChangeOperation.class);
    forged.setId(UUID.randomUUID());
    forged
        .getProperty()
        .withId(UUID.randomUUID())
        .withName("accountLabel")
        .withFullyQualifiedName(ontology.getFullyQualifiedName() + ".accountLabel")
        .withIri(URI.create(forged.getProperty().getIri() + "Label"));
    final OpenMetadataException refusal =
        assertThrows(
            OpenMetadataException.class,
            () -> apply(ns, ontology, second, List.of(forged), "secondName"));

    assertTrue(
        refusal.getMessage().contains("at most one display-name property"), refusal.getMessage());
    assertEquals(Set.of("accountName"), propertyNames(ontology));
  }

  @Test
  void aCsvRowThatMakesTheFlaggedPropertyAnObjectPropertyIsPreviewedAndAppliedWithoutTheFlag(
      TestNamespace ns) {
    final var client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "kindChange");
    final NativeOntologyImportPreview first =
        client.ontologies().previewImport(ontology.getId(), names(ns, "accountName"));
    apply(ns, ontology, first, first.getChangeSet().getOperations(), "flagged");
    assertEquals(true, storedProperty(ontology, "accountName").getIsDisplayName());

    final NativeOntologyImportPreview preview =
        client
            .ontologies()
            .previewImport(
                ontology.getId(),
                csvOf(
                    ns,
                    """
                    ex:Account a owl:Class ; rdfs:label "Account" .
                    ex:accountName a owl:ObjectProperty ; rdfs:label "accountName" ;
                      rdfs:domain ex:Account ; rdfs:range ex:Account .
                    """));

    assertEquals(1, preview.getSummary().getCounts().getUpdatedProperties());
    assertEquals(1, preview.getChangeSet().getOperations().size());
    apply(ns, ontology, preview, preview.getChangeSet().getOperations(), "toObject");
    final OntologyProperty stored = storedProperty(ontology, "accountName");
    assertEquals(OntologyPropertyKind.OBJECT, stored.getKind());
    assertNull(stored.getIsDisplayName());
  }

  @Test
  void
      aCsvRowThatAddsADomainClassWithADisplayNamePropertyIsRefusedByPreviewAndAForgedUpdateIsRefusedByApply(
          TestNamespace ns) {
    final var client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "domainSibling");
    final String both =
        """
        ex:Account a owl:Class ; rdfs:label "Account" .
        ex:Ledger a owl:Class ; rdfs:label "Ledger" .
        ex:accountName a owl:DatatypeProperty ; rdfs:label "accountName" ;
          rdfs:domain ex:Account ; rdfs:range xsd:string ;
          <https://open-metadata.org/ontology/displayNameIntent> true .
        ex:ledgerName a owl:DatatypeProperty ; rdfs:label "ledgerName" ;
          rdfs:domain ex:Ledger ; rdfs:range xsd:string ;
          <https://open-metadata.org/ontology/displayNameIntent> true .
        """;
    final NativeOntologyImportPreview first =
        client.ontologies().previewImport(ontology.getId(), turtleOf(ns, both));
    apply(ns, ontology, first, first.getChangeSet().getOperations(), "twoClasses");

    final NativeOntologyImportPreview preview =
        client
            .ontologies()
            .previewImport(
                ontology.getId(),
                csvOf(
                    ns,
                    both.replace("rdfs:domain ex:Account", "rdfs:domain ex:Account, ex:Ledger")));

    final NativeOntologyImportItem item =
        preview.getSummary().getItems().stream()
            .filter(candidate -> candidate.getLabel().equals("accountName"))
            .findFirst()
            .orElseThrow();
    assertEquals(NativeOntologyImportItemStatus.SKIPPED, item.getStatus());
    assertTrue(item.getReason().contains("at most one display-name property"), item.getReason());
    assertEquals(0, preview.getChangeSet().getOperations().size());
    final URI account =
        URI.create("https://example.org/displayNames/" + ns.shortPrefix() + "/Account");
    final URI ledger =
        URI.create("https://example.org/displayNames/" + ns.shortPrefix() + "/Ledger");
    assertEquals(List.of(account), storedProperty(ontology, "accountName").getDomain());

    final NativeOntologyImportPreview described =
        client
            .ontologies()
            .previewImport(
                ontology.getId(),
                csvOf(
                    ns,
                    both.replace(
                        "rdfs:label \"accountName\" ;",
                        "rdfs:label \"accountName\" ; rdfs:comment \"The account name\" ;")));
    final OntologyChangeOperation forged =
        JsonUtils.deepCopy(
            described.getChangeSet().getOperations().stream()
                .filter(operation -> operation.getProperty() != null)
                .findFirst()
                .orElseThrow(),
            OntologyChangeOperation.class);
    assertEquals(1, described.getChangeSet().getOperations().size());
    forged.getProperty().setDomain(List.of(account, ledger));
    final OpenMetadataException refusal =
        assertThrows(
            OpenMetadataException.class,
            () -> apply(ns, ontology, described, List.of(forged), "forgedDomain"));

    assertEquals(400, refusal.getStatusCode());
    assertEquals(
        "Ontology validation failed: A class has at most one display-name property, but "
            + account.toString().replace("/Account", "/accountName")
            + " and "
            + account.toString().replace("/Account", "/ledgerName")
            + " both name the same class",
        refusal.getMessage());
    assertEquals(List.of(account), storedProperty(ontology, "accountName").getDomain());
  }

  private static OntologyProperty storedProperty(Ontology ontology, String name) {
    final var client = SdkClients.adminClient();
    final UUID id =
        client
            .ontologyProperties()
            .list(new ListParams().addFilter("ontology", ontology.getFullyQualifiedName()))
            .getData()
            .stream()
            .filter(item -> item.getName().equals(name))
            .findFirst()
            .orElseThrow()
            .getId();
    return client.ontologyProperties().get(id);
  }

  private static final String PREFIXES =
      """
      @prefix owl: <http://www.w3.org/2002/07/owl#> .
      @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
      @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
      @prefix ex: <https://example.org/displayNames/%s/> .
      """;

  private static PreviewNativeOntologyImport turtleOf(TestNamespace ns, String body) {
    return new PreviewNativeOntologyImport()
        .withFormat(NativeOntologyImportFormat.TURTLE)
        .withData(PREFIXES.formatted(ns.shortPrefix()) + body);
  }

  private static PreviewNativeOntologyImport csvOf(TestNamespace ns, String body) {
    return new PreviewNativeOntologyImport()
        .withFormat(NativeOntologyImportFormat.CSV)
        .withData(
            NativeOntologyCsvCodec.write(
                new NativeOntologyRdfImporter().read(turtleOf(ns, body)).document()));
  }

  private static PreviewNativeOntologyImport names(TestNamespace ns, String property) {
    return new PreviewNativeOntologyImport()
        .withFormat(NativeOntologyImportFormat.TURTLE)
        .withData(NAMES.formatted(ns.shortPrefix(), property));
  }

  private static Set<String> propertyNames(Ontology ontology) {
    return SdkClients.adminClient()
        .ontologyProperties()
        .list(new ListParams().addFilter("ontology", ontology.getFullyQualifiedName()))
        .getData()
        .stream()
        .map(OntologyProperty::getName)
        .collect(Collectors.toSet());
  }

  private static UUID operationOf(NativeOntologyImportPreview preview, String label) {
    return preview.getSummary().getItems().stream()
        .filter(item -> item.getLabel().equals(label))
        .map(NativeOntologyImportItem::getOperationId)
        .findFirst()
        .orElseThrow();
  }

  private static Set<String> conceptNames(Ontology ontology) {
    return SdkClients.adminClient()
        .ontologyConcepts()
        .list(new ListParams().addFilter("ontology", ontology.getFullyQualifiedName()))
        .getData()
        .stream()
        .map(OntologyConcept::getName)
        .collect(Collectors.toSet());
  }

  private static void apply(
      TestNamespace ns,
      Ontology ontology,
      NativeOntologyImportPreview preview,
      java.util.List<OntologyChangeOperation> chosen,
      String name) {
    final var client = SdkClients.adminClient();
    final var draft =
        ns.trackRoot(
            "ontologyChangeSet",
            client
                .ontologyChangeSets()
                .create(
                    preview
                        .getChangeSet()
                        .withName(ns.prefix(name))
                        .withOperations(chosen)
                        .withUndoCursor(chosen.size())));
    assertEquals(
        OntologyChangeSetState.APPLIED,
        OntologyChangeSetTestSupport.applyOntologyChangeSet(client, draft, ns, name + "Editor")
            .getState());
  }

  private static PreviewNativeOntologyImport file(TestNamespace ns) {
    return new PreviewNativeOntologyImport()
        .withFormat(NativeOntologyImportFormat.TURTLE)
        .withData(MODEL.formatted(ns.shortPrefix()));
  }
}
