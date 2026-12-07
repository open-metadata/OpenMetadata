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

import jakarta.ws.rs.core.SecurityContext;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;

/**
 * The right that reads the operations of a change set, whatever the path that returns them. A
 * change set holds operations that no release has published, so it is read with the right that
 * edits its scope: edit on the ontology it targets, or edit on each glossary it targets. Every
 * response that carries the operations asks for this, so a user who may only view change sets
 * learns nothing a draft read would not show.
 */
public final class OntologyChangeSetReadAccess {
  /** The fields a check needs to find the scope of a stored change set. */
  public static final String SCOPE_FIELDS = "operations";

  private OntologyChangeSetReadAccess() {}

  /** Throws the authorizer's refusal unless the caller may read the operations of this change set. */
  public static void requireRead(
      final Authorizer authorizer,
      final SecurityContext securityContext,
      final OntologyChangeSet changeSet) {
    if (changeSet.getOntology() != null) {
      authorizer.authorize(
          securityContext,
          new OperationContext(Entity.ONTOLOGY, MetadataOperation.EDIT_ALL),
          new ResourceContext<>(Entity.ONTOLOGY, changeSet.getOntology().getId(), null));
      return;
    }
    for (final EntityReference glossary : listOrEmpty(changeSet.getGlossaries())) {
      requireGlossaryRead(
          authorizer, securityContext, glossary, plannedGlossary(changeSet, glossary));
    }
  }

  /**
   * Whether the caller may read the change set the loader returns. A refusal answers false, and so
   * does a change set that cannot be loaded or whose scope no longer exists: nothing decides the
   * right for it, so nothing is shown.
   */
  public static boolean mayRead(
      final Authorizer authorizer,
      final SecurityContext securityContext,
      final Supplier<OntologyChangeSet> loader) {
    try {
      requireRead(authorizer, securityContext, loader.get());
      return true;
    } catch (AuthorizationException | EntityNotFoundException unreadable) {
      return false;
    }
  }

  /**
   * The snapshots of the change sets the caller may read. The right is asked once for each change
   * set, whatever the number of its snapshots, and a snapshot of a change set the caller may not
   * read, or that cannot be decided, is dropped.
   */
  public static List<OntologyChangeSet> readable(
      final Authorizer authorizer,
      final SecurityContext securityContext,
      final List<OntologyChangeSet> snapshots,
      final Function<UUID, OntologyChangeSet> loader) {
    final Map<UUID, Boolean> decided = new HashMap<>();
    return snapshots.stream()
        .filter(
            snapshot ->
                decided.computeIfAbsent(
                    snapshot.getId(),
                    id -> mayRead(authorizer, securityContext, () -> loader.apply(id))))
        .toList();
  }

  private static void requireGlossaryRead(
      final Authorizer authorizer,
      final SecurityContext securityContext,
      final EntityReference glossary,
      final Glossary planned) {
    if (planned != null) {
      authorizer.authorize(
          securityContext,
          new OperationContext(Entity.GLOSSARY, MetadataOperation.CREATE),
          new CreateResourceContext<>(Entity.GLOSSARY, planned));
      return;
    }
    authorizer.authorize(
        securityContext,
        new OperationContext(Entity.GLOSSARY, MetadataOperation.EDIT_ALL),
        new ResourceContext<>(Entity.GLOSSARY, glossary.getId(), null));
  }

  private static Glossary plannedGlossary(
      final OntologyChangeSet changeSet, final EntityReference glossary) {
    return listOrEmpty(changeSet.getOperations()).stream()
        .filter(change -> change.getGlossary() != null)
        .map(change -> change.getGlossary())
        .filter(candidate -> candidate.getId().equals(glossary.getId()))
        .findFirst()
        .orElse(null);
  }
}
