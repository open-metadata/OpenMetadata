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
package org.openmetadata.service.search;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * What a read returns outside {@code _source}: the fields it sorts on (each hit carries its sort
 * values) and the fields it aggregates on (buckets carry their values). Matching on a field returns
 * nothing of it, so a hidden field may be searched but not sorted or aggregated on
 * (ADR:2026-12-04-every-caller-searches-user-email).
 */
public record ValueReads(List<String> fields, boolean runsScript) {
  public static final ValueReads NONE = new ValueReads(List.of(), false);

  private static final Set<String> FIELD_PARAMS = Set.of("field", "sort_field");
  private static final String SCRIPT_PARAM = "script";

  public ValueReads {
    fields = fields.stream().filter(Objects::nonNull).toList();
  }

  public static ValueReads ofFields(String... fields) {
    return new ValueReads(Stream.of(fields).filter(Objects::nonNull).toList(), false);
  }

  public static ValueReads ofSort(SearchSortFilter sort) {
    return sort == null ? NONE : ofFields(sort.getSortField(), sort.getThenSortField());
  }

  public static ValueReads ofAggregation(SearchAggregation aggregation) {
    List<Map<String, String>> params = new ArrayList<>();
    if (aggregation != null) {
      collectParams(aggregation.getAggregationTree(), params);
    }
    List<String> fields =
        params.stream()
            .flatMap(param -> FIELD_PARAMS.stream().map(param::get))
            .filter(Objects::nonNull)
            .toList();
    boolean runsScript = params.stream().anyMatch(param -> !nullOrEmpty(param.get(SCRIPT_PARAM)));
    return new ValueReads(fields, runsScript);
  }

  /** Whether this read returns a value of one of {@code hiddenFields}, or could through a script. */
  public boolean reveals(Collection<String> hiddenFields) {
    return !hiddenFields.isEmpty()
        && (runsScript || fields.stream().anyMatch(field -> hiddenFields.contains(root(field))));
  }

  private static String root(String field) {
    String trimmed = field.trim();
    int dot = trimmed.indexOf('.');
    return dot < 0 ? trimmed : trimmed.substring(0, dot);
  }

  private static void collectParams(SearchAggregationNode node, List<Map<String, String>> params) {
    if (node != null) {
      if (node.getValue() != null) {
        params.add(node.getValue());
      }
      listOrEmpty(node.getChildren()).forEach(child -> collectParams(child, params));
    }
  }
}
