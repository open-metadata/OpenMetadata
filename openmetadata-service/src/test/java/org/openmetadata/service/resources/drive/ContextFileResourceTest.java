package org.openmetadata.service.resources.drive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.dropwizard.jersey.validation.Validators;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.core.UriInfo;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.attachments.Asset;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.AssetRepository;
import org.openmetadata.service.jdbi3.ContextFileRepository;
import org.openmetadata.service.resources.EntityResource;

class ContextFileResourceTest {

  @Test
  void validatesPassageQueryAndLimit() throws NoSuchMethodException {
    final Method search =
        ContextFileResource.class.getMethod(
            "searchPassages",
            UriInfo.class,
            SecurityContext.class,
            UUID.class,
            String.class,
            int.class);
    assertEquals(1, violations(search, null, 5));
    assertEquals(1, violations(search, " ", 5));
    assertEquals(1, violations(search, "word", 0));
    assertEquals(1, violations(search, "word", 11));
    assertEquals(0, violations(search, "word", 1));
    assertEquals(0, violations(search, "word", 10));
  }

  @Test
  void validatesPassagePathIndex() throws NoSuchMethodException {
    final Method read =
        ContextFileResource.class.getMethod(
            "readPassage", UriInfo.class, SecurityContext.class, UUID.class, int.class);
    assertEquals(1, violations(read, -1));
    assertEquals(0, violations(read, 0));
  }

  private int violations(Method method, Object... routeArguments) {
    final Object[] arguments = new Object[3 + routeArguments.length];
    arguments[2] = UUID.randomUUID();
    System.arraycopy(routeArguments, 0, arguments, 3, routeArguments.length);
    return Validators.newValidator()
        .forExecutables()
        .validateParameters(mock(ContextFileResource.class), method, arguments)
        .size();
  }

  // ------------------------------------------------------------------
  // sanitizeFileName
  // ------------------------------------------------------------------

  @Test
  void testSanitizeFileName_normalName() {
    assertEquals("report.pdf", ContextFileResource.sanitizeFileName("report.pdf"));
  }

  @Test
  void testSanitizeFileName_removesDoubleQuotes() {
    assertEquals("file_name_.pdf", ContextFileResource.sanitizeFileName("file\"name\".pdf"));
  }

  @Test
  void testSanitizeFileName_removesBackslashes() {
    assertEquals("path_to_file.txt", ContextFileResource.sanitizeFileName("path\\to\\file.txt"));
  }

  @Test
  void testSanitizeFileName_removesNewlines() {
    assertEquals("file_name.txt", ContextFileResource.sanitizeFileName("file\nname.txt"));
  }

  @Test
  void testSanitizeFileName_removesCarriageReturns() {
    assertEquals("file_name.txt", ContextFileResource.sanitizeFileName("file\rname.txt"));
  }

  @Test
  void testSanitizeFileName_combinedInjection() {
    assertEquals("a_b_c_d_e.txt", ContextFileResource.sanitizeFileName("a\"b\\c\rd\ne.txt"));
  }

  @Test
  void testSanitizeFileName_nullFallback() {
    assertEquals("download", ContextFileResource.sanitizeFileName(null));
  }

  @Test
  void testSanitizeFileName_blankFallback() {
    assertEquals("download", ContextFileResource.sanitizeFileName("   "));
  }

  // ------------------------------------------------------------------
  // isDuplicateKeyException
  // ------------------------------------------------------------------

  @Test
  void testIsDuplicateKeyException_detectsMySqlDuplicateCode() {
    SQLException mysqlDuplicate = new SQLException("Duplicate entry", "23000", 1062);

    assertTrue(ContextFileResource.isDuplicateKeyException(new RuntimeException(mysqlDuplicate)));
  }

  @Test
  void testIsDuplicateKeyException_detectsPostgresDuplicateState() {
    SQLException postgresDuplicate =
        new SQLException("duplicate key value violates unique constraint", "23505");

    assertTrue(
        ContextFileResource.isDuplicateKeyException(new RuntimeException(postgresDuplicate)));
  }

  @Test
  void testIsDuplicateKeyException_ignoresNonDuplicateSqlErrors() {
    SQLException connectionFailure = new SQLException("connection refused", "08001", 0);

    assertFalse(
        ContextFileResource.isDuplicateKeyException(new RuntimeException(connectionFailure)));
  }

  // ------------------------------------------------------------------
  // buildContentDisposition
  // ------------------------------------------------------------------

  @Test
  void testBuildContentDisposition_asciiName() {
    assertEquals(
        "attachment; filename=\"report.pdf\"; filename*=UTF-8''report.pdf",
        ContextFileResource.buildContentDisposition("report.pdf"));
  }

  @Test
  void testBuildContentDisposition_encodesUnicode() {
    // Non-ASCII characters must be percent-encoded per RFC 5987.
    assertEquals(
        "attachment; filename=\"héllo.txt\"; filename*=UTF-8''h%C3%A9llo.txt",
        ContextFileResource.buildContentDisposition("héllo.txt"));
  }

  @Test
  void testBuildContentDisposition_encodesSpacesAsPercent20() {
    assertEquals(
        "attachment; filename=\"my file.txt\"; filename*=UTF-8''my%20file.txt",
        ContextFileResource.buildContentDisposition("my file.txt"));
  }

  @Test
  void testBuildContentDisposition_stripsInjectionCharacters() {
    assertEquals(
        "attachment; filename=\"_evil_.txt\"; filename*=UTF-8''_evil_.txt",
        ContextFileResource.buildContentDisposition("\"evil\".txt"));
  }

  // ------------------------------------------------------------------
  // clampExpiry
  // ------------------------------------------------------------------

  @Test
  void testClampExpiry_normalValue() {
    assertEquals(300, ContextFileResource.clampExpiry(300));
  }

  @Test
  void testClampExpiry_zeroClampedToOne() {
    assertEquals(1, ContextFileResource.clampExpiry(0));
  }

  @Test
  void testClampExpiry_negativeClampedToOne() {
    assertEquals(1, ContextFileResource.clampExpiry(-100));
  }

  @Test
  void testClampExpiry_exactMax() {
    assertEquals(3600, ContextFileResource.clampExpiry(3600));
  }

  @Test
  void testClampExpiry_exceedsMaxClampedToMax() {
    assertEquals(3600, ContextFileResource.clampExpiry(999999999));
  }

  @Test
  void testClampExpiry_intMaxClampedToMax() {
    assertEquals(3600, ContextFileResource.clampExpiry(Integer.MAX_VALUE));
  }

  @Test
  void testBuildDownloadResponse_setsSecurityHeaders() {
    Asset asset = new Asset();
    asset.setFileName("page.html");
    asset.setContentType("text/html");
    asset.setSize(42);
    StreamingOutput output = stream -> {};

    Response response = ContextFileResource.buildDownloadResponse(output, asset);

    assertEquals("nosniff", response.getHeaderString("X-Content-Type-Options"));
    assertEquals("sandbox", response.getHeaderString("Content-Security-Policy"));
    assertEquals("42", response.getHeaderString("Content-Length"));
    assertEquals(
        "attachment; filename=\"page.html\"; filename*=UTF-8''page.html",
        response.getHeaderString("Content-Disposition"));
  }

  @Test
  void testResolveAsset_fallsBackWhenHeadContentIsMissing() throws Exception {
    ContextFileRepository repository = mock(ContextFileRepository.class);
    AssetRepository assetRepository = mock(AssetRepository.class);
    Asset fallbackAsset = new Asset();
    fallbackAsset.setId("asset-fallback");
    when(repository.getContentById("missing-content"))
        .thenThrow(EntityNotFoundException.byMessage("not found"));
    when(repository.getAssetRepository()).thenReturn(assetRepository);
    when(assetRepository.getById("asset-fallback")).thenReturn(fallbackAsset);

    ContextFileResource resource = mock(ContextFileResource.class);
    Field daoField = EntityResource.class.getDeclaredField("repository");
    daoField.setAccessible(true);
    daoField.set(resource, repository);
    when(resource.resolveAsset(any(ContextFile.class))).thenCallRealMethod();

    ContextFile file =
        new ContextFile()
            .withId(UUID.randomUUID())
            .withHeadContentId("missing-content")
            .withAssetId("asset-fallback");

    assertSame(fallbackAsset, resource.resolveAsset(file));
  }
}
