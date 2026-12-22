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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.Comparator;
import java.util.List;
import org.apache.jena.rdf.model.Literal;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.shacl.vocabulary.SHACL;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.RDFS;
import org.apache.jena.vocabulary.XSD;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.OntologyLiteral;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.schema.type.OntologyShapeValue;

/**
 * Writes shapes as SHACL. Each shape is an {@code sh:NodeShape} named by {@code sh:name} and
 * written under an IRI made from its name; each constraint is an {@code sh:property} node whose IRI
 * is its shape's IRI, {@code #} and its constraint id, and whose {@code sh:order} is its authored
 * position. {@link OntologyShaclReader} reads the id and the order back from those.
 */
public final class OntologyShaclWriter {
  private OntologyShaclWriter() {}

  public static Model write(final Ontology root, final List<OntologyShape> shapes) {
    final Model model = ModelFactory.createDefaultModel();
    model.setNsPrefix("sh", SHACL.NS);
    model.setNsPrefix("rdfs", RDFS.uri);
    model.setNsPrefix("xsd", XSD.NS);
    listOrEmpty(root.getPrefixes())
        .forEach(prefix -> model.setNsPrefix(prefix.getPrefix(), prefix.getNamespace().toString()));
    shapes.stream()
        .sorted(Comparator.comparing(OntologyShape::getName))
        .forEach(shape -> write(model, shape));
    return model;
  }

  private static void write(final Model model, final OntologyShape shape) {
    final String shapeIri = OntologyShaclVocabulary.shapeIri(shape.getName());
    final Resource node = model.createResource(shapeIri);
    node.addProperty(RDF.type, OntologyShaclVocabulary.NODE_SHAPE);
    node.addProperty(OntologyShaclVocabulary.NAME, shape.getName());
    if (!nullOrEmpty(shape.getDisplayName())) {
      node.addProperty(RDFS.label, shape.getDisplayName());
    }
    if (!nullOrEmpty(shape.getDescription())) {
      node.addProperty(RDFS.comment, shape.getDescription());
    }
    node.addProperty(
        OntologyShaclVocabulary.TARGET_CLASS,
        model.createResource(shape.getTargetConcept().toString()));
    node.addProperty(OntologyShaclVocabulary.SEVERITY, severity(shape.getSeverity()));
    final List<OntologyShapeConstraint> constraints = listOrEmpty(shape.getConstraints());
    for (int index = 0; index < constraints.size(); index++) {
      final OntologyShapeConstraint constraint = constraints.get(index);
      final Resource property =
          model.createResource(OntologyShaclVocabulary.constraintIri(shapeIri, constraint.getId()));
      node.addProperty(OntologyShaclVocabulary.PROPERTY, property);
      write(model, property, constraint, index);
    }
  }

  private static Resource severity(final OntologyShapeSeverity severity) {
    return switch (severity == null ? OntologyShapeSeverity.VIOLATION : severity) {
      case VIOLATION -> OntologyShaclVocabulary.VIOLATION;
      case WARNING -> OntologyShaclVocabulary.WARNING;
      case INFO -> OntologyShaclVocabulary.INFO;
    };
  }

  private static void write(
      final Model model,
      final Resource property,
      final OntologyShapeConstraint constraint,
      final int position) {
    property.addProperty(
        OntologyShaclVocabulary.PATH, model.createResource(constraint.getPath().toString()));
    property.addLiteral(OntologyShaclVocabulary.ORDER, model.createTypedLiteral(position));
    if (constraint.getMinCount() != null) {
      property.addLiteral(
          OntologyShaclVocabulary.MIN_COUNT, model.createTypedLiteral(constraint.getMinCount()));
    }
    if (constraint.getMaxCount() != null) {
      property.addLiteral(
          OntologyShaclVocabulary.MAX_COUNT, model.createTypedLiteral(constraint.getMaxCount()));
    }
    if (constraint.getClassIri() != null) {
      property.addProperty(
          OntologyShaclVocabulary.CLASS, model.createResource(constraint.getClassIri().toString()));
    }
    if (constraint.getDatatypeIri() != null) {
      property.addProperty(
          OntologyShaclVocabulary.DATATYPE,
          model.createResource(constraint.getDatatypeIri().toString()));
    }
    if (constraint.getMinInclusive() != null) {
      property.addLiteral(
          OntologyShaclVocabulary.MIN_INCLUSIVE, literal(model, constraint.getMinInclusive()));
    }
    if (constraint.getMaxInclusive() != null) {
      property.addLiteral(
          OntologyShaclVocabulary.MAX_INCLUSIVE, literal(model, constraint.getMaxInclusive()));
    }
    if (constraint.getIn() != null) {
      property.addProperty(
          OntologyShaclVocabulary.IN,
          model.createList(
              constraint.getIn().stream().map(value -> node(model, value)).iterator()));
    }
    if (constraint.getPattern() != null) {
      property.addProperty(OntologyShaclVocabulary.PATTERN, constraint.getPattern());
    }
  }

  private static RDFNode node(final Model model, final OntologyShapeValue value) {
    return value.getIri() == null
        ? literal(model, value.getLiteral())
        : model.createResource(value.getIri().toString());
  }

  private static Literal literal(final Model model, final OntologyLiteral literal) {
    return literal.getDatatypeIri() == null
        ? model.createLiteral(literal.getValue())
        : model.createTypedLiteral(literal.getValue(), literal.getDatatypeIri().toString());
  }
}
