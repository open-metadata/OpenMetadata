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

import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.ResourceFactory;
import org.apache.jena.shacl.vocabulary.SHACL;

/** The SHACL terms a shape is written with and read from, and the IRIs that carry its identity. */
final class OntologyShaclVocabulary {
  static final String SHAPE_IRI_PREFIX = "urn:openmetadata:ontology-shape:";
  static final Resource NODE_SHAPE = resource("NodeShape");
  static final Resource VIOLATION = resource("Violation");
  static final Resource WARNING = resource("Warning");
  static final Resource INFO = resource("Info");
  static final Property NAME = property("name");
  static final Property TARGET_CLASS = property("targetClass");
  static final Property SEVERITY = property("severity");
  static final Property PROPERTY = property("property");
  static final Property PATH = property("path");
  static final Property ORDER = property("order");
  static final Property MIN_COUNT = property("minCount");
  static final Property MAX_COUNT = property("maxCount");
  static final Property CLASS = property("class");
  static final Property DATATYPE = property("datatype");
  static final Property MIN_INCLUSIVE = property("minInclusive");
  static final Property MAX_INCLUSIVE = property("maxInclusive");
  static final Property IN = property("in");
  static final Property PATTERN = property("pattern");

  private OntologyShaclVocabulary() {}

  static boolean isShacl(final Property predicate) {
    return SHACL.NS.equals(predicate.getNameSpace());
  }

  /** The IRI a shape is written under: its name, percent-encoded so distinct names stay distinct. */
  static String shapeIri(final String name) {
    final StringBuilder encoded = new StringBuilder(SHAPE_IRI_PREFIX);
    for (final byte value : name.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
      final char character = (char) (value & 0xff);
      if (isUnreserved(character)) {
        encoded.append(character);
      } else {
        encoded.append('%').append(String.format("%02X", value & 0xff));
      }
    }
    return encoded.toString();
  }

  /** The IRI a constraint is written under, so the importer can read its id back. */
  static String constraintIri(final String shapeIri, final String constraintId) {
    return shapeIri + "#" + constraintId;
  }

  private static boolean isUnreserved(final char character) {
    return (character >= 'a' && character <= 'z')
        || (character >= 'A' && character <= 'Z')
        || (character >= '0' && character <= '9')
        || character == '-'
        || character == '.'
        || character == '_'
        || character == '~';
  }

  private static Resource resource(final String name) {
    return ResourceFactory.createResource(SHACL.NS + name);
  }

  private static Property property(final String name) {
    return ResourceFactory.createProperty(SHACL.NS + name);
  }
}
