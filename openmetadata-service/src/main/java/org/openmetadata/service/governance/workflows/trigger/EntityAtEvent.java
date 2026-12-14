package org.openmetadata.service.governance.workflows.trigger;

import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.ChangeDescription;

/**
 * What a trigger filter judges: the entity as read once for the event, with every field, the
 * change of the version the event produced ({@code null} when that version carries none), the
 * event's type, and the bot that made the change when a workflow lists it ({@code null} for a
 * person's change).
 */
public record EntityAtEvent(
    EntityInterface entity, ChangeDescription change, String eventType, String changedByBot) {}
