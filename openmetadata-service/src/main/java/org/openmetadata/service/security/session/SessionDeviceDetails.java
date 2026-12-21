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
  // Cloudflare's country codes for an unknown country and for Tor exit nodes.
  private static final Set<String> UNKNOWN_COUNTRIES = Set.of("XX", "T1");

  /** One provider's geo headers; only CloudFront URL-encodes its values. */
  private record GeoHeaders(String city, String region, String country, boolean isUrlEncoded) {}

  private static final List<GeoHeaders> GEO_HEADERS =
      List.of(
          new GeoHeaders("CF-IPCity", "CF-Region", "CF-IPCountry", false),
          new GeoHeaders(
              "CloudFront-Viewer-City",
              "CloudFront-Viewer-Country-Region-Name",
              "CloudFront-Viewer-Country",
              true),
          new GeoHeaders("X-AppEngine-City", "X-AppEngine-Region", "X-AppEngine-Country", false),
          new GeoHeaders("X-Geo-City", "X-Geo-Region", "X-Geo-Country", false));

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
    String city = locationPart(request, headers.city(), headers.isUrlEncoded());
    String region = locationPart(request, headers.region(), headers.isUrlEncoded());
    String country = countryPart(request, headers);
    boolean isEmpty = city == null && region == null && country == null;
    return isEmpty
        ? null
        : new SessionLocation().withCity(city).withRegion(region).withCountry(country);
  }

  private static String locationPart(
      HttpServletRequest request, String headerName, boolean isUrlEncoded) {
    String raw = request.getHeader(headerName);
    return truncate(clean(isUrlEncoded ? decode(raw) : raw), MAX_LOCATION_PART_LENGTH);
  }

  private static String countryPart(HttpServletRequest request, GeoHeaders headers) {
    String country = locationPart(request, headers.country(), headers.isUrlEncoded());
    return country == null || UNKNOWN_COUNTRIES.contains(country) ? null : country;
  }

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
