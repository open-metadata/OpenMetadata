package org.openmetadata.service.security.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.auth.SessionLocation;
import org.openmetadata.schema.utils.JsonUtils;

class SessionDeviceDetailsTest {

  private static final String CHROME_ON_MAC =
      "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 Chrome/131.0 Safari/537.36";

  @Test
  void readsCloudflareGeoHeaders() {
    SessionDeviceDetails details =
        SessionDeviceDetails.fromRequest(
            requestWith(
                Map.of(
                    "User-Agent", CHROME_ON_MAC,
                    "CF-IPCity", "Pune",
                    "CF-Region", "Maharashtra",
                    "CF-IPCountry", "IN")));

    assertEquals(CHROME_ON_MAC, details.userAgent());
    assertLocation(details.location(), "Pune", "Maharashtra", "IN");
  }

  @Test
  void decodesUrlEncodedCloudFrontHeaders() {
    SessionDeviceDetails details =
        SessionDeviceDetails.fromRequest(
            requestWith(
                Map.of(
                    "CloudFront-Viewer-City", "S%C3%A3o%20Paulo",
                    "CloudFront-Viewer-Country-Region-Name", "S%C3%A3o%20Paulo",
                    "CloudFront-Viewer-Country", "BR")));

    assertLocation(details.location(), "São Paulo", "São Paulo", "BR");
  }

  @Test
  void readsAppEngineAndGenericHeaders() {
    assertLocation(
        SessionDeviceDetails.fromRequest(requestWith(Map.of("X-AppEngine-Country", "US")))
            .location(),
        null,
        null,
        "US");
    assertLocation(
        SessionDeviceDetails.fromRequest(
                requestWith(Map.of("X-Geo-City", "Berlin", "X-Geo-Country", "DE")))
            .location(),
        "Berlin",
        null,
        "DE");
  }

  @Test
  void firstProviderWithAnyHeaderWins() {
    SessionLocation location =
        SessionDeviceDetails.fromRequest(
                requestWith(Map.of("CF-IPCountry", "IN", "X-Geo-Country", "DE")))
            .location();

    assertLocation(location, null, null, "IN");
  }

  @Test
  void treatsCloudflareUnknownCountryAsMissing() {
    assertNull(
        SessionDeviceDetails.fromRequest(requestWith(Map.of("CF-IPCountry", "XX"))).location());
    assertNull(
        SessionDeviceDetails.fromRequest(requestWith(Map.of("CF-IPCountry", "T1"))).location());
  }

  @Test
  void decodesOnlyCloudFrontValues() {
    SessionLocation location =
        SessionDeviceDetails.fromRequest(
                requestWith(Map.of("X-Geo-City", "Winston+Salem", "X-Geo-Region", "100%")))
            .location();

    assertLocation(location, "Winston+Salem", "100%", null);
  }

  @Test
  void cloudflareUnknownCodesOnlyBlankTheCountry() {
    SessionLocation location =
        SessionDeviceDetails.fromRequest(
                requestWith(Map.of("CF-IPCity", "T1", "CF-Region", "XX", "CF-IPCountry", "XX")))
            .location();

    assertLocation(location, "T1", "XX", null);
  }

  @Test
  void truncatesOversizedValues() {
    SessionDeviceDetails details =
        SessionDeviceDetails.fromRequest(
            requestWith(Map.of("User-Agent", "a".repeat(2000), "X-Geo-City", "b".repeat(500))));

    assertEquals(SessionDeviceDetails.MAX_USER_AGENT_LENGTH, details.userAgent().length());
    assertEquals(
        SessionDeviceDetails.MAX_LOCATION_PART_LENGTH, details.location().getCity().length());
  }

  @Test
  void noHeadersGivesNoDeviceDetails() {
    SessionDeviceDetails details =
        SessionDeviceDetails.fromRequest(requestWith(Map.of("X-Geo-City", "   ")));

    assertNull(details.userAgent());
    assertNull(details.location());
    assertNull(SessionDeviceDetails.fromRequest(null).location());
  }

  @Test
  void neverRecordsTheClientIp() {
    HttpServletRequest request =
        requestWith(
            Map.of(
                "X-Forwarded-For", "203.0.113.7",
                "X-Real-IP", "203.0.113.7",
                "CF-Connecting-IP", "203.0.113.7",
                "CF-IPCountry", "IN"));
    when(request.getRemoteAddr()).thenReturn("203.0.113.7");

    String stored = JsonUtils.pojoToJson(SessionDeviceDetails.fromRequest(request));

    assertFalse(stored.contains("203.0.113.7"), stored);
  }

  private static HttpServletRequest requestWith(Map<String, String> headers) {
    HttpServletRequest request = mock(HttpServletRequest.class);
    headers.forEach((name, value) -> when(request.getHeader(name)).thenReturn(value));
    return request;
  }

  private static void assertLocation(
      SessionLocation location, String city, String region, String country) {
    assertEquals(city, location.getCity());
    assertEquals(region, location.getRegion());
    assertEquals(country, location.getCountry());
  }
}
