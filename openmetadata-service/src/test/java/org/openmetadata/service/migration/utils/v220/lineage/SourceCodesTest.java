package org.openmetadata.service.migration.utils.v220.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.service.lineage.model.LineageSource;

/**
 * The upgrade and the server each hold the numbers a source is stored as, because an upgrade step
 * may not use code that changes later. A number that differs would make copied lineage read as
 * another source's.
 */
class SourceCodesTest {

  @ParameterizedTest
  @EnumSource(
      value = LineageDetails.Source.class,
      mode = EnumSource.Mode.EXCLUDE,
      names = "CHILD_ASSETS")
  void aSourceIsStoredAsTheSameNumberByTheUpgradeAndTheServer(final LineageDetails.Source source) {
    assertEquals(LineageSource.of(source, true).code(), SourceCodes.of(source.value(), true));
    assertEquals(LineageSource.of(source, false).code(), SourceCodes.of(source.value(), false));
  }
}
