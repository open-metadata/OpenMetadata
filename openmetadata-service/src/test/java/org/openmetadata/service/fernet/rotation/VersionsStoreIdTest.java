/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.service.fernet.rotation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigInteger;
import org.junit.jupiter.api.Test;

class VersionsStoreIdTest {

  @Test
  void anUnsignedBigintIdIsReadBackAsALongTheNextBatchCanBind() {
    assertEquals(2915L, VersionsStore.bindableId(BigInteger.valueOf(2915)));
  }

  @Test
  void otherIdsAreBoundAsRead() {
    assertEquals("4f1c", VersionsStore.bindableId("4f1c"));
    assertEquals(7L, VersionsStore.bindableId(7L));
  }
}
