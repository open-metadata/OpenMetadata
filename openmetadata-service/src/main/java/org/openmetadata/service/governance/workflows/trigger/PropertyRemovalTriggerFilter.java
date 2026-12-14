package org.openmetadata.service.governance.workflows.trigger;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.Set;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.service.glossary.GlossaryTermPropertyRemoval;

/**
 * A glossary term change that only takes away values of properties the term no longer declares
 * starts no run: the removal after a definition change writes it, and the definition change is what
 * a workflow reviews. Judged on the term's effective properties, which a read of every field
 * carries, so the filter reads nothing itself.
 */
public record PropertyRemovalTriggerFilter() implements TriggerFilter {
  /** The field this filter judges besides the change. */
  public static final String EFFECTIVE_PROPERTIES = "effectiveProperties";

  @Override
  public boolean passes(EntityAtEvent at) {
    return !(at.entity() instanceof GlossaryTerm term
        && GlossaryTermPropertyRemoval.removesOnlyUndeclared(at.change(), declaredNames(term)));
  }

  private static Set<String> declaredNames(GlossaryTerm term) {
    return listOrEmpty(term.getEffectiveProperties()).stream()
        .map(effective -> effective.getProperty().getName())
        .collect(Collectors.toSet());
  }
}
