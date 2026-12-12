package org.openmetadata.service.rdf;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.vocabulary.XSD;
import org.openmetadata.schema.type.OntologyTextAnnotation;
import org.openmetadata.schema.type.OntologyTextAnnotation.Predicate;

/** Retains multilingual annotations alongside the single text shown in catalog search. */
final class OntologyTextAnnotations {
  private OntologyTextAnnotations() {}

  static Map<Resource, Set<OntologyTextAnnotation>> read(final Model model) {
    final Map<Resource, Set<OntologyTextAnnotation>> annotations = new HashMap<>();
    for (final Predicate predicate : Predicate.values()) {
      final var property = model.createProperty(predicate.value());
      for (final Resource subject : model.listSubjectsWithProperty(property).toList()) {
        final var literals =
            model.listStatements(subject, property, (RDFNode) null).toList().stream()
                .filter(statement -> statement.getObject().isLiteral())
                .map(Statement::getLiteral)
                .toList();
        if (literals.stream().anyMatch(literal -> !literal.getLanguage().isEmpty())) {
          final var values = annotations.computeIfAbsent(subject, ignored -> new LinkedHashSet<>());
          literals.stream()
              .filter(
                  literal ->
                      !literal.getLanguage().isEmpty()
                          || XSD.xstring.getURI().equals(literal.getDatatypeURI()))
              .map(
                  literal ->
                      new OntologyTextAnnotation()
                          .withPredicate(predicate)
                          .withValue(literal.getLexicalForm())
                          .withLanguage(
                              literal.getLanguage().isEmpty() ? null : literal.getLanguage()))
              .sorted(
                  Comparator.comparing(
                          OntologyTextAnnotation::getLanguage,
                          Comparator.nullsFirst(Comparator.naturalOrder()))
                      .thenComparing(OntologyTextAnnotation::getValue))
              .forEach(values::add);
        }
      }
    }
    return annotations;
  }

  static void write(final Resource subject, final Set<OntologyTextAnnotation> annotations) {
    if (annotations != null) {
      final Model model = subject.getModel();
      annotations.stream()
          .map(OntologyTextAnnotation::getPredicate)
          .distinct()
          .forEach(predicate -> subject.removeAll(model.createProperty(predicate.value())));
      for (final var text : annotations) {
        subject.addProperty(
            model.createProperty(text.getPredicate().value()),
            model.createLiteral(
                text.getValue(), text.getLanguage() == null ? "" : text.getLanguage()));
      }
    }
  }
}
