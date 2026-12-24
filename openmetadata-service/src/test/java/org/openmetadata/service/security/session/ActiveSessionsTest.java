package org.openmetadata.service.security.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.auth.ActiveSession;
import org.openmetadata.schema.auth.SessionDeviceType;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.fernet.Fernet;

class ActiveSessionsTest {

  private static final String FIREFOX_ON_LINUX =
      "Mozilla/5.0 (X11; Ubuntu; Linux x86_64; rv:133.0) Gecko/20100101 Firefox/133.0";
  private static final String FERNET_KEY = "jJ/9sz0g0OHxsfxOoSfdFdmk3ysNmPRnH3TUAbz3IHA=";

  private final InMemorySessionStore store = new InMemorySessionStore();
  private SessionService sessionService;

  @BeforeEach
  void setUp() {
    Fernet.getInstance().setFernetKey(FERNET_KEY);
    sessionService =
        new SessionService(
            new AuthenticationConfiguration(),
            store,
            Caffeine.newBuilder().maximumSize(100).build(),
            mock(ScheduledExecutorService.class));
  }

  @AfterEach
  void tearDown() {
    Fernet.getInstance().setFernetKey((String) null);
  }

  @Test
  void loginStoresDeviceDetailsAndListsThemWithoutSecrets() {
    User user = newUser();

    UserSession session =
        login(
            user,
            Map.of("User-Agent", FIREFOX_ON_LINUX, "CF-IPCity", "Pune", "CF-IPCountry", "IN"));

    List<UserSession> sessions = sessionService.listActiveSessions(user.getId().toString());
    assertEquals(1, sessions.size());
    ActiveSession view = sessions.getFirst().toActiveSession(session.getId());
    assertEquals(FIREFOX_ON_LINUX, view.getUserAgent());
    assertEquals("Firefox", view.getBrowser());
    assertEquals("Linux", view.getOs());
    assertEquals(SessionDeviceType.DESKTOP, view.getDeviceType());
    assertEquals("Pune", view.getLocation().getCity());
    assertEquals("IN", view.getLocation().getCountry());
    assertTrue(view.getCurrent());
    assertEquals("basic", view.getProvider());
  }

  @Test
  void theUsersViewNeverCarriesTheSessionCookie() {
    User user = newUser();
    UserSession session = login(user, Map.of());

    ActiveSession view = session.toActiveSession(session.getId());

    assertNotEquals(session.getId(), view.getId());
    assertEquals(session.publicHandle(), view.getId());
    assertEquals(view.getId(), session.publicHandle(), "the handle is stable");
    assertTrue(view.getCurrent());
  }

  @Test
  void listsOnlyTheUsersLiveSessions() {
    User user = newUser();
    UserSession kept = login(user, Map.of());
    UserSession revoked = login(user, Map.of());
    login(newUser(), Map.of());
    sessionService.revokeSession(revoked.getId());

    List<String> ids =
        sessionService.listActiveSessions(user.getId().toString()).stream()
            .map(UserSession::getId)
            .toList();

    assertEquals(List.of(kept.getId()), ids);
  }

  @Test
  void revokeUserSessionRefusesAnotherUsersSession() {
    User owner = newUser();
    UserSession session = login(owner, Map.of());

    String handle = session.publicHandle();
    assertFalse(sessionService.revokeUserSession(newUser().getId().toString(), handle));
    assertFalse(sessionService.revokeUserSession(owner.getId().toString(), "missing"));
    assertFalse(sessionService.revokeUserSession(owner.getId().toString(), null));
    // The raw session id is the cookie; it must not work as a handle.
    assertFalse(sessionService.revokeUserSession(owner.getId().toString(), session.getId()));
    assertEquals(SessionStatus.ACTIVE, store.findById(session.getId()).orElseThrow().getStatus());

    assertTrue(sessionService.revokeUserSession(owner.getId().toString(), handle));
    assertEquals(SessionStatus.REVOKED, store.findById(session.getId()).orElseThrow().getStatus());
  }

  @Test
  void revokeOtherSessionsKeepsTheCurrentOne() {
    User user = newUser();
    UserSession current = login(user, Map.of());
    login(user, Map.of());
    login(user, Map.of());

    int revoked = sessionService.revokeOtherSessions(user.getId().toString(), current.getId());

    assertEquals(2, revoked);
    assertEquals(
        List.of(current.getId()),
        sessionService.listActiveSessions(user.getId().toString()).stream()
            .map(UserSession::getId)
            .toList());
  }

  @Test
  void revokeOtherSessionsWithoutCurrentSignsOutEverywhere() {
    User user = newUser();
    login(user, Map.of());
    login(user, Map.of());

    assertEquals(2, sessionService.revokeOtherSessions(user.getId().toString(), null));
    assertTrue(sessionService.listActiveSessions(user.getId().toString()).isEmpty());
  }

  private UserSession login(User user, Map<String, String> headers) {
    HttpServletRequest request = mock(HttpServletRequest.class);
    headers.forEach((name, value) -> when(request.getHeader(name)).thenReturn(value));
    return sessionService.createActiveSession(
        request, mock(HttpServletResponse.class), "basic", user, "refresh-token");
  }

  private static User newUser() {
    UUID id = UUID.randomUUID();
    return new User().withId(id).withName("user-" + id).withEmail(id + "@example.com");
  }

  private static final class InMemorySessionStore implements SessionStore {
    private final Map<String, UserSession> sessions = new ConcurrentHashMap<>();

    @Override
    public Optional<UserSession> findById(String sessionId) {
      return Optional.ofNullable(sessions.get(sessionId));
    }

    @Override
    public List<UserSession> findByUserIdAndStatus(String userId, SessionStatus status, int limit) {
      return sessions.values().stream()
          .filter(s -> Objects.equals(userId, s.getUserId()) && status == s.getStatus())
          .sorted(Comparator.comparing(UserSession::getLastAccessedAt))
          .limit(limit)
          .toList();
    }

    @Override
    public List<UserSession> findSessionsToExpire(long now, int limit) {
      return List.of();
    }

    @Override
    public List<UserSession> findSessionsToPrune(long cutoff, int limit) {
      return List.of();
    }

    @Override
    public void create(UserSession session) {
      sessions.put(session.getId(), session);
    }

    @Override
    public synchronized boolean updateIfVersion(UserSession session, long expectedVersion) {
      UserSession current = sessions.get(session.getId());
      boolean isMatch = current != null && Objects.equals(current.getVersion(), expectedVersion);
      if (isMatch) {
        sessions.put(session.getId(), session);
      }
      return isMatch;
    }

    @Override
    public void delete(String sessionId) {
      sessions.remove(sessionId);
    }

    @Override
    public int deleteByIds(List<String> sessionIds) {
      return (int) sessionIds.stream().filter(id -> sessions.remove(id) != null).count();
    }
  }
}
