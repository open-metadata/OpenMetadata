/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.vocabulary.OWL;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.RDFS;
import org.apache.jena.vocabulary.SKOS;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.api.data.NativeOntologyImportFormat;
import org.openmetadata.schema.api.data.NativeOntologyImportPreview;
import org.openmetadata.schema.api.data.OntologyPackManifest;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyAxiom;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.type.OntologyReleaseMember.MemberKind;
import org.openmetadata.schema.type.OntologyState;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.rdf.NativeOntologyRdfImporter;
import org.openmetadata.service.rdf.RdfSerializationFormat;
import org.openmetadata.service.util.JsonStorageUtils;

/**
 * Every bundled pack is read by the real native importer. {@code members} is what the importer
 * keeps (concepts, properties and axioms). {@code skipped} is what reading the pack reports leaving
 * out. {@code previewSkipped} adds what the preview then drops because a subproperty link names a
 * property the pack never declares, so a change to either the pack bytes or the importer shows up
 * here.
 *
 * <p>The install plan of each pack, the change set its library preview shows and its install job
 * applies to an empty ontology, is pinned as a golden master: its size per kind, readable in a
 * review, and {@link OntologyPackSlicePlan#sliceDigest}, the digest the install job stamps on its
 * slices, which changes with any member's content. The plan is then held to what storing it
 * requires, so no pack needs installing on a database to show that it stores
 * (ADR:2026-11-06-ontology-library-packs-are-verbatim-pinned-upstream-releases, v7). Planning a
 * pack is the slow part, so each pack is planned once per class.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BundledOntologyPackImportTest {
  /** The {@code name} column of the definition tables is {@code varchar(256)}. */
  private static final int NAME_COLUMN_LENGTH = 256;

  private static final UUID ROOT_ID = UUID.fromString("00000000-0000-0000-0000-00000000a11b");

  private final OntologyPackCatalog catalog = OntologyPackCatalog.bundled();
  private final OntologyPackContentLoader loader =
      new OntologyPackContentLoader(getClass().getClassLoader());
  private final Map<String, NativeOntologyImportPreview> previews = new ConcurrentHashMap<>();

  static Stream<Arguments> packs() {
    return Stream.of(
        Arguments.of("brick", 12629, 10412, 10424),
        Arguments.of("dcat", 119, 568, 583),
        Arguments.of("dpv", 5048, 7069, 7069),
        Arguments.of("epcis", 761, 472, 472),
        Arguments.of("fhir", 18314, 17486, 17760),
        Arguments.of("fibo", 97452, 198, 200),
        Arguments.of("foaf", 256, 7, 8),
        Arguments.of("gs1", 6976, 8622, 8652),
        Arguments.of("hr-open", 14, 0, 0),
        Arguments.of("iof", 10532, 284, 287),
        Arguments.of("isa-95", 16, 0, 0),
        Arguments.of("odrl", 1286, 16, 16),
        Arguments.of("org", 115, 46, 48),
        Arguments.of("owl-time", 241, 260, 260),
        Arguments.of("prov-o", 659, 8, 8),
        Arguments.of("sosa-ssn", 325, 14, 14));
  }

  /** The install plan of each pack: the concepts, properties and axioms it adds, and its digest. */
  static Stream<Arguments> plans() {
    return Stream.of(
        Arguments.of(
            "brick",
            1794,
            151,
            10669,
            "4f902391de89ddda4faf9d54d250dcd7ee43e6c4090d387bafad986b4046d7b4"),
        Arguments.of(
            "dcat", 9, 26, 70, "bd20b807373a898b9b2adfaa2dc89a1c179bc3ca250dd07eb7803bd0d4558fd4"),
        Arguments.of(
            "dpv",
            1204,
            150,
            3690,
            "598422821232438c29580dbc300191eb5411805ac0430433fb917e4846f94c42"),
        Arguments.of(
            "epcis",
            26,
            62,
            641,
            "4826fbe679c2992b63016caf08da52f6ff7007e68b6d754b96984b3cc2dbd1bf"),
        Arguments.of(
            "fhir",
            1076,
            3242,
            13102,
            "1de82704a22ea12cb669351a18709101c3f762f37e66e0f571ebd80b744f743e"),
        Arguments.of(
            "fibo",
            2413,
            1035,
            93964,
            "a6462c1c675d4a2f18f931626fb58a72e991a33c5be848ca0a56e5835746ca1a"),
        Arguments.of(
            "foaf",
            14,
            68,
            168,
            "6677b5ce4ce4a4d5cc730c5123b5a06f1c426332bae772103ac1375b39797398"),
        Arguments.of(
            "gs1",
            56,
            396,
            6072,
            "dda24a979b8d6f2f6591d5e58992d6b30c6f5d29008f8a743e398b75d33f702c"),
        Arguments.of(
            "hr-open", 9, 0, 5, "2b2d7ec2b5a95124892165c62cda8f85bdcdb5d2ab6ff41001711ac7d5e5f01e"),
        Arguments.of(
            "iof",
            871,
            229,
            9415,
            "c406bd75988847f6e3272dbd70a7c60ce1c67af5f0369768de5f70a71c2030af"),
        Arguments.of(
            "isa-95", 9, 0, 7, "54681b49abea41d189641a64a7f57d390fd6c4b5eb34064d72f98aa9c5d92354"),
        Arguments.of(
            "odrl",
            214,
            66,
            1004,
            "d735dbc124698032c565629e6c5af0711def9786fc90767158721ff7dc6a6fa3"),
        Arguments.of(
            "org", 9, 26, 65, "8946f1f5a7ba4c6beff282fa24d8b57b745a9a77384efd7430299a228529b08c"),
        Arguments.of(
            "owl-time",
            20,
            58,
            159,
            "1926ddba360decb926d959bec005b91cf653486a2ccda458f6865f41f518390f"),
        Arguments.of(
            "prov-o",
            30,
            65,
            559,
            "2410e64b4bfc691df06a3239feb69a636eee087c85ca855b344a498317998a51"),
        Arguments.of(
            "sosa-ssn",
            22,
            49,
            254,
            "fb1807aa66dd20e88161d957d19fe75352045b97bd564629404df4ca23f4303d"));
  }

  static Stream<String> packIds() {
    return packs().map(arguments -> (String) arguments.get()[0]);
  }

  @Test
  void theTablesCoverEveryBundledPack() {
    final Set<String> bundled =
        catalog.list().stream().map(OntologyPackManifest::getId).collect(Collectors.toSet());
    assertEquals(bundled, packIds().collect(Collectors.toSet()));
    assertEquals(
        bundled, plans().map(arguments -> (String) arguments.get()[0]).collect(Collectors.toSet()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("packs")
  void aBundledPackReadsToTheRecordedMembersAndSkippedReport(
      final String packId, final int members, final int skipped, final int previewSkipped) {
    final var document = NativeOntologyRdfImporter.read(wholePack(packId));

    assertEquals(
        members,
        document.concepts().size() + document.properties().size() + document.axioms().size(),
        packId + " members");
    assertEquals(skipped, document.skipped().getTotal(), packId + " skipped");
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"gs1", "fhir", "dpv"})
  void theSkippedReportDoesNotDependOnParseOrder(final String packId) {
    final int first = NativeOntologyRdfImporter.read(wholePack(packId)).skipped().getTotal();

    for (int run = 0; run < 3; run++) {
      assertEquals(
          first, NativeOntologyRdfImporter.read(wholePack(packId)).skipped().getTotal(), packId);
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("packs")
  void everyPackFitsOneOntologyAndPreviewsWithoutErrors(
      final String packId, final int members, final int skipped, final int previewSkipped) {
    assertTrue(
        (long) members + 1 <= OntologyReleaseManifest.MAX_MEMBERS,
        packId + " members including root");
    final var preview = preview(packId);

    final var summary = preview.getSummary();
    assertEquals(
        previewSkipped, summary.getSkippedStatements().getTotal(), packId + " preview skipped");
    assertFalse(summary.getItems().isEmpty(), packId + " items");
    final var operations = preview.getChangeSet().getOperations();
    assertFalse(operations.isEmpty(), packId + " operations");
    final var releaseId = UUID.randomUUID();
    final long bytes =
        releaseBytes(releaseId, MemberKind.ONTOLOGY, emptyRoot())
            + operations.stream().mapToLong(operation -> releaseBytes(releaseId, operation)).sum();
    assertTrue(
        bytes <= OntologyReleaseManifest.MAX_RELEASE_BYTES, packId + " release bytes: " + bytes);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("plans")
  void aPackPlansItsPinnedInstall(
      final String packId,
      final int concepts,
      final int properties,
      final int axioms,
      final String digest) {
    final List<OntologyChangeOperation> operations = installPlan(packId);

    assertEquals(
        List.of(concepts, properties, axioms),
        List.of(
            countOf(operations, OntologyChangeOperationType.UPSERT_CONCEPT),
            countOf(operations, OntologyChangeOperationType.UPSERT_PROPERTY),
            countOf(operations, OntologyChangeOperationType.UPSERT_AXIOM)),
        packId + " concepts, properties and axioms planned");
    assertEquals(digest, OntologyPackSlicePlan.sliceDigest(operations), packId + " plan digest");
  }

  /**
   * Each definition table keys a row by its name (fqnHash), and a concept or property also by its
   * IRI, so a plan with two members of one name or IRI would store fewer rows than it applies.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("packIds")
  void everyPlannedMemberFitsTheRowItIsStoredIn(final String packId) {
    final List<OntologyDefinition> definitions =
        installPlan(packId).stream().map(NativeOntologyChanges::definition).toList();

    assertEquals(
        List.of(),
        repeated(
            definitions,
            definition -> definition.getClass().getSimpleName() + " " + definition.getName()),
        packId + " names planned twice");
    assertEquals(
        List.of(),
        repeated(
            definitions.stream()
                .filter(definition -> !(definition instanceof OntologyAxiom))
                .toList(),
            definition -> definition.getClass().getSimpleName() + " " + iriOf(definition)),
        packId + " IRIs planned twice");
    assertEquals(
        List.of(),
        definitions.stream()
            .map(OntologyDefinition::getName)
            .filter(name -> name.length() > NAME_COLUMN_LENGTH)
            .limit(5)
            .toList(),
        packId + " names longer than the column");
    assertEquals(
        List.of(),
        definitions.stream()
            .filter(
                definition ->
                    JsonUtils.pojoToJson(definition).getBytes(StandardCharsets.UTF_8).length
                        > OntologyReleaseManifest.MAX_MEMBER_BYTES)
            .map(OntologyDefinition::getName)
            .limit(5)
            .toList(),
        packId + " members over the member size limit");
  }

  /**
   * The install applies a pack in slices of {@link NativeOntologyRdfImporter#MAX_CHANGED_DEFINITIONS}
   * members, and the change-set preflight checks each slice on its own: every class a member names
   * must be a vocabulary class, created in the same slice, or stored by an earlier one.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("packIds")
  void everySliceTheInstallAppliesPassesThePreflight(final String packId) {
    final List<OntologyPackSlicePlan.Slice> slices =
        OntologyPackSlicePlan.of(
                installPlan(packId), NativeOntologyRdfImporter.MAX_CHANGED_DEFINITIONS, packId)
            .slices();

    final OntologyChangeSet changeSet =
        new OntologyChangeSet().withOntology(emptyRoot().getEntityReference());

    assertAll(
        packId + " slices the preflight refuses",
        slices.stream()
            .map(
                slice ->
                    () ->
                        afterEarlierSlices(slices, slice).validate(changeSet, slice.operations())));
  }

  /**
   * The checks the definition repositories run on each member the install writes (the concept
   * type, the property rules, absolute IRIs and the OWL profile of an axiom), the structure checks
   * of the working model, and the storage form, which drops the NUL characters PostgreSQL cannot
   * hold, so a member carrying one would differ when installed again.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("packIds")
  void everyPlannedMemberPassesTheWritePathChecksAndStoresUnchanged(final String packId) {
    final List<OntologyChangeOperation> operations = installPlan(packId);
    final OwlProfileGuard profile = new OwlProfileGuard(iri -> null);

    assertEquals(
        List.of(),
        operations.stream()
            .map(OntologyChangeOperation::getAxiom)
            .filter(Objects::nonNull)
            .filter(axiom -> !profile.validate(axiom).getValid())
            .map(OntologyAxiom::getName)
            .limit(5)
            .toList(),
        packId + " axioms outside the OWL profile");
    assertEquals(
        List.of(),
        operations.stream()
            .map(NativeOntologyChanges::definition)
            .flatMap(BundledOntologyPackImportTest::repositoryViolations)
            .limit(5)
            .toList(),
        packId + " members a definition repository refuses");
    assertDoesNotThrow(
        () ->
            OntologyStructureValidator.requireValidWorking(
                operations.stream().map(NativeOntologyChanges::definition).toList()),
        packId + " working model structure");
    assertEquals(
        List.of(),
        operations.stream()
            .map(NativeOntologyChanges::definition)
            .map(JsonUtils::pojoToJson)
            .filter(json -> !json.equals(JsonStorageUtils.sanitizeNulCharacters(json)))
            .limit(5)
            .toList(),
        packId + " members the storage form changes");
  }

  /**
   * Saving a rule refuses one that states exactly what a live rule states, and validates at most
   * {@link OntologyWriteClosureLimits#WORKING_MODEL_CLOSURE} rules of one subject.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("packIds")
  void everyPlannedRuleIsDistinctAndItsSubjectStaysWithinTheRuleBound(final String packId) {
    final List<OntologyAxiom> rules =
        installPlan(packId).stream()
            .map(OntologyChangeOperation::getAxiom)
            .filter(Objects::nonNull)
            .toList();

    assertEquals(
        List.of(),
        rules.stream()
            .collect(
                Collectors.groupingBy(NativeOntologyDocument::signature, Collectors.counting()))
            .entrySet()
            .stream()
            .filter(entry -> entry.getValue() > 1)
            .map(Map.Entry::getKey)
            .limit(3)
            .toList(),
        packId + " rules planned twice");
    assertEquals(
        List.of(),
        rules.stream()
            .collect(
                Collectors.groupingBy(
                    rule -> rule.getSubjectIri().toString(), Collectors.counting()))
            .entrySet()
            .stream()
            .filter(entry -> entry.getValue() > OntologyWriteClosureLimits.WORKING_MODEL_CLOSURE)
            .map(Map.Entry::getKey)
            .toList(),
        packId + " subjects over the rule bound");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("packs")
  void everyDefinitionAPackInstallsStartsWithOneOfItsNamespaces(
      final String packId, final int members, final int skipped, final int previewSkipped) {
    final List<String> namespaces = namespacesOf(packId);
    final var document = NativeOntologyRdfImporter.read(wholePack(packId));

    final List<String> outside =
        Stream.concat(
                document.concepts().stream().map(concept -> concept.getIri().toString()),
                document.properties().stream().map(property -> property.getIri().toString()))
            .filter(iri -> namespaces.stream().noneMatch(iri::startsWith))
            .limit(5)
            .toList();

    assertTrue(outside.isEmpty(), packId + " definitions outside " + namespaces + ": " + outside);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("packs")
  void everyNamespaceOfAPackStartsAClassOrPropertyItDeclares(
      final String packId, final int members, final int skipped, final int previewSkipped) {
    final Model model = wholePack(packId);
    final List<String> declared =
        Stream.of(
                OWL.Class,
                RDFS.Class,
                SKOS.Concept,
                OWL.ObjectProperty,
                OWL.DatatypeProperty,
                OWL.AnnotationProperty,
                RDF.Property)
            .flatMap(type -> model.listSubjectsWithProperty(RDF.type, type).toList().stream())
            .filter(subject -> subject.isURIResource())
            .map(subject -> subject.getURI())
            .toList();

    for (final String namespace : namespacesOf(packId)) {
      assertTrue(
          declared.stream().anyMatch(iri -> iri.startsWith(namespace)),
          packId + " lists " + namespace + " but declares nothing in it");
    }
  }

  /** The Library shows a sample of the concepts an install creates before a person installs it. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("packIds")
  void everyPackShowsASampleOfItsConceptsInTheLibrary(final String packId) {
    final var sample =
        new OntologyPackSampler(catalog, loader)
            .sample(
                packId,
                catalog.require(packId).getModules().stream()
                    .map(module -> module.getId())
                    .toList());

    assertTrue(sample.getConceptCount() > 0, packId + " sample concept count");
    assertFalse(sample.getConcepts().isEmpty(), packId + " sample concepts");
  }

  @Test
  void aLibraryInstallNamesClassesAfterThePackAndKeepsThePublishersIriAndLabel() {
    final List<OntologyConcept> concepts =
        installPlan("gs1").stream()
            .map(OntologyChangeOperation::getConcept)
            .filter(Objects::nonNull)
            .toList();
    final OntologyConcept product =
        concepts.stream()
            .filter(
                concept -> "https://ref.gs1.org/voc/Product".equals(concept.getIri().toString()))
            .findFirst()
            .orElseThrow();

    assertEquals("gs1-Product", product.getName());
    assertEquals("Product", product.getDisplayName());
    assertTrue(concepts.stream().allMatch(concept -> concept.getName().startsWith("gs1-")));
  }

  /**
   * Of the 92 rdfs:subPropertyOf links in GS1, 30 name schema.org properties the pack does not
   * declare and 61 sit on the link-type properties, which the plan refuses for their xsd:anyURI
   * range, so one link is installed.
   */
  @Test
  void aGs1InstallKeepsOnlyTheSubpropertyLinkBetweenPropertiesItInstalls() {
    final Map<URI, List<URI>> links =
        installPlan("gs1").stream()
            .map(OntologyChangeOperation::getProperty)
            .filter(Objects::nonNull)
            .filter(property -> !listOrEmpty(property.getSuperProperties()).isEmpty())
            .collect(
                Collectors.toMap(OntologyProperty::getIri, OntologyProperty::getSuperProperties));

    assertEquals(
        Map.of(
            URI.create("https://ref.gs1.org/voc/afterHoursContact"),
            List.of(URI.create("https://ref.gs1.org/voc/contactPoint"))),
        links);
  }

  /** The whole pack previewed into an empty ontology with the install's name prefix. */
  private NativeOntologyImportPreview preview(final String packId) {
    return previews.computeIfAbsent(packId, this::previewPack);
  }

  private List<OntologyChangeOperation> installPlan(final String packId) {
    return preview(packId).getChangeSet().getOperations();
  }

  private NativeOntologyImportPreview previewPack(final String packId) {
    final var selected =
        loader.select(
            catalog,
            packId,
            catalog.require(packId).getModules().stream().map(module -> module.getId()).toList());
    final var model = new OntologyPackModels(loader).load(selected.modules());
    final NativeOntologyRdfImporter.Source source;
    try {
      source =
          new NativeOntologyRdfImporter.Source(
              NativeOntologyImportFormat.fromValue(selected.format()),
              NativeOntologyRdfImporter.read(model));
    } finally {
      model.close();
    }
    return new NativeOntologyRdfImporter(OntologyPackInstallations.namePrefix(packId))
        .previewUnbounded(source, emptyTarget());
  }

  private static int countOf(
      final List<OntologyChangeOperation> operations, final OntologyChangeOperationType type) {
    return (int)
        operations.stream().filter(operation -> operation.getOperationType() == type).count();
  }

  private static List<String> repeated(
      final List<OntologyDefinition> definitions, final Function<OntologyDefinition, String> key) {
    return definitions.stream()
        .collect(Collectors.groupingBy(key, Collectors.counting()))
        .entrySet()
        .stream()
        .filter(entry -> entry.getValue() > 1)
        .map(Map.Entry::getKey)
        .sorted()
        .limit(5)
        .toList();
  }

  private static URI iriOf(final OntologyDefinition definition) {
    return definition instanceof OntologyConcept concept
        ? concept.getIri()
        : ((OntologyProperty) definition).getIri();
  }

  /** The preflight of one slice, which sees the concepts of the slices before it as stored. */
  private static OntologyChangePreflight afterEarlierSlices(
      final List<OntologyPackSlicePlan.Slice> slices, final OntologyPackSlicePlan.Slice slice) {
    final Set<String> stored =
        slices.subList(0, slice.index()).stream()
            .flatMap(earlier -> earlier.operations().stream())
            .map(OntologyChangeOperation::getConcept)
            .filter(Objects::nonNull)
            .map(concept -> concept.getIri().toString())
            .collect(Collectors.toSet());
    return new OntologyChangePreflight(
        (type, id) -> null,
        (ontologyId, iris) -> iris.stream().filter(stored::contains).collect(Collectors.toSet()));
  }

  /** What the repository of each definition kind refuses before it writes the member. */
  private static Stream<String> repositoryViolations(final OntologyDefinition definition) {
    final Stream<String> violations =
        switch (definition) {
          case OntologyConcept concept -> Stream.of(
              concept.getConceptType() == null ? "conceptType is required" : null,
              iriMessage(concept.getIri(), "iri"),
              iriMessage(concept.getDefinitionSource(), "definitionSource"),
              iriMessage(concept.getReplacedBy(), "replacedBy"));
          case OntologyProperty property -> Stream.of(
              iriMessage(property.getIri(), "iri"),
              Optional.ofNullable(OntologyPropertyRules.firstViolation(property, () -> false))
                  .map(violation -> violation.field() + ": " + violation.message())
                  .orElse(null));
          case OntologyAxiom axiom -> Stream.of(iriMessage(axiom.getSubjectIri(), "subjectIri"));
          default -> throw new AssertionError(definition.getClass());
        };
    return violations
        .filter(Objects::nonNull)
        .map(message -> definition.getName() + ": " + message);
  }

  private static String iriMessage(final URI iri, final String field) {
    return iri == null ? null : OntologyPropertyRules.relativeIriMessage(iri, field);
  }

  private static long releaseBytes(final UUID releaseId, final OntologyChangeOperation operation) {
    final MemberKind kind =
        switch (operation.getOperationType()) {
          case UPSERT_CONCEPT -> MemberKind.CONCEPT;
          case UPSERT_PROPERTY -> MemberKind.PROPERTY;
          case UPSERT_AXIOM -> MemberKind.AXIOM;
          default -> throw new AssertionError(operation.getOperationType());
        };
    return releaseBytes(releaseId, kind, NativeOntologyChanges.definition(operation));
  }

  private static long releaseBytes(
      final UUID releaseId, final MemberKind kind, final OntologyDefinition definition) {
    return OntologyReleaseManifest.member(
            releaseId, kind, definition.getId(), OntologyReleaseContent.project(definition))
        .getPayloadBytes();
  }

  private List<String> namespacesOf(final String packId) {
    final List<String> namespaces =
        catalog.require(packId).getNamespaces().stream().map(URI::toString).sorted().toList();
    assertFalse(namespaces.isEmpty(), packId + " namespaces");
    return namespaces;
  }

  private static Ontology emptyRoot() {
    return new Ontology().withId(ROOT_ID).withName("library").withFullyQualifiedName("library");
  }

  private static OntologyWorkingSnapshot.Snapshot emptyTarget() {
    final Ontology root = emptyRoot();
    return new OntologyWorkingSnapshot.Snapshot(
        new OntologyState().withOntologyId(root.getId()).withWorkingRevision(0L),
        List.of(new OntologyWorkingSnapshot.Entry(MemberKind.ONTOLOGY, root)));
  }

  private Model wholePack(final String packId) {
    final Model model = ModelFactory.createDefaultModel();
    for (final var module : catalog.require(packId).getModules()) {
      final RdfSerializationFormat format =
          RdfSerializationFormat.parse(module.getFormat().value());
      RDFParser.fromString(
              loader.load(module.getResourcePath()).body(), format.rdfFormat().getLang())
          .parse(model);
    }
    return model;
  }
}
