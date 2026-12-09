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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.BoundTable;

/** Turns a stored table binding into the bound table that the search-around hop rules read. */
final class OntologyBoundTables {
  private OntologyBoundTables() {}

  /**
   * The table as one concept binds it. A column binding whose property is not in {@code properties}
   * or whose column left the table is left out.
   */
  static BoundTable of(
      final Table table, final BindingRow row, final Map<UUID, OntologyProperty> properties) {
    final List<OntologyColumnBinding> resolved =
        row.columns().stream()
            .filter(binding -> properties.containsKey(binding.getPropertyId()))
            .filter(
                binding ->
                    OntologyBindingRules.resolveColumn(table, binding.getColumnPath()) != null)
            .toList();
    return new BoundTable(
        table.getFullyQualifiedName(),
        table.getServiceType() == null ? null : table.getServiceType().value(),
        resolved.stream().map(OntologyColumnBinding::getColumnPath).toList(),
        objectColumns(resolved, properties),
        identifierColumn(resolved, properties),
        listOrEmpty(table.getTableConstraints()),
        () -> OntologyTableBindingChecks.storedRowFilter(table, row.rowFilter()));
  }

  /** The column each object property is bound to, the first binding winning. */
  private static Map<UUID, List<String>> objectColumns(
      final List<OntologyColumnBinding> resolved, final Map<UUID, OntologyProperty> properties) {
    return resolved.stream()
        .filter(binding -> kindOf(properties, binding) == OntologyPropertyKind.OBJECT)
        .collect(
            Collectors.toMap(
                OntologyColumnBinding::getPropertyId,
                OntologyColumnBinding::getColumnPath,
                (first, ignored) -> first,
                LinkedHashMap::new));
  }

  private static List<String> identifierColumn(
      final List<OntologyColumnBinding> resolved, final Map<UUID, OntologyProperty> properties) {
    return resolved.stream()
        .filter(binding -> isIdentifier(properties.get(binding.getPropertyId())))
        .findFirst()
        .map(OntologyColumnBinding::getColumnPath)
        .orElse(List.of());
  }

  private static OntologyPropertyKind kindOf(
      final Map<UUID, OntologyProperty> properties, final OntologyColumnBinding binding) {
    return properties.get(binding.getPropertyId()).getKind();
  }

  private static boolean isIdentifier(final OntologyProperty property) {
    return property.getKind() == OntologyPropertyKind.DATA
        && Boolean.TRUE.equals(property.getIsIdentifier());
  }
}
