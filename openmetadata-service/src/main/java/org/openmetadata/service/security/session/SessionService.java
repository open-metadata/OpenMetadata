package org.openmetadata.service.security.session;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.dropwizard.lifecycle.Managed;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.fernet.Fernet;

@Slf4j
public class SessionService implements Managed {
  public static final String NO_ACTIVE_SESSION = "No active session";
  public static final String SESSION_REVOKED = "Session revoked";
  private static final int PENDING_SESSION_TIMEOUT_SECONDS = 10 * 60;
  private static final long REFRESH_LEASE_MILLIS = 15_000L;
  private static final long CLEANUP_INTERVAL_MINUTES = 15L;
  private static final long CLEANUP_RETENTION_MILLIS = TimeUnit.DAYS.toMillis(7);
  private static final int CLEANUP_BATCH_SIZE = 1_000;
  private static final int DEFAULT_MAX_ACTIVE_SESSIONS_PER_USER = 5;
  private static final int SESSION_LIMIT_RETRIES = 3;
  private static final int SESSION_LIMIT_MAX_ITERATIONS = 20;
  private static final int SESSION_LIMIT_LOOKUP_MULTIPLIER = 4;
  private static final long SESSION_ACCESS_UPDATE_INTERVAL_MILLIS = TimeUnit.MINUTES.toMillis(5);
  private static final List<SessionStatus> REVOCABLE_STATUSES =
      List.of(SessionStatus.ACTIVE, SessionStatus.REFRESHING);

  private volatile AuthenticationConfiguration authConfig;
  private final SessionStore repository;
  private final Cache<String, UserSession> cache;
  private final ScheduledExecutorService scheduler;
  private final AtomicBoolean started = new AtomicBoolean(false);
  private final AtomicBoolean lowIdleTimeoutLogged = new AtomicBoolean(false);
  // Notified once per local revocation with the revoked session. Listeners include
  // WebSocketManager (closes active sockets for the user) and SessionRevocationBroadcaster
  // (republishes to Redis so other pods do the same). Failures in a listener are logged and
  // do not block the revocation result.
  private final List<Consumer<UserSession>> revocationListeners = new CopyOnWriteArrayList<>();

  /**
   * What a sign-in or a refresh learned about the identity provider's side of a confidential OIDC
   * session. Renewal times are epoch millis by which a refresh has to renew the provider's tokens.
   */
  public sealed interface ProviderTokenUpdate {
    ProviderTokenUpdate NONE = new None();

    /** The session keeps the provider refresh token and renewal time it already has. */
    record None() implements ProviderTokenUpdate {}

    /** The provider refresh token stays; only the next renewal moves. */
    record Rescheduled(long renewalDueAt) implements ProviderTokenUpdate {}

    /** A provider refresh token to store, persisted encrypted, replacing any the session had. */
    record Replaced(String refreshToken, long renewalDueAt) implements ProviderTokenUpdate {
      public Replaced {
        Objects.requireNonNull(refreshToken, "refreshToken");
      }
    }
  }

  public SessionService(AuthenticationConfiguration authConfig) {
    this(authConfig, SessionStoreFactory.create());
  }

  public SessionService(AuthenticationConfiguration authConfig, SessionStore store) {
    this(
        authConfig,
        store,
        Caffeine.newBuilder().maximumSize(10_000).expireAfterAccess(10, TimeUnit.SECONDS).build(),
        Executors.newSingleThreadScheduledExecutor(
            runnable ->
                Thread.ofPlatform().name("om-session-cleanup").daemon(true).unstarted(runnable)));
  }

  SessionService(
      AuthenticationConfiguration authConfig,
      SessionStore repository,
      Cache<String, UserSession> cache,
      ScheduledExecutorService scheduler) {
    this.authConfig = authConfig;
    this.repository = repository;
    this.cache = cache;
    this.scheduler = scheduler;
  }

  public void updateConfiguration(AuthenticationConfiguration authConfig) {
    this.authConfig = authConfig;
    lowIdleTimeoutLogged.set(false);
  }

  /**
   * Register a callback fired on each successful local revocation. Idempotent — registering the same
   * listener twice is allowed but harmless.
   */
  public void registerRevocationListener(Consumer<UserSession> listener) {
    if (listener != null && !revocationListeners.contains(listener)) {
      revocationListeners.add(listener);
    }
  }

  private void notifyRevocation(UserSession session) {
    if (session == null || session.getUserId() == null) {
      return;
    }
    for (Consumer<UserSession> listener : revocationListeners) {
      try {
        listener.accept(session);
      } catch (Exception e) {
        LOG.warn(
            "Session revocation listener failed for session {}", truncateId(session.getId()), e);
      }
    }
  }

  @Override
  public void start() {
    if (!started.compareAndSet(false, true)) {
      return;
    }
    scheduler.scheduleWithFixedDelay(
        this::runCleanupSafely,
        CLEANUP_INTERVAL_MINUTES,
        CLEANUP_INTERVAL_MINUTES,
        TimeUnit.MINUTES);
  }

  @Override
  public void stop() {
    if (!started.compareAndSet(true, false)) {
      return;
    }
    scheduler.shutdownNow();
  }

  public UserSession createActiveSession(
      jakarta.servlet.http.HttpServletRequest request,
      jakarta.servlet.http.HttpServletResponse response,
      String provider,
      User user,
      String omRefreshToken) {
    long now = System.currentTimeMillis();
    int sessionExpirySeconds = getSessionExpirySeconds();
    long expiresAt = now + TimeUnit.SECONDS.toMillis(sessionExpirySeconds);
    SessionDeviceDetails device = SessionDeviceDetails.fromRequest(request);
    UserSession session =
        UserSession.builder()
            .id(SessionIdGenerator.newSessionId())
            .type(SessionType.AUTH)
            .provider(provider)
            .status(SessionStatus.ACTIVE)
            .userId(user.getId().toString())
            .username(user.getName())
            .email(user.getEmail())
            .omRefreshToken(encryptIfPresent(omRefreshToken))
            .userAgent(device.userAgent())
            .location(device.location())
            .version(0L)
            .createdAt(now)
            .updatedAt(now)
            .lastAccessedAt(now)
            .expiresAt(expiresAt)
            .idleExpiresAt(expiresAt)
            .build();
    repository.create(session);
    cache.put(session.getId(), session);
    applySessionLimit(user.getId().toString(), session.getId());
    SessionCookieUtil.writeSessionCookie(
        request, response, authConfig, session.getId(), sessionExpirySeconds);
    return session;
  }

  public UserSession createPendingSession(
      jakarta.servlet.http.HttpServletRequest request,
      jakarta.servlet.http.HttpServletResponse response,
      String provider,
      String redirectUri,
      String state,
      String nonce,
      String pkceVerifier) {
    long now = System.currentTimeMillis();
    long pendingExpiry = now + TimeUnit.SECONDS.toMillis(PENDING_SESSION_TIMEOUT_SECONDS);
    UserSession session =
        UserSession.builder()
            .id(SessionIdGenerator.newSessionId())
            .type(SessionType.AUTH)
            .provider(provider)
            .status(SessionStatus.PENDING)
            .redirectUri(redirectUri)
            .state(state)
            .nonce(nonce)
            .pkceVerifier(pkceVerifier)
            .version(0L)
            .createdAt(now)
            .updatedAt(now)
            .lastAccessedAt(now)
            .expiresAt(pendingExpiry)
            .idleExpiresAt(pendingExpiry)
            .build();
    repository.create(session);
    cache.put(session.getId(), session);
    SessionCookieUtil.writeSessionCookie(
        request, response, authConfig, session.getId(), PENDING_SESSION_TIMEOUT_SECONDS);
    return session;
  }

  public Optional<UserSession> activatePendingSession(
      jakarta.servlet.http.HttpServletRequest request,
      jakarta.servlet.http.HttpServletResponse response,
      UserSession pendingSession,
      User user,
      String omRefreshToken,
      ProviderTokenUpdate providerTokens) {
    long now = System.currentTimeMillis();
    long expectedVersion = safeVersion(pendingSession);

    // Expire the pending session to prevent reuse (session fixation defense)
    UserSession expired =
        pendingSession.toBuilder()
            .status(SessionStatus.EXPIRED)
            .version(expectedVersion + 1)
            .build();
    if (!repository.updateIfVersion(expired, expectedVersion)) {
      LOG.warn(
          "Failed to expire pending session {} during activation due to concurrent modification; refusing to issue an active session",
          truncateId(pendingSession.getId()));
      cache.invalidate(pendingSession.getId());
      SessionCookieUtil.clearSessionCookie(request, response, authConfig);
      return Optional.empty();
    }
    cache.invalidate(pendingSession.getId());

    int sessionExpirySeconds = getSessionExpirySeconds();
    long expiresAt = now + TimeUnit.SECONDS.toMillis(sessionExpirySeconds);
    String newSessionId = SessionIdGenerator.newSessionId();
    SessionDeviceDetails device = SessionDeviceDetails.fromRequest(request);
    UserSession.UserSessionBuilder activatedBuilder =
        UserSession.builder()
            .id(newSessionId)
            .type(pendingSession.getType())
            .provider(pendingSession.getProvider())
            .status(SessionStatus.ACTIVE)
            .userId(user.getId().toString())
            .username(user.getName())
            .email(user.getEmail())
            .omRefreshToken(encryptIfPresent(omRefreshToken))
            .redirectUri(pendingSession.getRedirectUri())
            .userAgent(device.userAgent())
            .location(device.location())
            .lastAccessedAt(now)
            .createdAt(now)
            .updatedAt(now)
            .expiresAt(expiresAt)
            .idleExpiresAt(expiresAt)
            .version(0L);
    UserSession activated = withProviderTokens(activatedBuilder, providerTokens).build();
    repository.create(activated);
    cache.put(activated.getId(), activated);
    applySessionLimit(user.getId().toString(), activated.getId());
    SessionCookieUtil.writeSessionCookie(
        request, response, authConfig, activated.getId(), sessionExpirySeconds);
    return Optional.of(activated);
  }

  public Optional<UserSession> getSession(jakarta.servlet.http.HttpServletRequest request) {
    return SessionCookieUtil.getSessionId(request).flatMap(this::getSessionById);
  }

  /**
   * Why a refresh found no active session behind the request's session cookie. A session revoked on
   * purpose (the per-user session cap, an administrator, a logout) must not be signed straight back
   * in: under the cap, the new session would evict another one.
   */
  public String describeMissingSession(jakarta.servlet.http.HttpServletRequest request) {
    boolean isRevoked =
        getSession(request)
            .map(session -> session.getStatus() == SessionStatus.REVOKED)
            .orElse(false);
    return isRevoked ? SESSION_REVOKED : NO_ACTIVE_SESSION;
  }

  public Optional<UserSession> getPendingSession(
      jakarta.servlet.http.HttpServletRequest request,
      jakarta.servlet.http.HttpServletResponse response) {
    Optional<UserSession> session = getSession(request);
    if (session.isEmpty()) {
      SessionCookieUtil.clearSessionCookie(request, response, authConfig);
      return Optional.empty();
    }

    UserSession userSession = session.get();
    if (userSession.getStatus() != SessionStatus.PENDING || userSession.isExpired(now())) {
      expireIfNecessary(userSession);
      SessionCookieUtil.clearSessionCookie(request, response, authConfig);
      return Optional.empty();
    }
    return Optional.of(userSession);
  }

  /**
   * Resolves a {@code PENDING} session directly by its id, independent of the {@code OM_SESSION}
   * cookie. The SAML callback uses this because the pending-session id arrives in the SAML {@code
   * RelayState} (POST body) — the cross-site IdP POST drops a {@code SameSite=Lax} cookie. Returns
   * empty for malformed ids and for unknown, non-pending, or expired sessions.
   */
  public Optional<UserSession> getPendingSessionById(String sessionId) {
    Optional<UserSession> result = Optional.empty();
    if (SessionCookieUtil.isValidSessionId(sessionId)) {
      UserSession userSession = getSessionById(sessionId).orElse(null);
      if (userSession != null) {
        if (userSession.getStatus() == SessionStatus.PENDING && !userSession.isExpired(now())) {
          result = Optional.of(userSession);
        } else {
          expireIfNecessary(userSession);
        }
      }
    }
    return result;
  }

  /**
   * Stores what a pending login must later match, such as the id of the SAML request sent to the
   * identity provider. Loses to any concurrent change of the session, and then returns empty.
   */
  public Optional<UserSession> recordPendingState(UserSession pendingSession, String state) {
    return updatePendingSession(pendingSession, builder -> builder.state(state));
  }

  /**
   * Attaches the account an identity provider vouched for to a pending login and returns the
   * one-time code that completes it. The code goes back only to the browser that delivered the
   * answer, and completing the login takes it together with the cookie of the browser that started
   * the login, so only a browser that did both completes it. Only the code's hash is stored. The
   * state it matched is cleared, so one answer is used once.
   */
  public Optional<String> recordPendingUser(UserSession pendingSession, User user) {
    String completionCode = SessionIdGenerator.newSessionId();
    return updatePendingSession(
            pendingSession,
            builder ->
                builder
                    .state(null)
                    .nonce(completionCodeHash(completionCode))
                    .userId(user.getId().toString())
                    .username(user.getName())
                    .email(user.getEmail()))
        .map(recorded -> completionCode);
  }

  /** Whether {@code code} is the one-time code {@link #recordPendingUser} issued for the login. */
  public boolean isCompletionCode(UserSession pendingSession, String code) {
    String stored = pendingSession.getNonce();
    return !nullOrEmpty(stored)
        && !nullOrEmpty(code)
        && MessageDigest.isEqual(
            stored.getBytes(StandardCharsets.UTF_8),
            completionCodeHash(code).getBytes(StandardCharsets.UTF_8));
  }

  private static String completionCodeHash(String code) {
    return DigestUtils.sha256Hex(code);
  }

  private Optional<UserSession> updatePendingSession(
      UserSession pendingSession, UnaryOperator<UserSession.UserSessionBuilder> change) {
    long expectedVersion = safeVersion(pendingSession);
    UserSession updated =
        change
            .apply(pendingSession.toBuilder())
            .updatedAt(now())
            .version(expectedVersion + 1)
            .build();
    if (!repository.updateIfVersion(updated, expectedVersion)) {
      cache.invalidate(pendingSession.getId());
      return Optional.empty();
    }
    cache.put(updated.getId(), updated);
    return Optional.of(updated);
  }

  public Optional<UserSession> getActiveSession(
      jakarta.servlet.http.HttpServletRequest request,
      jakarta.servlet.http.HttpServletResponse response) {
    Optional<UserSession> session =
        SessionCookieUtil.getSessionId(request).flatMap(this::reloadSession);
    if (session.isEmpty()) {
      SessionCookieUtil.clearSessionCookie(request, response, authConfig);
      return Optional.empty();
    }
    UserSession userSession = session.get();
    if (userSession.getStatus() != SessionStatus.ACTIVE || userSession.isExpired(now())) {
      expireIfNecessary(userSession);
      SessionCookieUtil.clearSessionCookie(request, response, authConfig);
      return Optional.empty();
    }
    return Optional.of(userSession);
  }

  public Optional<UserSession> acquireRefreshLease(
      jakarta.servlet.http.HttpServletRequest request,
      jakarta.servlet.http.HttpServletResponse response) {
    Optional<UserSession> maybeSession = getSession(request);
    if (maybeSession.isEmpty()) {
      SessionCookieUtil.clearSessionCookie(request, response, authConfig);
      return Optional.empty();
    }

    UserSession current = maybeSession.get();
    if (isFromAnotherProvider(current)) {
      // Renewing it would mint a token the next request rejects as issued by a provider that is
      // no longer configured, and the browser would refresh again in a loop. Ending it sends the
      // user to sign in with the current provider.
      // ADR:2026-10-20-a-refresh-ends-sessions-issued-by-a-provider-no-longer-configured
      revokeSession(current.getId());
      SessionCookieUtil.clearSessionCookie(request, response, authConfig);
      return Optional.empty();
    }

    int maxAttempts = 5;
    for (int attempt = 0; attempt < maxAttempts && current != null; attempt++) {
      long now = now();
      if (current.getStatus() == SessionStatus.PENDING && !current.isExpired(now)) {
        // A login is in flight on this session: the cookie is written at /login but the
        // session only becomes ACTIVE at /callback. A concurrent refresh (another tab's
        // expiry timer) must not clear the cookie, or it breaks the pending login at the
        // IdP round-trip and loops the user. Report "no active session" and leave it be.
        return Optional.empty();
      }
      if (current.isExpired(now)
          || current.getStatus() == SessionStatus.REVOKED
          || current.getStatus() == SessionStatus.EXPIRED
          || current.getStatus() == SessionStatus.PENDING) {
        expireIfNecessary(current);
        SessionCookieUtil.clearSessionCookie(request, response, authConfig);
        return Optional.empty();
      }

      if (current.getStatus() == SessionStatus.REFRESHING && !current.hasStaleRefreshLease(now)) {
        UserSession refreshed = reloadSession(current.getId()).orElse(null);
        if (refreshed == null) {
          SessionCookieUtil.clearSessionCookie(request, response, authConfig);
          return Optional.empty();
        }
        if (refreshed.getStatus() == SessionStatus.REFRESHING
            && !refreshed.hasStaleRefreshLease(now)) {
          throw new SessionRefreshInProgressException(getRetryAfterMillis(refreshed, now));
        }
        current = refreshed;
        continue;
      }

      long expectedVersion = safeVersion(current);
      UserSession leased =
          current.toBuilder()
              .status(SessionStatus.REFRESHING)
              .refreshLeaseUntil(now + REFRESH_LEASE_MILLIS)
              .lastAccessedAt(now)
              .updatedAt(now)
              .idleExpiresAt(refreshedIdleExpiresAt(now, current))
              .version(expectedVersion + 1)
              .build();
      if (repository.updateIfVersion(leased, expectedVersion)) {
        cache.put(leased.getId(), leased);
        SessionCookieUtil.writeSessionCookie(
            request, response, authConfig, leased.getId(), sessionCookieMaxAgeSeconds(leased, now));
        return Optional.of(leased);
      }

      current = reloadSession(current.getId()).orElse(null);
    }

    SessionCookieUtil.clearSessionCookie(request, response, authConfig);
    return Optional.empty();
  }

  /**
   * Judged against the configuration this server runs now, so a reload applies at the next check.
   */
  public boolean isFromAnotherProvider(UserSession session) {
    AuthenticationConfiguration current = authConfig;
    return current != null
        && SessionProviders.isFromAnotherProvider(session.getProvider(), current.getProvider());
  }

  /**
   * Returns a leased session to {@code ACTIVE}. The absolute {@code expiresAt} never moves: only a
   * new sign-in starts a new session lifetime.
   *
   * @param providerTokens what a confidential OIDC refresh learned from the identity provider, or
   *     {@link ProviderTokenUpdate#NONE} when it did not contact the provider
   */
  public Optional<UserSession> completeRefresh(
      UserSession leasedSession, String omRefreshToken, ProviderTokenUpdate providerTokens) {
    long now = System.currentTimeMillis();
    long expectedVersion = safeVersion(leasedSession);
    UserSession.UserSessionBuilder refreshedBuilder =
        leasedSession.toBuilder()
            .status(SessionStatus.ACTIVE)
            .omRefreshToken(
                omRefreshToken == null
                    ? leasedSession.getOmRefreshToken()
                    : encryptIfPresent(omRefreshToken))
            .refreshLeaseUntil(null)
            .lastAccessedAt(now)
            .updatedAt(now)
            .idleExpiresAt(refreshedIdleExpiresAt(now, leasedSession))
            .version(expectedVersion + 1);
    UserSession refreshed = withProviderTokens(refreshedBuilder, providerTokens).build();
    if (!repository.updateIfVersion(refreshed, expectedVersion)) {
      return reloadSession(refreshed.getId());
    }
    cache.put(refreshed.getId(), refreshed);
    return Optional.of(refreshed);
  }

  /**
   * Best-effort release of a refresh lease back to {@code ACTIVE} when a refresh fails after the
   * lease was acquired. Without this, a transient provider/token error would leave the session
   * {@code REFRESHING} until the lease expires, making concurrent refreshes return 503 in the
   * meantime. A lost compare-and-set is ignored — another node already moved the session on, and
   * stale-lease recovery covers the rest.
   */
  public void releaseRefreshLease(UserSession leasedSession) {
    if (leasedSession == null || leasedSession.getStatus() != SessionStatus.REFRESHING) {
      return;
    }
    UserSession current = reloadSession(leasedSession.getId()).orElse(null);
    if (current == null || current.getStatus() != SessionStatus.REFRESHING) {
      return;
    }
    long now = System.currentTimeMillis();
    long expectedVersion = safeVersion(current);
    UserSession released =
        current.toBuilder()
            .status(SessionStatus.ACTIVE)
            .refreshLeaseUntil(null)
            .updatedAt(now)
            .version(expectedVersion + 1)
            .build();
    if (repository.updateIfVersion(released, expectedVersion)) {
      cache.put(released.getId(), released);
    }
  }

  public void revokeSession(
      jakarta.servlet.http.HttpServletRequest request,
      jakarta.servlet.http.HttpServletResponse response) {
    SessionCookieUtil.getSessionId(request).ifPresent(this::revokeSession);
    SessionCookieUtil.clearSessionCookie(request, response, authConfig);
  }

  public Optional<UserSession> revokeSession(String sessionId) {
    UserSession current = reloadSession(sessionId).orElse(null);
    if (current == null) {
      cache.invalidate(sessionId);
      return Optional.empty();
    }

    for (int attempt = 0; attempt < SESSION_LIMIT_RETRIES && current != null; attempt++) {
      if (current.getStatus() == SessionStatus.REVOKED
          || current.getStatus() == SessionStatus.EXPIRED) {
        cache.put(current.getId(), current);
        return Optional.of(current);
      }

      long now = System.currentTimeMillis();
      if (current.isExpired(now)) {
        expireIfNecessary(current);
        current = reloadSession(sessionId).orElse(null);
        continue;
      }

      long expectedVersion = safeVersion(current);
      UserSession revoked =
          current.toBuilder()
              .status(SessionStatus.REVOKED)
              .refreshLeaseUntil(null)
              .updatedAt(now)
              .lastAccessedAt(now)
              .version(expectedVersion + 1)
              .build();
      if (repository.updateIfVersion(revoked, expectedVersion)) {
        cache.put(revoked.getId(), revoked);
        notifyRevocation(revoked);
        return Optional.of(revoked);
      }

      current = reloadSession(sessionId).orElse(null);
    }

    if (current == null) {
      cache.invalidate(sessionId);
      return Optional.empty();
    }
    LOG.error(
        "Failed to revoke session {}... after {} attempts",
        truncateId(sessionId),
        SESSION_LIMIT_RETRIES);
    cache.put(current.getId(), current);
    return Optional.of(current);
  }

  public Optional<UserSession> getSessionById(String sessionId) {
    UserSession cachedSession = cache.getIfPresent(sessionId);
    if (cachedSession != null) {
      return Optional.of(cachedSession);
    }

    return reloadSession(sessionId);
  }

  public Optional<UserSession> getFreshSessionById(String sessionId) {
    return reloadSession(sessionId);
  }

  public Optional<UserSession> recordSessionAccess(UserSession session) {
    if (session == null) {
      return Optional.empty();
    }

    long now = now();
    if (session.getStatus() != SessionStatus.ACTIVE || session.isExpired(now)) {
      expireIfNecessary(session);
      return Optional.empty();
    }
    if (!shouldRecordSessionAccess(session, now)) {
      return Optional.of(session);
    }

    long expectedVersion = safeVersion(session);
    UserSession accessed =
        session.toBuilder()
            .lastAccessedAt(now)
            .updatedAt(now)
            .idleExpiresAt(refreshedIdleExpiresAt(now, session))
            .version(expectedVersion + 1)
            .build();
    if (repository.updateIfVersion(accessed, expectedVersion)) {
      cache.put(accessed.getId(), accessed);
      return Optional.of(accessed);
    }
    return reloadSession(session.getId());
  }

  private boolean shouldRecordSessionAccess(UserSession session, long now) {
    Long lastAccessedAt = session.getLastAccessedAt();
    if (lastAccessedAt == null || now - lastAccessedAt >= SESSION_ACCESS_UPDATE_INTERVAL_MILLIS) {
      return true;
    }
    Long idleExpiresAt = session.getIdleExpiresAt();
    return idleExpiresAt != null && idleExpiresAt - now <= SESSION_ACCESS_UPDATE_INTERVAL_MILLIS;
  }

  public String decryptProviderRefreshToken(UserSession session) {
    if (nullOrEmpty(session.getProviderRefreshToken())) {
      return null;
    }
    return Fernet.getInstance().decryptIfApplies(session.getProviderRefreshToken());
  }

  public String decryptOmRefreshToken(UserSession session) {
    if (nullOrEmpty(session.getOmRefreshToken())) {
      return null;
    }
    return Fernet.getInstance().decryptIfApplies(session.getOmRefreshToken());
  }

  public void runCleanupOnce() {
    long now = now();
    expireSessionsInBatches(now);
    pruneSessionsInBatches(now - CLEANUP_RETENTION_MILLIS);
  }

  private void runCleanupSafely() {
    try {
      runCleanupOnce();
    } catch (Exception e) {
      LOG.warn("Failed to run session cleanup", e);
    }
  }

  private void applySessionLimit(String userId, String currentSessionId) {
    int maxActiveSessionsPerUser = getMaxActiveSessionsPerUser();
    int sessionLookupLimit = sessionLookupLimit(maxActiveSessionsPerUser);
    for (int attempt = 0; attempt < SESSION_LIMIT_MAX_ITERATIONS; attempt++) {
      List<UserSession> sessions =
          new ArrayList<>(
              repository.findByUserIdAndStatus(userId, SessionStatus.ACTIVE, sessionLookupLimit));
      if (sessions.size() <= maxActiveSessionsPerUser) {
        return;
      }

      List<UserSession> sessionsToRevoke =
          sessions.stream()
              .filter(session -> !currentSessionId.equals(session.getId()))
              .sorted(
                  Comparator.comparing(
                      session ->
                          session.getLastAccessedAt() == null ? 0L : session.getLastAccessedAt()))
              .limit(Math.max(0, sessions.size() - maxActiveSessionsPerUser))
              .toList();
      if (sessionsToRevoke.isEmpty()) {
        return;
      }

      sessionsToRevoke.forEach(
          session -> {
            revokeSession(session.getId());
            cache.invalidate(session.getId());
          });
    }
    LOG.warn("Unable to enforce active session limit for user {}", userId);
  }

  private int getMaxActiveSessionsPerUser() {
    Integer configuredLimit = authConfig == null ? null : authConfig.getMaxActiveSessionsPerUser();
    return configuredLimit != null && configuredLimit >= 1
        ? configuredLimit
        : DEFAULT_MAX_ACTIVE_SESSIONS_PER_USER;
  }

  /**
   * Revokes every revocable session for a user. Called when the user is deleted (soft or hard) or
   * otherwise off-boarded — without it a soft-deleted user keeps API access until their token
   * expires. Bounded: each pass reads at most {@link #CLEANUP_BATCH_SIZE} sessions per status and the
   * loop is capped, so a user with a pathological session count degrades rather than spinning.
   */
  public int revokeSessionsForUser(String userId) {
    int revoked = 0;
    if (!nullOrEmpty(userId)) {
      java.util.Set<String> previousBatchIds = java.util.Collections.emptySet();
      for (int attempt = 0; attempt < SESSION_LIMIT_MAX_ITERATIONS; attempt++) {
        List<UserSession> sessions = findRevocableSessions(userId);
        if (sessions.isEmpty()) {
          break;
        }
        java.util.Set<String> currentBatchIds =
            sessions.stream().map(UserSession::getId).collect(java.util.stream.Collectors.toSet());
        // A revoke that loses every compare-and-set leaves the session where it was, so the next
        // pass
        // reads the same batch back. Stop instead of burning every remaining pass on rows that will
        // not move; the cleanup sweep expires them at their timeout.
        if (currentBatchIds.equals(previousBatchIds)) {
          LOG.warn(
              "Unable to revoke {} session(s) for user {}; leaving them to session cleanup",
              currentBatchIds.size(),
              userId);
          break;
        }
        for (UserSession session : sessions) {
          if (revokeSession(session.getId()).filter(SessionService::isTerminal).isPresent()) {
            revoked++;
          }
        }
        previousBatchIds = currentBatchIds;
      }
    }
    return revoked;
  }

  /** The user's live sign-in sessions, most recently used first. MCP sessions are not listed. */
  public List<UserSession> listActiveSessions(String userId) {
    long now = now();
    return findRevocableSessions(userId).stream()
        .filter(session -> session.getType() == SessionType.AUTH && !session.isExpired(now))
        .sorted(Comparator.comparing(SessionService::lastAccessedOrZero).reversed())
        .toList();
  }

  /**
   * Revokes one of the user's own live sessions, found by its {@link UserSession#publicHandle()}.
   * Returns {@code false} when none of the user's sessions has that handle, so callers cannot tell a
   * stranger's session from a missing one, or when the revoke did not take effect.
   */
  public boolean revokeUserSession(String userId, String publicHandle) {
    Optional<UserSession> ownSession =
        nullOrEmpty(publicHandle)
            ? Optional.empty()
            : listActiveSessions(userId).stream()
                .filter(session -> publicHandle.equals(session.publicHandle()))
                .findFirst();
    return ownSession
        .flatMap(session -> revokeSession(session.getId()))
        .filter(SessionService::isTerminal)
        .isPresent();
  }

  /** Signs the user out everywhere except {@code keepSessionId}, which may be null. */
  public int revokeOtherSessions(String userId, String keepSessionId) {
    int revoked = 0;
    for (UserSession session : listActiveSessions(userId)) {
      boolean isOther = !session.getId().equals(keepSessionId);
      if (isOther
          && revokeSession(session.getId()).filter(SessionService::isTerminal).isPresent()) {
        revoked++;
      }
    }
    return revoked;
  }

  private static long lastAccessedOrZero(UserSession session) {
    return session.getLastAccessedAt() == null ? 0L : session.getLastAccessedAt();
  }

  /**
   * {@code REFRESHING} has to be included, not just {@code ACTIVE}: a session mid-refresh holds a
   * lease and is invisible to an ACTIVE-only lookup, and {@code completeRefresh} /
   * {@link #releaseRefreshLease} put it back to {@code ACTIVE} afterwards — so a user deleted inside
   * that window would keep a live session. {@code PENDING} is not revocable by user because a login
   * in flight has no user attached yet ({@code createPendingSession} sets no {@code userId}).
   */
  private List<UserSession> findRevocableSessions(String userId) {
    List<UserSession> sessions = new ArrayList<>();
    for (SessionStatus status : REVOCABLE_STATUSES) {
      sessions.addAll(repository.findByUserIdAndStatus(userId, status, CLEANUP_BATCH_SIZE));
    }
    return sessions;
  }

  private static boolean isTerminal(UserSession session) {
    return session.getStatus() == SessionStatus.REVOKED
        || session.getStatus() == SessionStatus.EXPIRED;
  }

  private int sessionLookupLimit(int maxActiveSessionsPerUser) {
    long lookupLimit = (long) maxActiveSessionsPerUser * SESSION_LIMIT_LOOKUP_MULTIPLIER;
    return lookupLimit > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) lookupLimit;
  }

  private void expireSessionsInBatches(long now) {
    int maxIterations = 100;
    java.util.Set<String> previousBatchIds = java.util.Collections.emptySet();
    for (int i = 0; i < maxIterations; i++) {
      List<UserSession> sessions = repository.findSessionsToExpire(now, CLEANUP_BATCH_SIZE);
      if (sessions.isEmpty()) {
        return;
      }
      java.util.Set<String> currentBatchIds =
          sessions.stream().map(UserSession::getId).collect(java.util.stream.Collectors.toSet());
      if (currentBatchIds.equals(previousBatchIds)) {
        LOG.warn(
            "expireSessionsInBatches making no progress on {} sessions; aborting to avoid loop",
            currentBatchIds.size());
        return;
      }
      sessions.forEach(this::expireIfNecessary);
      if (sessions.size() < CLEANUP_BATCH_SIZE) {
        return;
      }
      previousBatchIds = currentBatchIds;
    }
    LOG.warn("expireSessionsInBatches reached maximum iterations ({})", maxIterations);
  }

  private Optional<UserSession> reloadSession(String sessionId) {
    Optional<UserSession> session = repository.findById(sessionId);
    if (session.isPresent()) {
      cache.put(session.get().getId(), session.get());
    } else {
      cache.invalidate(sessionId);
    }
    return session;
  }

  private long getRetryAfterMillis(UserSession session, long now) {
    if (session.getRefreshLeaseUntil() == null) {
      return REFRESH_LEASE_MILLIS;
    }
    return Math.max(1L, session.getRefreshLeaseUntil() - now);
  }

  private void pruneSessionsInBatches(long cutoff) {
    int maxIterations = 100;
    for (int i = 0; i < maxIterations; i++) {
      List<UserSession> sessions = repository.findSessionsToPrune(cutoff, CLEANUP_BATCH_SIZE);
      if (sessions.isEmpty()) {
        return;
      }
      List<String> ids = sessions.stream().map(UserSession::getId).toList();
      int deleted = repository.deleteByIds(ids);
      ids.forEach(cache::invalidate);
      LOG.debug("Pruned {} sessions in batch", deleted);
      if (sessions.size() < CLEANUP_BATCH_SIZE) {
        return;
      }
    }
    LOG.warn("pruneSessionsInBatches reached maximum iterations ({})", maxIterations);
  }

  private void expireIfNecessary(UserSession session) {
    long now = System.currentTimeMillis();
    if (!session.isExpired(now) || session.getStatus() == SessionStatus.REVOKED) {
      return;
    }

    long expectedVersion = safeVersion(session);
    UserSession expired =
        session.toBuilder()
            .status(SessionStatus.EXPIRED)
            .refreshLeaseUntil(null)
            .updatedAt(now)
            .version(expectedVersion + 1)
            .build();
    if (repository.updateIfVersion(expired, expectedVersion)) {
      cache.put(expired.getId(), expired);
    } else {
      repository.findById(session.getId()).ifPresent(value -> cache.put(value.getId(), value));
    }
  }

  private UserSession.UserSessionBuilder withProviderTokens(
      UserSession.UserSessionBuilder builder, ProviderTokenUpdate providerTokens) {
    return switch (providerTokens) {
      case ProviderTokenUpdate.None none -> builder;
      case ProviderTokenUpdate.Rescheduled rescheduled -> builder.providerRenewalDueAt(
          rescheduled.renewalDueAt());
      case ProviderTokenUpdate.Replaced replaced -> builder
          .providerRefreshToken(encryptIfPresent(replaced.refreshToken()))
          .providerRenewalDueAt(replaced.renewalDueAt());
    };
  }

  private String encryptIfPresent(String value) {
    if (nullOrEmpty(value)) {
      return null;
    }
    Fernet fernet = Fernet.getInstance();
    if (!fernet.isKeyDefined()) {
      throw new IllegalStateException(
          "Fernet encryption key is not configured; refresh tokens cannot be persisted without "
              + "encryption. Configure fernetConfiguration.fernetKey before enabling session "
              + "storage.");
    }
    try {
      return fernet.encryptIfApplies(value);
    } catch (Exception e) {
      throw new IllegalStateException(
          "Fernet encryption failed while persisting a session refresh token", e);
    }
  }

  private int getSessionExpirySeconds() {
    Integer configuredSessionExpiry =
        SessionTimeoutResolver.getConfiguredSessionExpirySeconds(authConfig);
    if (configuredSessionExpiry != null) {
      if (configuredSessionExpiry >= SessionTimeoutResolver.MIN_SESSION_EXPIRY_SECONDS) {
        return configuredSessionExpiry;
      }
      if (lowIdleTimeoutLogged.compareAndSet(false, true)) {
        LOG.warn(
            "Configured sessionExpiry {} is below the supported minimum {}. Falling back to {} seconds.",
            configuredSessionExpiry,
            SessionTimeoutResolver.MIN_SESSION_EXPIRY_SECONDS,
            SessionTimeoutResolver.DEFAULT_SESSION_EXPIRY_SECONDS);
      }
    }
    return SessionTimeoutResolver.DEFAULT_SESSION_EXPIRY_SECONDS;
  }

  private long refreshedIdleExpiresAt(long now, UserSession session) {
    long idleExpiresAt = now + TimeUnit.SECONDS.toMillis(getSessionExpirySeconds());
    return session.getExpiresAt() == null
        ? idleExpiresAt
        : Math.min(idleExpiresAt, session.getExpiresAt());
  }

  private int sessionCookieMaxAgeSeconds(UserSession session, long now) {
    long effectiveExpiresAt = Long.MAX_VALUE;
    if (session.getExpiresAt() != null) {
      effectiveExpiresAt = Math.min(effectiveExpiresAt, session.getExpiresAt());
    }
    if (session.getIdleExpiresAt() != null) {
      effectiveExpiresAt = Math.min(effectiveExpiresAt, session.getIdleExpiresAt());
    }
    if (effectiveExpiresAt == Long.MAX_VALUE) {
      return getSessionExpirySeconds();
    }
    long maxAgeSeconds = TimeUnit.MILLISECONDS.toSeconds(Math.max(0L, effectiveExpiresAt - now));
    return maxAgeSeconds > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) maxAgeSeconds;
  }

  private long safeVersion(UserSession session) {
    return session.getVersion() == null ? 0L : session.getVersion();
  }

  private long now() {
    return System.currentTimeMillis();
  }

  public static String truncateId(String sessionId) {
    if (sessionId == null || sessionId.length() <= 8) {
      return sessionId;
    }
    return sessionId.substring(0, 8) + "...";
  }
}
