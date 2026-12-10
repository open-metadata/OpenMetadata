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
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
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
  /** Shapes one file may hold, as many as the native import allows changed definitions. */
  public static final int MAX_SHAPES = 1_000;

  /** Cells of one {@code sh:in} list that are read before the list counts as malformed. */
  static final int MAX_LIST_CELLS = 1_000;

  private static final int MAX_NAME_LENGTH = 256;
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

  /**
   * Parses with the bounds of the native import: at most 10 MiB, 100,000 statements and 30 seconds,
   * and no relative identifiers or named graphs.
   */
  public static Parsed read(final String turtle) {
    final Model model = new SafeRdfModelParser().parse(turtle, RdfSerializationFormat.TURTLE);
    try {
      return new OntologyShaclReader().parse(model);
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
    if (nodes.size() > MAX_SHAPES) {
      throw new BadRequestException("A file holds at most " + MAX_SHAPES + " shapes");
    }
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

  /**
   * A name is kept as the file states it, so the caller can refuse one the name rules do not allow.
   * Only the suffix that tells two equal names apart is fitted to the length limit.
   */
  private String uniqueName(final Resource node, final Resource target, final Set<String> taken) {
    final RDFNode named = single(node, OntologyShaclVocabulary.NAME, label(node), null);
    final String base =
        named != null && named.isLiteral()
            ? named.asLiteral().getString()
            : node.isURIResource()
                ? localName(node.getURI())
                : localName(target.getURI()) + "Shape";
    final String clean = base.isBlank() ? "Shape" : base.strip().replace("::", ":_");
    String candidate = clean;
    for (int suffix = 2; !taken.add(candidate); suffix++) {
      final String tail = Integer.toString(suffix);
      candidate = truncate(clean, MAX_NAME_LENGTH - tail.length()) + tail;
    }
    return candidate;
  }

  private static String truncate(final String value, final int length) {
    return value.length() > length ? value.substring(0, length) : value;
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
    final RDFNode value = single(node, OntologyShaclVocabulary.SEVERITY, name, null);
    if (value == null) {
      return OntologyShapeSeverity.VIOLATION;
    }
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
    final RDFNode object = single(node, predicate, shapeName, path);
    if (object == null) {
      return false;
    }
    final Integer value = nonNegative(object);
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
    final RDFNode object = single(node, predicate, shapeName, path);
    if (object == null) {
      return false;
    }
    if (!object.isURIResource()) {
      report(
          "sh:" + predicate.getLocalName(),
          shapeName,
          path,
          "The value is not an IRI; the constraint was left out");
      return false;
    }
    setter.accept(URI.create(object.asResource().getURI()));
    return true;
  }

  private boolean bound(
      final Resource node,
      final Property predicate,
      final String shapeName,
      final URI path,
      final java.util.function.Consumer<OntologyLiteral> setter) {
    final RDFNode object = single(node, predicate, shapeName, path);
    if (object == null) {
      return false;
    }
    if (!object.isLiteral() || !object.asLiteral().getLanguage().isEmpty()) {
      report(
          "sh:" + predicate.getLocalName(),
          shapeName,
          path,
          object.isLiteral()
              ? "A language-tagged literal is not held; the constraint was left out"
              : "The value is not a literal; the constraint was left out");
      return false;
    }
    setter.accept(literal(object.asLiteral()));
    return true;
  }

  private boolean values(
      final Resource node,
      final String shapeName,
      final URI path,
      final OntologyShapeConstraint constraint) {
    final RDFNode head = single(node, OntologyShaclVocabulary.IN, shapeName, path);
    if (head == null) {
      return false;
    }
    final List<RDFNode> elements = items(head);
    final List<OntologyShapeValue> values = elements == null ? null : values(elements);
    if (values == null) {
      report(
          "sh:in",
          shapeName,
          path,
          elements == null
              ? "The value is not a well-formed list of at most "
                  + MAX_LIST_CELLS
                  + " IRIs and literals; the constraint was left out"
              : "A list value that is not an IRI or a plain or typed literal is not held; "
                  + "the constraint was left out");
      return false;
    }
    constraint.setIn(values);
    return true;
  }

  /** Null when a value is a blank node or a language-tagged literal. */
  private static List<OntologyShapeValue> values(final List<RDFNode> elements) {
    final List<OntologyShapeValue> values = new ArrayList<>();
    for (final RDFNode element : elements) {
      if (element.isURIResource()) {
        values.add(new OntologyShapeValue().withIri(URI.create(element.asResource().getURI())));
      } else if (element.isLiteral() && element.asLiteral().getLanguage().isEmpty()) {
        values.add(new OntologyShapeValue().withLiteral(literal(element.asLiteral())));
      } else {
        return null;
      }
    }
    return values;
  }

  /**
   * Walks {@code rdf:first} and {@code rdf:rest} itself, because a list that loops back on itself
   * never ends. Null when the list repeats a cell, lacks or doubles a link, ends in anything but
   * {@code rdf:nil}, or has more than {@link #MAX_LIST_CELLS} cells.
   */
  private static List<RDFNode> items(final RDFNode head) {
    final List<RDFNode> items = new ArrayList<>();
    final Set<Resource> visited = new HashSet<>();
    RDFNode cell = head;
    while (!RDF.nil.equals(cell)) {
      if (!cell.isResource() || !visited.add(cell.asResource()) || items.size() >= MAX_LIST_CELLS) {
        return null;
      }
      final List<RDFNode> first = objects(cell.asResource(), RDF.first);
      final List<RDFNode> rest = objects(cell.asResource(), RDF.rest);
      if (first.size() != 1 || rest.size() != 1) {
        return null;
      }
      items.add(first.getFirst());
      cell = rest.getFirst();
    }
    return items;
  }

  private static List<RDFNode> objects(final Resource node, final Property predicate) {
    return node.listProperties(predicate).mapWith(Statement::getObject).toList();
  }

  /**
   * The value of a predicate. A second value is reported and the first in lexical order is kept, so
   * the same file always reads the same.
   */
  private RDFNode single(
      final Resource node, final Property predicate, final String shapeName, final URI path) {
    final List<RDFNode> values = new ArrayList<>(objects(node, predicate));
    if (values.isEmpty()) {
      return null;
    }
    if (values.size() > 1) {
      values.sort(Comparator.comparing(RDFNode::toString));
      report(
          "sh:" + predicate.getLocalName(),
          shapeName,
          path,
          "Only one value is held; the first in lexical order was used");
    }
    return values.getFirst();
  }

  private boolean pattern(
      final Resource node,
      final String shapeName,
      final URI path,
      final OntologyShapeConstraint constraint) {
    final RDFNode value = single(node, OntologyShaclVocabulary.PATTERN, shapeName, path);
    if (value == null) {
      return false;
    }
    if (!value.isLiteral()) {
      report(
          "sh:pattern", shapeName, path, "The value is not a string; the constraint was left out");
      return false;
    }
    constraint.setPattern(value.asLiteral().getString());
    return true;
  }

  private static OntologyLiteral literal(final Literal literal) {
    final String datatype = literal.getDatatypeURI();
    final boolean plain = datatype == null || XSD.xstring.getURI().equals(datatype);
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
