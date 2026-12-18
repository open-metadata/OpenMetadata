package org.openmetadata.service.rdf;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiPredicate;
import org.apache.jena.rdf.model.Literal;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.vocabulary.DCTerms;
import org.apache.jena.vocabulary.OWL2;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.RDFS;
import org.apache.jena.vocabulary.SKOS;
import org.openmetadata.schema.api.data.NativeOntologyImportSkipReason;

/**
 * Narrows what a real-world source states to what the native model can hold, before any
 * definition is read. Every decision is a pure function of the statements, never of their parse
 * order, because the pack installer re-runs the import and requires an identical plan.
 */
final class RdfSourceNormalizer {
  private static final List<Property> TEXT_PREDICATES =
      List.of(
          RDFS.label,
          RDFS.comment,
          SKOS.prefLabel,
          SKOS.altLabel,
          SKOS.definition,
          OntologyRdfVocabulary.UNIT);
  private static final List<Property> SINGLE_VALUED =
      List.of(
          RDFS.label,
          RDFS.comment,
          SKOS.prefLabel,
          SKOS.definition,
          DCTerms.source,
          DCTerms.isReplacedBy,
          OWL2.deprecated,
          OWL2.inverseOf,
          OWL2.versionIRI,
          OntologyRdfVocabulary.ABSTRACT,
          OntologyRdfVocabulary.UNIT,
          OntologyRdfVocabulary.IDENTIFIER_INTENT,
          OntologyRdfVocabulary.DISPLAY_NAME_INTENT);
  private static final List<Property> DESCRIPTIONS = List.of(SKOS.definition, RDFS.comment);
  private static final Set<String> MARKUP_DATATYPES =
      Set.of(RDF.HTML.getURI(), RDF.xmlLiteral.getURI());
  private static final String ENGLISH = "en";

  /**
   * A blank-node signature recurses into nested blank nodes; a deep chain (a pathological value an
   * attacker could attach to a single-valued predicate) cannot be allowed to overflow the stack, so
   * the recursion stops here and falls back to a fixed marker.
   */
  private static final int MAX_BLANK_SIGNATURE_DEPTH = 64;

  private final BiPredicate<Resource, Property> retained;
  private final Model model;
  private final RdfSkipLedger ledger;

  private RdfSourceNormalizer(
      final Model model,
      final RdfSkipLedger ledger,
      final BiPredicate<Resource, Property> retained) {
    this.retained = retained;
    this.model = model;
    this.ledger = ledger;
  }

  static void normalize(
      final Model model,
      final RdfSkipLedger ledger,
      final BiPredicate<Resource, Property> retained) {
    final RdfSourceNormalizer normalizer = new RdfSourceNormalizer(model, ledger, retained);
    normalizer.dropImports();
    DESCRIPTIONS.forEach(normalizer::dropDescriptionsThatAreNotText);
    TEXT_PREDICATES.forEach(normalizer::preferOneLanguage);
    SINGLE_VALUED.forEach(normalizer::keepFirstValue);
  }

  /** A bundled pack ships merged files and the importer never fetches a document. */
  private void dropImports() {
    final List<Statement> imports =
        model.listStatements(null, OWL2.imports, (RDFNode) null).toList();
    imports.forEach(statement -> ledger.skip(NativeOntologyImportSkipReason.IMPORTS, statement));
    imports.forEach(model::remove);
  }

  /**
   * A description that is a resource or markup cannot become native text without guessing at its
   * rendering, so it is skipped and the subject keeps its other description or none. ESCO, for
   * one, states each definition as a node with an HTML-bearing literal.
   */
  private void dropDescriptionsThatAreNotText(final Property predicate) {
    for (final Statement statement :
        model.listStatements(null, predicate, (RDFNode) null).toList()) {
      if (!statement.getObject().isLiteral() || isMarkup(statement.getLiteral())) {
        ledger.skip(NativeOntologyImportSkipReason.UNSUPPORTED_STRUCTURE, statement);
        model.remove(statement);
        removeUnreferencedBlankStructure(statement.getObject());
      }
    }
  }

  private static boolean isMarkup(final Literal literal) {
    return MARKUP_DATATYPES.contains(literal.getDatatypeURI());
  }

  /** The structure belongs to the skipped statement, so it is neither read nor counted again. */
  private void removeUnreferencedBlankStructure(final RDFNode start) {
    final List<Resource> pending = new ArrayList<>();
    final Set<Resource> seen = new HashSet<>();
    if (start.isAnon()) {
      pending.add(start.asResource());
    }
    while (!pending.isEmpty()) {
      final Resource node = pending.removeLast();
      if (seen.add(node) && !model.contains(null, null, node)) {
        for (final Statement inner : model.listStatements(node, null, (RDFNode) null).toList()) {
          model.remove(inner);
          if (inner.getObject().isAnon()) {
            pending.add(inner.getObject().asResource());
          }
        }
      }
    }
  }

  /**
   * Keeps the untagged value when a subject has one, else the {@code en} values, else the
   * lexicographically first tag; the kept values lose their tag so the reader sees plain text.
   */
  private void preferOneLanguage(final Property predicate) {
    for (final Resource subject : model.listSubjectsWithProperty(predicate).toList()) {
      if (usesFunctionalAnnotations(subject)) {
        continue;
      }
      final List<Statement> literals = literalsOf(subject, predicate);
      final Set<String> tags = tagsOf(literals);
      if (!tags.isEmpty()) {
        final boolean hasUntagged = literals.stream().anyMatch(s -> languageOf(s).isEmpty());
        final String keep = hasUntagged ? "" : chooseTag(tags);
        literals.forEach(statement -> settle(statement, keep));
      }
    }
  }

  private boolean usesFunctionalAnnotations(final Resource subject) {
    return model.contains(subject, RDF.type, OWL2.Axiom)
        || model.contains(subject, RDF.type, OWL2.AllDisjointClasses)
        || model.contains(subject, RDF.type, OWL2.AllDisjointProperties)
        || model.contains(subject, RDF.type, OWL2.AllDifferent)
        || model.contains(subject, RDF.type, OWL2.NegativePropertyAssertion)
        || model.contains(subject, RDF.type, OWL2.NamedIndividual)
            && !model.contains(subject, RDF.type, OWL2.Class)
            && !model.contains(subject, RDF.type, SKOS.Concept)
            && !model.contains(subject, RDF.type, RDFS.Class);
  }

  private List<Statement> literalsOf(final Resource subject, final Property predicate) {
    return model.listStatements(subject, predicate, (RDFNode) null).toList().stream()
        .filter(statement -> statement.getObject().isLiteral())
        .toList();
  }

  private static Set<String> tagsOf(final List<Statement> literals) {
    final Set<String> tags = new TreeSet<>();
    literals.stream()
        .map(RdfSourceNormalizer::languageOf)
        .filter(tag -> !tag.isEmpty())
        .forEach(tags::add);
    return tags;
  }

  private static String languageOf(final Statement statement) {
    return statement.getLiteral().getLanguage().toLowerCase(Locale.ROOT);
  }

  /** {@code tags} is sorted, so the first {@code en-*} or the first tag is deterministic. */
  private static String chooseTag(final Set<String> tags) {
    if (tags.contains(ENGLISH)) {
      return ENGLISH;
    }
    return tags.stream()
        .filter(tag -> tag.startsWith(ENGLISH + "-"))
        .findFirst()
        .orElse(tags.iterator().next());
  }

  private void settle(final Statement statement, final String keptTag) {
    final String tag = languageOf(statement);
    if (tag.isEmpty()) {
      return;
    }
    model.remove(statement);
    if (tag.equals(keptTag)) {
      model.add(
          statement.getSubject(),
          statement.getPredicate(),
          statement.getLiteral().getLexicalForm());
    } else if (!retained.test(statement.getSubject(), statement.getPredicate())) {
      ledger.skip(NativeOntologyImportSkipReason.NON_PREFERRED_LANGUAGE, statement);
    }
  }

  /** The smallest value by lexical form, datatype, then kind, so the choice never depends on parse order. */
  private void keepFirstValue(final Property predicate) {
    for (final Resource subject : model.listSubjectsWithProperty(predicate).toList()) {
      if (usesFunctionalAnnotations(subject)) {
        continue;
      }
      final List<Statement> values =
          new ArrayList<>(model.listStatements(subject, predicate, (RDFNode) null).toList());
      if (values.size() > 1 && !model.contains(subject, RDF.type, OWL2.Axiom)) {
        values.sort(Comparator.comparing(this::sortKey));
        values.subList(1, values.size()).forEach(extra -> drop(extra));
      }
    }
  }

  private void drop(final Statement extra) {
    if (!retained.test(extra.getSubject(), extra.getPredicate())) {
      ledger.skip(NativeOntologyImportSkipReason.EXTRA_VALUE, extra);
    }
    model.remove(extra);
    // The dropped value's own blank-node structure is orphaned by the removal; drain it now so it
    // is neither read nor counted again, the way a kept value's blank structure is consumed by the
    // reader. Otherwise the skipped total would depend on the size of the dropped structure.
    removeUnreferencedBlankStructure(extra.getObject());
  }

  /**
   * The smallest value by lexical form, datatype, then kind. A blank-node object is keyed by its
   * content rather than by Jena's per-parse anon label (which changes on every parse of the same
   * bytes), so the kept value — and therefore the skipped report — is a pure function of the input.
   */
  private String sortKey(final Statement statement) {
    final RDFNode object = statement.getObject();
    if (object.isLiteral()) {
      final Literal literal = object.asLiteral();
      return "1|" + literal.getLexicalForm() + "|" + literal.getDatatypeURI();
    }
    if (object.isURIResource()) {
      return "0|" + object.asResource().getURI();
    }
    return "2|" + blankSignature(object.asResource(), new HashSet<>(), 0);
  }

  /**
   * A deterministic rendering of a blank node's statements, so two blank values of one
   * single-valued predicate are ordered by content instead of by Jena's freshly generated anon
   * label. Outgoing statements are sorted by predicate then value; a nested blank node is rendered
   * the same way. {@code path} guards cycles (a revisited node has the same shape whatever it is
   * labelled) and {@code depth} bounds the stack against a pathological chain.
   */
  private String blankSignature(final Resource node, final Set<Resource> path, final int depth) {
    if (depth >= MAX_BLANK_SIGNATURE_DEPTH || !path.add(node)) {
      return "*";
    }
    final List<String> entries = new ArrayList<>();
    for (final Statement inner : model.listStatements(node, null, (RDFNode) null).toList()) {
      entries.add(
          inner.getPredicate().getURI() + "=" + signatureValue(inner.getObject(), path, depth));
    }
    path.remove(node);
    Collections.sort(entries);
    return "{" + String.join(";", entries) + "}";
  }

  private String signatureValue(final RDFNode value, final Set<Resource> path, final int depth) {
    if (value.isLiteral()) {
      final Literal literal = value.asLiteral();
      return literal.getLexicalForm()
          + "@"
          + literal.getDatatypeURI()
          + ":"
          + literal.getLanguage();
    }
    if (value.isURIResource()) {
      return value.asResource().getURI();
    }
    return blankSignature(value.asResource(), path, depth + 1);
  }
}
