package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GlossaryTermPropertyPassTest {
  @Test
  void theFirstPassChecksRecordsAndPurges() {
    GlossaryTermPropertyPass pass = GlossaryTermPropertyPass.of(false, false);

    assertEquals(GlossaryTermPropertyPass.CHECK_AND_PURGE, pass);
    assertTrue(pass.checks());
    assertTrue(pass.records());
    assertTrue(pass.purges());
  }

  @Test
  void aReplayAfterTheFirstPassOnlyRecords() {
    GlossaryTermPropertyPass pass = GlossaryTermPropertyPass.of(false, true);

    assertTrue(pass.records());
    assertFalse(pass.checks());
    assertFalse(pass.purges());
  }

  @Test
  void theRevertToThePreviousVersionDoesNothing() {
    for (boolean checked : new boolean[] {false, true}) {
      GlossaryTermPropertyPass pass = GlossaryTermPropertyPass.of(true, checked);
      assertEquals(GlossaryTermPropertyPass.SKIP, pass);
      assertFalse(pass.records());
    }
  }
}
