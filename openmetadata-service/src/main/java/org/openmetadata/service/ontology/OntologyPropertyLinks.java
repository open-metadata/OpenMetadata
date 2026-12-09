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

package org.openmetadata.service.ontology;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.net.URI;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.service.ontology.NativeOntologyDataGraphService.Link;

/**
 * The links an object property states by its domain and range. A property that names no domain or
 * range of its own takes those of the properties it specializes, and then the opposite side of its
 * inverse. A link joins every domain class of the graph to every range class of the graph, so a
 * property whose range is a datatype gives none.
 */
final class OntologyPropertyLinks {
  private enum Side {
    DOMAIN(OntologyProperty::getDomain),
    RANGE(OntologyProperty::getRange);

    private final Function<OntologyProperty, List<URI>> own;

    Side(final Function<OntologyProperty, List<URI>> own) {
      this.own = own;
    }

    Side opposite() {
      return this == DOMAIN ? RANGE : DOMAIN;
    }
  }

  private OntologyPropertyLinks() {}

  static Set<Link> derive(
      final Collection<OntologyProperty> properties,
      final Map<String, UUID> conceptsByIri,
      final Predicate<OntologyProperty> include) {
    final Map<String, OntologyProperty> byIri = new HashMap<>();
    properties.forEach(property -> byIri.put(property.getIri().toString(), property));
    final Set<Link> links = new LinkedHashSet<>();
    for (final var property : properties) {
      if (include.test(property)) {
        final var domain =
            classes(effective(property, Side.DOMAIN, byIri, new HashSet<>()), conceptsByIri);
        final var range =
            classes(effective(property, Side.RANGE, byIri, new HashSet<>()), conceptsByIri);
        domain.forEach(
            from -> range.forEach(to -> links.add(new Link(from, to, property.getIri()))));
      }
    }
    return links;
  }

  private static Set<UUID> classes(final Set<URI> iris, final Map<String, UUID> conceptsByIri) {
    final Set<UUID> classes = new LinkedHashSet<>();
    iris.forEach(
        iri -> {
          final UUID id = conceptsByIri.get(iri.toString());
          if (id != null) {
            classes.add(id);
          }
        });
    return classes;
  }

  private static Set<URI> effective(
      final OntologyProperty property,
      final Side side,
      final Map<String, OntologyProperty> byIri,
      final Set<String> visited) {
    final Set<URI> own = new LinkedHashSet<>(listOrEmpty(side.own.apply(property)));
    if (own.isEmpty() && visited.add(property.getIri().toString() + side)) {
      own.addAll(inherited(property, side, byIri, visited));
    }
    return own;
  }

  private static Set<URI> inherited(
      final OntologyProperty property,
      final Side side,
      final Map<String, OntologyProperty> byIri,
      final Set<String> visited) {
    final Set<URI> inherited = new LinkedHashSet<>();
    for (final var superIri : listOrEmpty(property.getSuperProperties())) {
      final var parent = byIri.get(superIri.toString());
      if (parent != null) {
        inherited.addAll(effective(parent, side, byIri, visited));
      }
    }
    final var inverse =
        property.getInverse() == null ? null : byIri.get(property.getInverse().toString());
    if (inherited.isEmpty() && inverse != null) {
      inherited.addAll(effective(inverse, side.opposite(), byIri, visited));
    }
    return inherited;
  }
}
