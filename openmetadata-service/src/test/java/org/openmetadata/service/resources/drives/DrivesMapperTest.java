package org.openmetadata.service.resources.drives;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.CreateDirectory;
import org.openmetadata.schema.api.data.CreateFile;
import org.openmetadata.schema.api.data.CreateSpreadsheet;
import org.openmetadata.schema.api.data.CreateWorksheet;
import org.openmetadata.schema.entity.data.Directory;
import org.openmetadata.schema.entity.data.File;
import org.openmetadata.schema.entity.data.Spreadsheet;
import org.openmetadata.schema.entity.data.Worksheet;

/**
 * Unit tests for the drive entity mappers ({@link WorksheetMapper}, {@link SpreadsheetMapper},
 * {@link FileMapper}, {@link DirectoryMapper}).
 *
 * <p>The bulk create/update endpoint skips unchanged entities by comparing the connector-supplied
 * {@code sourceHash} on the incoming entity against the stored one (see {@code
 * EntityRepository#isSourceHashUnchanged}). That fast-path is only reachable when the mapper copies
 * {@code sourceHash} from the create request onto the entity. These tests guard against the
 * regression where the drive mappers dropped that field, which left the fast-path unreachable and
 * forced every ingestion run to fully hydrate and re-diff every drive entity.
 */
class DrivesMapperTest {

  @Test
  void worksheetMapperCopiesSourceHash() {
    CreateWorksheet request =
        new CreateWorksheet()
            .withName("sheet1")
            .withSpreadsheet("drive_svc.workbook")
            .withSourceHash("abc123");

    Worksheet entity = new WorksheetMapper().createToEntity(request, "admin");

    assertEquals("abc123", entity.getSourceHash(), "worksheet mapper must copy sourceHash");
  }

  @Test
  void worksheetMapperPreservesNullSourceHash() {
    CreateWorksheet request =
        new CreateWorksheet().withName("sheet1").withSpreadsheet("drive_svc.workbook");

    Worksheet entity = new WorksheetMapper().createToEntity(request, "admin");

    assertNull(entity.getSourceHash(), "worksheet mapper must leave sourceHash null when absent");
  }

  @Test
  void spreadsheetMapperCopiesSourceHash() {
    CreateSpreadsheet request =
        new CreateSpreadsheet()
            .withName("workbook")
            .withService("drive_svc")
            .withSourceHash("def456");

    Spreadsheet entity = new SpreadsheetMapper().createToEntity(request, "admin");

    assertEquals("def456", entity.getSourceHash(), "spreadsheet mapper must copy sourceHash");
  }

  @Test
  void spreadsheetMapperPreservesNullSourceHash() {
    CreateSpreadsheet request =
        new CreateSpreadsheet().withName("workbook").withService("drive_svc");

    Spreadsheet entity = new SpreadsheetMapper().createToEntity(request, "admin");

    assertNull(entity.getSourceHash(), "spreadsheet mapper must leave sourceHash null when absent");
  }

  @Test
  void fileMapperCopiesSourceHash() {
    CreateFile request =
        new CreateFile().withName("report.csv").withService("drive_svc").withSourceHash("ghi789");

    File entity = new FileMapper().createToEntity(request, "admin");

    assertEquals("ghi789", entity.getSourceHash(), "file mapper must copy sourceHash");
  }

  @Test
  void fileMapperPreservesNullSourceHash() {
    CreateFile request = new CreateFile().withName("report.csv").withService("drive_svc");

    File entity = new FileMapper().createToEntity(request, "admin");

    assertNull(entity.getSourceHash(), "file mapper must leave sourceHash null when absent");
  }

  @Test
  void directoryMapperCopiesSourceHash() {
    CreateDirectory request =
        new CreateDirectory().withName("folder1").withService("drive_svc").withSourceHash("jkl012");

    Directory entity = new DirectoryMapper().createToEntity(request, "admin");

    assertEquals("jkl012", entity.getSourceHash(), "directory mapper must copy sourceHash");
  }

  @Test
  void directoryMapperPreservesNullSourceHash() {
    CreateDirectory request = new CreateDirectory().withName("folder1").withService("drive_svc");

    Directory entity = new DirectoryMapper().createToEntity(request, "admin");

    assertNull(entity.getSourceHash(), "directory mapper must leave sourceHash null when absent");
  }
}
