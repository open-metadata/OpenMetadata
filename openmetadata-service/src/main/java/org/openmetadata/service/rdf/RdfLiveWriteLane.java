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

import java.util.List;
import java.util.Set;
import org.openmetadata.schema.type.EntityRelationship;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/**
 * The queue lane a live graph write is delivered in. Each lane is first in, first out; the writer
 * applies a ready membership write before any ordered one, so a team's {@code om:has} edges do not
 * wait behind a bulk write (ADR:2026-12-22-team-membership-graph-writes-have-their-own-lane).
 */
public enum RdfLiveWriteLane {
  ORDERED(0),
  MEMBERSHIP(1);

  /** The order the writer looks for a ready head in. */
  static final List<RdfLiveWriteLane> BY_PRIORITY = List.of(MEMBERSHIP, ORDERED);

  private static final Set<String> MEMBERSHIP_ENDS = Set.of(Entity.TEAM, Entity.USER);

  private final int code;

  RdfLiveWriteLane(final int code) {
    this.code = code;
  }

  /** The value stored in {@code rdf_live_write_queue.lane}. */
  public int code() {
    return code;
  }

  /**
   * A team-to-user {@code has} edge, added or removed, and the delete of a team or a user, which
   * removes every edge that touches it. Every other write reads the database when it is applied, so
   * applying it after a later membership write projects the same state.
   */
  public static RdfLiveWriteLane of(final RdfLiveWrite write) {
    final boolean membership =
        switch (write) {
          case RdfLiveWrite.RelationshipChange change -> isMembershipEdge(change);
          case RdfLiveWrite.EntityDelete delete -> MEMBERSHIP_ENDS.contains(delete.entityType());
          default -> false;
        };
    return membership ? MEMBERSHIP : ORDERED;
  }

  /** The lane of a queued payload; one that is not a live write, or is unreadable, is ordered. */
  public static RdfLiveWriteLane ofPayload(final String payload) {
    RdfLiveWriteLane lane;
    try {
      final RdfLiveWrite write = JsonUtils.readValue(payload, RdfLiveWrite.class);
      lane = write == null ? ORDERED : of(write);
    } catch (RuntimeException unreadable) {
      lane = ORDERED;
    }
    return lane;
  }

  private static boolean isMembershipEdge(final RdfLiveWrite.RelationshipChange change) {
    final EntityRelationship relationship =
        change.relationshipJson() == null
            ? null
            : JsonUtils.readValue(change.relationshipJson(), EntityRelationship.class);
    return relationship != null
        && relationship.getRelationshipType() == Relationship.HAS
        && Entity.TEAM.equals(relationship.getFromEntity())
        && Entity.USER.equals(relationship.getToEntity());
  }
}
