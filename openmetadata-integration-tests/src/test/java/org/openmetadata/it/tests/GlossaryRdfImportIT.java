/*
 *  Copyright 2024 Collate.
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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.RelationshipTypeTestSupport;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.ConceptMapping;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateRelationshipType;
import org.openmetadata.schema.entity.Type;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.entity.type.CustomProperty;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.RelationProvenance;
import org.openmetadata.schema.type.RelationshipPaletteKey;
import org.openmetadata.schema.type.RelationshipTypeCategory;
import org.openmetadata.schema.type.TermRelation;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.ontology.RelationshipTypeIds;

/**
 * End-to-end test for the RDF vocabulary import endpoint
 * ({@code PUT /v1/glossaries/name/{name}/importRdf}). Verifies that vocabulary is materialized as
 * real, editable glossary terms with hierarchy, synonyms, canonical IRIs, SKOS concept mappings,
 * governed relationship types and ordinary glossary custom properties.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class GlossaryRdfImportIT {

  private final Set<String> customPropertyNames = new HashSet<>();
  private final Set<UUID> relationshipTypeIds = new HashSet<>();

  private static final HttpClient HTTP_CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
  private static final String ONTOLOGY =
      """
      @prefix skos: <http://www.w3.org/2004/02/skos/core#> .
      @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
      @prefix owl:  <http://www.w3.org/2002/07/owl#> .
      @prefix hcp:  <http://example.com/ontology/hcp#> .
      @prefix sct:  <http://snomed.info/id/> .
      @prefix xsd:  <http://www.w3.org/2001/XMLSchema#> .

      hcp:HealthcareProvider a skos:Concept ;
          skos:prefLabel "Healthcare Provider" ;
          skos:definition "A person who delivers care." ;
          skos:altLabel "HCP" , "Provider" ;
          skos:closeMatch sct:158965000 .

      hcp:Physician a owl:Class ;
          skos:prefLabel "Physician" ;
          rdfs:subClassOf hcp:HealthcareProvider ;
          hcp:prescribes hcp:Drug .

      hcp:Drug a skos:Concept ;
          skos:prefLabel "Drug" .

      hcp:prescribes a owl:ObjectProperty ;
          rdfs:label "prescribes" .

      hcp:hasNpiNumber a owl:DatatypeProperty ;
          rdfs:domain hcp:HealthcareProvider ;
          rdfs:range xsd:string .
      """;

  @AfterEach
  void cleanup(TestNamespace ns) throws Exception {
    NamespaceCleanup.deleteRoots(ns.drainTrackedRoots());
    customPropertyNames.forEach(this::deleteCustomProperty);
    RelationshipTypeTestSupport.hardDeleteAll(relationshipTypeIds);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void skipsExistingCustomPropertyWithoutChangingItsDefinition(boolean dryRun, TestNamespace ns)
      throws Exception {
    Glossary glossary = GlossaryTestFactory.createWithName(ns, "glossary" + dryRun);
    String propertyName = "status" + ns.shortPrefix();
    CustomProperty original =
        new CustomProperty()
            .withName(propertyName)
            .withDisplayName("Business status")
            .withDescription("Shared status maintained outside RDF imports")
            .withPropertyType(getType("string").getEntityReference());
    customPropertyNames.add(propertyName);
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/metadata/types/" + getType("glossaryTerm").getId(),
            original,
            Type.class);

    JsonNode result =
        importRdfBody(
            glossary.getName(),
            ontologyFor(glossary.getName()).replace("hasNpiNumber", propertyName),
            dryRun);

    CustomProperty actual =
        getType("glossaryTerm").getCustomProperties().stream()
            .filter(property -> propertyName.equals(property.getName()))
            .findFirst()
            .orElseThrow();
    assertEquals(original.getDisplayName(), actual.getDisplayName());
    assertEquals(original.getDescription(), actual.getDescription());
    assertEquals(original.getPropertyType().getId(), actual.getPropertyType().getId());
    assertEquals(0, result.path("customPropertiesCreated").asInt(), result.toString());
    assertTrue(result.path("messages").toString().contains(propertyName), result.toString());
    assertTrue(result.path("messages").toString().contains("already exists"), result.toString());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void skipsDatatypePropertiesWhoseNamesCollideWithinTheImport(boolean dryRun, TestNamespace ns)
      throws Exception {
    Glossary glossary = GlossaryTestFactory.createWithName(ns, "glossary" + dryRun);
    String propertyName = "status" + ns.shortPrefix();
    customPropertyNames.add(propertyName);
    String ontology =
        ontologyFor(glossary.getName()).replace("hasNpiNumber", propertyName)
            + "\n<http://other.example/"
            + propertyName
            + "> a owl:DatatypeProperty ; rdfs:range xsd:string .";

    JsonNode result = importRdfBody(glossary.getName(), ontology, dryRun);

    assertEquals(1, result.path("customPropertiesCreated").asInt(), result.toString());
    assertTrue(result.path("messages").toString().contains(propertyName), result.toString());
    assertEquals(
        dryRun ? 0 : 1,
        getType("glossaryTerm").getCustomProperties().stream()
            .filter(property -> propertyName.equals(property.getName()))
            .count());
  }

  @Test
  void importsOwlOntologyIntoGlossary(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    String glossaryName = glossary.getName();

    JsonNode result = importRdf(glossaryName, false);
    String detail = " | result=" + result;
    assertFalse(result.get("dryRun").asBoolean(), detail);
    assertTrue(result.get("termsCreated").asInt() >= 3, "all three concepts become terms" + detail);
    assertTrue(
        result.get("relationsAdded").asInt() >= 1, "custom prescribes relation wired" + detail);
    assertTrue(result.get("conceptMappingsAdded").asInt() >= 1, "external closeMatch" + detail);
    assertTrue(
        result.get("customPropertiesCreated").asInt() >= 1,
        "datatype property -> released glossary custom property" + detail);

    GlossaryTerm provider = getTerm(glossaryName + ".HealthcareProvider");
    assertNotNull(provider.getIri(), "canonical ontology IRI is persisted");
    assertTrue(provider.getSynonyms().contains("HCP"), "altLabel -> synonym");
    assertFalse(provider.getConceptMappings().isEmpty(), "SKOS closeMatch -> conceptMapping");
    assertEquals(
        EntityStatus.APPROVED,
        provider.getEntityStatus(),
        "without reviewers, imported terms default to Approved");

    GlossaryTerm physician = getTerm(glossaryName + ".HealthcareProvider.Physician");
    assertNotNull(physician.getParent(), "rdfs:subClassOf -> parent");
    assertEquals("HealthcareProvider", physician.getParent().getName());
    assertTrue(
        physician.getRelatedTerms().stream()
            .anyMatch(
                relation -> relationshipTypeName(glossaryName).equals(relation.getRelationType())),
        "object property -> typed relatedTerm");
  }

  @Test
  void importsEveryBroaderEdgeInPolyhierarchy(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    String diamondOntology =
        """
        @prefix skos: <http://www.w3.org/2004/02/skos/core#> .
        @prefix hcp:  <http://example.com/ontology/diamond#> .
        @prefix ext:  <http://external.example.com/ontology#> .

        hcp:AlphaParent a skos:Concept ; skos:prefLabel "Alpha Parent" .
        hcp:ZuluParent a skos:Concept ; skos:prefLabel "Zulu Parent" .
        hcp:Child a skos:Concept ;
            skos:prefLabel "Child" ;
            skos:broader hcp:ZuluParent, hcp:AlphaParent, ext:ExternalParent .
        """;

    JsonNode result = importRdfBody(glossary.getName(), diamondOntology);
    GlossaryTerm child = getTerm(glossary.getName() + ".AlphaParent.Child");

    assertEquals("AlphaParent", child.getParent().getName());
    assertTrue(
        child.getRelatedTerms().stream()
            .anyMatch(
                relation ->
                    "broader".equals(relation.getRelationType())
                        && "ZuluParent".equals(relation.getTerm().getName())
                        && RelationProvenance.IMPORTED.equals(relation.getProvenance())),
        "the additional internal broader edge must be retained: " + child.getRelatedTerms());
    assertTrue(
        child.getConceptMappings().stream()
            .anyMatch(
                mapping ->
                    ConceptMapping.ConceptMappingType.BROAD_MATCH.equals(mapping.getMappingType())
                        && "http://external.example.com/ontology#ExternalParent"
                            .equals(mapping.getConceptIri().toString())),
        "the external broader edge must be retained as a broad mapping");
    assertTrue(result.get("relationsAdded").asInt() >= 1, result.toString());
    assertTrue(result.get("conceptMappingsAdded").asInt() >= 1, result.toString());
  }

  @Test
  void patchesConceptMappingsAsVersionedTermChanges(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    GlossaryTerm term =
        SdkClients.adminClient()
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName("MappedConcept")
                    .withDescription("Concept mapping PATCH probe.")
                    .withGlossary(glossary.getFullyQualifiedName()));
    String patch =
        """
        [{"op":"add","path":"/conceptMappings","value":[{
          "conceptIri":"http://example.com/external/MappedConcept",
          "mappingType":"EXACT_MATCH",
          "source":"External standard"
        }]}]
        """;
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(
                URI.create(
                    String.format(
                        "%s/v1/glossaryTerms/%s", SdkClients.getServerUrl(), term.getId())))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .header("Content-Type", "application/json-patch+json")
            .timeout(Duration.ofSeconds(30))
            .method("PATCH", HttpRequest.BodyPublishers.ofString(patch))
            .build();

    HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode(), response.body());
    GlossaryTerm updated = OBJECT_MAPPER.readValue(response.body(), GlossaryTerm.class);
    assertTrue(updated.getVersion() > term.getVersion(), "mapping PATCH must create a new version");
    assertTrue(
        updated.getConceptMappings().stream()
            .anyMatch(
                mapping ->
                    ConceptMapping.ConceptMappingType.EXACT_MATCH.equals(mapping.getMappingType())
                        && "http://example.com/external/MappedConcept"
                            .equals(mapping.getConceptIri().toString())),
        response.body());
    assertTrue(
        response.body().contains("conceptMappings"),
        "the change description must name the mapped field: " + response.body());

    HttpResponse<String> versions =
        get(
            String.format(
                "%s/v1/glossaryTerms/%s/versions", SdkClients.getServerUrl(), term.getId()));
    assertEquals(200, versions.statusCode(), versions.body());
    assertTrue(
        OBJECT_MAPPER.readTree(versions.body()).path("versions").size() >= 2,
        "mapping PATCH must be visible in version history: " + versions.body());
  }

  @Test
  void dryRunReportsCountsWithoutPersistingTerms(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);

    JsonNode result = importRdf(glossary.getName(), true);
    assertTrue(result.get("dryRun").asBoolean());
    assertEquals(
        404,
        termStatus(glossary.getName() + ".HealthcareProvider"),
        "dry run must not create terms");
  }

  @Test
  void dryRunReportsRelationAndCustomPropertyCounts(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);

    JsonNode result = importRdf(glossary.getName(), true);

    assertTrue(result.get("dryRun").asBoolean());
    assertTrue(
        result.get("relationsAdded").asInt() >= 1,
        "dry-run preview must report relations that would be added: " + result);
    assertTrue(
        result.get("customPropertiesCreated").asInt() >= 1,
        "dry-run preview must report datatype attributes that would be created: " + result);
    assertTrue(result.get("termsCreated").asInt() >= 3, "all concepts previewed: " + result);
    assertEquals(
        404,
        termStatus(glossary.getName() + ".HealthcareProvider"),
        "dry-run still must not persist terms");
  }

  @Test
  void dryRunReImportCountsExistingNestedTermsAsUpdates(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    importRdf(glossary.getName(), false);

    JsonNode result = importRdf(glossary.getName(), true);

    assertTrue(result.get("dryRun").asBoolean());
    assertEquals(
        0,
        result.get("termsCreated").asInt(),
        "a re-import dry-run must not count existing terms as creates: " + result);
    assertTrue(
        result.get("termsUpdated").asInt() >= 3,
        "a re-import dry-run must count existing nested terms (e.g. the child Physician) "
            + "as updates, which requires the correct nested FQN: "
            + result);
    assertEquals(
        0,
        result.get("conceptMappingsAdded").asInt(),
        "a re-import must not re-count concept mappings already present on updated terms: "
            + result);
  }

  @Test
  void dryRunWithConceptSchemeDoesNotCreateGlossary(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    String schemeOntology =
        """
        @prefix skos: <http://www.w3.org/2004/02/skos/core#> .
        @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
        @prefix hcp:  <http://example.com/ontology/hcp#> .

        hcp:DryRunSchemeProbe a skos:ConceptScheme ;
            rdfs:label "Dry Run Scheme Probe" .
        hcp:DryRunProvider a skos:Concept ;
            skos:prefLabel "Dry Run Provider" ;
            skos:inScheme hcp:DryRunSchemeProbe .
        """;

    HttpResponse<String> response =
        sendImportRdf(glossary.getName(), SdkClients.getAdminToken(), schemeOntology, true);

    assertEquals(200, response.statusCode(), response.body());
    assertEquals(
        404,
        glossaryStatus("DryRunSchemeProbe"),
        "a dry-run must not persist a glossary for a declared skos:ConceptScheme");
  }

  @Test
  void importRoutesConceptSchemeTermsIntoSelectedTarget(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    String schemeOntology =
        """
        @prefix skos: <http://www.w3.org/2004/02/skos/core#> .
        @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
        @prefix hcp:  <http://example.com/ontology/hcp#> .

        hcp:TargetRouteSchemeProbe a skos:ConceptScheme ;
            rdfs:label "Target Route Scheme Probe" .
        hcp:RoutedProvider a skos:Concept ;
            skos:prefLabel "Routed Provider" ;
            skos:inScheme hcp:TargetRouteSchemeProbe .
        """;

    JsonNode result = importRdfBody(glossary.getName(), schemeOntology);

    assertTrue(result.get("termsCreated").asInt() >= 1, result.toString());
    assertEquals(
        200,
        termStatus(glossary.getName() + ".RoutedProvider"),
        "an inScheme term is materialized in the user-selected target glossary");
    assertEquals(
        404,
        glossaryStatus("TargetRouteSchemeProbe"),
        "no separate ConceptScheme glossary is created when a target is selected");
  }

  @Test
  void importSkipsLocalNameCollisionAndCountsOnlyPersistedMappings(TestNamespace ns)
      throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    // Two concepts from different vocabularies share the local name "Drug"; both would collapse to
    // the FQN <glossary>.Drug. The second must be skipped (not silently overwrite the first), and
    // only the persisted term's concept mapping may be counted.
    String collisionOntology =
        """
        @prefix skos: <http://www.w3.org/2004/02/skos/core#> .
        @prefix sct:  <http://snomed.info/id/> .
        @prefix ex1:  <http://example.com/vocab1#> .
        @prefix ex2:  <http://example.com/vocab2#> .

        ex1:Drug a skos:Concept ;
            skos:prefLabel "Drug One" ;
            skos:closeMatch sct:11111 .
        ex2:Drug a skos:Concept ;
            skos:prefLabel "Drug Two" ;
            skos:closeMatch sct:22222 .
        """;

    JsonNode result = importRdfBody(glossary.getName(), collisionOntology);
    String detail = " | result=" + result;

    assertEquals(
        1,
        result.get("termsCreated").asInt(),
        "two concepts sharing a local name must yield one term, not a silent overwrite" + detail);
    assertEquals(
        0,
        result.get("termsUpdated").asInt(),
        "the collision is skipped, not applied as an overwriting update" + detail);
    assertTrue(
        result.get("messages").toString().contains("collides"),
        "the local-name collision must be surfaced in the import messages" + detail);
    assertEquals(
        1,
        result.get("conceptMappingsAdded").asInt(),
        "only the persisted term's mapping is counted; the skipped term's is not" + detail);

    GlossaryTerm survivor = getTerm(glossary.getName() + ".Drug");
    String iri = survivor.getIri().toString();
    assertTrue(
        "http://example.com/vocab1#Drug".equals(iri)
            || "http://example.com/vocab2#Drug".equals(iri),
        "the surviving term keeps exactly one concept's canonical IRI" + detail);
  }

  @Test
  void importDoesNotOverwriteAConceptPersistedByAnEarlierImport(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    String vocab1 =
        """
        @prefix skos: <http://www.w3.org/2004/02/skos/core#> .
        @prefix ex1:  <http://example.com/vocab1#> .

        ex1:Drug a skos:Concept ;
            skos:prefLabel "Drug One" .
        """;
    String vocab2 =
        """
        @prefix skos: <http://www.w3.org/2004/02/skos/core#> .
        @prefix ex2:  <http://example.com/vocab2#> .

        ex2:Drug a skos:Concept ;
            skos:prefLabel "Drug Two" .
        """;

    // First import persists <glossary>.Drug carrying the ex1 canonical IRI.
    importRdfBody(glossary.getName(), vocab1);
    GlossaryTerm first = getTerm(glossary.getName() + ".Drug");
    assertEquals(
        "http://example.com/vocab1#Drug",
        first.getIri().toString(),
        "the first import persists the ex1 concept IRI");

    // A later import of a different-namespace concept with the same local name must be skipped,
    // not applied as a silent overwrite of the already-persisted term (fresh iriByFqn per run).
    JsonNode result = importRdfBody(glossary.getName(), vocab2);
    String detail = " | result=" + result;
    assertEquals(
        0,
        result.get("termsUpdated").asInt(),
        "the persisted term must not be overwritten" + detail);
    assertEquals(
        0,
        result.get("termsCreated").asInt(),
        "the colliding concept is skipped, not created" + detail);
    assertTrue(
        result.get("messages").toString().contains("collides"),
        "the collision with the persisted term must be surfaced" + detail);

    GlossaryTerm afterSecond = getTerm(glossary.getName() + ".Drug");
    assertEquals(
        "http://example.com/vocab1#Drug",
        afterSecond.getIri().toString(),
        "the persisted term keeps its original canonical IRI, not silently replaced" + detail);
  }

  @Test
  void importDoesNotOverwriteAManuallyCreatedTermWithNoIri(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    // A term created outside the importer (e.g. by hand or CSV) carries no canonical IRI.
    GlossaryTerm manual =
        SdkClients.adminClient()
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName("Drug")
                    .withDisplayName("Manual Drug")
                    .withDescription("Created by hand, not from an ontology.")
                    .withGlossary(glossary.getFullyQualifiedName()));
    assertNull(manual.getIri(), "a manually created term has no canonical IRI");

    String ontology =
        """
        @prefix skos: <http://www.w3.org/2004/02/skos/core#> .
        @prefix ex:   <http://example.com/vocab#> .

        ex:Drug a skos:Concept ;
            skos:prefLabel "Drug Concept" .
        """;

    JsonNode result = importRdfBody(glossary.getName(), ontology);
    String detail = " | result=" + result;
    assertEquals(
        0, result.get("termsUpdated").asInt(), "the manual term must not be overwritten" + detail);
    assertEquals(
        0, result.get("termsCreated").asInt(), "the colliding concept is skipped" + detail);
    assertTrue(
        result.get("messages").toString().contains("collides"),
        "the collision with the non-ontology term must be surfaced" + detail);

    GlossaryTerm afterImport = getTerm(glossary.getName() + ".Drug");
    assertNull(
        afterImport.getIri(),
        "the manual term keeps its null IRI — it is not adopted/overwritten by the import"
            + detail);
    assertEquals(
        "Created by hand, not from an ontology.",
        afterImport.getDescription(),
        "the manual term's data is left untouched" + detail);
  }

  @Test
  void rejectsMalformedRdfWithBadRequest(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);

    HttpResponse<String> response =
        sendImportRdf(
            glossary.getName(),
            SdkClients.getAdminToken(),
            "this is not @@@ valid <<< turtle ;;;",
            true);

    assertEquals(400, response.statusCode(), "malformed RDF must be rejected: " + response.body());
  }

  @Test
  void importRequiresGlossaryEditPermission(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    User nonAdmin = UserTestFactory.createUser(ns, "ontologyNoEdit");
    String nonAdminToken =
        JwtAuthProvider.tokenFor(nonAdmin.getEmail(), nonAdmin.getEmail(), new String[] {}, 3600);

    HttpResponse<String> response =
        sendImportRdf(glossary.getName(), nonAdminToken, ONTOLOGY, true);

    assertEquals(
        403,
        response.statusCode(),
        "import must require glossary EDIT permission: " + response.body());
  }

  @Test
  void nonAdminOwnerImportsTermsWithoutChangingGlobalCustomProperties(TestNamespace ns)
      throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    User owner = UserTestFactory.createUser(ns, "ontologyOwner");
    setGlossaryOwner(glossary.getId().toString(), owner);
    String ownerToken =
        JwtAuthProvider.tokenFor(owner.getEmail(), owner.getEmail(), new String[] {}, 3600);

    HttpResponse<String> response = sendImportRdf(glossary.getName(), ownerToken, ONTOLOGY, false);

    assertEquals(200, response.statusCode(), response.body());
    JsonNode result = OBJECT_MAPPER.readTree(response.body());
    assertTrue(
        result.get("termsCreated").asInt() >= 3,
        "a non-admin glossary owner may still materialize terms: " + result);
    assertEquals(
        0,
        result.get("relationTypesRegistered").asInt(),
        "a non-admin owner must not register global relation types: " + result);
    assertEquals(
        0,
        result.get("customPropertiesCreated").asInt(),
        "a non-admin owner must not register global custom properties: " + result);
  }

  @Test
  void dryRunForNonAdminDoesNotCountUnregisterableRelations(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    User owner = UserTestFactory.createUser(ns, "ontologyDryRunOwner");
    setGlossaryOwner(glossary.getId().toString(), owner);
    String ownerToken =
        JwtAuthProvider.tokenFor(owner.getEmail(), owner.getEmail(), new String[] {}, 3600);

    // A custom object property that no other test registers, so it is guaranteed to be
    // unregistered when this non-admin import runs, and a non-admin never registers it.
    String ontology =
        """
        @prefix skos: <http://www.w3.org/2004/02/skos/core#> .
        @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
        @prefix owl:  <http://www.w3.org/2002/07/owl#> .
        @prefix hcp:  <http://example.com/ontology/hcp#> .

        hcp:NonAdminProbeA a skos:Concept ;
            skos:prefLabel "Non Admin Probe A" .
        hcp:NonAdminProbeB a skos:Concept ;
            skos:prefLabel "Non Admin Probe B" ;
            hcp:nonAdminProbeLink hcp:NonAdminProbeA .
        hcp:nonAdminProbeLink a owl:ObjectProperty ;
            rdfs:label "non admin probe link" .
        """;

    HttpResponse<String> response = sendImportRdf(glossary.getName(), ownerToken, ontology, true);

    assertEquals(200, response.statusCode(), response.body());
    JsonNode result = OBJECT_MAPPER.readTree(response.body());
    assertTrue(result.get("dryRun").asBoolean());
    assertEquals(
        0,
        result.get("relationTypesRegistered").asInt(),
        "a non-admin cannot register custom relation types: " + result);
    assertEquals(
        0,
        result.get("relationsAdded").asInt(),
        "the dry-run preview must not count a relation using a custom type the non-admin cannot "
            + "register (it would otherwise contradict relationTypesRegistered=0): "
            + result);
  }

  @Test
  void importIntoGlossaryWithReviewersCreatesDraftTerms(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    User reviewer = UserTestFactory.createUser(ns, "ontologyReviewer");
    setGlossaryReviewer(glossary.getId().toString(), reviewer);

    importRdf(glossary.getName(), false);

    GlossaryTerm provider = getTerm(glossary.getName() + ".HealthcareProvider");
    assertTrue(
        provider.getEntityStatus() == EntityStatus.DRAFT
            || provider.getEntityStatus() == EntityStatus.IN_REVIEW,
        "terms imported into a glossary with reviewers must be Draft (or already In Review via"
            + " approval workflow), not auto-published: "
            + provider.getEntityStatus());
  }

  @Test
  void importsValidConceptsAndGracefullySkipsDanglingReferences(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    String partialOntology =
        """
        @prefix skos: <http://www.w3.org/2004/02/skos/core#> .
        @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
        @prefix hcp:  <http://example.com/ontology/hcp#> .
        @prefix ext:  <http://external.example.com/notimported#> .

        hcp:Root a skos:Concept ;
            skos:prefLabel "Root" .

        hcp:Child a skos:Concept ;
            skos:prefLabel "Child" ;
            rdfs:subClassOf hcp:Root .

        hcp:Orphan a skos:Concept ;
            skos:prefLabel "Orphan" ;
            rdfs:subClassOf ext:NotImported ;
            hcp:relatesTo ext:AlsoNotImported .
        """;

    JsonNode result = importRdfBody(glossary.getName(), partialOntology);

    assertTrue(
        result.get("termsCreated").asInt() >= 3,
        "every well-formed concept is materialized despite dangling references: " + result);
    assertEquals(
        200,
        termStatus(glossary.getName() + ".Root.Child"),
        "a concept with an internal parent keeps its hierarchy");
    GlossaryTerm child = getTerm(glossary.getName() + ".Root.Child");
    assertEquals("Root", child.getParent().getName(), "internal subClassOf wires the parent");
    assertEquals(
        200,
        termStatus(glossary.getName() + ".Orphan"),
        "a concept whose only parent is an unimported external IRI is still created as a root");
  }

  @Test
  void reimportIsIdempotent(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    String glossaryName = glossary.getName();

    JsonNode first = importRdf(glossaryName, false);
    assertTrue(first.get("termsCreated").asInt() >= 3, "first import creates the terms");

    JsonNode second = importRdf(glossaryName, false);
    assertEquals(
        0, second.get("termsCreated").asInt(), "re-import creates no new terms: " + second);
    assertEquals(0, second.path("customPropertiesCreated").asInt(), second.toString());
    assertTrue(second.get("termsUpdated").asInt() >= 3, "re-import updates the existing terms");
    assertEquals(200, termStatus(glossaryName + ".HealthcareProvider"), "term still resolves once");
  }

  @Test
  void roundTripsThroughRdfExport(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    importRdf(glossary.getName(), false);

    String turtle = exportGlossaryAsTurtle(glossary.getId().toString());
    assertTrue(
        turtle.contains("http://example.com/ontology/hcp#HealthcareProvider"),
        "export preserves the canonical ontology IRI as the subject: " + turtle);
    assertTrue(turtle.contains("broader"), "subClassOf hierarchy is exported as skos:broader");
    assertTrue(
        turtle.contains("closeMatch") && turtle.contains("http://snomed.info/id/158965000"),
        "typed external concept mappings survive ontology export: " + turtle);
  }

  @Test
  void roundTripsEveryPolyhierarchyEdgeThroughRdfExport(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    String diamondOntology =
        """
        @prefix skos: <http://www.w3.org/2004/02/skos/core#> .
        @prefix hcp:  <http://example.com/ontology/roundtrip#> .

        hcp:AlphaParent a skos:Concept .
        hcp:ZuluParent a skos:Concept .
        hcp:Child a skos:Concept ;
            skos:broader hcp:ZuluParent, hcp:AlphaParent .
        """;
    importRdfBody(glossary.getName(), diamondOntology);

    String nTriples = exportGlossary(glossary.getId().toString(), "ntriples");
    String broader = "<http://www.w3.org/2004/02/skos/core#broader>";
    String child = "<http://example.com/ontology/roundtrip#Child> " + broader + " ";

    assertTrue(
        nTriples.contains(child + "<http://example.com/ontology/roundtrip#AlphaParent> ."),
        nTriples);
    assertTrue(
        nTriples.contains(child + "<http://example.com/ontology/roundtrip#ZuluParent> ."),
        nTriples);
    assertEquals(
        2,
        nTriples.lines().filter(line -> line.startsWith(child)).count(),
        "both broader edges must survive import and export");
  }

  @ParameterizedTest
  @ValueSource(strings = {"undeclared", "declared", "reverse", "both", "blank"})
  void importRegistersInversePairAndWiresBothUuidOrderings(String declaration, TestNamespace ns)
      throws Exception {
    Glossary glossary = GlossaryTestFactory.createWithName(ns, "glossary" + declaration);
    String forward = relationshipTypeName(glossary.getName());
    String inverse = forward + "Inverse";
    relationshipTypeIds.add(RelationshipTypeIds.stableId(forward));
    relationshipTypeIds.add(RelationshipTypeIds.stableId(inverse));

    JsonNode result =
        importRdfBody(
            glossary.getName(),
            inverseCycleOntology(glossary.getName(), forward, inverse, declaration));

    assertEquals(2, result.path("relationTypesRegistered").asInt(), result.toString());
    assertEquals(3, result.path("relationsAdded").asInt(), result.toString());
    assertInversePair(forward, inverse);
    assertCyclePerspectives(glossary, forward, inverse);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void importWiresExistingPartnerWithoutReplacingItsDefinition(
      boolean createdViaRest, TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createWithName(ns, "glossary" + createdViaRest);
    String forward = relationshipTypeName(glossary.getName());
    String inverse = forward + "Inverse";
    relationshipTypeIds.add(RelationshipTypeIds.stableId(forward));
    String initial =
        inverseCycleOntology(glossary.getName(), inverse, forward, "none")
            .replace("hcp:Term", "hcp:Earlier");
    if (createdViaRest) {
      RelationshipType existing = createExistingPartner(glossary, inverse, null);
      relationshipTypeIds.add(existing.getId());
    } else {
      importRdfBody(glossary.getName(), initial);
      relationshipTypeIds.add(RelationshipTypeIds.stableId(inverse));
    }
    JsonNode before = getRelationshipType(inverse);

    JsonNode result =
        importRdfBody(
            glossary.getName(),
            inverseCycleOntology(glossary.getName(), forward, inverse, "undeclared"));

    assertEquals(1, result.path("relationTypesRegistered").asInt(), result.toString());
    assertEquals(3, result.path("relationsAdded").asInt(), result.toString());
    assertInversePair(forward, inverse);
    JsonNode after = getRelationshipType(inverse);
    for (String field :
        List.of("id", "description", "displayName", "rdfPredicate", "category", "paletteKey")) {
      assertEquals(before.path(field), after.path(field), field);
    }
    assertCyclePerspectives(glossary, forward, inverse);
  }

  @Test
  void importReportsConflictingExistingInverseWithoutOverwritingIt(TestNamespace ns)
      throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    String forward = relationshipTypeName(glossary.getName());
    String inverse = forward + "Inverse";
    RelationshipType existing = createExistingPartner(glossary, inverse, "broader");
    relationshipTypeIds.add(existing.getId());
    relationshipTypeIds.add(RelationshipTypeIds.stableId(forward));
    JsonNode before = getRelationshipType(inverse);

    JsonNode result =
        importRdfBody(
            glossary.getName(),
            inverseCycleOntology(glossary.getName(), forward, inverse, "undeclared"));

    assertEquals(3, result.path("relationsAdded").asInt(), result.toString());
    assertTrue(result.path("messages").toString().contains(inverse), result.toString());
    assertTrue(getRelationshipType(forward).path("inverse").isMissingNode());
    assertEquals(before, getRelationshipType(inverse));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void importSkipsInvalidInversePairWithoutSavingEitherHalf(boolean dryRun, TestNamespace ns)
      throws Exception {
    Glossary glossary = GlossaryTestFactory.createWithName(ns, "invalidInversePair" + dryRun);
    String forward = relationshipTypeName(glossary.getName());
    String inverse = forward + "Inverse";
    String independent = forward + "Independent";
    for (String name : List.of(forward, inverse, independent)) {
      relationshipTypeIds.add(RelationshipTypeIds.stableId(name));
    }
    String ontology =
        inverseCycleOntology(glossary.getName(), forward, inverse, "declared")
            + "hcp:"
            + inverse
            + " a owl:ReflexiveProperty, owl:IrreflexiveProperty .\n"
            + "hcp:Term0 hcp:"
            + independent
            + " hcp:Term1 .\n";

    JsonNode result = importRdfBody(glossary.getName(), ontology, dryRun);

    assertEquals(1, result.path("relationTypesRegistered").asInt(), result.toString());
    assertEquals(1, result.path("relationsAdded").asInt(), result.toString());
    assertTrue(result.path("messages").toString().contains("incompatible"), result.toString());
    String relationSkipped =
        "Relation %s skipped: its relationship type '%s' was skipped as invalid"
            .formatted(forward, forward);
    List<String> messages = new ArrayList<>();
    result.path("messages").forEach(message -> messages.add(message.asText()));
    assertEquals(3, messages.stream().filter(relationSkipped::equals).count(), result.toString());
    assertFalse(result.path("messages").toString().contains("not registered"), result.toString());
    assertRelationshipTypeMissing(forward);
    assertRelationshipTypeMissing(inverse);
    if (dryRun) {
      assertRelationshipTypeMissing(independent);
      assertEquals(404, termStatus(glossary.getName() + ".Term0"));
    } else {
      assertEquals(independent, getRelationshipType(independent).path("name").asText());
      GlossaryTerm term = getTerm(glossary.getName() + ".Term0");
      assertEquals(1, term.getRelatedTerms().size());
      assertEquals(independent, term.getRelatedTerms().getFirst().getRelationType());
    }
  }

  @Test
  void importReusesGovernedInversePredicateWithoutCreatingAnAlias(TestNamespace ns)
      throws Exception {
    Glossary glossary = GlossaryTestFactory.createWithName(ns, "governedInversePredicate");
    String forward = relationshipTypeName(glossary.getName());
    relationshipTypeIds.add(RelationshipTypeIds.stableId(forward));
    JsonNode synonym = getRelationshipType("synonym");
    String ontology =
        inverseCycleOntology(glossary.getName(), forward, "unused", "none")
            + "hcp:"
            + forward
            + " owl:inverseOf skos:exactMatch .\n";

    JsonNode result = importRdfBody(glossary.getName(), ontology);

    assertEquals(1, result.path("relationTypesRegistered").asInt(), result.toString());
    assertEquals(3, result.path("relationsAdded").asInt(), result.toString());
    assertRelationshipTypeMissing("exactMatch");
    JsonNode after = getRelationshipType("synonym");
    assertEquals(synonym.path("id"), after.path("id"));
    assertEquals(synonym.path("rdfPredicate"), after.path("rdfPredicate"));
    assertEquals(synonym.path("inverse").path("id"), after.path("inverse").path("id"));
    assertEquals(synonym.path("characteristics"), after.path("characteristics"));
    assertTrue(getRelationshipType(forward).path("inverse").isMissingNode());
    for (int index = 0; index < 3; index++) {
      GlossaryTerm term = getTerm(glossary.getName() + ".Term" + index);
      assertEquals(2, term.getRelatedTerms().size());
      assertTrue(
          term.getRelatedTerms().stream()
              .allMatch(relation -> forward.equals(relation.getRelationType())));
    }
  }

  @Test
  void importReusesTheGovernedNameOfAnAuthoredPredicate(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    String alias = relationshipTypeName(glossary.getName()) + "Alias";
    String governed = alias + "Governed";
    String inverse = alias + "Inverse";
    RelationshipType existing =
        SdkClients.adminClient()
            .relationshipTypes()
            .create(
                new CreateRelationshipType()
                    .withName(governed)
                    .withDisplayName(governed)
                    .withDescription("Governed definition")
                    .withRdfPredicate(
                        URI.create(
                            "http://example.com/ontology/" + glossary.getName() + "#" + alias))
                    .withCategory(RelationshipTypeCategory.CUSTOM)
                    .withPaletteKey(RelationshipPaletteKey.VIOLET));
    relationshipTypeIds.add(existing.getId());
    relationshipTypeIds.add(RelationshipTypeIds.stableId(alias));
    relationshipTypeIds.add(RelationshipTypeIds.stableId(inverse));
    JsonNode result =
        importRdfBody(
            glossary.getName(),
            inverseCycleOntology(glossary.getName(), alias, inverse, "declared"));
    assertEquals(1, result.path("relationTypesRegistered").asInt(), result.toString());
    assertEquals(3, result.path("relationsAdded").asInt(), result.toString());
    assertRelationshipTypeMissing(alias);
    assertInversePair(governed, inverse);
    assertCyclePerspectives(glossary, governed, inverse);
    assertEquals("Governed definition", getRelationshipType(governed).path("description").asText());
  }

  @ParameterizedTest(name = "invalid claimer sorts before the valid one: {0}")
  @ValueSource(booleans = {false, true})
  void importDoesNotRejectAValidPairForAnUnwiredInvalidDeclaration(
      boolean invalidSortsFirst, TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createWithName(ns, "unwired" + invalidSortsFirst);
    String base = relationshipTypeName(glossary.getName());
    String alpha = base + "Alpha";
    String beta = alpha + "Beta";
    // The unclaimed partner pairs with the first claiming IRI in sort order; cover both orders.
    String gamma = invalidSortsFirst ? base + "AGamma" : alpha + "Gamma";
    assertEquals(invalidSortsFirst, gamma.compareTo(alpha) < 0);
    for (String name : List.of(alpha, beta, gamma)) {
      relationshipTypeIds.add(RelationshipTypeIds.stableId(name));
    }
    String ontology =
        inverseCycleOntology(glossary.getName(), alpha, beta, "declared")
            + "hcp:"
            + gamma
            + " a owl:ObjectProperty, owl:ReflexiveProperty, owl:IrreflexiveProperty ; owl:inverseOf hcp:"
            + beta
            + " .\n"
            + "hcp:Term0 hcp:"
            + gamma
            + " hcp:Term1 .\n";
    JsonNode result = importRdfBody(glossary.getName(), ontology);
    assertEquals(2, result.path("relationTypesRegistered").asInt(), result.toString());
    assertEquals(3, result.path("relationsAdded").asInt(), result.toString());
    assertTrue(result.path("messages").toString().contains(gamma), result.toString());
    assertRelationshipTypeMissing(gamma);
    assertInversePair(alpha, beta);
    assertCyclePerspectives(glossary, alpha, beta);
  }

  private void assertRelationshipTypeMissing(String name) throws Exception {
    HttpResponse<String> response =
        HTTP_CLIENT.send(
            HttpRequest.newBuilder(
                    URI.create(SdkClients.getServerUrl() + "/v1/relationshipTypes/name/" + name))
                .header("Authorization", "Bearer " + SdkClients.getAdminToken())
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(404, response.statusCode(), response.body());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void importRestoresASoftDeletedInverseFoundByItsPredicate(boolean governedName, TestNamespace ns)
      throws Exception {
    Glossary glossary = GlossaryTestFactory.createWithName(ns, "glossaryRestore" + governedName);
    String forward = relationshipTypeName(glossary.getName());
    String inverse = forward + "Inverse";
    relationshipTypeIds.add(RelationshipTypeIds.stableId(forward));
    relationshipTypeIds.add(RelationshipTypeIds.stableId(inverse));
    RelationshipType deleted = softDeletedPartner(glossary, inverse, governedName);
    relationshipTypeIds.add(deleted.getId());
    String ontology = inverseCycleOntology(glossary.getName(), forward, inverse, "undeclared");

    JsonNode planned = importRdfBody(glossary.getName(), ontology, true);

    assertTrue(
        planned.path("messages").toString().contains(deleted.getName() + "' is deleted"),
        planned.toString());
    assertTrue(relationshipTypeById(deleted.getId()).path("deleted").asBoolean());

    long restoredAfter = System.currentTimeMillis();
    JsonNode result = importRdfBody(glossary.getName(), ontology);

    assertEquals(3, result.path("relationsAdded").asInt(), result.toString());
    assertEquals(planned.path("relationsAdded"), result.path("relationsAdded"));
    assertEquals(planned.path("relationTypesRegistered"), result.path("relationTypesRegistered"));
    JsonNode restored = getRelationshipType(deleted.getName());
    assertEquals(deleted.getId().toString(), restored.path("id").asText());
    assertFalse(restored.path("deleted").asBoolean());
    if (governedName) {
      assertEquals(
          404,
          get(SdkClients.getServerUrl() + "/v1/relationshipTypes/name/" + inverse).statusCode(),
          "no alias is registered beside the governed type");
    }
    assertInversePair(forward, deleted.getName());
    assertCyclePerspectives(glossary, forward, deleted.getName());
    assertTrue(
        restoreEventsSince(deleted.getId(), restoredAfter), "the restore is recorded as an event");
  }

  private boolean restoreEventsSince(UUID id, long timestamp) {
    RelationshipTypeTestSupport.Reply reply =
        RelationshipTypeTestSupport.send(
            "GET", "/v1/events?entityRestored=relationshipType&timestamp=" + timestamp, null);
    assertEquals(200, reply.status(), reply.message());
    boolean found = false;
    for (JsonNode event : reply.body().path("data")) {
      found |= id.toString().equals(event.path("entityId").asText());
    }
    return found;
  }

  @Test
  void importPreservesSymmetricSelfInverseWhenNamedInverseIsDeclared(TestNamespace ns)
      throws Exception {
    Glossary glossary = GlossaryTestFactory.createWithName(ns, "glossarySymmetric");
    String forward = relationshipTypeName(glossary.getName());
    String inverse = forward + "Inverse";
    relationshipTypeIds.add(RelationshipTypeIds.stableId(forward));
    relationshipTypeIds.add(RelationshipTypeIds.stableId(inverse));

    String ontology = symmetricInverseOntology(glossary.getName(), forward, inverse, forward);

    JsonNode result = importRdfBody(glossary.getName(), ontology);

    assertTrue(result.path("messages").isEmpty(), result.toString());
    assertEquals(2, result.path("relationTypesRegistered").asInt(), result.toString());
    assertEquals(3, result.path("relationsAdded").asInt(), result.toString());
    JsonNode forwardType = getRelationshipType(forward);
    JsonNode inverseType = getRelationshipType(inverse);
    // Symmetric properties must retain their self-inverse.
    assertEquals(forward, forwardType.path("inverse").path("name").asText());
    assertEquals(forwardType.path("id"), forwardType.path("inverse").path("id"));
    assertTrue(inverseType.path("inverse").isMissingNode());
    for (int index = 0; index < 3; index++) {
      GlossaryTerm term = getTerm(glossary.getName() + ".Term" + index);
      String next = "Term" + ((index + 1) % 3);
      String previous = "Term" + ((index + 2) % 3);
      assertTrue(
          term.getRelatedTerms().stream()
              .anyMatch(
                  edge ->
                      forward.equals(edge.getRelationType())
                          && next.equals(edge.getTerm().getName())),
          "term " + index + " missing forward edge to " + next);
      assertTrue(
          term.getRelatedTerms().stream()
              .anyMatch(
                  edge ->
                      forward.equals(edge.getRelationType())
                          && previous.equals(edge.getTerm().getName())),
          "term " + index + " missing symmetric reverse edge to " + previous);
      assertTrue(
          term.getRelatedTerms().stream().noneMatch(edge -> inverse.equals(edge.getRelationType())),
          "named inverse must not appear on symmetric edges");
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void importSkipsANameHeldByADeletedTypeOnAnotherPredicate(boolean dryRun, TestNamespace ns)
      throws Exception {
    Glossary glossary = GlossaryTestFactory.createWithName(ns, "glossaryNameHeld" + dryRun);
    String authored = relationshipTypeName(glossary.getName());
    relationshipTypeIds.add(RelationshipTypeIds.stableId(authored));
    URI oldPredicate = URI.create("http://example.com/elsewhere/" + glossary.getName() + "#old");
    RelationshipType held =
        SdkClients.adminClient()
            .relationshipTypes()
            .create(
                new CreateRelationshipType()
                    .withName(authored)
                    .withDisplayName("Held name")
                    .withDescription("Governed on another predicate")
                    .withRdfPredicate(oldPredicate)
                    .withCategory(RelationshipTypeCategory.CUSTOM)
                    .withPaletteKey(RelationshipPaletteKey.BLUE));
    relationshipTypeIds.add(held.getId());
    assertEquals(200, RelationshipTypeTestSupport.deleteType(held.getId(), false).status());

    JsonNode result =
        importRdfBody(
            glossary.getName(),
            inverseCycleOntology(glossary.getName(), authored, "unused", "none"),
            dryRun);

    assertTrue(
        result
            .path("messages")
            .toString()
            .contains("held by a deleted relationship type on " + oldPredicate),
        result.toString());
    assertTrue(
        result
            .path("messages")
            .toString()
            .contains("its relationship type '" + authored + "' was skipped as invalid"),
        result.toString());
    assertEquals(0, result.path("relationTypesRegistered").asInt(), result.toString());
    assertEquals(0, result.path("relationsAdded").asInt(), result.toString());
    JsonNode stored = relationshipTypeById(held.getId());
    assertTrue(stored.path("deleted").asBoolean(), stored.toString());
    assertEquals(oldPredicate.toString(), stored.path("rdfPredicate").asText());
  }

  /**
   * A soft-deleted type on the predicate the ontology names {@code name}: one an earlier import
   * registered under that name, or a governed type whose name differs from the IRI's local name.
   */
  private RelationshipType softDeletedPartner(Glossary glossary, String name, boolean governedName)
      throws Exception {
    RelationshipType type;
    if (governedName) {
      type =
          SdkClients.adminClient()
              .relationshipTypes()
              .create(
                  new CreateRelationshipType()
                      .withName(name + "Governed")
                      .withDisplayName("Governed inverse")
                      .withDescription("Governed under its own name")
                      .withRdfPredicate(
                          URI.create(
                              "http://example.com/ontology/" + glossary.getName() + "#" + name))
                      .withCategory(RelationshipTypeCategory.CUSTOM)
                      .withPaletteKey(RelationshipPaletteKey.BLUE));
    } else {
      importRdfBody(
          glossary.getName(),
          inverseCycleOntology(glossary.getName(), name, "unused", "none")
              .replace("hcp:Term", "hcp:Earlier"));
      for (int index = 0; index < 3; index++) {
        RelationshipTypeTestSupport.Reply deleted =
            RelationshipTypeTestSupport.send(
                "DELETE",
                "/v1/glossaryTerms/name/"
                    + glossary.getName()
                    + ".Earlier"
                    + index
                    + "?hardDelete=true",
                null);
        assertEquals(200, deleted.status(), deleted.message());
      }
      type = RelationshipTypeTestSupport.asType(RelationshipTypeTestSupport.getTypeByName(name));
    }
    RelationshipTypeTestSupport.Reply reply =
        RelationshipTypeTestSupport.deleteType(type.getId(), false);
    assertEquals(200, reply.status(), reply.message());
    return type;
  }

  private JsonNode relationshipTypeById(UUID id) throws Exception {
    HttpResponse<String> response =
        get(SdkClients.getServerUrl() + "/v1/relationshipTypes/" + id + "?include=all");
    assertEquals(200, response.statusCode(), response.body());
    return OBJECT_MAPPER.readTree(response.body());
  }

  @Test
  void importKeepsNamedPartnerEdgesWhenInverseIsSymmetric(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createWithName(ns, "glossarySymmetricPartner");
    String symmetric = relationshipTypeName(glossary.getName());
    String authored = symmetric + "Inverse";
    relationshipTypeIds.add(RelationshipTypeIds.stableId(symmetric));
    relationshipTypeIds.add(RelationshipTypeIds.stableId(authored));

    JsonNode result =
        importRdfBody(
            glossary.getName(),
            symmetricInverseOntology(glossary.getName(), symmetric, authored, authored));

    assertTrue(result.path("messages").isEmpty(), result.toString());
    assertEquals(2, result.path("relationTypesRegistered").asInt(), result.toString());
    assertEquals(3, result.path("relationsAdded").asInt(), result.toString());
    // A directed cycle necessarily includes both UUID orderings.
    for (int index = 0; index < 3; index++) {
      GlossaryTerm term = getTerm(glossary.getName() + ".Term" + index);
      assertEquals(2, term.getRelatedTerms().size());
      for (TermRelation relation : term.getRelatedTerms()) {
        assertEquals(
            authored,
            relation.getRelationType(),
            "Both ends must retain the authored named partner");
      }
      assertEquals(
          Set.of("Term" + ((index + 1) % 3), "Term" + ((index + 2) % 3)),
          term.getRelatedTerms().stream()
              .map(relation -> relation.getTerm().getName())
              .collect(Collectors.toSet()));
    }
    assertEquals(symmetric, getRelationshipType(symmetric).path("inverse").path("name").asText());
    assertTrue(getRelationshipType(authored).path("inverse").isMissingNode());
  }

  private String symmetricInverseOntology(
      String glossaryName, String symmetric, String partner, String authored) {
    return inverseCycleOntology(glossaryName, authored, partner, "none")
        + "hcp:"
        + symmetric
        + " a owl:ObjectProperty, owl:SymmetricProperty ; owl:inverseOf hcp:"
        + partner
        + " .\n"
        + "hcp:"
        + partner
        + " a owl:ObjectProperty .\n";
  }

  private RelationshipType createExistingPartner(Glossary glossary, String name, String inverse) {
    return SdkClients.adminClient()
        .relationshipTypes()
        .create(
            new CreateRelationshipType()
                .withName(name)
                .withDisplayName("Existing inverse")
                .withDescription("Independently governed description")
                .withRdfPredicate(
                    URI.create("http://example.com/ontology/" + glossary.getName() + "#" + name))
                .withInverse(inverse)
                .withCategory(RelationshipTypeCategory.CUSTOM)
                .withPaletteKey(RelationshipPaletteKey.BLUE));
  }

  private JsonNode getRelationshipType(String name) throws Exception {
    HttpResponse<String> response =
        get(SdkClients.getServerUrl() + "/v1/relationshipTypes/name/" + name);
    assertEquals(200, response.statusCode(), response.body());
    return OBJECT_MAPPER.readTree(response.body());
  }

  private void assertInversePair(String forward, String inverse) throws Exception {
    JsonNode forwardType = getRelationshipType(forward);
    JsonNode inverseType = getRelationshipType(inverse);
    assertEquals(inverse, forwardType.path("inverse").path("name").asText());
    assertEquals(forward, inverseType.path("inverse").path("name").asText());
    assertEquals(inverseType.path("id"), forwardType.path("inverse").path("id"));
    assertEquals(forwardType.path("id"), inverseType.path("inverse").path("id"));
  }

  private void assertCyclePerspectives(Glossary glossary, String forward, String inverse)
      throws Exception {
    // A directed cycle necessarily includes both UUID orderings.
    for (int index = 0; index < 3; index++) {
      GlossaryTerm term = getTerm(glossary.getName() + ".Term" + index);
      String next = "Term" + ((index + 1) % 3);
      String previous = "Term" + ((index + 2) % 3);
      assertTrue(
          term.getRelatedTerms().stream()
              .anyMatch(
                  edge ->
                      forward.equals(edge.getRelationType())
                          && next.equals(edge.getTerm().getName())));
      assertTrue(
          term.getRelatedTerms().stream()
              .anyMatch(
                  edge ->
                      inverse.equals(edge.getRelationType())
                          && previous.equals(edge.getTerm().getName())));
    }
  }

  private String inverseCycleOntology(
      String glossaryName, String forward, String inverse, String declaration) {
    String ontology =
        """
        @prefix skos: <http://www.w3.org/2004/02/skos/core#> .
        @prefix owl: <http://www.w3.org/2002/07/owl#> .
        @prefix hcp: <http://example.com/ontology/%s#> .
        hcp:Term0 a skos:Concept ; hcp:%s hcp:Term1 .
        hcp:Term1 a skos:Concept ; hcp:%s hcp:Term2 .
        hcp:Term2 a skos:Concept ; hcp:%s hcp:Term0 .
        hcp:%s a owl:ObjectProperty .
        """
            .formatted(glossaryName, forward, forward, forward, forward);
    if (!"none".equals(declaration)) {
      ontology +=
          "reverse".equals(declaration)
              ? "hcp:" + inverse + " owl:inverseOf hcp:" + forward + " .\n"
              : "hcp:" + forward + " owl:inverseOf hcp:" + inverse + " .\n";
    }
    if ("declared".equals(declaration) || "both".equals(declaration)) {
      ontology += "hcp:" + inverse + " a owl:ObjectProperty .\n";
    }
    if ("both".equals(declaration)) {
      ontology += "hcp:" + inverse + " owl:inverseOf hcp:" + forward + " .\n";
    }
    if ("blank".equals(declaration)) {
      ontology += "hcp:" + forward + " owl:inverseOf [] . [] owl:inverseOf hcp:" + forward + " .\n";
    }
    return ontology;
  }

  private JsonNode importRdf(String glossaryName, boolean dryRun) throws Exception {
    String propertyName = "npi" + glossaryName.replaceAll("[^a-zA-Z0-9]", "");
    customPropertyNames.add(propertyName);
    return importRdfBody(
        glossaryName, ontologyFor(glossaryName).replace("hasNpiNumber", propertyName), dryRun);
  }

  private String ontologyFor(String glossaryName) {
    String name = relationshipTypeName(glossaryName);
    relationshipTypeIds.add(RelationshipTypeIds.stableId(name));
    return ONTOLOGY.replace("hcp:prescribes", "hcp:" + name);
  }

  private String relationshipTypeName(String glossaryName) {
    return "prescribes" + RelationshipTypeIds.stableId(glossaryName).toString().replace("-", "");
  }

  private HttpResponse<String> sendImportRdf(
      String glossaryName, String token, String body, boolean dryRun) throws Exception {
    String url =
        String.format(
            "%s/v1/glossaries/name/%s/importRdf?dryRun=%s&format=turtle",
            SdkClients.getServerUrl(), glossaryName, dryRun);
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(url))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "text/turtle")
            .timeout(Duration.ofSeconds(60))
            .PUT(HttpRequest.BodyPublishers.ofString(body))
            .build();

    return HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
  }

  private JsonNode importRdfBody(String glossaryName, String body) throws Exception {
    return importRdfBody(glossaryName, body, false);
  }

  private JsonNode importRdfBody(String glossaryName, String body, boolean dryRun)
      throws Exception {
    HttpResponse<String> response =
        sendImportRdf(glossaryName, SdkClients.getAdminToken(), body, dryRun);
    assertEquals(200, response.statusCode(), "import failed: " + response.body());

    return OBJECT_MAPPER.readTree(response.body());
  }

  private Type getType(String name) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/metadata/types/name/" + name + "?fields=customProperties",
            null,
            Type.class);
  }

  private void deleteCustomProperty(String name) {
    // Other tests edit this shared type, so guard the property index and retry if it moves.
    Awaitility.await("delete custom property " + name)
        .atMost(Duration.ofSeconds(30))
        .ignoreException(InvalidRequestException.class)
        .untilAsserted(
            () -> {
              Type type = getType("glossaryTerm");
              for (int index = 0; index < type.getCustomProperties().size(); index++) {
                if (name.equals(type.getCustomProperties().get(index).getName())) {
                  JsonNode patch =
                      OBJECT_MAPPER.readTree(
                          """
                          [{"op":"test","path":"/customProperties/%1$d/name","value":"%2$s"},
                           {"op":"remove","path":"/customProperties/%1$d"}]
                          """
                              .formatted(index, name));
                  SdkClients.adminClient()
                      .getHttpClient()
                      .execute(
                          HttpMethod.PATCH,
                          "/v1/metadata/types/" + type.getId(),
                          patch,
                          Type.class);
                  break;
                }
              }
            });
  }

  private void setGlossaryOwner(String glossaryId, User owner) throws Exception {
    String body =
        String.format(
            "[{\"op\":\"add\",\"path\":\"/owners\",\"value\":[{\"id\":\"%s\",\"type\":\"user\"}]}]",
            owner.getId());
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(
                URI.create(
                    String.format("%s/v1/glossaries/%s", SdkClients.getServerUrl(), glossaryId)))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .header("Content-Type", "application/json-patch+json")
            .timeout(Duration.ofSeconds(30))
            .method("PATCH", HttpRequest.BodyPublishers.ofString(body))
            .build();
    HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode(), "failed to set glossary owner: " + response.body());
  }

  private void setGlossaryReviewer(String glossaryId, User reviewer) throws Exception {
    String body =
        String.format(
            "[{\"op\":\"add\",\"path\":\"/reviewers\",\"value\":[{\"id\":\"%s\",\"type\":\"user\"}]}]",
            reviewer.getId());
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(
                URI.create(
                    String.format("%s/v1/glossaries/%s", SdkClients.getServerUrl(), glossaryId)))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .header("Content-Type", "application/json-patch+json")
            .timeout(Duration.ofSeconds(30))
            .method("PATCH", HttpRequest.BodyPublishers.ofString(body))
            .build();
    HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode(), "failed to set glossary reviewer: " + response.body());
  }

  private GlossaryTerm getTerm(String fqn) throws Exception {
    String url =
        String.format(
            "%s/v1/glossaryTerms/name/%s?fields=conceptMappings,parent,relatedTerms",
            SdkClients.getServerUrl(), fqn);
    HttpResponse<String> response = get(url);
    assertEquals(200, response.statusCode(), "getTerm failed: " + response.body());
    return OBJECT_MAPPER.readValue(response.body(), GlossaryTerm.class);
  }

  private int termStatus(String fqn) throws Exception {
    return get(String.format("%s/v1/glossaryTerms/name/%s", SdkClients.getServerUrl(), fqn))
        .statusCode();
  }

  private int glossaryStatus(String name) throws Exception {
    return get(String.format("%s/v1/glossaries/name/%s", SdkClients.getServerUrl(), name))
        .statusCode();
  }

  private HttpResponse<String> get(String url) throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(url))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .timeout(Duration.ofSeconds(30))
            .GET()
            .build();
    return HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
  }

  private String exportGlossaryAsTurtle(String glossaryId) throws Exception {
    return exportGlossary(glossaryId, "turtle");
  }

  private String exportGlossary(String glossaryId, String format) throws Exception {
    String url =
        String.format(
            "%s/v1/glossaries/%s/exportOntology?format=%s",
            SdkClients.getServerUrl(), glossaryId, format);
    HttpResponse<String> response = get(url);
    assertEquals(200, response.statusCode(), "export failed: " + response.body());
    return response.body();
  }
}
