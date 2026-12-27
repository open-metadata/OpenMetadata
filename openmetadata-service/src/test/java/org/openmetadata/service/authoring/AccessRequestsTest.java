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

package org.openmetadata.service.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.EntityReference;

class AccessRequestsTest {
  @Test
  void onlyAsManyOwnersAreMentionedAsTheMessageHasRoomFor() {
    List<EntityReference> owners =
        IntStream.range(0, 3)
            .mapToObj(
                index ->
                    new EntityReference().withType("user").withFullyQualifiedName("owner" + index))
            .toList();
    String firstTwo = "<#E::user::owner0> <#E::user::owner1> ";

    assertEquals(firstTwo, AccessRequests.mention(owners, firstTwo.length() + 1));
  }
}
