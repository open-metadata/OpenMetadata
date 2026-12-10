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

package org.openmetadata.service.resources;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.jdbi3.ListFilter.SORT_BY_DISPLAY_NAME;
import static org.openmetadata.service.jdbi3.ListFilter.SORT_ORDER_ASC;
import static org.openmetadata.service.jdbi3.ListFilter.SORT_ORDER_DESC;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.QueryParam;
import java.util.Locale;
import java.util.Set;
import org.openmetadata.service.jdbi3.ListFilter;

/**
 * The optional order of an entity list that pages on the label shown. Only the list endpoints
 * whose table carries the display-name sort key take these parameters.
 * ADR:2026-12-10-name-sorted-entity-lists-page-on-a-database-sort-key
 */
public class EntityListSortParams {
  private static final Set<String> SORT_ORDERS = Set.of(SORT_ORDER_ASC, SORT_ORDER_DESC);

  @Parameter(
      description =
          "Order the list by the label shown: `displayName`, falling back to `name` when blank, "
              + "case-insensitive, then `id`. Without it the list is ordered by `name`.",
      schema = @Schema(type = "string", allowableValues = SORT_BY_DISPLAY_NAME))
  @QueryParam("sortBy")
  private String sortBy;

  @Parameter(
      description = "Direction of `sortBy`.",
      schema =
          @Schema(
              type = "string",
              allowableValues = {SORT_ORDER_ASC, SORT_ORDER_DESC}))
  @QueryParam("sortOrder")
  @DefaultValue(SORT_ORDER_ASC)
  private String sortOrder;

  public EntityListSortParams() {
    /* Populated by JAX-RS */
  }

  public EntityListSortParams(String sortBy, String sortOrder) {
    this.sortBy = sortBy;
    this.sortOrder = sortOrder;
  }

  public boolean isSorted() {
    return !nullOrEmpty(sortBy);
  }

  /** Applies the order to {@code filter}, rejecting a field or direction the list cannot page on. */
  public ListFilter applyTo(ListFilter filter) {
    if (isSorted()) {
      filter.withSort(requireSortField(sortBy), requireSortOrder(sortOrder));
    }
    return filter;
  }

  private static String requireSortField(String field) {
    if (!SORT_BY_DISPLAY_NAME.equals(field)) {
      throw new BadRequestException(
          String.format("Invalid sortBy '%s'; supported value: %s", field, SORT_BY_DISPLAY_NAME));
    }
    return field;
  }

  private static String requireSortOrder(String order) {
    String normalized = nullOrEmpty(order) ? SORT_ORDER_ASC : order.toLowerCase(Locale.ROOT);
    if (!SORT_ORDERS.contains(normalized)) {
      throw new BadRequestException(
          String.format("Invalid sortOrder '%s'; supported values: asc, desc", order));
    }
    return normalized;
  }
}
