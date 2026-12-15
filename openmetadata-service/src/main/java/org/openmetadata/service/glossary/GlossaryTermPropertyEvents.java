package org.openmetadata.service.glossary;

import java.util.Objects;
import java.util.function.UnaryOperator;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.ChangeEventHandler;

/**
 * A stored change event of a glossary term, shown as a read shows the term. The event records what
 * the write stored, so each of its readers is filtered here, through the redaction that shows a
 * stored version of the term.
 */
@Slf4j
final class GlossaryTermPropertyEvents {
  private GlossaryTermPropertyEvents() {}

  /** The event itself when it is about another entity type, or when its reader is shown all of it. */
  static ChangeEvent shown(final ChangeEvent event, final UnaryOperator<GlossaryTerm> redaction) {
    ChangeEvent shown = event;
    if (Entity.GLOSSARY_TERM.equals(event.getEntityType())) {
      shown = event.getEntityId() == null ? withheld(event) : filtered(event, redaction);
    }
    return shown;
  }

  // The redaction looks up what a term holds by its id, so an event that names none shows nothing.
  private static ChangeEvent withheld(final ChangeEvent event) {
    return ChangeEventHandler.copyChangeEvent(event)
        .withChangeDescription(null)
        .withIncrementalChangeDescription(null);
  }

  private static ChangeEvent filtered(
      final ChangeEvent event, final UnaryOperator<GlossaryTerm> redaction) {
    final GlossaryTerm stored = termOf(event);
    final GlossaryTerm term = stored == null ? null : redaction.apply(termOf(event));
    final GlossaryTerm changes = redaction.apply(changesOf(event, stored));
    final boolean unreadable = event.getEntity() != null && stored == null;
    ChangeEvent shown = event;
    if (unreadable || !Objects.equals(stored, term) || !sameChanges(event, changes)) {
      shown =
          ChangeEventHandler.copyChangeEvent(event)
              .withEntity(event.getEntity() instanceof String ? jsonOf(term) : term)
              .withChangeDescription(changes.getChangeDescription())
              .withIncrementalChangeDescription(changes.getIncrementalChangeDescription());
    }
    return shown;
  }

  /**
   * The changes the event itself lists, on a term the redaction can read. They are the term's own
   * for a write of the term, and another change for one recorded about it, such as its assets.
   */
  private static GlossaryTerm changesOf(final ChangeEvent event, final GlossaryTerm stored) {
    return new GlossaryTerm()
        .withId(event.getEntityId())
        .withPropertyDefinitions(stored == null ? null : stored.getPropertyDefinitions())
        .withChangeDescription(copyOf(event.getChangeDescription()))
        .withIncrementalChangeDescription(copyOf(event.getIncrementalChangeDescription()));
  }

  private static ChangeDescription copyOf(final ChangeDescription change) {
    return change == null ? null : JsonUtils.deepCopy(change, ChangeDescription.class);
  }

  private static boolean sameChanges(final ChangeEvent event, final GlossaryTerm changes) {
    return Objects.equals(event.getChangeDescription(), changes.getChangeDescription())
        && Objects.equals(
            event.getIncrementalChangeDescription(), changes.getIncrementalChangeDescription());
  }

  // An entity that does not parse cannot be filtered, so the event is shown without it.
  private static GlossaryTerm termOf(final ChangeEvent event) {
    GlossaryTerm term = null;
    try {
      term = JsonUtils.readOrConvertValueLenient(event.getEntity(), GlossaryTerm.class);
    } catch (JsonParsingException | IllegalArgumentException e) {
      LOG.debug("Withholding the entity of a glossary term event that does not parse", e);
    }
    if (term != null) {
      term.setId(event.getEntityId());
    }
    return term;
  }

  private static String jsonOf(final GlossaryTerm term) {
    return term == null ? null : JsonUtils.pojoToJson(term);
  }
}
