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

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.FieldChange;

/**
 * Makes a joined propagation script leave a child document unwritten when it would not change any
 * field the script touches. An update-by-query writes every document its script returns, even an
 * unchanged one, and each write is a version conflict for any other task over the same document; a
 * no-op is not written. A replay therefore writes only the children still missing the parent's
 * value (ADR:2026-11-03-a-failed-background-propagation-is-replayed).
 */
final class PropagationNoop {
  // A tag change also re-derives these from tags (SearchClient.TAG_RESEPARATION_SCRIPT).
  private static final List<String> TAG_FIELDS =
      List.of("tags", "tier", "classificationTags", "glossaryTags");
  private static final String BEFORE = "String propagatedFieldsBefore = %s.toString(); ";
  private static final String NOOP_WHEN_UNCHANGED =
      " if (%s.toString().equals(propagatedFieldsBefore)) { ctx.op = 'noop'; }";

  private PropagationNoop() {}

  /** Wraps a non-blank joined script once; the wrapped script must not be joined again. */
  static void wrap(
      StringBuilder script,
      ChangeDescription change,
      Map<String, PropagationDescriptor> descriptors) {
    Set<String> touched = touchedFields(change, descriptors);
    if (!script.toString().isBlank() && !touched.isEmpty()) {
      String fields =
          touched.stream()
              .map("ctx._source.get('%s')"::formatted)
              .collect(Collectors.joining(", ", "[", "]"));
      script.insert(0, BEFORE.formatted(fields));
      script.append(NOOP_WHEN_UNCHANGED.formatted(fields));
    }
  }

  private static Set<String> touchedFields(
      ChangeDescription change, Map<String, PropagationDescriptor> descriptors) {
    return Stream.of(change.getFieldsAdded(), change.getFieldsUpdated(), change.getFieldsDeleted())
        .flatMap(changes -> listOrEmpty(changes).stream())
        .map(FieldChange::getName)
        .map(descriptors::get)
        .filter(Objects::nonNull)
        .flatMap(PropagationNoop::topLevelFields)
        .collect(Collectors.toCollection(TreeSet::new));
  }

  private static Stream<String> topLevelFields(PropagationDescriptor descriptor) {
    return switch (descriptor.propagationType()) {
      case TAG_LABEL_LIST -> TAG_FIELDS.stream();
      case NESTED_FIELD -> Stream.of(descriptor.nestPath().split("\\.")[0]);
      case EXTERNAL_HANDLER -> Stream.empty();
      case ENTITY_REFERENCE_LIST, ENTITY_REFERENCE, SIMPLE_VALUE, RAW_REPLACE -> Stream.of(
          descriptor.fieldName());
    };
  }
}
