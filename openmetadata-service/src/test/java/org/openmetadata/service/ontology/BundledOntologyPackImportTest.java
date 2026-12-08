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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.List;
import java.util.UUID;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.api.data.NativeOntologyImportFormat;
import org.openmetadata.schema.api.data.OntologyPackManifest;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.type.OntologyReleaseMember.MemberKind;
import org.openmetadata.schema.type.OntologyState;
import org.openmetadata.service.rdf.NativeOntologyRdfImporter;
import org.openmetadata.service.rdf.RdfSerializationFormat;

/**
 * Every bundled pack is read by the real native importer. {@code members} is what the importer
 * keeps (concepts, properties and axioms). {@code skipped} is what reading the pack reports leaving
 * out. {@code previewSkipped} adds what the preview then drops because a subproperty link names a
 * property the pack never declares. {@code operations} is the size of the change set the preview
 * plans against an empty ontology, which the install job applies. A change to either the pack bytes
 * or the importer shows up here.
 */
class BundledOntologyPackImportTest {
  private final OntologyPackCatalog catalog = OntologyPackCatalog.bundled();
  private final OntologyPackContentLoader loader =
      new OntologyPackContentLoader(getClass().getClassLoader());

  static Stream<Arguments> packs() {
    return Stream.of(
        Arguments.of("brick", 11825, 11216, 11228, 11810),
        Arguments.of("dcat", 62, 1307, 1322, 48),
        Arguments.of("dpv", 3692, 8425, 8425, 3688),
        Arguments.of("epcis", 231, 1003, 1003, 199),
        Arguments.of("fhir", 16567, 19235, 19509, 15673),
        Arguments.of("fibo", 9940, 102527, 102529, 9901),
        Arguments.of("foaf", 105, 158, 159, 100),
        Arguments.of("gs1", 1523, 14098, 14128, 1071),
        Arguments.of("hr-open", 14, 0, 0, 14),
        Arguments.of("iof", 2642, 8283, 8286, 2642),
        Arguments.of("isa-95", 16, 0, 0, 16),
        Arguments.of("odrl", 758, 544, 544, 756),
        Arguments.of("org", 65, 408, 410, 50),
        Arguments.of("owl-time", 211, 532, 532, 208),
        Arguments.of("prov-o", 130, 548, 548, 130),
        Arguments.of("sosa-ssn", 144, 199, 199, 144));
  }

  @Test
  void theTableCoversEveryBundledPack() {
    assertEquals(
        catalog.list().stream().map(OntologyPackManifest::getId).collect(Collectors.toSet()),
        packs().map(arguments -> (String) arguments.get()[0]).collect(Collectors.toSet()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("packs")
  void aBundledPackReadsToTheRecordedMembersAndSkippedReport(
      final String packId,
      final int members,
      final int skipped,
      final int previewSkipped,
      final int operations) {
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
      final String packId,
      final int members,
      final int skipped,
      final int previewSkipped,
      final int operations) {
    assertTrue(members <= OntologyReleaseManifest.MAX_MEMBERS, packId + " members");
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

    final var preview = new NativeOntologyRdfImporter().previewUnbounded(source, emptyTarget());

    final var summary = preview.getSummary();
    assertEquals(
        previewSkipped, summary.getSkippedStatements().getTotal(), packId + " preview skipped");
    assertFalse(summary.getItems().isEmpty(), packId + " items");
    assertEquals(operations, preview.getChangeSet().getOperations().size(), packId + " operations");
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

  private List<String> namespacesOf(final String packId) {
    final List<String> namespaces =
        catalog.require(packId).getNamespaces().stream().map(URI::toString).sorted().toList();
    assertFalse(namespaces.isEmpty(), packId + " namespaces");
    return namespaces;
  }

  @Test
  void aLibraryInstallNamesClassesAfterThePackAndKeepsThePublishersIriAndLabel() {
    final var selected = loader.select(catalog, "gs1", List.of("gs1-voc"));
    final var model = new OntologyPackModels(loader).load(selected.modules());
    final var changeSet =
        new NativeOntologyRdfImporter(OntologyPackInstallations.namePrefix("gs1"))
            .previewUnbounded(
                new NativeOntologyRdfImporter.Source(
                    NativeOntologyImportFormat.fromValue(selected.format()),
                    NativeOntologyRdfImporter.read(model)),
                emptyTarget())
            .getChangeSet();
    model.close();

    final var product =
        changeSet.getOperations().stream()
            .map(operation -> operation.getConcept())
            .filter(concept -> concept != null)
            .filter(
                concept -> "https://ref.gs1.org/voc/Product".equals(concept.getIri().toString()))
            .findFirst()
            .orElseThrow();
    assertEquals("gs1-Product", product.getName());
    assertEquals("Product", product.getDisplayName());
    assertTrue(
        changeSet.getOperations().stream()
            .map(operation -> operation.getConcept())
            .filter(concept -> concept != null)
            .allMatch(concept -> concept.getName().startsWith("gs1-")));
  }

  private static OntologyWorkingSnapshot.Snapshot emptyTarget() {
    final Ontology root =
        new Ontology()
            .withId(UUID.randomUUID())
            .withName("library")
            .withFullyQualifiedName("library");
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
