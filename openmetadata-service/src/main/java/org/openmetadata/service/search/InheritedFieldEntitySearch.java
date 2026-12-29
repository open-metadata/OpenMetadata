/*
 *  Copyright 2024 Collate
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

package org.openmetadata.service.search;

import static org.openmetadata.service.search.SearchConstants.DEFAULT_SORT_FIELD;
import static org.openmetadata.service.search.SearchConstants.DEFAULT_SORT_ORDER;
import static org.openmetadata.service.search.SearchConstants.GLOSSARY_ASSET_SORT_FIELD;
import static org.openmetadata.service.search.SearchConstants.GLOSSARY_ASSET_SORT_ORDER;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

public interface InheritedFieldEntitySearch {

  InheritedFieldResult getEntitiesForField(
      InheritedFieldQuery query, Supplier<InheritedFieldResult> fallback);

  /** Visits the entire result set in bounded pages, propagating search failures to the caller. */
  void forEachEntityPage(InheritedFieldQuery query, Consumer<List<EntityReference>> visit)
      throws IOException;

  Integer getCountForField(InheritedFieldQuery query, Supplier<Integer> fallback);

  Map<String, Integer> getAggregatedCountsByField(String fieldPath, String queryFilter);

  Map<String, Integer> getAggregatedCountsByField(String fieldPath, String queryFilter, int size);

  /** As above, counting only the documents {@code caller}'s search access policies allow. */
  default Map<String, Integer> getAggregatedCountsByField(
      String fieldPath, String queryFilter, int size, SubjectContext caller) {
    return getAggregatedCountsByField(fieldPath, queryFilter, size);
  }

  /**
   * The asset count of each classification tag or glossary term in {@code tagFqns}, in request
   * order, from one aggregation per chunk of names rather than one search per name. It counts what
   * {@link InheritedFieldQuery#forTag} and {@link InheritedFieldQuery#forGlossaryTerm} count,
   * deleted assets included, and leaves out assets {@code caller}'s search access policies deny.
   * When the aggregation is refused or fails, that chunk falls back to one count per name. A name
   * no asset carries counts 0.
   */
  Map<String, Integer> getTagAssetCounts(List<String> tagFqns, SubjectContext caller);

  List<GlossaryTermAssetBucket> getAssetBucketsForTerms(
      List<String> termFullyQualifiedNames, int assetPreviewSize, SubjectContext subjectContext);

  record GlossaryTermAssetBucket(
      String termFullyQualifiedName, int assetCount, List<EntityReference> assets) {
    public GlossaryTermAssetBucket {
      assets = List.copyOf(assets);
    }
  }

  enum QueryFilterType {
    DOMAIN_ASSETS,
    OWNER_ASSETS,
    TAG_ASSETS,
    USER_ASSETS,
    GENERIC
  }

  class InheritedFieldQuery {
    private final String fieldPath;
    private final String fieldValue;
    private final List<String> fieldValues;
    private final boolean supportsHierarchy;
    private final String entityTypeFilter;
    private final int from;
    private final int size;
    private final boolean includeDeleted;
    private final QueryFilterType filterType;
    private final String sortField;
    private final String sortOrder;
    private final SubjectContext subjectContext;

    private InheritedFieldQuery(Builder builder) {
      this.fieldPath = builder.fieldPath;
      this.fieldValue = builder.fieldValue;
      this.fieldValues = builder.fieldValues;
      this.supportsHierarchy = builder.supportsHierarchy;
      this.entityTypeFilter = builder.entityTypeFilter;
      this.from = builder.from;
      this.size = builder.size;
      this.includeDeleted = builder.includeDeleted;
      this.filterType = builder.filterType;
      this.sortField = builder.sortField;
      this.sortOrder = builder.sortOrder;
      this.subjectContext = null;
    }

    private InheritedFieldQuery(InheritedFieldQuery query, SubjectContext subjectContext) {
      this.fieldPath = query.fieldPath;
      this.fieldValue = query.fieldValue;
      this.fieldValues = query.fieldValues;
      this.supportsHierarchy = query.supportsHierarchy;
      this.entityTypeFilter = query.entityTypeFilter;
      this.from = query.from;
      this.size = query.size;
      this.includeDeleted = query.includeDeleted;
      this.filterType = query.filterType;
      this.sortField = query.sortField;
      this.sortOrder = query.sortOrder;
      this.subjectContext = subjectContext;
    }

    /**
     * The same query answered for {@code caller}: the search applies the caller's access policies,
     * so an asset the caller may not view is left out. A null caller searches unfiltered.
     */
    public InheritedFieldQuery forCaller(SubjectContext caller) {
      return new InheritedFieldQuery(this, caller);
    }

    public SubjectContext getSubjectContext() {
      return subjectContext;
    }

    public String getFieldPath() {
      return fieldPath;
    }

    public String getFieldValue() {
      return fieldValue;
    }

    public List<String> getFieldValues() {
      return fieldValues;
    }

    public boolean isSupportsHierarchy() {
      return supportsHierarchy;
    }

    public String getEntityTypeFilter() {
      return entityTypeFilter;
    }

    public int getFrom() {
      return from;
    }

    public int getSize() {
      return size;
    }

    public boolean isIncludeDeleted() {
      return includeDeleted;
    }

    public QueryFilterType getFilterType() {
      return filterType;
    }

    public String getSortField() {
      return sortField;
    }

    public String getSortOrder() {
      return sortOrder;
    }

    public static Builder builder() {
      return new Builder();
    }

    public static class Builder {
      private String fieldPath;
      private String fieldValue;
      private List<String> fieldValues;
      private boolean supportsHierarchy = false;
      private String entityTypeFilter;
      private int from = 0;
      private int size = 100;
      private boolean includeDeleted = false;
      private QueryFilterType filterType = QueryFilterType.GENERIC;
      private String sortField = DEFAULT_SORT_FIELD;
      private String sortOrder = DEFAULT_SORT_ORDER;

      public Builder fieldPath(String fieldPath) {
        this.fieldPath = fieldPath;
        return this;
      }

      public Builder fieldValue(String fieldValue) {
        this.fieldValue = fieldValue;
        return this;
      }

      public Builder fieldValues(List<String> fieldValues) {
        this.fieldValues = fieldValues;
        return this;
      }

      public Builder supportsHierarchy(boolean supportsHierarchy) {
        this.supportsHierarchy = supportsHierarchy;
        return this;
      }

      public Builder entityTypeFilter(String entityTypeFilter) {
        this.entityTypeFilter = entityTypeFilter;
        return this;
      }

      public Builder from(int from) {
        this.from = from;
        return this;
      }

      public Builder size(int size) {
        this.size = size;
        return this;
      }

      public Builder includeDeleted(boolean includeDeleted) {
        this.includeDeleted = includeDeleted;
        return this;
      }

      public Builder filterType(QueryFilterType filterType) {
        this.filterType = filterType;
        return this;
      }

      public Builder sortField(String sortField) {
        this.sortField = sortField;
        return this;
      }

      public Builder sortOrder(String sortOrder) {
        this.sortOrder = sortOrder;
        return this;
      }

      public InheritedFieldQuery build() {
        if (fieldPath == null) {
          throw new IllegalArgumentException("fieldPath is required");
        }
        if (fieldValue == null && (fieldValues == null || fieldValues.isEmpty())) {
          throw new IllegalArgumentException("Either fieldValue or fieldValues is required");
        }
        return new InheritedFieldQuery(this);
      }
    }

    public static InheritedFieldQuery forDomain(String domainFqn, int offset, int limit) {
      return builder()
          .fieldPath("domains.fullyQualifiedName")
          .fieldValue(domainFqn)
          .supportsHierarchy(true)
          .filterType(QueryFilterType.DOMAIN_ASSETS)
          .includeDeleted(true)
          .from(offset)
          .size(limit)
          .build();
    }

    public static InheritedFieldQuery forTag(String tagFqn, int offset, int limit) {
      return builder()
          .fieldPath("tags.tagFQN")
          .fieldValue(tagFqn)
          .supportsHierarchy(false)
          .filterType(QueryFilterType.TAG_ASSETS)
          .includeDeleted(true)
          .from(offset)
          .size(limit)
          .build();
    }

    /**
     * Matched by id, not name: a product deleted and created again under the same name has a new
     * id, so asset documents the old product's asynchronous cleanup has not reached yet stay out.
     */
    public static InheritedFieldQuery forDataProduct(String dataProductId, int offset, int limit) {
      return builder()
          .fieldPath("dataProducts.id")
          .fieldValue(dataProductId)
          .supportsHierarchy(false)
          .filterType(QueryFilterType.GENERIC)
          .includeDeleted(false)
          .from(offset)
          .size(limit)
          .build();
    }

    public static InheritedFieldQuery forGlossaryTerm(
        String glossaryTermFqn, int offset, int limit) {
      return builder()
          .fieldPath("tags.tagFQN")
          .fieldValue(glossaryTermFqn)
          .supportsHierarchy(false)
          .filterType(QueryFilterType.TAG_ASSETS)
          .includeDeleted(true)
          .from(offset)
          .size(limit)
          .sortField(GLOSSARY_ASSET_SORT_FIELD)
          .sortOrder(GLOSSARY_ASSET_SORT_ORDER)
          .build();
    }

    public static InheritedFieldQuery forTeam(String teamId, int offset, int limit) {
      return builder()
          .fieldPath("owners.id")
          .fieldValue(teamId)
          .supportsHierarchy(false)
          .filterType(QueryFilterType.OWNER_ASSETS)
          .includeDeleted(true)
          .from(offset)
          .size(limit)
          .build();
    }

    public static InheritedFieldQuery forUser(
        String userId, List<String> teamIds, int offset, int limit) {
      List<String> ownerIds = new ArrayList<>();
      ownerIds.add(userId);
      if (teamIds != null) {
        ownerIds.addAll(teamIds);
      }
      return builder()
          .fieldPath("owners.id")
          .fieldValues(ownerIds)
          .supportsHierarchy(false)
          .filterType(QueryFilterType.USER_ASSETS)
          .includeDeleted(true)
          .from(offset)
          .size(limit)
          .build();
    }
  }

  record InheritedFieldResult(List<EntityReference> entities, Integer total) {}
}
