package org.openmetadata.service.rdf;

import com.github.benmanes.caffeine.cache.Caffeine;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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

  /**
   * Each blank node's signature is folded into a fixed-size digest, so the signature never embeds a
   * child's full string. Without this, a chain of blank nodes (each pointing to the next through two
   * predicates) would double the signature size at every level and exhaust memory on a small upload.
   */
  private static final String BLANK_SIGNATURE_MARKER = "*";

  /**
   * Upper bound on the blank-node signature cache. The cache only memoizes a pure content digest,
   * so evicting an entry recomputes it on the next visit (correct, just slower); the {@code path} and
   * {@code depth} guards still bound recursion independently. Bounded per the repo rule that every
   * cache carries an explicit cap.
   */
  private static final int MAX_SIGNATURE_CACHE_SIZE = 1024;

  private final BiPredicate<Resource, Property> retained;
  private final Model model;
  private final RdfSkipLedger ledger;
  private final Map<Resource, String> signatureCache =
      Caffeine.newBuilder().maximumSize(MAX_SIGNATURE_CACHE_SIZE).<Resource, String>build().asMap();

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

  /**
   * The smallest value by lexical form, datatype, then kind, so the choice never depends on parse order.
   */
  private void keepFirstValue(final Property predicate) {
    final List<Resource> outer = new ArrayList<>();
    final List<Resource> inner = new ArrayList<>();
    for (final Resource subject : model.listSubjectsWithProperty(predicate).toList()) {
      if (model.contains(null, predicate, subject)) {
        inner.add(subject);
      } else {
        outer.add(subject);
      }
    }
    // Subjects that are not themselves values of this predicate are processed first, so a dropped
    // blank value's structure drains before its own subject entry would count the predicate's
    // internal extra values — otherwise the skip total would depend on which subject is visited
    // first.
    for (final Resource subject : outer) {
      keepFirstValueFor(predicate, subject);
    }
    for (final Resource subject : inner) {
      keepFirstValueFor(predicate, subject);
    }
  }

  private void keepFirstValueFor(final Property predicate, final Resource subject) {
    if (!usesFunctionalAnnotations(subject) && !model.contains(subject, RDF.type, OWL2.Axiom)) {
      final List<Statement> values =
          new ArrayList<>(model.listStatements(subject, predicate, (RDFNode) null).toList());
      if (values.size() > 1) {
        values.sort(Comparator.comparing(this::sortKey));
        values.subList(1, values.size()).forEach(this::drop);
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
   * The smallest value by lexical form, datatype, then kind. A blank-node object is keyed by a
   * content-based digest ({@link #blankSignature}) instead of Jena's per-parse anon label (which
   * changes on every parse of the same bytes), so the kept value — and therefore the skipped report —
   * is a pure function of the input.
   */
  private String sortKey(final Statement statement) {
    final RDFNode object = statement.getObject();
    final String key;
    if (object.isLiteral()) {
      final Literal literal = object.asLiteral();
      key = "1|" + literal.getLexicalForm() + "|" + literal.getDatatypeURI();
    } else if (object.isURIResource()) {
      key = "0|" + object.asResource().getURI();
    } else {
      key = "2|" + blankSignature(object.asResource(), new HashSet<>(), 0);
    }
    return key;
  }

  /**
   * A deterministic, fixed-size digest of a blank node's statements, so two blank values of one
   * single-valued predicate are ordered by content instead of by Jena's freshly generated anon
   * label. Outgoing statements are sorted by predicate then value; a nested blank node is folded the
   * same way. {@code path} guards cycles (a revisited node has the same shape whatever it is labelled)
   * and {@code depth} bounds the stack against a pathological chain. Each node's digest is cached, so
   * a chain of shared children expands once rather than exponentially, and the digest is folded to a
   * fixed size at every level so the signature never grows with the chain depth.
   */
  private String blankSignature(final Resource node, final Set<Resource> path, final int depth) {
    final boolean added = depth < MAX_BLANK_SIGNATURE_DEPTH && path.add(node);
    final String signature;
    if (!added) {
      signature = BLANK_SIGNATURE_MARKER;
    } else {
      final String cached = signatureCache.get(node);
      if (cached != null) {
        signature = cached;
      } else {
        final List<String> entries = new ArrayList<>();
        for (final Statement inner : model.listStatements(node, null, (RDFNode) null).toList()) {
          entries.add(
              inner.getPredicate().getURI() + "=" + signatureValue(inner.getObject(), path, depth));
        }
        Collections.sort(entries);
        final String computed = digest(String.join(";", entries));
        signatureCache.put(node, computed);
        signature = computed;
      }
    }
    if (added) {
      path.remove(node);
    }
    return signature;
  }

  private String signatureValue(final RDFNode value, final Set<Resource> path, final int depth) {
    final String rendered;
    if (value.isLiteral()) {
      final Literal literal = value.asLiteral();
      rendered =
          literal.getLexicalForm() + "@" + literal.getDatatypeURI() + ":" + literal.getLanguage();
    } else if (value.isURIResource()) {
      rendered = value.asResource().getURI();
    } else {
      rendered = blankSignature(value.asResource(), path, depth + 1);
    }
    return rendered;
  }

  /** SHA-256 hex digest, so a blank signature is a fixed-size string regardless of subtree size. */
  private static String digest(final String input) {
    try {
      final MessageDigest md = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("JVM does not provide SHA-256", exception);
    }
  }
}
