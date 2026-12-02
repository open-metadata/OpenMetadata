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

package org.openmetadata.service.search.indexes;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.File;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.TagLabel;

class FileIndexColumnsTest {

  @Test
  void flattensNestedColumnNamesAndMergesColumnTags() {
    final TagLabel pii =
        new TagLabel().withTagFQN("PII.Sensitive").withSource(TagLabel.TagSource.CLASSIFICATION);
    final Column region =
        new Column().withName("region").withDataType(ColumnDataType.STRING).withTags(List.of(pii));
    final Column address =
        new Column()
            .withName("address")
            .withDataType(ColumnDataType.STRUCT)
            .withChildren(List.of(region));
    final File file =
        new File()
            .withName("report_q3")
            .withColumns(
                List.of(
                    new Column()
                        .withName("quarterlyrevenuexyz")
                        .withDataType(ColumnDataType.DOUBLE),
                    address));
    final Map<String, Object> doc = new HashMap<>();
    doc.put("tags", new ArrayList<TagLabel>());

    new FileIndex(file).buildSearchIndexDocInternal(doc);

    @SuppressWarnings("unchecked")
    final List<String> columnNames = (List<String>) doc.get("columnNames");
    assertTrue(
        columnNames.containsAll(List.of("quarterlyrevenuexyz", "address", "address.region")));
    assertTrue(((String) doc.get("columnNamesFuzzy")).contains("quarterlyrevenuexyz"));
    @SuppressWarnings("unchecked")
    final List<TagLabel> tags = (List<TagLabel>) doc.get("tags");
    assertTrue(tags.stream().anyMatch(tag -> "PII.Sensitive".equals(tag.getTagFQN())));
  }

  @Test
  void fileWithoutColumnsHasNoColumnFields() {
    final Map<String, Object> doc = new HashMap<>();

    new FileIndex(new File().withName("notes.pdf")).buildSearchIndexDocInternal(doc);

    assertFalse(doc.containsKey("columnNames"));
    assertFalse(doc.containsKey("columnNamesFuzzy"));
  }

  @Test
  void searchFieldsIncludeColumnFieldsAndReindexRequestsColumns() {
    final Map<String, Float> fields = FileIndex.getFields();

    assertTrue(fields.containsKey("columns.name"));
    assertTrue(fields.containsKey("columnNamesFuzzy"));
    assertTrue(new FileIndex(new File()).getRequiredReindexFields().contains("columns"));
  }
}
