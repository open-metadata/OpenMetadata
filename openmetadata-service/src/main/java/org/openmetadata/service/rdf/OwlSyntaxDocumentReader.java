package org.openmetadata.service.rdf;

import java.io.StringWriter;
import java.net.URI;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Predicate;
import org.apache.commons.lang3.StringUtils;
import org.apache.jena.rdf.model.Literal;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Resource;
import org.openmetadata.schema.api.data.NativeOntologyImportFormat;
import org.openmetadata.schema.entity.data.OntologyAxiom;
import org.openmetadata.schema.type.OntologyAxiomType;
import org.openmetadata.service.exception.BadRequestException;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.formats.TurtleDocumentFormat;
import org.semanticweb.owlapi.functional.parser.OWLFunctionalSyntaxOWLParserFactory;
import org.semanticweb.owlapi.functional.renderer.FunctionalSyntaxObjectRenderer;
import org.semanticweb.owlapi.io.OWLParser;
import org.semanticweb.owlapi.io.RDFLiteral;
import org.semanticweb.owlapi.io.RDFParserMetaData;
import org.semanticweb.owlapi.io.RDFResource;
import org.semanticweb.owlapi.io.StringDocumentSource;
import org.semanticweb.owlapi.manchestersyntax.parser.ManchesterOWLSyntaxOntologyParserFactory;
import org.semanticweb.owlapi.model.OWLAxiom;
import org.semanticweb.owlapi.model.OWLImportsDeclaration;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLOntologyCreationException;
import org.semanticweb.owlapi.model.OWLOntologyLoaderConfiguration;
import org.semanticweb.owlapi.model.OWLRuntimeException;
import org.semanticweb.owlapi.owlxml.parser.OWLXMLParserFactory;
import org.semanticweb.owlapi.profiles.OWL2DLProfile;
import org.semanticweb.owlapi.rdf.model.RDFTranslator;
import org.semanticweb.owlapi.rdf.turtle.parser.TurtleOntologyParserFactory;
import org.semanticweb.owlapi.rdf.turtle.renderer.TurtleRenderer;
import uk.ac.manchester.cs.owl.owlapi.OWLOntologyFactoryImpl;
import uk.ac.manchester.cs.owl.owlapi.OWLOntologyImpl;
import uk.ac.manchester.cs.owl.owlapi.OWLOntologyManagerImpl;

/** Adapts a local OWL document to the bounded graph importer. Import declarations stay inert. */
public final class OwlSyntaxDocumentReader {
  private OwlSyntaxDocumentReader() {}

  static String turtle(final String data, final NativeOntologyImportFormat format) {
    return render(parse(data, format));
  }

  private static String render(final OWLOntology ontology) {
    final var writer = new StringWriter();
    new TurtleRenderer(ontology, writer, new TurtleDocumentFormat()).render();
    return writer.toString();
  }

  private static OWLOntology parse(final String data, final NativeOntologyImportFormat format) {
    SafeRdfModelParser.requireContent(
        data,
        SafeRdfModelParser.MAX_INPUT_BYTES,
        "OWL document is empty",
        "OWL documents must contain at most 10 MiB of data");
    if (format == NativeOntologyImportFormat.OWLXML
        && data.toUpperCase(Locale.ROOT).contains("<!DOCTYPE")) {
      throw new BadRequestException("OWL/XML DOCTYPE declarations are not allowed");
    }
    final var manager = new LocalManager();
    try {
      final var ontology = manager.createOntology();
      parser(format)
          .parse(new StringDocumentSource(data), ontology, new OWLOntologyLoaderConfiguration());
      if (ontology.getAxiomCount() > SafeRdfModelParser.MAX_TRIPLES) {
        throw new BadRequestException("The OWL document exceeds the axiom limit");
      }
      return ontology;
    } catch (OWLOntologyCreationException | OWLRuntimeException exception) {
      throw new BadRequestException(
          "Invalid "
              + format.value()
              + " ontology: "
              + StringUtils.abbreviate(exception.getMessage(), 200));
    }
  }

  public static OWLAxiom singleAxiom(final String expression) {
    SafeRdfModelParser.requireContent(
        expression, 65536, "A functional axiom is required", "An axiom exceeds 64 KiB");
    final var ontology =
        parse("Ontology(\n" + expression + "\n)", NativeOntologyImportFormat.FUNCTIONAL);
    if (ontology.getAxiomCount() != 1
        || ontology.importsDeclarations().findAny().isPresent()
        || ontology.annotations().findAny().isPresent()
        || !ontology.isAnonymous()) {
      throw new BadRequestException("Enter exactly one OWL axiom using absolute IRIs");
    }
    final var axiom = ontology.axioms().findFirst().orElseThrow();
    if (axiom.signature().anyMatch(entity -> !entity.getIRI().isAbsolute())) {
      throw new BadRequestException("An OWL axiom requires absolute IRIs");
    }
    return axiom;
  }

  public static boolean validProfile(final OWLAxiom axiom, final Predicate<URI> nonSimple) {
    final var manager = new LocalManager();
    try {
      final var ontology = manager.createOntology(Set.of(axiom));
      final var factory = manager.getOWLDataFactory();
      axiom
          .signature()
          .filter(entity -> !entity.isBuiltIn())
          .forEach(entity -> manager.addAxiom(ontology, factory.getOWLDeclarationAxiom(entity)));
      axiom
          .objectPropertiesInSignature()
          .filter(property -> nonSimple.test(property.getIRI().toURI()))
          .forEach(
              property ->
                  manager.addAxiom(
                      ontology, factory.getOWLTransitiveObjectPropertyAxiom(property)));
      return new OWL2DLProfile().checkOntology(ontology).isInProfile();
    } catch (OWLOntologyCreationException invalid) {
      throw new IllegalStateException("Could not validate OWL axiom", invalid);
    }
  }

  public static String canonicalSyntax(final OWLAxiom axiom) {
    final var writer = new StringWriter();
    axiom.accept(new FunctionalSyntaxObjectRenderer(null, writer));
    return writer.toString();
  }

  static List<OntologyAxiom> graphAxioms(final String data) {
    final var manager = new LocalManager();
    try {
      final var ontology = manager.createOntology();
      final var format =
          new TurtleOntologyParserFactory()
              .createParser()
              .parse(
                  new StringDocumentSource(data), ontology, new OWLOntologyLoaderConfiguration());
      final boolean incomplete =
          format
              .getOntologyLoaderMetaData()
              .filter(RDFParserMetaData.class::isInstance)
              .map(RDFParserMetaData.class::cast)
              .map(meta -> meta.getUnparsedTriples().findAny().isPresent())
              .orElse(false);
      if (incomplete
          || ontology
              .signature()
              .anyMatch(
                  entity ->
                      entity
                          .getIRI()
                          .toString()
                          .startsWith("http://org.semanticweb.owlapi/error#"))) {
        return List.of();
      }
      return ontology
          .axioms()
          .filter(axiom -> axiom.isLogicalAxiom() || axiom.isAnnotated())
          .map(
              axiom -> {
                final var subject =
                    axiom
                        .signature()
                        .sorted(
                            java.util.Comparator.comparing(
                                    org.semanticweb.owlapi.model.OWLEntity::isBuiltIn)
                                .thenComparing(entity -> entity.getIRI()))
                        .map(entity -> entity.getIRI().toURI())
                        .findFirst()
                        .orElseThrow(
                            () ->
                                new BadRequestException("An authored axiom needs a named entity"));
                return new OntologyAxiom()
                    .withSubjectIri(subject)
                    .withAxiomType(OntologyAxiomType.OWL_AXIOM)
                    .withFunctionalSyntax(canonicalSyntax(axiom));
              })
          .toList();
    } catch (OWLOntologyCreationException | OWLRuntimeException invalid) {
      throw new BadRequestException("Invalid RDF encoding of OWL axiom");
    }
  }

  static void writeAxiom(final Model target, final String expression) {
    final var axiom = singleAxiom(expression);
    final var manager = new LocalManager();
    try {
      final var ontology = manager.createOntology(Set.of(axiom));
      final var translator =
          new RDFTranslator(
              manager,
              ontology,
              new TurtleDocumentFormat(),
              false,
              ignored -> false,
              ignored -> false,
              new AtomicInteger(),
              new HashMap<>(),
              new HashSet<>());
      axiom
          .signature()
          .filter(entity -> !entity.isBuiltIn())
          .forEach(
              entity ->
                  translator.translate(manager.getOWLDataFactory().getOWLDeclarationAxiom(entity)));
      translator.translate(axiom);
      final Map<RDFResource, Resource> blanks = new HashMap<>();
      translator
          .getGraph()
          .getAllTriples()
          .forEach(
              triple ->
                  target.add(
                      resource(target, blanks, triple.getSubject()),
                      target.createProperty(triple.getPredicate().getIRI().toString()),
                      triple.getObject() instanceof RDFLiteral literal
                          ? literal(target, literal)
                          : resource(target, blanks, (RDFResource) triple.getObject())));
    } catch (OWLOntologyCreationException exception) {
      throw new IllegalStateException("Could not project OWL axiom", exception);
    }
  }

  private static Resource resource(
      final Model model, final Map<RDFResource, Resource> blanks, final RDFResource node) {
    return node.isAnonymous()
        ? blanks.computeIfAbsent(node, ignored -> model.createResource())
        : model.createResource(node.getIRI().toString());
  }

  private static Literal literal(final Model model, final RDFLiteral value) {
    return value.hasLang()
        ? model.createLiteral(value.getLexicalForm(), value.getLang())
        : model.createTypedLiteral(value.getLexicalForm(), value.getDatatype().toString());
  }

  private static OWLParser parser(final NativeOntologyImportFormat format) {
    return switch (format) {
      case FUNCTIONAL -> new OWLFunctionalSyntaxOWLParserFactory().createParser();
      case MANCHESTER -> new ManchesterOWLSyntaxOntologyParserFactory().createParser();
      case OWLXML -> new OWLXMLParserFactory().createParser();
      default -> throw new IllegalArgumentException("Unsupported OWL syntax: " + format);
    };
  }

  private static final class LocalManager extends OWLOntologyManagerImpl {
    LocalManager() {
      super(OWLManager.getOWLDataFactory(), new ReentrantReadWriteLock());
      getOntologyFactories().add(new OWLOntologyFactoryImpl(OWLOntologyImpl::new));
    }

    @Override
    public void makeLoadImportRequest(
        final OWLImportsDeclaration declaration,
        final OWLOntologyLoaderConfiguration configuration) {
      // The parser records the declaration separately. Importing a local file must never open
      // another one.
    }
  }
}
