package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.service.Entity.populateEntityFieldTags;
import static org.openmetadata.service.resources.tags.TagLabelUtil.addDerivedTagsWithPreFetched;

import java.util.List;
import java.util.Map;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.util.FullyQualifiedName;

/** Unfiltered source metadata for the failed-row read policy. */
final class FailedRowsSampleStore {
  private final CollectionDAO dao;

  FailedRowsSampleStore(CollectionDAO dao) {
    this.dao = dao;
  }

  Table readTable(String fqn) {
    Table table = dao.tableDAO().findEntityByName(fqn, NON_DELETED);
    // Certification presentation filters must not hide labels from the private masking policy.
    Map<String, List<TagLabel>> policyTags =
        dao.tagUsageDAO().getPolicyTags(table.getFullyQualifiedName());
    Map<String, List<TagLabel>> derivedTags = derivedTags(policyTags);
    populateEntityFieldTags(
        table.getColumns(), table.getFullyQualifiedName(), true, policyTags, derivedTags);
    table.setTags(
        addDerivedTagsWithPreFetched(
            listOrEmpty(
                policyTags.get(FullyQualifiedName.buildHash(table.getFullyQualifiedName()))),
            derivedTags));
    return table;
  }

  private Map<String, List<TagLabel>> derivedTags(Map<String, List<TagLabel>> policyTags) {
    List<String> terms =
        policyTags.values().stream()
            .flatMap(List::stream)
            .filter(tag -> tag.getSource() == TagLabel.TagSource.GLOSSARY)
            .map(TagLabel::getTagFQN)
            .distinct()
            .sorted()
            .toList();
    return SettingsCache.isGlossaryTagPropagationEnabled() && !terms.isEmpty()
        ? dao.tagUsageDAO().getPolicyDerivedTags(terms)
        : Map.of();
  }
}
