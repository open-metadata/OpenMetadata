package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.ContractSecurity;
import org.openmetadata.schema.entity.data.DataContract;

class DataContractRepositoryTest {

  @Test
  void aContractWithOnlySecurityDefinesItsOwnTerms() {
    DataContract contract =
        new DataContract().withSecurity(new ContractSecurity().withDataClassification("internal"));

    assertFalse(DataContractRepository.holdsOnlyResults(contract));
  }
}
