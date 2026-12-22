package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DataContractResultsContractNameTest {
  private static final int NAME_COLUMN_LENGTH = 256;

  @Test
  void aShortNameIsTheParentContractAndTheAsset() {
    assertEquals(
        "shop_contract - orders",
        DataContractRepository.resultsContractName("shop_contract", "orders"));
  }

  @Test
  void aLongNameIsCutToFitTheNameColumn() {
    String name = DataContractRepository.resultsContractName("shop_contract", "t".repeat(300));

    assertEquals(NAME_COLUMN_LENGTH, name.length());
    assertTrue(name.startsWith("shop_contract - ttt"));
  }

  @Test
  void twoLongNamesThatShareAPrefixStayDistinct() {
    String prefix = "t".repeat(300);

    assertNotEquals(
        DataContractRepository.resultsContractName("shop_contract", prefix + "_a"),
        DataContractRepository.resultsContractName("shop_contract", prefix + "_b"));
  }
}
