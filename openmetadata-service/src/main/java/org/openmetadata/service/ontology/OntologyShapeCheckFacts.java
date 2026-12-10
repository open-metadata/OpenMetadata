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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedTable;

/**
 * Everything the shape check compile reads, as plain values
 * (ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered). Every table is here whether or not
 * the caller may view it, because the compile is the same for every caller and what a caller may
 * not view is masked after it.
 *
 * @param properties the properties of the ontology version that the shapes name, by IRI, with the
 *     property each relation declares as its inverse
 * @param targets the classes of that version that a {@code class} part names, by IRI
 * @param boundOnInverse the ids of the relations whose declared inverse a class of the domain of
 *     that inverse binds
 * @param revisions the binding revision of every class whose bindings were read, by class id
 */
record OntologyShapeCheckFacts(
    Subject subject,
    Map<URI, OntologyProperty> properties,
    Map<URI, Target> targets,
    Set<UUID> boundOnInverse,
    Map<UUID, Long> revisions) {

  /**
   * The class whose shapes are compiled.
   *
   * @param tables every table the class binds that exists, the identity table first
   */
  record Subject(UUID id, URI iri, List<MappedTable> tables) {
    Optional<MappedTable> identity() {
      return tables.stream()
          .filter(table -> table.row().role() == OntologyBindingRole.IDENTITY)
          .findFirst();
    }

    /**
     * Where the records of the class hold the values of a property: each column of the identity
     * table and of the contributing tables that the property is bound to, the identity table
     * first. A table with no role defines no record and adds nothing to one.
     */
    List<Place> places(final UUID propertyId) {
      return tables.stream()
          .filter(table -> table.row().role() != null)
          .flatMap(table -> bound(table, propertyId))
          .toList();
    }

    /** Every column the class binds the property to, in a table of any role or of none. */
    List<Place> bindings(final UUID propertyId) {
      return tables.stream().flatMap(table -> bound(table, propertyId)).toList();
    }

    /** True when the class binds the property in a column of any table, whatever its role. */
    boolean binds(final UUID propertyId) {
      return !bindings(propertyId).isEmpty();
    }

    private static Stream<Place> bound(final MappedTable table, final UUID propertyId) {
      return listOrEmpty(table.row().columns()).stream()
          .filter(binding -> propertyId.equals(binding.getPropertyId()))
          .map(binding -> new Place(table, binding));
    }
  }

  /** One column of one table that a property is bound to. */
  record Place(MappedTable holder, OntologyColumnBinding binding) {
    boolean onIdentity() {
      return holder.row().role() == OntologyBindingRole.IDENTITY;
    }
  }

  /**
   * A class that a {@code class} part names.
   *
   * @param identity its identity table, or null when it has none or the table no longer exists
   * @param subclassSharesTable true when a subclass of the class has its identity table on the
   *     same table
   */
  record Target(UUID id, MappedTable identity, boolean subclassSharesTable) {}
}
