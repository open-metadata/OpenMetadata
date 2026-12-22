package org.openmetadata.service.rdf;

import com.apicatalog.jsonld.JsonLdError;
import com.apicatalog.jsonld.JsonLdOptions;
import java.util.List;
import java.util.function.Consumer;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.riot.system.jsonld.JenaToTitanium;
import org.apache.jena.shared.JenaException;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.api.data.OntologyReleaseExportOptions;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyAxiom;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.OntologyReleaseMember;
import org.openmetadata.schema.type.OntologyReleaseMember.MemberKind;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.jdbi3.OntologyReleaseRepository;
import org.openmetadata.service.ontology.NativeOntologyCsvCodec;
import org.openmetadata.service.ontology.NativeOntologyDocument;
import org.openmetadata.service.ontology.OntologyReleaseReader;
import org.openmetadata.service.rdf.OwlEntityDeclarations.EntityKind;

/** Exports authorized, verified release content independently of the optional RDF service. */
public final class OntologyReleaseExporter {
  private final OntologyReleaseReader reader;

  public OntologyReleaseExporter(final OntologyReleaseRepository releases) {
    reader = new OntologyReleaseReader(releases.getDaoCollection());
  }

  public String export(
      final OntologyRelease release,
      final OntologyExportFormat format,
      final OntologyReleaseExportOptions options,
      final Consumer<List<? extends OntologyDefinition>> authorize,
      final BoundAssetLinks assetLinks) {
    requireSupported(format, options);
    return render(release, reader.read(release, authorize), format, options, assetLinks);
  }

  /** Writes unpublished working content; bound asset links belong to published releases only. */
  public static String exportDraft(
      final OntologyRelease draft,
      final List<OntologyReleaseMember> members,
      final OntologyExportFormat format,
      final OntologyReleaseExportOptions options) {
    if (options.getIncludeBoundAssets()) {
      throw new BadRequestException("Bound asset links can only be exported with a release");
    }
    return render(draft, members, format, options, BoundAssetLinks.NONE);
  }

  static String render(
      final OntologyRelease release,
      final List<OntologyReleaseMember> members,
      final OntologyExportFormat format,
      final OntologyReleaseExportOptions options,
      final BoundAssetLinks assetLinks) {
    requireSupported(format, options);
    if (format == OntologyExportFormat.SHACL) {
      return shacl(release, members);
    }
    return format.isGraph()
        ? graph(release, members, format, options, assetLinks)
        : csv(release, members, options);
  }

  private static void requireSupported(
      final OntologyExportFormat format, final OntologyReleaseExportOptions options) {
    if (!format.isOntologyGraph() && options.getIncludeBoundAssets()) {
      throw new BadRequestException(
          "Bound asset links cannot be written to " + format.wire().value());
    }
  }

  private static String graph(
      final OntologyRelease release,
      final List<OntologyReleaseMember> members,
      final OntologyExportFormat format,
      final OntologyReleaseExportOptions options,
      final BoundAssetLinks assetLinks) {
    final Model model = project(release, members, format, options);
    try {
      if (options.getIncludeBoundAssets()) {
        addBoundAssets(model, release, members, assetLinks);
      }
      return switch (format) {
        case JSON_LD -> expandedJsonLd(model);
        case RDF_XML -> RdfGraphSerializer.ontologyRdfXml(model);
        default -> RdfGraphSerializer.asString(model, format.serialization());
      };
    } finally {
      model.close();
    }
  }

  /** Protégé Desktop reads expanded nodes with absolute property IRIs. */
  private static String expandedJsonLd(final Model model) {
    if (!RdfGraphSerializer.canRepresent(model, RdfSerializationFormat.JSON_LD)) {
      throw new UnsupportedRdfSerializationException(RdfSerializationFormat.JSON_LD);
    }
    try {
      // JSON-LD @list omits an explicit rdf:type rdf:List on its cells.
      final var options = new JsonLdOptions();
      options.setUseRdfType(true);
      return JenaToTitanium.convert(DatasetGraphFactory.wrap(model.getGraph()), options).toString();
    } catch (JsonLdError error) {
      throw new JenaException("Could not serialize ontology as JSON-LD", error);
    }
  }

  private static Model project(
      final OntologyRelease release,
      final List<OntologyReleaseMember> members,
      final OntologyExportFormat format,
      final OntologyReleaseExportOptions options) {
    return switch (format) {
      case SKOS -> new OntologySkosProjection(false).build(release, members);
      case SKOS_XL -> new OntologySkosProjection(true).build(release, members);
      default -> new OntologyReleaseProjection()
          .build(release, members, options.getIncludeInverses());
    };
  }

  private static void addBoundAssets(
      final Model model,
      final OntologyRelease release,
      final List<OntologyReleaseMember> members,
      final BoundAssetLinks assetLinks) {
    OwlEntityDeclarations.declare(
        model, OntologyRdfVocabulary.BOUND_ASSET, EntityKind.ANNOTATION_PROPERTY);
    members.stream()
        .filter(member -> member.getMemberKind() == MemberKind.CONCEPT)
        .map(member -> (OntologyConcept) OntologyReleaseReader.definition(release, member))
        .forEach(concept -> linkAssets(model, concept, assetLinks));
  }

  private static void linkAssets(
      final Model model, final OntologyConcept concept, final BoundAssetLinks assetLinks) {
    final Resource subject = model.createResource(concept.getIri().toString());
    assetLinks
        .assetsOf(concept)
        .forEach(
            asset ->
                subject.addProperty(
                    OntologyRdfVocabulary.BOUND_ASSET, model.createResource(asset.toString())));
  }

  private static String shacl(
      final OntologyRelease release, final List<OntologyReleaseMember> members) {
    final List<OntologyShape> shapes =
        members.stream()
            .filter(member -> member.getMemberKind() == MemberKind.SHAPE)
            .map(member -> (OntologyShape) OntologyReleaseReader.definition(release, member))
            .toList();
    final Model model =
        OntologyShaclWriter.write(OntologyReleaseReader.root(release, members), shapes);
    try {
      return RdfGraphSerializer.asString(model, RdfSerializationFormat.TURTLE);
    } finally {
      model.close();
    }
  }

  private static String csv(
      final OntologyRelease release,
      final List<OntologyReleaseMember> members,
      final OntologyReleaseExportOptions options) {
    final List<OntologyDefinition> definitions =
        members.stream().map(member -> OntologyReleaseReader.definition(release, member)).toList();
    final List<OntologyProperty> properties = ofType(definitions, OntologyProperty.class);
    if (!options.getIncludeInverses()) {
      properties.forEach(property -> property.setInverse(null));
    }
    final Ontology root = OntologyReleaseReader.root(release, members);
    return NativeOntologyCsvCodec.write(
        new NativeOntologyDocument(
            new NativeOntologyDocument.Header(
                root.getIri(), root.getDisplayName(), root.getDescription()),
            ofType(definitions, OntologyConcept.class),
            properties,
            ofType(definitions, OntologyAxiom.class)));
  }

  private static <T extends OntologyDefinition> List<T> ofType(
      final List<OntologyDefinition> definitions, final Class<T> type) {
    return definitions.stream().filter(type::isInstance).map(type::cast).toList();
  }
}
