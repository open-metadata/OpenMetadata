package org.openmetadata.service.rdf;

import java.io.StringWriter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.vocabulary.DCTerms;
import org.apache.jena.vocabulary.OWL2;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.RDFS;
import org.openmetadata.schema.entity.data.OntologyAxiom;

/** Reads OWL constructs without a structured Studio form as editable functional axioms. */
final class OntologyFunctionalAxioms {
  private static final Set<Property> PREDICATES =
      Set.of(
          OWL2.hasKey,
          OWL2.sameAs,
          OWL2.differentFrom,
          OWL2.equivalentProperty,
          OWL2.disjointUnionOf);
  static final Set<Resource> AXIOM_NODE_TYPES =
      Set.of(
          OWL2.NegativePropertyAssertion,
          OWL2.AllDisjointProperties,
          OWL2.AllDisjointClasses,
          OWL2.AllDifferent);
  private static final Set<Resource> DECLARATIONS =
      Set.of(
          OWL2.Class,
          OWL2.NamedIndividual,
          OWL2.ObjectProperty,
          OWL2.DatatypeProperty,
          OWL2.AnnotationProperty,
          RDFS.Datatype);

  private OntologyFunctionalAxioms() {}

  static List<OntologyAxiom> read(final Model source, final Set<Statement> remaining) {
    final List<Statement> roots =
        remaining.stream().filter(OntologyFunctionalAxioms::root).toList();
    final List<Statement> annotated = new ArrayList<>(roots);
    for (final Resource node : source.listSubjectsWithProperty(RDF.type, OWL2.Axiom).toList()) {
      final Statement predicate = node.getProperty(OWL2.annotatedProperty);
      if (predicate != null
          && predicate.getObject().isURIResource()
          && !predicate.getObject().equals(OWL2.inverseOf)
          && node.listProperties().toList().stream()
              .anyMatch(statement -> authoredAnnotation(statement))) {
        final Statement from = node.getProperty(OWL2.annotatedSource);
        final Statement to = node.getProperty(OWL2.annotatedTarget);
        if (from != null && from.getObject().isResource() && to != null) {
          final Statement base =
              source.createStatement(
                  from.getResource(),
                  source.createProperty(predicate.getResource().getURI()),
                  to.getObject());
          if (source.contains(base)) {
            annotated.add(base);
            annotated.add(node.getProperty(RDF.type));
          }
        }
      }
    }
    if (annotated.isEmpty()) {
      return List.of();
    }
    final Model graph = ModelFactory.createDefaultModel();
    try {
      final Set<Statement> fragment = closure(source, annotated);
      fragment.forEach(graph::add);
      // OWL maps a key or assertion differently depending on the declared kind of its property.
      final Set<Resource> named = new HashSet<>();
      for (final Statement statement : fragment) {
        if (statement.getSubject().isURIResource()) {
          named.add(statement.getSubject());
        }
        named.add(statement.getPredicate());
        if (statement.getObject().isURIResource()) {
          named.add(statement.getResource());
        }
      }
      named.forEach(
          resource ->
              source
                  .listStatements(resource, RDF.type, (RDFNode) null)
                  .filterKeep(declaration -> DECLARATIONS.contains(declaration.getObject()))
                  .forEachRemaining(graph::add));
      final StringWriter text = new StringWriter();
      RDFDataMgr.write(text, graph, Lang.NTRIPLES);
      final var parsed = OwlSyntaxDocumentReader.graphAxioms(text.toString());
      if (!parsed.isEmpty()) {
        remaining.removeAll(fragment);
      }
      return parsed;
    } finally {
      graph.close();
    }
  }

  private static boolean authoredAnnotation(final Statement statement) {
    return !Set.of(
            RDF.type,
            OWL2.annotatedSource,
            OWL2.annotatedProperty,
            OWL2.annotatedTarget,
            DCTerms.source)
        .contains(statement.getPredicate());
  }

  private static boolean root(final Statement statement) {
    return (statement.getPredicate().equals(OWL2.equivalentClass)
            && statement.getSubject().hasProperty(RDF.type, RDFS.Datatype))
        || (statement.getPredicate().equals(RDFS.range)
            && statement.getSubject().hasProperty(RDF.type, OWL2.DatatypeProperty)
            && statement.getObject().isURIResource()
            && statement.getResource().hasProperty(RDF.type, RDFS.Datatype))
        || (statement.getObject().isLiteral()
            && !statement.getLiteral().getLanguage().isEmpty()
            && statement.getPredicate().hasProperty(RDF.type, OWL2.DatatypeProperty))
        || PREDICATES.contains(statement.getPredicate())
        || statement.getPredicate().equals(RDF.type)
            && AXIOM_NODE_TYPES.contains(statement.getObject())
        || statement.getSubject().isAnon() && statement.getPredicate().equals(RDFS.subClassOf);
  }

  private static Set<Statement> closure(final Model model, final List<Statement> roots) {
    final Set<Statement> result = new HashSet<>(roots);
    final ArrayDeque<Resource> pending = new ArrayDeque<>();
    roots.forEach(
        root -> {
          enqueue(pending, root.getSubject());
          enqueue(pending, root.getObject());
        });
    final Set<Resource> seen = new HashSet<>();
    while (!pending.isEmpty()) {
      final Resource resource = pending.remove();
      if (seen.add(resource)) {
        model
            .listStatements(resource, null, (RDFNode) null)
            .forEachRemaining(
                statement -> {
                  result.add(statement);
                  enqueue(pending, statement.getObject());
                });
      }
    }
    return result;
  }

  private static void enqueue(final ArrayDeque<Resource> pending, final RDFNode node) {
    if (node.isAnon()) {
      pending.add(node.asResource());
    }
  }
}
