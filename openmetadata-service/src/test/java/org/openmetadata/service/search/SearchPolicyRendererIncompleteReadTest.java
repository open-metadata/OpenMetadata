/*
 *  Copyright 2021 Collate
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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.openmetadata.sdk.exception.SearchException;

class SearchPolicyRendererIncompleteReadTest {

  private static final String INDEX = "di_data_assets";

  @Test
  void aTimedOutRestrictedReadIsTemporarilyUnavailable() {
    SearchException error =
        assertThrows(
            SearchException.class,
            () -> SearchPolicyRenderer.refuseIncompleteRestrictedRead(0, true, INDEX));

    assertEquals(503, error.getResponse().getStatus());
    assertEquals(
        "Cannot compute exact results on index 'di_data_assets' under the caller's access policy"
            + " because the search timed out",
        error.getMessage());
  }

  @Test
  void aRestrictedReadWithFailedShardsIsTemporarilyUnavailable() {
    SearchException error =
        assertThrows(
            SearchException.class,
            () -> SearchPolicyRenderer.refuseIncompleteRestrictedRead(2, false, INDEX));

    assertEquals(503, error.getResponse().getStatus());
    assertEquals(
        "Cannot compute exact results on index 'di_data_assets' under the caller's access policy"
            + " because 2 shard(s) failed",
        error.getMessage());
  }

  @Test
  void aCompleteRestrictedReadIsServed() {
    assertDoesNotThrow(() -> SearchPolicyRenderer.refuseIncompleteRestrictedRead(0, false, INDEX));
  }
}
