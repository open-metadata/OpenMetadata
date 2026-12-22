package org.openmetadata.csv;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.StringReader;
import java.util.List;
import java.util.Set;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.jdbi3.GlossaryRepository.GlossaryCsv;

class GlossaryCsvDuplicateNameTest {
  @Test
  void rejectsNameReusedUnderAnotherParent() throws IOException {
    assertEquals(Set.of(4L), rejected("parent,name\n,Rate\n,Loan\nFinance.Loan,rate\n", Set.of()));
  }

  @Test
  void allowsStoredTermsAndRepeatedRows() throws IOException {
    String csv = "parent,name\n,Rate\nFinance.Loan,Rate\n,Rate\n";

    assertEquals(Set.of(), rejected(csv, Set.of("Finance.Loan.Rate")));
  }

  private static Set<Long> rejected(String csv, Set<String> storedFqns) throws IOException {
    List<CSVRecord> records = CSVFormat.DEFAULT.parse(new StringReader(csv)).getRecords();
    return GlossaryCsv.rowsReusingNames(records, "Finance", storedFqns::contains);
  }
}
