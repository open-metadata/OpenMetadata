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
package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.util.FullyQualifiedName;

class GlossaryTermPendingLabelsTest {

  private static final TagLabel LABEL = new TagLabel().withTagFQN("Sales.ChurnRisk");

  /**
   * An approval batch spans many assets, so each asset is written only the labels on itself and
   * its fields: a sibling whose name only starts like the asset's is not one of them.
   */
  @Test
  void labelsUnderKeepsOnlyTheHolderAndTargetsNestedUnderIt() {
    String orders = FullyQualifiedName.buildHash("svc.db.shop.orders");
    String ordersColumn = FullyQualifiedName.buildHash("svc.db.shop.orders.order_id");
    String sibling = FullyQualifiedName.buildHash("svc.db.shop.orders_archive");
    String other = FullyQualifiedName.buildHash("svc.db.shop.payments");

    Map<String, TagLabel> under =
        GlossaryTermPendingLabels.labelsUnder(
            orders, Map.of(orders, LABEL, ordersColumn, LABEL, sibling, LABEL, other, LABEL));

    assertEquals(Set.of(orders, ordersColumn), under.keySet());
  }

  @Test
  void labelsUnderIsEmptyForAHolderWithNoLabels() {
    String orders = FullyQualifiedName.buildHash("svc.db.shop.orders");
    String other = FullyQualifiedName.buildHash("svc.db.shop.payments");

    assertEquals(Map.of(), GlossaryTermPendingLabels.labelsUnder(orders, Map.of(other, LABEL)));
  }
}
