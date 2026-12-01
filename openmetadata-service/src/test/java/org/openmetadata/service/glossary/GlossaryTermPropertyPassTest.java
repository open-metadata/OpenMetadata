package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GlossaryTermPropertyPassTest {
  @Test
  void theFirstPassChecksAndPurges() {
    GlossaryTermPropertyPass pass = GlossaryTermPropertyPass.of(false, false);

    assertEquals(GlossaryTermPropertyPass.CHECK_AND_PURGE, pass);
    assertTrue(pass.checks());
    assertTrue(pass.purges());
  }

  @Test
  void aReplayAfterThePurgeOnlyChecks() {
    GlossaryTermPropertyPass pass = GlossaryTermPropertyPass.of(false, true);

    assertTrue(pass.checks());
    assertFalse(pass.purges());
  }

  @Test
  void theRevertToThePreviousVersionNeitherChecksNorPurges() {
    assertEquals(GlossaryTermPropertyPass.SKIP, GlossaryTermPropertyPass.of(true, false));
    assertEquals(GlossaryTermPropertyPass.SKIP, GlossaryTermPropertyPass.of(true, true));
  }
}
