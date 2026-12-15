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
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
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
 * applies to an empty ontology, is pinned by its number of concepts, properties and axioms, so a
 * change to a pack payload or to the importer shows up as a changed literal. The plan is then held
 * to what storing it requires, so no pack needs installing on a database to show that it stores
 * (ADR:2026-11-06-ontology-library-packs-are-verbatim-pinned-upstream-releases, v7). Planning a
 * pack is the slow part, so each pack is planned once and all checks of its plan run on it.
 */
class BundledOntologyPackImportTest {
  /** The {@code name} column of the definition tables is {@code varchar(256)}. */
  private static final int NAME_COLUMN_LENGTH = 256;

  private static final UUID ROOT_ID = UUID.fromString("00000000-0000-0000-0000-00000000a11b");

  private final OntologyPackCatalog catalog = OntologyPackCatalog.bundled();
  private final OntologyPackContentLoader loader =
      new OntologyPackContentLoader(getClass().getClassLoader());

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

  /** The install plan of each pack: the concepts, properties and axioms it adds. */
  static Stream<Arguments> plans() {
    return Stream.of(
        Arguments.of("brick", 1794, 151, 10669),
        Arguments.of("dcat", 9, 26, 70),
        Arguments.of("dpv", 1204, 150, 3690),
        Arguments.of("epcis", 26, 62, 641),
        Arguments.of("fhir", 1076, 3242, 13102),
        Arguments.of("fibo", 2413, 1035, 93964),
        Arguments.of("foaf", 14, 68, 168),
        Arguments.of("gs1", 56, 396, 6072),
        Arguments.of("hr-open", 9, 0, 5),
        Arguments.of("iof", 871, 229, 9415),
        Arguments.of("isa-95", 9, 0, 7),
        Arguments.of("odrl", 214, 66, 1004),
        Arguments.of("org", 9, 26, 65),
        Arguments.of("owl-time", 20, 58, 159),
        Arguments.of("prov-o", 30, 65, 559),
        Arguments.of("sosa-ssn", 22, 49, 254));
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

  /**
   * Plans each pack once, as its library preview and its install job do, runs every check of the
   * plan on it, and lets the plan go before the next pack, so only one plan is held at a time.
   */
  @TestFactory
  Stream<DynamicContainer> everyPacksInstallPlan() {
    final Map<String, Integer> previewSkipped =
        packs()
            .map(Arguments::get)
            .collect(Collectors.toMap(row -> (String) row[0], row -> (Integer) row[3]));
    return plans()
        .map(Arguments::get)
        .map(
            row -> {
              final PlannedPack pack = new PlannedPack((String) row[0]);
              return DynamicContainer.dynamicContainer(
                  pack.packId(),
                  Stream.of(
                          DynamicTest.dynamicTest(
                              "fits one ontology and previews without errors",
                              () ->
                                  fitsOneOntologyAndPreviewsWithoutErrors(
                                      pack, previewSkipped.get(pack.packId()))),
                          DynamicTest.dynamicTest(
                              "plans its pinned counts",
                              () ->
                                  plansItsPinnedCounts(
                                      pack, (int) row[1], (int) row[2], (int) row[3])),
                          DynamicTest.dynamicTest(
                              "every member fits the row it is stored in",
                              () -> everyMemberFitsTheRowItIsStoredIn(pack)),
                          DynamicTest.dynamicTest(
                              "every slice the install applies passes the preflight",
                              () -> everySliceTheInstallAppliesPassesThePreflight(pack)),
                          DynamicTest.dynamicTest(
                              "every member passes the write path checks and stores unchanged",
                              () -> everyMemberPassesTheWritePathChecksAndStoresUnchanged(pack)),
                          DynamicTest.dynamicTest(
                              "every rule is distinct and its subject stays within the rule bound",
                              () -> everyRuleIsDistinctAndItsSubjectStaysWithinTheRuleBound(pack)))
                      .onClose(pack::release));
            });
  }

  private static void fitsOneOntologyAndPreviewsWithoutErrors(
      final PlannedPack pack, final int previewSkipped) {
    final String packId = pack.packId();
    final var preview = pack.preview();
    assertTrue(
        (long) preview.getChangeSet().getOperations().size() + 1
            <= OntologyReleaseManifest.MAX_MEMBERS,
        packId + " members including root");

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

  private static void plansItsPinnedCounts(
      final PlannedPack pack, final int concepts, final int properties, final int axioms) {
    final String packId = pack.packId();
    final List<OntologyChangeOperation> operations = pack.operations();

    assertEquals(
        List.of(concepts, properties, axioms),
        List.of(
            countOf(operations, OntologyChangeOperationType.UPSERT_CONCEPT),
            countOf(operations, OntologyChangeOperationType.UPSERT_PROPERTY),
            countOf(operations, OntologyChangeOperationType.UPSERT_AXIOM)),
        packId + " concepts, properties and axioms planned");
  }

  /**
   * Each definition table keys a row by its name (fqnHash), and a concept or property also by its
   * IRI, so a plan with two members of one name or IRI would store fewer rows than it applies.
   */
  private static void everyMemberFitsTheRowItIsStoredIn(final PlannedPack pack) {
    final String packId = pack.packId();
    final List<OntologyDefinition> definitions =
        pack.operations().stream().map(NativeOntologyChanges::definition).toList();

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
  private static void everySliceTheInstallAppliesPassesThePreflight(final PlannedPack pack) {
    final String packId = pack.packId();
    final List<OntologyPackSlicePlan.Slice> slices =
        OntologyPackSlicePlan.of(
                pack.operations(), NativeOntologyRdfImporter.MAX_CHANGED_DEFINITIONS, packId)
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
  private static void everyMemberPassesTheWritePathChecksAndStoresUnchanged(
      final PlannedPack pack) {
    final String packId = pack.packId();
    final List<OntologyChangeOperation> operations = pack.operations();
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
  private static void everyRuleIsDistinctAndItsSubjectStaysWithinTheRuleBound(
      final PlannedPack pack) {
    final String packId = pack.packId();
    final List<OntologyAxiom> rules =
        pack.operations().stream()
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

  /** One pack's preview, planned when a check first needs it and dropped when its checks end. */
  private final class PlannedPack {
    private final String packId;
    private NativeOntologyImportPreview preview;

    PlannedPack(final String packId) {
      this.packId = packId;
    }

    String packId() {
      return packId;
    }

    NativeOntologyImportPreview preview() {
      if (preview == null) {
        preview = previewPack(packId);
      }
      return preview;
    }

    List<OntologyChangeOperation> operations() {
      return preview().getChangeSet().getOperations();
    }

    void release() {
      preview = null;
    }
  }

  private List<OntologyChangeOperation> installPlan(final String packId) {
    return previewPack(packId).getChangeSet().getOperations();
  }

  /** The whole pack previewed into an empty ontology with the install's name prefix. */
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
