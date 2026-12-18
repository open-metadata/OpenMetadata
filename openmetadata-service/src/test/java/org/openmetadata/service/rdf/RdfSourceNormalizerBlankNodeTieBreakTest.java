package org.openmetadata.service.rdf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Statement;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.NativeOntologyImportFormat;
import org.openmetadata.schema.api.data.NativeOntologyImportSkipGroup;
import org.openmetadata.schema.api.data.NativeOntologyImportSkipReason;
import org.openmetadata.schema.api.data.NativeOntologyImportSkipped;
import org.openmetadata.schema.api.data.PreviewNativeOntologyImport;
import org.openmetadata.service.ontology.NativeOntologyDocument;

/**
 * A single-valued predicate that carries two or more blank-node values once broke determinism: the
 * tie-break keyed blank objects by Jena's freshly generated anon label, which changes on every
 * parse of the same bytes, and the kept/dropped choice changed the skipped total because the
 * dropped blank's internal triples stayed in the model and were counted one by one. These tests pin
 * the contract {@code RdfSourceNormalizer} and {@code RdfSkipLedger} document: two parses of the
 * same source report the same thing, no matter how the parser orders blank nodes or statements.
 */
class RdfSourceNormalizerBlankNodeTieBreakTest {
  private static final String SOURCE_IRI = "https://example.org/MyClass";

  private static final String TURTLE =
      """
      @prefix owl: <http://www.w3.org/2002/07/owl#> .
      @prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
      @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
      @prefix dct: <http://purl.org/dc/terms/> .
      @prefix ex: <https://example.org/> .

      ex:MyClass a owl:Class ;
          rdfs:label "My Class" ;
          dct:source _:a, _:b .

      # A larger provenance block hanging off one of the two values.
      _:a a ex:Agent ;
          rdfs:label "Agent A" ;
          dct:modified "2020" .

      # A smaller block hanging off the other value.
      _:b rdfs:label "Source B" .
      """;

  private final NativeOntologyRdfImporter importer = new NativeOntologyRdfImporter();

  /**
   * Parsing byte-identical Turtle repeatedly must report the same skipped total. Before the fix the
   * total flipped between 3 (small blank kept) and 5 (large blank kept) because the tie-break used
   * Jena's per-parse anon label.
   */
  @Test
  void theSkippedTotalIsStableAcrossReparsesOfTheSameBytes() {
    final Set<Integer> totals = new LinkedHashSet<>();
    for (int run = 0; run < 12; run++) {
      totals.add(read().skipped().getTotal());
    }
    assertEquals(Set.of(2), totals, "skipped total must be identical across reparses");
  }

  /** The whole document — not just the count — is a pure function of the input bytes. */
  @Test
  void twoReparsesProduceEqualDocumentsAndSkipReports() {
    final NativeOntologyDocument first = read();
    final NativeOntologyDocument second = read();

    assertEquals(first, second, "the parsed document must be identical across reparses");
    assertEquals(
        first.skipped(), second.skipped(), "the skip report must be identical across reparses");
  }

  /**
   * Shuffling the statements the parser emits must not change the document or the skip report, the
   * guarantee the existing upstream determinism test holds for fixtures without twin blank values.
   */
  @Test
  void shuffledStatementOrderDoesNotChangeTheDocumentOrTheSkipReport() {
    final NativeOntologyDocument expected = read();
    final List<Statement> statements =
        importer.parse(TURTLE, RdfSerializationFormat.TURTLE).listStatements().toList();

    for (int seed = 0; seed < 5; seed++) {
      final List<Statement> shuffled = new ArrayList<>(statements);
      Collections.shuffle(shuffled, new Random(seed));
      final Model reordered = ModelFactory.createDefaultModel().add(shuffled);
      try {
        final NativeOntologyDocument actual = NativeOntologyRdfImporter.read(reordered);
        assertEquals(
            expected, actual, "document must be stable under statement shuffle, seed " + seed);
        assertEquals(
            expected.skipped(),
            actual.skipped(),
            "skip report must be stable under shuffle, seed " + seed);
      } finally {
        reordered.close();
      }
    }
  }

  /**
   * The dropped blank-node value is counted once as {@code EXTRA_VALUE}; its internal triples are
   * drained with it (the way a kept value's blank structure is consumed), never counted statement
   * by statement. The kept blank value is counted once as {@code UNSUPPORTED_ANNOTATION}. The total
   * is therefore 2 regardless of which blank survives.
   */
  @Test
  void theDroppedBlankStructureIsCountedOnceNotStatementByStatement() {
    final NativeOntologyImportSkipped skipped = read().skipped();

    assertEquals(2, skipped.getTotal(), "pinned skipped total");
    final List<NativeOntologyImportSkipGroup> groups = skipped.getGroups();
    assertEquals(2, groups.size(), groups.toString());

    final NativeOntologyImportSkipGroup extra =
        groupFor(groups, NativeOntologyImportSkipReason.EXTRA_VALUE);
    final NativeOntologyImportSkipGroup unsupported =
        groupFor(groups, NativeOntologyImportSkipReason.UNSUPPORTED_ANNOTATION);
    assertEquals(1, extra.getCount(), "the dropped blank value is counted once");
    assertEquals(1, unsupported.getCount(), "the kept blank value is counted once");
    assertEquals("http://purl.org/dc/terms/source", extra.getPredicate());
    assertEquals("http://purl.org/dc/terms/source", unsupported.getPredicate());
    assertTrue(extra.getSubjects().contains(SOURCE_IRI), extra.getSubjects().toString());
    assertTrue(
        unsupported.getSubjects().contains(SOURCE_IRI), unsupported.getSubjects().toString());
  }

  private NativeOntologyDocument read() {
    return importer
        .read(
            new PreviewNativeOntologyImport()
                .withFormat(NativeOntologyImportFormat.TURTLE)
                .withData(TURTLE))
        .document();
  }

  private static NativeOntologyImportSkipGroup groupFor(
      final List<NativeOntologyImportSkipGroup> groups,
      final NativeOntologyImportSkipReason reason) {
    return groups.stream()
        .filter(group -> group.getReason() == reason)
        .findFirst()
        .orElseThrow(() -> new AssertionError("missing group " + reason + " in " + groups));
  }
}
