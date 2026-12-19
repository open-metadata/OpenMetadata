package org.openmetadata.service.rdf;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.jena.rdf.model.Literal;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.ResourceFactory;
import org.apache.jena.vocabulary.DCTerms;
import org.apache.jena.vocabulary.OWL2;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.SKOS;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyAxiom;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.type.OntologyReleaseMember;
import org.openmetadata.schema.type.OntologyTextAnnotation;
import org.openmetadata.schema.type.OntologyTextAnnotation.Predicate;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.ontology.OntologyClassHierarchy;
import org.openmetadata.service.ontology.OntologyReleaseManifest;
import org.openmetadata.service.ontology.OntologyReleaseReader;

/**
 * Projects the concepts of a sealed release as SKOS. Every concept becomes a {@code skos:Concept}
 * in the release's concept scheme, named parents become {@code skos:broader}, and mappings keep
 * their match predicates. Properties and axioms other than named subclass parents have no SKOS
 * form and are left out. With extended labels each label also becomes its own {@code
 * skosxl:Label} resource that carries the text.
 */
public final class OntologySkosProjection {
  public static final String SKOSXL_NAMESPACE = "http://www.w3.org/2008/05/skos-xl#";
  private static final Resource LABEL_CLASS =
      ResourceFactory.createResource(SKOSXL_NAMESPACE + "Label");
  private static final Property LITERAL_FORM =
      ResourceFactory.createProperty(SKOSXL_NAMESPACE + "literalForm");
  private static final Property XL_PREF_LABEL =
      ResourceFactory.createProperty(SKOSXL_NAMESPACE + "prefLabel");
  private static final Property XL_ALT_LABEL =
      ResourceFactory.createProperty(SKOSXL_NAMESPACE + "altLabel");

  private final boolean extendedLabels;

  public OntologySkosProjection(final boolean extendedLabels) {
    this.extendedLabels = extendedLabels;
  }

  public Model build(final OntologyRelease release, final List<OntologyReleaseMember> members) {
    OntologyReleaseManifest.verify(release, members);
    final List<OntologyDefinition> definitions =
        members.stream().map(member -> OntologyReleaseReader.definition(release, member)).toList();
    final Ontology ontology = root(definitions);
    final List<OntologyConcept> concepts = ofType(definitions, OntologyConcept.class);
    final Set<String> conceptIris =
        concepts.stream().map(concept -> concept.getIri().toString()).collect(Collectors.toSet());
    final Model model = model(ontology);
    try {
      final Resource scheme = scheme(model, ontology);
      concepts.forEach(concept -> concept(model, release, scheme, concept));
      ofType(definitions, OntologyAxiom.class).forEach(axiom -> broader(model, conceptIris, axiom));
      return model;
    } catch (RuntimeException exception) {
      model.close();
      throw exception;
    }
  }

  private static <T extends OntologyDefinition> List<T> ofType(
      final List<OntologyDefinition> definitions, final Class<T> type) {
    return definitions.stream().filter(type::isInstance).map(type::cast).toList();
  }

  private static Ontology root(final List<OntologyDefinition> definitions) {
    final List<Ontology> roots = ofType(definitions, Ontology.class);
    if (roots.size() != 1) {
      throw new BadRequestException("An ontology release requires exactly one ontology root");
    }
    return roots.getFirst();
  }

  private Model model(final Ontology ontology) {
    final Model model = ModelFactory.createDefaultModel();
    model.setNsPrefixes(
        Map.of(
            "skos",
            SKOS.uri,
            "owl",
            OWL2.NS,
            "dct",
            DCTerms.NS,
            "om",
            OntologyRdfVocabulary.NAMESPACE));
    if (extendedLabels) {
      model.setNsPrefix("skosxl", SKOSXL_NAMESPACE);
    }
    listOrEmpty(ontology.getPrefixes())
        .forEach(prefix -> model.setNsPrefix(prefix.getPrefix(), prefix.getNamespace().toString()));
    return model;
  }

  private static Resource scheme(final Model model, final Ontology ontology) {
    final Resource scheme =
        model
            .createResource(ontology.getIri().toString())
            .addProperty(RDF.type, SKOS.ConceptScheme)
            .addProperty(SKOS.prefLabel, label(ontology));
    if (!nullOrEmpty(ontology.getDescription())) {
      scheme.addProperty(SKOS.definition, ontology.getDescription());
    }
    return scheme;
  }

  private void concept(
      final Model model,
      final OntologyRelease release,
      final Resource scheme,
      final OntologyConcept concept) {
    final Resource subject =
        model
            .createResource(concept.getIri().toString())
            .addProperty(RDF.type, SKOS.Concept)
            .addProperty(SKOS.inScheme, scheme);
    final List<String> descriptions =
        Optional.ofNullable(concept.getDescription()).stream().toList();
    literals(
            model, concept, descriptions, Set.of(Predicate.SKOS_DEFINITION, Predicate.RDFS_COMMENT))
        .forEach(value -> subject.addProperty(SKOS.definition, value));
    labels(subject, release.getVersionIri() + ":CONCEPT:" + concept.getId(), concept);
    mappings(subject, concept);
    deprecation(subject, concept);
  }

  private void labels(
      final Resource subject, final String labelBase, final OntologyConcept concept) {
    final Set<Literal> candidates = preferredCandidates(subject.getModel(), concept);
    final Map<String, Literal> byLanguage = new LinkedHashMap<>();
    candidates.forEach(
        value -> byLanguage.putIfAbsent(value.getLanguage().toLowerCase(Locale.ROOT), value));
    writeLabels(
        subject, labelBase, SKOS.prefLabel, XL_PREF_LABEL, List.copyOf(byLanguage.values()));
    final List<String> synonyms =
        Optional.ofNullable(concept.getSynonyms()).stream().flatMap(Set::stream).sorted().toList();
    candidates.addAll(
        literals(subject.getModel(), concept, synonyms, Set.of(Predicate.SKOS_ALT_LABEL)));
    byLanguage.values().forEach(candidates::remove);
    writeLabels(subject, labelBase, SKOS.altLabel, XL_ALT_LABEL, List.copyOf(candidates));
  }

  private static Set<Literal> preferredCandidates(
      final Model model, final OntologyConcept concept) {
    // SKOS S14 allows one preference per language. Offer explicit preferences before RDFS labels.
    final Set<Literal> values =
        new LinkedHashSet<>(literals(model, concept, List.of(), Set.of(Predicate.SKOS_PREF_LABEL)));
    values.addAll(literals(model, concept, List.of(), Set.of(Predicate.RDFS_LABEL)));
    if (values.isEmpty()) {
      values.add(model.createLiteral(label(concept)));
    }
    return values;
  }

  private void writeLabels(
      final Resource subject,
      final String base,
      final Property plain,
      final Property extended,
      final List<Literal> values) {
    for (int i = 0; i < values.size(); i++) {
      final String suffix = i == 0 && plain.equals(SKOS.prefLabel) ? "" : ":" + i;
      label(subject, plain, extended, base + ":" + plain.getLocalName() + suffix, values.get(i));
    }
  }

  private static List<Literal> literals(
      final Model model,
      final OntologyConcept concept,
      final List<String> defaults,
      final Set<Predicate> predicates) {
    final Set<Literal> values = new LinkedHashSet<>();
    final List<OntologyTextAnnotation> annotations =
        Optional.ofNullable(concept.getTextAnnotations()).stream()
            .flatMap(Set::stream)
            .filter(text -> predicates.contains(text.getPredicate()))
            .toList();
    for (final String text : defaults) {
      if (!text.isEmpty() && annotations.isEmpty()) {
        values.add(model.createLiteral(text));
      }
    }
    annotations.forEach(
        annotation ->
            values.add(
                model.createLiteral(
                    annotation.getValue(),
                    annotation.getLanguage() == null ? "" : annotation.getLanguage())));
    return values.stream()
        .sorted(Comparator.comparing(Literal::getLexicalForm).thenComparing(Literal::getLanguage))
        .toList();
  }

  private static void mappings(final Resource subject, final OntologyConcept concept) {
    listOrEmpty(concept.getConceptMappings())
        .forEach(
            mapping ->
                subject.addProperty(
                    OntologyRdfVocabulary.mapping(mapping.getMappingType()),
                    subject.getModel().createResource(mapping.getConceptIri().toString())));
  }

  private void label(
      final Resource subject,
      final Property plain,
      final Property extended,
      final String labelIri,
      final Literal text) {
    subject.addProperty(plain, text);
    if (extendedLabels) {
      final Resource label =
          subject
              .getModel()
              .createResource(labelIri)
              .addProperty(RDF.type, LABEL_CLASS)
              .addProperty(LITERAL_FORM, text);
      subject.addProperty(extended, label);
    }
  }

  private static void deprecation(final Resource subject, final OntologyConcept concept) {
    if (Boolean.TRUE.equals(concept.getDeprecated())) {
      subject.addLiteral(OWL2.deprecated, true);
    }
    if (concept.getReplacedBy() != null) {
      subject.addProperty(
          DCTerms.isReplacedBy,
          subject.getModel().createResource(concept.getReplacedBy().toString()));
    }
  }

  private static void broader(
      final Model model, final Set<String> conceptIris, final OntologyAxiom axiom) {
    if (axiom.getSubjectIri() == null || !conceptIris.contains(axiom.getSubjectIri().toString())) {
      return;
    }
    final Resource subject = model.createResource(axiom.getSubjectIri().toString());
    OntologyClassHierarchy.namedParents(axiom)
        .forEach(
            parent -> subject.addProperty(SKOS.broader, model.createResource(parent.toString())));
  }

  private static String label(final OntologyDefinition definition) {
    return nullOrEmpty(definition.getDisplayName())
        ? definition.getName()
        : definition.getDisplayName();
  }
}
