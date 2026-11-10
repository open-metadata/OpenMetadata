package org.openmetadata.service.search.indexes;

import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.schema.type.BusinessProcessDocumentSummary;
import org.openmetadata.schema.type.BusinessProcessDraftSummary;
import org.openmetadata.service.Entity;

public record BusinessProcessIndex(BusinessProcess businessProcess) implements TaggableIndex {
  private static final String FIELD_DOCUMENT = "document";
  private static final String FIELD_DRAFT = "draft";
  private static final String FIELD_PUBLICATION_STATUS = "publicationStatus";
  private static final Set<String> EXCLUDED_FIELDS = Set.of(FIELD_DOCUMENT, FIELD_DRAFT);

  @Override
  public Object getEntity() {
    return businessProcess;
  }

  @Override
  public String getEntityTypeName() {
    return Entity.BUSINESS_PROCESS;
  }

  /**
   * The list page reads its rows from this index, and what a row shows of the document and the
   * draft is kept in rows of their own, which only these fields load.
   */
  @Override
  public Set<String> getRequiredReindexFields() {
    Set<String> fields = new HashSet<>(TaggableIndex.super.getRequiredReindexFields());
    fields.addAll(Set.of(FIELD_DOCUMENT, FIELD_DRAFT, FIELD_PUBLICATION_STATUS));
    return Collections.unmodifiableSet(fields);
  }

  /** Loading the publication status loads the two summaries it is derived from. */
  @Override
  public Set<String> getFieldsLoadedOnWrite() {
    return Set.of(FIELD_PUBLICATION_STATUS);
  }

  @Override
  public Set<String> getExcludedFields() {
    return EXCLUDED_FIELDS;
  }

  /**
   * A row counts the steps of the published document, or of the draft before the first publish, and
   * says who last saved the draft or edited the entity, whichever came later.
   */
  @Override
  public Map<String, Object> buildSearchIndexDocInternal(Map<String, Object> doc) {
    BusinessProcessDocumentSummary document = businessProcess.getDocument();
    BusinessProcessDraftSummary draft = businessProcess.getDraft();
    boolean isDraftLatest = draft != null && draft.getSavedAt() > businessProcess.getUpdatedAt();
    doc.put("published", document != null);
    doc.put("revision", document == null ? 0 : document.getRevision());
    doc.put("stepCount", stepCount(document, draft));
    doc.put("lastEditedAt", isDraftLatest ? draft.getSavedAt() : businessProcess.getUpdatedAt());
    doc.put("lastEditedBy", isDraftLatest ? draft.getSavedBy() : businessProcess.getUpdatedBy());
    return doc;
  }

  /** The step count of what viewers can open, so a list row never counts steps they cannot see. */
  private static Integer stepCount(
      BusinessProcessDocumentSummary document, BusinessProcessDraftSummary draft) {
    if (document != null) {
      return document.getStepCount();
    }
    return draft == null ? Integer.valueOf(0) : draft.getStepCount();
  }
}
