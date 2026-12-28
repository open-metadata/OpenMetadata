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

package org.openmetadata.service.jdbi3;

import static org.openmetadata.schema.type.EventType.ENTITY_UPDATED;

import com.google.common.collect.Lists;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.ChangeEventHandler;
import org.openmetadata.service.glossary.GlossaryTermPropertyRemoval;
import org.openmetadata.service.glossary.GlossaryTermPropertyRemoval.Writer;
import org.openmetadata.service.jdbi3.EntityDataDAOs.GlossaryTermDAO;
import org.openmetadata.service.rdf.RdfUpdater;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.PostCommitActionQueue;

/**
 * Removes the entries of properties that the terms below a glossary or a term no longer have. Each
 * term that held one gets a new version, whose change lists the values it lost, and a change
 * event that names who left the property out
 * (ADR:2026-11-12-glossary-terms-declare-their-own-properties-and-values).
 *
 * <p>The versions and the rows are written in the transaction of the write that changes the
 * definitions, a page at a time, on rows it locks as it reads them. The events and the graph follow
 * once that transaction has committed, from the rows as they are then. So the transaction holds no
 * event it has not yet published, and a write that rolls back announces nothing. The search
 * document of a term carries none of its property fields, so it is not rewritten.
 */
final class GlossaryTermPropertyPurge {
  static final int PAGE_SIZE = 100;

  /** A term the purge wrote, and the version it wrote. */
  private record Purged(UUID id, Double version) {}

  private final GlossaryTermRepository repository;
  private final CollectionDAO daoCollection;

  GlossaryTermPropertyPurge(
      final GlossaryTermRepository repository, final CollectionDAO daoCollection) {
    this.repository = repository;
    this.daoCollection = daoCollection;
  }

  /** Removes the entries of {@code names} from every term below {@code fqn}, deleted ones too. */
  void removeBelow(final String fqn, final List<String> names, final Writer writer) {
    final List<Purged> purged = new ArrayList<>();
    for (final String name : names) {
      purged.addAll(removeEntries(fqn, name, names, writer));
      terms()
          .deletePropertyReferences(fqn, name, CustomPropertyReferences.GLOSSARY_TERM_PROPERTY_KEY);
    }
    // Each page is its own action, so one that fails to announce is logged and the rest still run.
    for (final List<Purged> page : Lists.partition(purged, PAGE_SIZE)) {
      PostCommitActionQueue.runOrDefer(() -> announce(page, writer));
    }
  }

  // A term loses all of the names in one version, so a later name finds it without an entry.
  private List<Purged> removeEntries(
      final String fqn, final String name, final List<String> names, final Writer writer) {
    final List<Purged> purged = new ArrayList<>();
    String afterHash = "";
    boolean more = true;
    while (more) {
      final List<GlossaryTerm> holders = lockHolders(fqn, name, afterHash);
      if (!holders.isEmpty()) {
        afterHash = FullyQualifiedName.buildHash(holders.getLast().getFullyQualifiedName());
        purged.addAll(writeWithout(holders, names, writer));
      }
      more = holders.size() == PAGE_SIZE;
    }
    return purged;
  }

  private List<GlossaryTerm> lockHolders(
      final String fqn, final String name, final String afterHash) {
    return terms()
        .lockPropertyEntriesAfter(
            fqn, GlossaryTermDAO.propertyEntryPath(name), name, afterHash, PAGE_SIZE)
        .stream()
        .map(json -> JsonUtils.readValue(json, GlossaryTerm.class))
        .toList();
  }

  // The row is rewritten from what it stores, so it keeps every other field as it was. The term as
  // it stood becomes a version the way an edit stores one, read with the fields a PUT carries.
  private List<Purged> writeWithout(
      final List<GlossaryTerm> holders, final List<String> names, final Writer writer) {
    final List<GlossaryTerm> written =
        holders.stream()
            .map(holder -> GlossaryTermPropertyRemoval.without(holder, names, writer))
            .flatMap(Optional::stream)
            .toList();
    repository.setFieldsInBulk(repository.getPutFields(), holders);
    repository.storeVersions(holders);
    repository.updateMany(written);
    repository.invalidateMany(written);
    return written.stream().map(term -> new Purged(term.getId(), term.getVersion())).toList();
  }

  private void announce(final List<Purged> page, final Writer writer) {
    final List<GlossaryTerm> current =
        repository.getDao().findEntitiesByIds(page.stream().map(Purged::id).toList(), Include.ALL);
    repository.setFieldsInBulk(repository.getPutFields(), current);
    insertEvents(page, current, writer);
    RdfUpdater.updateEntities(current);
  }

  private void insertEvents(
      final List<Purged> page, final List<GlossaryTerm> current, final Writer writer) {
    final Map<UUID, GlossaryTerm> currentById =
        current.stream().collect(Collectors.toMap(GlossaryTerm::getId, Function.identity()));
    final List<String> events =
        page.stream()
            .map(purged -> asPurged(purged, currentById.get(purged.id()), writer))
            .flatMap(Optional::stream)
            .map(term -> ChangeEventHandler.entityChangeEvent(writer.name(), ENTITY_UPDATED, term))
            .map(JsonUtils::pojoToJson)
            .toList();
    if (!events.isEmpty()) {
      daoCollection.changeEventDAO().insertBatch(events);
    }
  }

  // A later write moves the term on, and what the purge wrote is then one of its versions. A write
  // built before the purge that stored after it replaced that version under the same number. Its
  // own change lists the value as deleted, so its event reports the loss and the purge adds none.
  // A term hard deleted since has no row and no version to announce.
  private Optional<GlossaryTerm> asPurged(
      final Purged purged, final GlossaryTerm current, final Writer writer) {
    Optional<GlossaryTerm> term = Optional.ofNullable(current);
    if (current == null || !purged.version().equals(current.getVersion())) {
      final String version =
          daoCollection
              .entityExtensionDAO()
              .getExtension(
                  purged.id(),
                  EntityUtil.getVersionExtension(Entity.GLOSSARY_TERM, purged.version()));
      term =
          Optional.ofNullable(version).map(json -> JsonUtils.readValue(json, GlossaryTerm.class));
    }
    return term.filter(writer::wrote);
  }

  private GlossaryTermDAO terms() {
    return daoCollection.glossaryTermDAO();
  }
}
