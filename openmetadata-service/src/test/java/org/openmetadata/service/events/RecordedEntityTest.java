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

package org.openmetadata.service.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.GlossaryTerm;

class RecordedEntityTest {

  @Test
  void aCopyShownToTheCallerLeadsToWhatWasStored() {
    GlossaryTerm stored = new GlossaryTerm().withName("customer").withDescription("stored");
    GlossaryTerm shown = new GlossaryTerm().withName("customer").withDescription("shown");

    assertSame(shown, RecordedEntity.shownAs(shown, stored));
    assertSame(stored, RecordedEntity.of(shown));
  }

  @Test
  void anEqualCopyOfAnotherResponseIsNotLinked() {
    GlossaryTerm stored = new GlossaryTerm().withName("customer").withDescription("stored");
    GlossaryTerm shown = new GlossaryTerm().withName("customer").withDescription("shown");
    GlossaryTerm sameContent = new GlossaryTerm().withName("customer").withDescription("shown");
    RecordedEntity.shownAs(shown, stored);

    assertEquals(shown, sameContent);
    assertSame(sameContent, RecordedEntity.of(sameContent));
  }

  @Test
  void aCopyOfACopyLeadsToWhatWasStored() {
    GlossaryTerm stored = new GlossaryTerm().withName("customer").withDescription("stored");
    GlossaryTerm first = new GlossaryTerm().withName("customer").withDescription("first");
    GlossaryTerm second = new GlossaryTerm().withName("customer").withDescription("second");
    RecordedEntity.shownAs(first, stored);
    RecordedEntity.shownAs(second, first);

    assertSame(stored, RecordedEntity.of(second));
  }

  @Test
  void aBodyNoCopyReplacedIsItsOwnRecord() {
    GlossaryTerm stored = new GlossaryTerm().withName("customer");

    assertSame(stored, RecordedEntity.of(stored));
    assertNull(RecordedEntity.of(null));
  }
}
