package org.openmetadata.service.security.session;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.schema.auth.ActiveSession;
import org.openmetadata.schema.auth.SessionLocation;

// Sessions are shared by every server; a server must still read a row written by a newer one.
@JsonIgnoreProperties(ignoreUnknown = true)
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder(toBuilder = true)
public class UserSession {
  private String id;
  private SessionType type;
  private String provider;
  private SessionStatus status;
  private String userId;
  private String username;
  private String email;
  private String omRefreshToken;
  private String providerRefreshToken;
  private Long providerRenewalDueAt;
  private String redirectUri;
  private String state;
  private String nonce;
  private String pkceVerifier;
  private Long version;
  private Long refreshLeaseUntil;
  private Long createdAt;
  private Long updatedAt;
  private Long lastAccessedAt;
  private Long expiresAt;
  private Long idleExpiresAt;
  private String userAgent;
  private SessionLocation location;

  @JsonIgnore
  public boolean isExpired(long now) {
    return status == SessionStatus.EXPIRED
        || status == SessionStatus.REVOKED
        || (expiresAt != null && expiresAt <= now)
        || (idleExpiresAt != null && idleExpiresAt <= now);
  }

  /**
   * The view a user sees of their own session: device details only, never tokens or state. Its id
   * is {@link #publicHandle()}, because the session id is the session cookie, which refresh accepts
   * as its only credential.
   */
  public ActiveSession toActiveSession(String currentSessionId) {
    UserAgentDescription device = UserAgentDescription.of(userAgent);
    return new ActiveSession()
        .withId(publicHandle())
        .withProvider(provider)
        .withCreatedAt(createdAt)
        .withLastAccessedAt(lastAccessedAt)
        .withExpiresAt(expiresAt)
        .withUserAgent(userAgent)
        .withBrowser(device.browser())
        .withOs(device.os())
        .withDeviceType(device.deviceType())
        .withLocation(location)
        .withCurrent(id.equals(currentSessionId));
  }

  /**
   * A stable, one-way handle for this session that is safe to show and to revoke by
   * (ADR:2026-12-01-active-sessions-are-identified-by-a-hash-of-the-session-id).
   */
  @JsonIgnore
  public String publicHandle() {
    return DigestUtils.sha256Hex(id);
  }

  @JsonIgnore
  public boolean hasStaleRefreshLease(long now) {
    return status == SessionStatus.REFRESHING
        && refreshLeaseUntil != null
        && refreshLeaseUntil <= now;
  }

  /**
   * Lombok fills in this builder. It is declared so javadoc, which runs no annotation processors,
   * can resolve method signatures that name it; without it the {@code release} build fails.
   */
  public static class UserSessionBuilder {}
}
