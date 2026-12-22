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

import jakarta.ws.rs.BadRequestException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.openmetadata.schema.type.OntologyAssetBinding;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyBindingChange;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyColumnBindingChange;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.schema.type.OntologyJoinChange;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.sdk.exception.WebServiceException;

/**
 * A table binding as a change set operation carries it: what the operation must look like before
 * anything is read, and the binding it writes once its property IRIs have ids.
 */
public final class OntologyBindingChanges {
  private OntologyBindingChanges() {}

  /** One table bound to one class. A draft writes each at most once. */
  record Target(String classIri, UUID tableId) {
    static Target of(final OntologyBindingChange change) {
      return new Target(change.getClassIri().toString(), change.getTableId());
    }
  }

  public static boolean isBinding(final OntologyChangeOperation operation) {
    return operation.getOperationType() == OntologyChangeOperationType.UPSERT_BINDING;
  }

  /** The checks that read nothing: the payload, its IRIs and the binding rules on its fields. */
  static void validate(final OntologyChangeOperation operation) {
    final OntologyBindingChange change = requirePayload(operation);
    requireAbsolute(operation, change.getClassIri(), "classIri");
    listOrEmpty(change.getColumns())
        .forEach(column -> requireAbsolute(operation, propertyIri(column), "propertyIri"));
    requireWholeRevision(operation);
    requireBindingRules(operation, change);
  }

  private static OntologyBindingChange requirePayload(final OntologyChangeOperation operation) {
    final OntologyBindingChange change = operation.getBinding();
    if (change == null || OntologyChangeSetValidator.payloadCount(operation) != 1) {
      throw invalid(operation, "operation UPSERT_BINDING requires exactly one binding");
    }
    if (operation.getTargetId() != null) {
      throw invalid(
          operation, "a binding operation names its table in its payload, not in targetId");
    }
    if (change.getTableId() == null) {
      throw invalid(operation, "a binding requires a tableId");
    }
    return change;
  }

  /**
   * The binding the operation writes, with each property IRI turned into the id {@code propertyIds}
   * gives it. A join is {@code confirmed} only when {@code joinStatus} says the source table
   * declares that foreign key, and {@code inferred} otherwise.
   */
  static OntologyAssetBinding assetBinding(
      final OntologyBindingChange change,
      final Function<URI, UUID> propertyIds,
      final Function<OntologyJoinChange, OntologyJoinStatus> joinStatus) {
    return new OntologyAssetBinding()
        .withAssetType(OntologyBindingAssetType.TABLE)
        .withAssetId(change.getTableId())
        .withRole(change.getRole())
        .withSubjectKey(change.getSubjectKey())
        .withRowFilter(change.getRowFilter())
        .withColumns(
            listOrEmpty(change.getColumns()).stream()
                .map(column -> columnBinding(column, propertyIds, joinStatus))
                .toList());
  }

  /** The binding revision the operation was built against, or null when it carries none. */
  static Long builtAgainst(final OntologyChangeOperation operation) {
    final Double version = operation.getBaseVersion();
    return version == null ? null : version.longValue();
  }

  /** Every IRI the columns of a binding name, in the order they appear. */
  static List<URI> propertyIris(final OntologyBindingChange change) {
    return listOrEmpty(change.getColumns()).stream()
        .map(OntologyColumnBindingChange::getPropertyIri)
        .distinct()
        .toList();
  }

  private static OntologyColumnBinding columnBinding(
      final OntologyColumnBindingChange column,
      final Function<URI, UUID> propertyIds,
      final Function<OntologyJoinChange, OntologyJoinStatus> joinStatus) {
    return new OntologyColumnBinding()
        .withPropertyId(propertyIds.apply(column.getPropertyIri()))
        .withColumnPath(column.getColumnPath())
        .withJoin(column.getJoin() == null ? null : columnJoin(column.getJoin(), joinStatus));
  }

  private static OntologyColumnJoin columnJoin(
      final OntologyJoinChange join,
      final Function<OntologyJoinChange, OntologyJoinStatus> joinStatus) {
    return new OntologyColumnJoin()
        .withTargetAssetId(join.getTargetAssetId())
        .withStatus(joinStatus.apply(join))
        .withOn(join.getOn());
  }

  private static URI propertyIri(final OntologyColumnBindingChange column) {
    return column == null ? null : column.getPropertyIri();
  }

  private static void requireAbsolute(
      final OntologyChangeOperation operation, final URI iri, final String field) {
    final String message = OntologyPropertyRules.relativeIriMessage(iri, field);
    if (message != null) {
      throw invalid(operation, message);
    }
  }

  private static void requireWholeRevision(final OntologyChangeOperation operation) {
    final Double version = operation.getBaseVersion();
    final boolean whole =
        version == null
            || (version >= 0
                && version == Math.rint(version)
                && version <= OntologyBindingRules.MAX_REVISION);
    if (!whole) {
      throw invalid(
          operation, "baseVersion is the whole binding revision the operation was built against");
    }
  }

  /**
   * The rules the bindings API applies to the fields of a binding. They compare properties by id,
   * so each IRI stands in as an id derived from its text.
   */
  private static void requireBindingRules(
      final OntologyChangeOperation operation, final OntologyBindingChange change) {
    try {
      OntologyBindingRules.validate(
          assetBinding(
              change, OntologyBindingChanges::standInId, join -> OntologyJoinStatus.INFERRED));
    } catch (final WebServiceException refused) {
      throw invalid(operation, refused.getMessage());
    }
  }

  private static UUID standInId(final URI propertyIri) {
    return UUID.nameUUIDFromBytes(propertyIri.toString().getBytes(StandardCharsets.UTF_8));
  }

  private static BadRequestException invalid(
      final OntologyChangeOperation operation, final String message) {
    return OntologyChangeSetValidator.invalid(operation, message);
  }
}
