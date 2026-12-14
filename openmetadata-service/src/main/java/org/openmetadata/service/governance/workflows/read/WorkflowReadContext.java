package org.openmetadata.service.governance.workflows.read;

import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.TriggeringChange;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.util.FreshReadScope;

/**
 * A workflow run's related entity, read at most once per set of declared fields until the run
 * waits: each read goes to the database, past every cache, because a gate must not decide on a
 * copy another server's change has not reached. The context travels as a Flowable transient
 * variable, so it is never stored, and a run that resumes after a wait reads again. A step that
 * writes the entity drops the copy, so the next step reads what was written.
 */
public final class WorkflowReadContext {
  /** The transient variable that carries the context through a run. */
  public static final String VARIABLE = "workflowReadContext";

  private final MessageParser.EntityLink link;
  private final UUID entityId;
  private EntityInterface entity;
  private DeclaredFields read = DeclaredFields.none();
  private boolean seeded;

  public WorkflowReadContext(MessageParser.EntityLink link, UUID entityId) {
    this.link = link;
    this.entityId = entityId;
  }

  /** The one place governance code enters a fresh-read scope. */
  public static FreshReadScope.Handle freshReads() {
    return FreshReadScope.enter();
  }

  /** The entity with at least {@code wanted}, read now unless an earlier read covered them. */
  public synchronized EntityInterface entity(DeclaredFields wanted) {
    if (entity == null || !read.covers(wanted)) {
      DeclaredFields fields = read.and(wanted);
      try (FreshReadScope.Handle ignored = freshReads()) {
        entity = fetch(fields.forRead(storedApart(fields)));
      }
      read = fields;
    }
    return entity;
  }

  // The fields the repository stores apart from the entity's JSON; a read of every field asks for
  // all of them and needs no repository.
  private Set<String> storedApart(DeclaredFields fields) {
    return fields.all()
        ? Set.of()
        : Entity.getEntityRepository(link.getEntityType()).getAllowedFields();
  }

  /** Seeds the context with an entity read elsewhere with {@code fields}, such as the dispatcher's. */
  public synchronized void seed(EntityInterface copy, DeclaredFields fields) {
    entity = copy;
    read = fields;
    seeded = true;
  }

  /** Whether the dispatcher started the run after judging the trigger's filter on its own read. */
  public synchronized boolean seededByDispatcher() {
    return seeded;
  }

  /** After a step wrote the entity: the next read goes to the database. */
  public synchronized void wrote() {
    entity = null;
    read = DeclaredFields.none();
  }

  /** The change of the version the triggering event produced (see {@link TriggeringChange}). */
  public ChangeDescription triggeringChange(DeclaredFields wanted, Object triggeringVersion) {
    return TriggeringChange.of(entity(wanted), triggeringVersion);
  }

  public boolean isFor(MessageParser.EntityLink other) {
    return link.getLinkString().equals(other.getLinkString());
  }

  public MessageParser.EntityLink link() {
    return link;
  }

  private EntityInterface fetch(String fields) {
    return entityId == null
        ? Entity.getEntity(link, fields, Include.ALL)
        : Entity.getEntity(link.getEntityType(), entityId, fields, Include.ALL);
  }
}
