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

package org.openmetadata.service.rdf;

import java.io.StringReader;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.jena.rdf.model.Literal;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFList;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.riot.RiotException;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.RDFS;
import org.apache.jena.vocabulary.XSD;
import org.openmetadata.schema.api.data.OntologyShapeUnsupportedConstruct;
import org.openmetadata.schema.type.OntologyLiteral;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.schema.type.OntologyShapeValue;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.BadRequestException;

/**
 * Reads the SHACL node shapes of a Turtle document. A shape is an {@code sh:NodeShape} with one
 * {@code sh:targetClass} and {@code sh:property} nodes whose {@code sh:path} is a single IRI. A
 * property node holds the constraints the shape model has: {@code sh:minCount}, {@code
 * sh:maxCount}, {@code sh:class}, {@code sh:datatype}, {@code sh:minInclusive}, {@code
 * sh:maxInclusive}, {@code sh:in} and {@code sh:pattern}. Every other SHACL construct is
 * reported by name and left out; the rest of the file is still read.
 */
public final class OntologyShaclReader {
  private static final String BASE = "urn:openmetadata:import:";
  private static final Pattern CONSTRAINT_ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$");
  private static final Set<Property> NODE_CONSUMED =
      Set.of(
          OntologyShaclVocabulary.NAME,
          OntologyShaclVocabulary.TARGET_CLASS,
          OntologyShaclVocabulary.SEVERITY,
          OntologyShaclVocabulary.PROPERTY);
  private static final Set<Property> PROPERTY_CONSUMED =
      Set.of(
          OntologyShaclVocabulary.PATH,
          OntologyShaclVocabulary.ORDER,
          OntologyShaclVocabulary.MIN_COUNT,
          OntologyShaclVocabulary.MAX_COUNT,
          OntologyShaclVocabulary.CLASS,
          OntologyShaclVocabulary.DATATYPE,
          OntologyShaclVocabulary.MIN_INCLUSIVE,
          OntologyShaclVocabulary.MAX_INCLUSIVE,
          OntologyShaclVocabulary.IN,
          OntologyShaclVocabulary.PATTERN);

  /** A node shape as the file states it; the caller turns it into a stored shape. */
  public record ParsedShape(
      String name,
      String displayName,
      String description,
      URI targetConcept,
      OntologyShapeSeverity severity,
      List<OntologyShapeConstraint> constraints) {}

  public record Parsed(
      List<ParsedShape> shapes, List<OntologyShapeUnsupportedConstruct> unsupported) {}

  private final List<OntologyShapeUnsupportedConstruct> unsupported = new ArrayList<>();

  private OntologyShaclReader() {}

  public static Parsed read(final String turtle) {
    final Model model = ModelFactory.createDefaultModel();
    try {
      RDFDataMgr.read(model, new StringReader(turtle), BASE, Lang.TURTLE);
      return new OntologyShaclReader().parse(model);
    } catch (RiotException invalid) {
      throw new BadRequestException("The file is not valid Turtle: " + invalid.getMessage());
    } finally {
      model.close();
    }
  }

  private Parsed parse(final Model model) {
    final Set<Resource> attached =
        new HashSet<>(
            model
                .listObjectsOfProperty(OntologyShaclVocabulary.PROPERTY)
                .filterKeep(RDFNode::isResource)
                .mapWith(RDFNode::asResource)
                .toList());
    final List<Resource> nodes = nodeShapes(model, attached);
    reportDetachedPropertyShapes(model, attached, nodes);
    final Set<String> taken = new HashSet<>();
    final List<ParsedShape> shapes = new ArrayList<>();
    for (final Resource node : nodes) {
      final ParsedShape shape = shape(node, taken);
      if (shape != null) {
        shapes.add(shape);
      }
    }
    shapes.sort(Comparator.comparing(ParsedShape::name));
    return new Parsed(List.copyOf(shapes), List.copyOf(unsupported));
  }

  private static List<Resource> nodeShapes(final Model model, final Set<Resource> attached) {
    final Map<String, Resource> nodes = new LinkedHashMap<>();
    final List<Resource> candidates = new ArrayList<>();
    candidates.addAll(
        model.listSubjectsWithProperty(RDF.type, OntologyShaclVocabulary.NODE_SHAPE).toList());
    candidates.addAll(
        model.listSubjectsWithProperty(OntologyShaclVocabulary.TARGET_CLASS).toList());
    for (final Resource candidate : candidates) {
      final boolean typed = candidate.hasProperty(RDF.type, OntologyShaclVocabulary.NODE_SHAPE);
      if (typed || !attached.contains(candidate)) {
        nodes.putIfAbsent(key(candidate), candidate);
      }
    }
    return nodes.values().stream().sorted(Comparator.comparing(OntologyShaclReader::key)).toList();
  }

  private static String key(final RDFNode node) {
    return node.isURIResource() ? node.asResource().getURI() : "_:" + node.asResource().getId();
  }

  private void reportDetachedPropertyShapes(
      final Model model, final Set<Resource> attached, final List<Resource> nodes) {
    model
        .listSubjectsWithProperty(OntologyShaclVocabulary.PATH)
        .filterDrop(attached::contains)
        .filterDrop(nodes::contains)
        .toList()
        .stream()
        .sorted(Comparator.comparing(OntologyShaclReader::key))
        .forEach(
            node ->
                report(
                    "sh:PropertyShape",
                    null,
                    pathOf(node),
                    "A property shape that no node shape holds through sh:property was left out"));
  }

  private ParsedShape shape(final Resource node, final Set<String> taken) {
    final List<RDFNode> targets =
        node.listProperties(OntologyShaclVocabulary.TARGET_CLASS)
            .mapWith(Statement::getObject)
            .toList();
    final String label = label(node);
    final List<RDFNode> classes = targets.stream().filter(RDFNode::isURIResource).toList();
    if (classes.size() != 1 || classes.size() != targets.size()) {
      report(
          "sh:targetClass",
          label,
          null,
          "A node shape needs exactly one sh:targetClass that is an IRI; the shape was left out");
      reportUnconsumed(node, NODE_CONSUMED, label, null);
      return null;
    }
    final String name = uniqueName(node, classes.getFirst().asResource(), taken);
    reportUnconsumed(node, NODE_CONSUMED, name, null);
    final List<OntologyShapeConstraint> constraints = constraints(node, name);
    return new ParsedShape(
        name,
        text(node, RDFS.label, name),
        text(node, RDFS.comment, ""),
        URI.create(classes.getFirst().asResource().getURI()),
        severity(node, name),
        constraints);
  }

  private static String label(final Resource node) {
    return node.isURIResource() ? node.getURI() : "_:" + node.getId();
  }

  private String uniqueName(final Resource node, final Resource target, final Set<String> taken) {
    final Statement named = node.getProperty(OntologyShaclVocabulary.NAME);
    final String base =
        named != null && named.getObject().isLiteral()
            ? named.getString()
            : node.isURIResource()
                ? localName(node.getURI())
                : localName(target.getURI()) + "Shape";
    final String clean = base.isBlank() ? "Shape" : base.strip().replace("::", ":_");
    String candidate = clean.length() > 256 ? clean.substring(0, 256) : clean;
    for (int suffix = 2; !taken.add(candidate); suffix++) {
      candidate = clean + suffix;
    }
    return candidate;
  }

  private static String localName(final String iri) {
    final int cut =
        Math.max(Math.max(iri.lastIndexOf('#'), iri.lastIndexOf('/')), iri.lastIndexOf(':'));
    final String local = cut < 0 ? iri : iri.substring(cut + 1);
    try {
      return URLDecoder.decode(local.replace("+", "%2B"), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException undecodable) {
      return local;
    }
  }

  private static String text(final Resource node, final Property property, final String fallback) {
    final Statement statement = node.getProperty(property);
    return statement != null && statement.getObject().isLiteral()
        ? statement.getString()
        : fallback;
  }

  private OntologyShapeSeverity severity(final Resource node, final String name) {
    final Statement statement = node.getProperty(OntologyShaclVocabulary.SEVERITY);
    if (statement == null) {
      return OntologyShapeSeverity.VIOLATION;
    }
    final RDFNode value = statement.getObject();
    if (OntologyShaclVocabulary.VIOLATION.equals(value)) {
      return OntologyShapeSeverity.VIOLATION;
    }
    if (OntologyShaclVocabulary.WARNING.equals(value)) {
      return OntologyShapeSeverity.WARNING;
    }
    if (OntologyShaclVocabulary.INFO.equals(value)) {
      return OntologyShapeSeverity.INFO;
    }
    report(
        "sh:severity",
        name,
        null,
        "Only sh:Violation, sh:Warning and sh:Info are held; Violation was used");
    return OntologyShapeSeverity.VIOLATION;
  }

  private List<OntologyShapeConstraint> constraints(final Resource node, final String shapeName) {
    final List<PropertyNode> properties = new ArrayList<>();
    for (final Statement statement :
        node.listProperties(OntologyShaclVocabulary.PROPERTY).toList()) {
      final RDFNode object = statement.getObject();
      if (!object.isResource()) {
        report(
            "sh:property", shapeName, null, "A sh:property value that is not a node was left out");
        continue;
      }
      final PropertyNode property = propertyNode(object.asResource(), shapeName);
      if (property != null) {
        properties.add(property);
      }
    }
    properties.sort(
        Comparator.comparingLong(PropertyNode::order)
            .thenComparing(property -> property.constraint().getPath().toString())
            .thenComparing(property -> JsonUtils.pojoToJson(property.constraint())));
    return assignIds(node, properties);
  }

  private PropertyNode propertyNode(final Resource node, final String shapeName) {
    final List<RDFNode> paths =
        node.listProperties(OntologyShaclVocabulary.PATH).mapWith(Statement::getObject).toList();
    if (paths.size() != 1 || !paths.getFirst().isURIResource()) {
      report(
          "sh:path",
          shapeName,
          null,
          "A property path that is not a single IRI is not held; the property shape was left out");
      return null;
    }
    final URI path = URI.create(paths.getFirst().asResource().getURI());
    reportUnconsumed(node, PROPERTY_CONSUMED, shapeName, path);
    final OntologyShapeConstraint constraint = new OntologyShapeConstraint().withPath(path);
    final boolean any =
        count(node, OntologyShaclVocabulary.MIN_COUNT, shapeName, path, constraint::setMinCount)
            | count(
                node, OntologyShaclVocabulary.MAX_COUNT, shapeName, path, constraint::setMaxCount)
            | iri(node, OntologyShaclVocabulary.CLASS, shapeName, path, constraint::setClassIri)
            | iri(
                node, OntologyShaclVocabulary.DATATYPE, shapeName, path, constraint::setDatatypeIri)
            | bound(
                node,
                OntologyShaclVocabulary.MIN_INCLUSIVE,
                shapeName,
                path,
                constraint::setMinInclusive)
            | bound(
                node,
                OntologyShaclVocabulary.MAX_INCLUSIVE,
                shapeName,
                path,
                constraint::setMaxInclusive)
            | values(node, shapeName, path, constraint)
            | pattern(node, shapeName, path, constraint);
    if (!any) {
      report(
          "sh:property",
          shapeName,
          path,
          "A property shape with no supported constraint was left out");
      return null;
    }
    return new PropertyNode(node, order(node), constraint);
  }

  private static long order(final Resource node) {
    final Statement statement = node.getProperty(OntologyShaclVocabulary.ORDER);
    if (statement != null && statement.getObject().isLiteral()) {
      try {
        return Long.parseLong(statement.getLiteral().getLexicalForm().strip());
      } catch (NumberFormatException ignored) {
        return Long.MAX_VALUE;
      }
    }
    return Long.MAX_VALUE;
  }

  private boolean count(
      final Resource node,
      final Property predicate,
      final String shapeName,
      final URI path,
      final java.util.function.Consumer<Integer> setter) {
    final Statement statement = node.getProperty(predicate);
    if (statement == null) {
      return false;
    }
    final Integer value = nonNegative(statement.getObject());
    if (value == null) {
      report(
          "sh:" + predicate.getLocalName(),
          shapeName,
          path,
          "The value is not a non-negative integer; the constraint was left out");
      return false;
    }
    setter.accept(value);
    return true;
  }

  private static Integer nonNegative(final RDFNode object) {
    if (!object.isLiteral()) {
      return null;
    }
    try {
      final int value = Integer.parseInt(object.asLiteral().getLexicalForm().strip());
      return value < 0 ? null : value;
    } catch (NumberFormatException invalid) {
      return null;
    }
  }

  private boolean iri(
      final Resource node,
      final Property predicate,
      final String shapeName,
      final URI path,
      final java.util.function.Consumer<URI> setter) {
    final Statement statement = node.getProperty(predicate);
    if (statement == null) {
      return false;
    }
    if (!statement.getObject().isURIResource()) {
      report(
          "sh:" + predicate.getLocalName(),
          shapeName,
          path,
          "The value is not an IRI; the constraint was left out");
      return false;
    }
    setter.accept(URI.create(statement.getResource().getURI()));
    return true;
  }

  private boolean bound(
      final Resource node,
      final Property predicate,
      final String shapeName,
      final URI path,
      final java.util.function.Consumer<OntologyLiteral> setter) {
    final Statement statement = node.getProperty(predicate);
    if (statement == null) {
      return false;
    }
    if (!statement.getObject().isLiteral()) {
      report(
          "sh:" + predicate.getLocalName(),
          shapeName,
          path,
          "The value is not a literal; the constraint was left out");
      return false;
    }
    setter.accept(literal(statement.getLiteral()));
    return true;
  }

  private boolean values(
      final Resource node,
      final String shapeName,
      final URI path,
      final OntologyShapeConstraint constraint) {
    final Statement statement = node.getProperty(OntologyShaclVocabulary.IN);
    if (statement == null) {
      return false;
    }
    final List<OntologyShapeValue> values = new ArrayList<>();
    final boolean list =
        statement.getObject().isResource() && statement.getObject().canAs(RDFList.class);
    if (list) {
      for (final RDFNode element : statement.getObject().as(RDFList.class).asJavaList()) {
        if (element.isURIResource()) {
          values.add(new OntologyShapeValue().withIri(URI.create(element.asResource().getURI())));
        } else if (element.isLiteral()) {
          values.add(new OntologyShapeValue().withLiteral(literal(element.asLiteral())));
        } else {
          list(shapeName, path);
          return false;
        }
      }
    } else {
      list(shapeName, path);
      return false;
    }
    constraint.setIn(values);
    return true;
  }

  private void list(final String shapeName, final URI path) {
    report(
        "sh:in",
        shapeName,
        path,
        "The value is not a list of IRIs and literals; the constraint was left out");
  }

  private boolean pattern(
      final Resource node,
      final String shapeName,
      final URI path,
      final OntologyShapeConstraint constraint) {
    final Statement statement = node.getProperty(OntologyShaclVocabulary.PATTERN);
    if (statement == null) {
      return false;
    }
    if (!statement.getObject().isLiteral()) {
      report(
          "sh:pattern", shapeName, path, "The value is not a string; the constraint was left out");
      return false;
    }
    constraint.setPattern(statement.getString());
    return true;
  }

  private static OntologyLiteral literal(final Literal literal) {
    final String datatype = literal.getDatatypeURI();
    final boolean plain =
        datatype == null
            || XSD.xstring.getURI().equals(datatype)
            || RDF.langString.getURI().equals(datatype);
    return new OntologyLiteral()
        .withValue(literal.getLexicalForm())
        .withDatatypeIri(plain ? null : URI.create(datatype));
  }

  /**
   * A property node written by {@link OntologyShaclWriter} carries its id after the {@code #} of
   * its IRI, under its shape's own IRI. Any other node, such as a blank node, gets {@code c1},
   * {@code c2}, in the order the constraints are held.
   */
  private static List<OntologyShapeConstraint> assignIds(
      final Resource shape, final List<PropertyNode> properties) {
    final Set<String> used = new HashSet<>();
    final Map<PropertyNode, String> explicit = new LinkedHashMap<>();
    for (final PropertyNode property : properties) {
      final String id = explicitId(shape, property.node());
      if (id != null && used.add(id)) {
        explicit.put(property, id);
      }
    }
    final List<OntologyShapeConstraint> constraints = new ArrayList<>();
    int serial = 0;
    for (final PropertyNode property : properties) {
      String id = explicit.get(property);
      while (id == null) {
        final String candidate = "c" + ++serial;
        id = used.add(candidate) ? candidate : null;
      }
      constraints.add(property.constraint().withId(id));
    }
    return constraints;
  }

  private static String explicitId(final Resource shape, final Resource property) {
    if (!shape.isURIResource() || !property.isURIResource()) {
      return null;
    }
    final String prefix = shape.getURI() + "#";
    final String uri = property.getURI();
    if (!uri.startsWith(prefix)) {
      return null;
    }
    final String id = uri.substring(prefix.length());
    return CONSTRAINT_ID.matcher(id).matches() ? id : null;
  }

  private void reportUnconsumed(
      final Resource node, final Set<Property> consumed, final String shapeName, final URI path) {
    final Set<String> reported = new HashSet<>();
    for (final Statement statement : node.listProperties().toList()) {
      final Property predicate = statement.getPredicate();
      if (OntologyShaclVocabulary.isShacl(predicate)
          && !consumed.contains(predicate)
          && reported.add(predicate.getLocalName())) {
        report("sh:" + predicate.getLocalName(), shapeName, path, "Not held by the shape model");
      }
    }
  }

  private static URI pathOf(final Resource node) {
    final Statement path = node.getProperty(OntologyShaclVocabulary.PATH);
    return path != null && path.getObject().isURIResource()
        ? URI.create(path.getResource().getURI())
        : null;
  }

  private void report(
      final String construct, final String shape, final URI path, final String message) {
    unsupported.add(
        new OntologyShapeUnsupportedConstruct()
            .withConstruct(construct)
            .withShape(shape)
            .withPath(path)
            .withMessage(message));
  }

  private record PropertyNode(Resource node, long order, OntologyShapeConstraint constraint) {}
}
