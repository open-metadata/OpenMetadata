package org.openmetadata.service.security.session;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.openmetadata.schema.auth.SessionLocation;

/**
 * Device details recorded on a session so a user can recognise it in Active Sessions. Location comes
 * only from geo headers that a proxy or CDN in front of OpenMetadata already sets; the client IP is
 * never read, so it can never be stored
 * (ADR:2026-12-01-session-location-comes-from-proxy-geo-headers-and-the-ip-is-never-read).
 *
 * <p>ponytail: fixed list of well-known geo headers; make the names configurable in
 * authenticationConfiguration if a deployment's proxy uses others.
 */
public record SessionDeviceDetails(String userAgent, SessionLocation location) {
  static final int MAX_USER_AGENT_LENGTH = 512;
  static final int MAX_LOCATION_PART_LENGTH = 100;
  private static final String USER_AGENT_HEADER = "User-Agent";
  // Cloudflare sends XX for an unknown country and T1 for Tor exit nodes.
  private static final Set<String> UNKNOWN_VALUES = Set.of("XX", "T1");

  private record GeoHeaders(String city, String region, String country) {}

  private static final List<GeoHeaders> GEO_HEADERS =
      List.of(
          new GeoHeaders("CF-IPCity", "CF-Region", "CF-IPCountry"),
          new GeoHeaders(
              "CloudFront-Viewer-City",
              "CloudFront-Viewer-Country-Region-Name",
              "CloudFront-Viewer-Country"),
          new GeoHeaders("X-AppEngine-City", "X-AppEngine-Region", "X-AppEngine-Country"),
          new GeoHeaders("X-Geo-City", "X-Geo-Region", "X-Geo-Country"));

  public static SessionDeviceDetails fromRequest(HttpServletRequest request) {
    return request == null
        ? new SessionDeviceDetails(null, null)
        : new SessionDeviceDetails(
            truncate(clean(request.getHeader(USER_AGENT_HEADER)), MAX_USER_AGENT_LENGTH),
            locationFrom(request));
  }

  private static SessionLocation locationFrom(HttpServletRequest request) {
    return GEO_HEADERS.stream()
        .map(headers -> toLocation(request, headers))
        .filter(Objects::nonNull)
        .findFirst()
        .orElse(null);
  }

  private static SessionLocation toLocation(HttpServletRequest request, GeoHeaders headers) {
    String city = locationPart(request, headers.city());
    String region = locationPart(request, headers.region());
    String country = locationPart(request, headers.country());
    boolean isEmpty = city == null && region == null && country == null;
    return isEmpty
        ? null
        : new SessionLocation().withCity(city).withRegion(region).withCountry(country);
  }

  private static String locationPart(HttpServletRequest request, String headerName) {
    String value = truncate(clean(decode(request.getHeader(headerName))), MAX_LOCATION_PART_LENGTH);
    return value == null || UNKNOWN_VALUES.contains(value) ? null : value;
  }

  // CloudFront URL-encodes city and region names.
  private static String decode(String value) {
    String decoded = value;
    if (value != null) {
      try {
        decoded = URLDecoder.decode(value, StandardCharsets.UTF_8);
      } catch (IllegalArgumentException malformedEncoding) {
        decoded = value;
      }
    }
    return decoded;
  }

  private static String clean(String value) {
    String trimmed = value == null ? null : value.strip();
    return nullOrEmpty(trimmed) ? null : trimmed;
  }

  private static String truncate(String value, int maxLength) {
    return value == null || value.length() <= maxLength ? value : value.substring(0, maxLength);
  }
}
