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

import com.google.common.collect.Lists;
import jakarta.ws.rs.BadRequestException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.entity.data.OntologyAxiom;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.OntologyBindingChange;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.type.OntologyDeclinedDefinition;
import org.openmetadata.schema.type.OntologyDeclinedDefinitionMatch;
import org.openmetadata.schema.type.OntologyDeclinedDefinitionMatches;
import org.openmetadata.schema.type.OntologyDeclinedDefinitionPage;
import org.openmetadata.service.jdbi3.OntologyDeclinedDefinitionDAO;
import org.openmetadata.service.jdbi3.OntologyDeclinedDefinitionDAO.StoredDeclinedDefinition;

/**
 * The record of definitions a person declined. A generator reads it to leave out what was declined
 * before, and it matches on the operation type, the IRI and the content digest, so a definition
 * that changed is proposed again.
 */
public final class OntologyDeclinedDefinitions {
  private static final int LOOKUP_BATCH = 500;
  private static final char CURSOR_SEPARATOR = '|';

  private final OntologyDeclinedDefinitionDAO dao;
  private final Clock clock;

  public OntologyDeclinedDefinitions(final OntologyDeclinedDefinitionDAO dao, final Clock clock) {
    this.dao = dao;
    this.clock = clock;
  }

  /** The identity of one declinable definition. */
  record Key(OntologyChangeOperationType type, URI iri, String payloadDigest) {
    String iriHash() {
      return DigestUtils.sha256Hex(iri.toString());
    }
  }

  /** The key of the definition the operation carries, or null when it carries none. */
  static Key keyOf(final OntologyChangeOperation operation) {
    return switch (operation.getOperationType()) {
      case UPSERT_BINDING -> bindingKey(operation);
      case UPSERT_SHAPE -> shapeKey(operation);
      default -> definitionKey(operation);
    };
  }

  private static Key definitionKey(final OntologyChangeOperation operation) {
    final OntologyDefinition definition = NativeOntologyChanges.definition(operation);
    final URI iri = iriOf(definition);
    return iri == null
        ? null
        : new Key(operation.getOperationType(), iri, OntologyDefinitionDigest.of(definition));
  }

  /** A binding stands under its class, and its digest covers the table, role, keys and columns. */
  private static Key bindingKey(final OntologyChangeOperation operation) {
    final OntologyBindingChange binding = operation.getBinding();
    return binding == null || binding.getClassIri() == null
        ? null
        : new Key(
            operation.getOperationType(),
            binding.getClassIri(),
            OntologyDefinitionDigest.ofBinding(binding));
  }

  /** A shape stands under its target class, and its digest covers its constraints. */
  private static Key shapeKey(final OntologyChangeOperation operation) {
    final OntologyShape shape = operation.getShape();
    return shape == null || shape.getTargetConcept() == null
        ? null
        : new Key(
            operation.getOperationType(),
            shape.getTargetConcept(),
            OntologyDefinitionDigest.ofShapeConstraints(shape));
  }

  /**
   * An axiom has no IRI of its own, so its subject stands in. Several axioms of one subject differ
   * by digest.
   */
  private static URI iriOf(final OntologyDefinition definition) {
    return definition == null
        ? null
        : switch (definition) {
          case OntologyConcept concept -> concept.getIri();
          case OntologyProperty property -> property.getIri();
          case OntologyAxiom axiom -> axiom.getSubjectIri();
          default -> null;
        };
  }

  /**
   * Records the definitions of these operations as declined. An operation already declined keeps
   * its first record, so declining twice changes nothing. The result holds the record of every
   * named operation, in the order named.
   */
  public OntologyDeclinedDefinitionPage decline(
      final OntologyChangeSet changeSet,
      final Collection<UUID> operationIds,
      final String reason,
      final String user) {
    final UUID ontologyId = changeSet.getOntology().getId();
    final Map<UUID, OntologyChangeOperation> stored =
        listOrEmpty(changeSet.getOperations()).stream()
            .collect(Collectors.toMap(OntologyChangeOperation::getId, operation -> operation));
    final Map<UUID, Key> keys = new LinkedHashMap<>();
    for (final UUID operationId : operationIds) {
      keys.put(operationId, declinableKey(changeSet, stored.get(operationId), operationId));
    }
    final long declinedAt = clock.millis();
    keys.forEach(
        (operationId, key) ->
            dao.insertIfAbsent(
                new StoredDeclinedDefinition(
                    ontologyId.toString(),
                    key.type().value(),
                    key.iri().toString(),
                    key.iriHash(),
                    key.payloadDigest(),
                    user,
                    declinedAt,
                    reason,
                    changeSet.getId().toString(),
                    operationId.toString())));
    final Map<Key, OntologyDeclinedDefinition> records =
        recordsByKey(ontologyId, List.copyOf(keys.values()));
    return new OntologyDeclinedDefinitionPage()
        .withRecords(keys.values().stream().map(records::get).toList());
  }

  private static Key declinableKey(
      final OntologyChangeSet changeSet,
      final OntologyChangeOperation operation,
      final UUID operationId) {
    if (operation == null) {
      throw new BadRequestException(
          "Operation '" + operationId + "' is not part of change set '" + changeSet.getId() + "'");
    }
    final Key key = keyOf(operation);
    if (key == null) {
      throw new BadRequestException(
          "Operation '" + operationId + "' carries no definition that can be declined");
    }
    return key;
  }

  /** For each candidate, in order, the record that matches its type, IRI and digest, if any. */
  public OntologyDeclinedDefinitionMatches match(
      final UUID ontologyId, final List<OntologyChangeOperation> candidates) {
    final List<Key> keys = candidates.stream().map(OntologyDeclinedDefinitions::keyOf).toList();
    final Map<Key, OntologyDeclinedDefinition> records =
        recordsByKey(ontologyId, keys.stream().filter(java.util.Objects::nonNull).toList());
    final List<OntologyDeclinedDefinitionMatch> matches = new ArrayList<>();
    for (int index = 0; index < candidates.size(); index++) {
      matches.add(matchOf(candidates.get(index), keys.get(index), records));
    }
    return new OntologyDeclinedDefinitionMatches().withMatches(matches);
  }

  private static OntologyDeclinedDefinitionMatch matchOf(
      final OntologyChangeOperation candidate,
      final Key key,
      final Map<Key, OntologyDeclinedDefinition> records) {
    final OntologyDeclinedDefinition record = key == null ? null : records.get(key);
    return new OntologyDeclinedDefinitionMatch()
        .withOperationId(candidate.getId())
        .withOperationType(candidate.getOperationType())
        .withIri(key == null ? null : key.iri())
        .withPayloadDigest(key == null ? null : key.payloadDigest())
        .withDeclined(record != null)
        .withRecord(record);
  }

  private Map<Key, OntologyDeclinedDefinition> recordsByKey(
      final UUID ontologyId, final List<Key> keys) {
    final Set<String> hashes = keys.stream().map(Key::iriHash).collect(Collectors.toSet());
    final Map<Key, OntologyDeclinedDefinition> found = new HashMap<>();
    Lists.partition(List.copyOf(hashes), LOOKUP_BATCH)
        .forEach(
            batch ->
                dao.findByIriHashes(ontologyId.toString(), batch)
                    .forEach(
                        record ->
                            found.put(
                                new Key(
                                    record.getOperationType(),
                                    record.getIri(),
                                    record.getPayloadDigest()),
                                record)));
    return found;
  }

  /** One page of records in the order they were declined; {@code after} comes from a page. */
  public OntologyDeclinedDefinitionPage list(
      final UUID ontologyId, final int limit, final String after) {
    final String[] position = after == null ? null : decodeCursor(after);
    final List<OntologyDeclinedDefinition> rows =
        dao.listAfter(
            ontologyId.toString(),
            position != null,
            position == null ? 0L : Long.parseLong(position[0]),
            position == null ? "" : position[1],
            position == null ? "" : position[2],
            position == null ? "" : position[3],
            limit + 1);
    final List<OntologyDeclinedDefinition> page = rows.subList(0, Math.min(limit, rows.size()));
    return new OntologyDeclinedDefinitionPage()
        .withRecords(List.copyOf(page))
        .withAfter(rows.size() > limit ? encodeCursor(page.get(page.size() - 1)) : null);
  }

  private static String encodeCursor(final OntologyDeclinedDefinition last) {
    final String position =
        String.join(
            String.valueOf(CURSOR_SEPARATOR),
            String.valueOf(last.getDeclinedAt()),
            last.getOperationType().value(),
            DigestUtils.sha256Hex(last.getIri().toString()),
            last.getPayloadDigest());
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(position.getBytes(StandardCharsets.UTF_8));
  }

  private static String[] decodeCursor(final String cursor) {
    try {
      final String[] parts =
          new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8)
              .split("\\" + CURSOR_SEPARATOR, -1);
      Long.parseLong(parts[0]);
      if (parts.length == 4) {
        return parts;
      }
    } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException exception) {
      // Falls through to the refusal below.
    }
    throw new BadRequestException("The after cursor is not one this endpoint returned");
  }
}
