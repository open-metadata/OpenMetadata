package org.openmetadata.service.security.listaccess;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmetadata.service.Entity;

class RowStoragesTest {
  private static final String DOWNSTREAM_TYPE = "rowStoragesTestDownstreamType";

  @Test
  void aTypeDeclaredFromOutsideWithItsOwnRowsIsCoveredAndMayBeDeclaredAgain() {
    ListAccess.declareOwnRows(DOWNSTREAM_TYPE);

    assertTrue(RowStorages.covers(DOWNSTREAM_TYPE));
    assertTrue(ListAccess.coveredTypes().contains(DOWNSTREAM_TYPE));
    assertDoesNotThrow(() -> ListAccess.declareOwnRows(DOWNSTREAM_TYPE));
  }

  @Test
  void aTypeDeclaredWithAnotherStorageIsNotRedeclaredAsOwnRows() {
    assertThrows(IllegalStateException.class, () -> ListAccess.declareOwnRows(Entity.DOMAIN));
  }
}
