package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.LoginRequest;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * Active Sessions: a user lists their own sign-ins with device and location details, revokes one,
 * or signs out every other device. The client IP must never appear.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class ActiveSessionsIT {
  private static final String SESSIONS_PATH = "/v1/users/security/sessions";
  private static final String CLIENT_IP = "203.0.113.7";
  private static final String CHROME_ON_MAC =
      "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 Chrome/131.0 Safari/537.36";
  private static final String SAFARI_ON_IPHONE =
      "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 Version/17.5"
          + " Mobile/15E148 Safari/604.1";

  @Test
  void listsSessionsWithDeviceAndLocationButNoIp(TestNamespace ns) throws Exception {
    String password = passwordFor(ns);
    User user = createUser(ns, password);
    SignIn laptop =
        signIn(user, password, Map.of("User-Agent", CHROME_ON_MAC, "CF-IPCountry", "IN"));
    signIn(user, password, Map.of("User-Agent", SAFARI_ON_IPHONE, "X-Geo-City", "Berlin"));

    HttpResponse<String> response = send(laptop, "GET", SESSIONS_PATH);

    assertEquals(200, response.statusCode(), response.body());
    assertFalse(response.body().contains(CLIENT_IP), response.body());
    List<JsonNode> sessions = sessionsIn(response);
    assertEquals(2, sessions.size());
    // The phone signed in later, so it was used more recently; the caller is still listed first.
    assertTrue(sessions.getFirst().get("current").asBoolean(), response.body());
    JsonNode current = onlyCurrent(sessions);
    assertEquals(handleOf(laptop), current.get("id").asText());
    assertEquals(CHROME_ON_MAC, current.get("userAgent").asText());
    assertEquals("Chrome", current.get("browser").asText());
    assertEquals("macOS", current.get("os").asText());
    assertEquals("Desktop", current.get("deviceType").asText());
    assertEquals("IN", current.get("location").get("country").asText());
    JsonNode phone =
        sessions.stream()
            .filter(s -> "Berlin".equals(s.path("location").path("city").asText()))
            .findFirst()
            .orElseThrow();
    assertEquals("Safari", phone.get("browser").asText());
    assertEquals("iOS", phone.get("os").asText());
    assertEquals("Mobile", phone.get("deviceType").asText());
  }

  @Test
  void revokingASessionSignsThatDeviceOut(TestNamespace ns) throws Exception {
    String password = passwordFor(ns);
    User user = createUser(ns, password);
    SignIn laptop = signIn(user, password, Map.of());
    SignIn phone = signIn(user, password, Map.of());
    assertEquals(200, send(phone, "GET", SESSIONS_PATH).statusCode());

    HttpResponse<String> revoke = send(laptop, "DELETE", SESSIONS_PATH + "/" + handleOf(phone));

    assertEquals(200, revoke.statusCode(), revoke.body());
    assertEquals(List.of(handleOf(laptop)), idsIn(revoke));
    assertEquals(401, send(phone, "GET", SESSIONS_PATH).statusCode());
    // Refresh accepts the session cookie as its only credential, so it must refuse it too.
    assertEquals(401, refreshWithCookie(phone).statusCode());
    assertEquals(200, send(laptop, "GET", SESSIONS_PATH).statusCode());
  }

  @Test
  void aUserCannotRevokeSomeoneElsesSession(TestNamespace ns) throws Exception {
    String password = passwordFor(ns);
    SignIn victim = signIn(createUser(ns, "victim", password), password, Map.of());
    SignIn attacker = signIn(createUser(ns, "attacker", password), password, Map.of());

    HttpResponse<String> revoke = send(attacker, "DELETE", SESSIONS_PATH + "/" + handleOf(victim));

    assertEquals(404, revoke.statusCode(), revoke.body());
    assertEquals(200, send(victim, "GET", SESSIONS_PATH).statusCode());
  }

  @Test
  void signOutOtherDevicesKeepsOnlyTheCurrentSession(TestNamespace ns) throws Exception {
    String password = passwordFor(ns);
    User user = createUser(ns, password);
    SignIn first = signIn(user, password, Map.of());
    SignIn second = signIn(user, password, Map.of());
    SignIn current = signIn(user, password, Map.of());

    HttpResponse<String> response = send(current, "DELETE", SESSIONS_PATH);

    assertEquals(200, response.statusCode(), response.body());
    assertEquals(List.of(handleOf(current)), idsIn(response));
    assertEquals(401, send(first, "GET", SESSIONS_PATH).statusCode());
    assertEquals(401, send(second, "GET", SESSIONS_PATH).statusCode());
  }

  @Test
  void anApiClientWithoutTheCookieIsKnownByItsTokensSession(TestNamespace ns) throws Exception {
    String password = passwordFor(ns);
    User user = createUser(ns, password);
    SignIn other = signIn(user, password, Map.of());
    SignIn apiClient = signIn(user, password, Map.of());

    HttpResponse<String> list = sendBearerOnly(apiClient, "GET", SESSIONS_PATH);
    assertEquals(handleOf(apiClient), onlyCurrent(sessionsIn(list)).get("id").asText());

    HttpResponse<String> response = sendBearerOnly(apiClient, "DELETE", SESSIONS_PATH);

    assertEquals(200, response.statusCode(), response.body());
    assertEquals(List.of(handleOf(apiClient)), idsIn(response));
    assertEquals(401, send(other, "GET", SESSIONS_PATH).statusCode());
    assertEquals(200, sendBearerOnly(apiClient, "GET", SESSIONS_PATH).statusCode());
  }

  @Test
  void signingOutEverywhereIncludingHereEndsTheCallersSession(TestNamespace ns) throws Exception {
    String password = passwordFor(ns);
    User user = createUser(ns, password);
    SignIn other = signIn(user, password, Map.of());
    SignIn current = signIn(user, password, Map.of());

    HttpResponse<String> response = send(current, "DELETE", SESSIONS_PATH + "?exceptCurrent=false");

    assertEquals(200, response.statusCode(), response.body());
    assertTrue(idsIn(response).isEmpty(), response.body());
    assertEquals(401, send(current, "GET", SESSIONS_PATH).statusCode());
    assertEquals(401, send(other, "GET", SESSIONS_PATH).statusCode());
  }

  @Test
  void revokingAnUnknownSessionIsNotFound(TestNamespace ns) throws Exception {
    String password = passwordFor(ns);
    SignIn signIn = signIn(createUser(ns, password), password, Map.of());

    assertEquals(404, send(signIn, "DELETE", SESSIONS_PATH + "/does-not-exist").statusCode());
    assertEquals(200, send(signIn, "GET", SESSIONS_PATH).statusCode());
  }

  @Test
  void theListNeverRevealsASessionCookie(TestNamespace ns) throws Exception {
    String password = passwordFor(ns);
    User user = createUser(ns, password);
    SignIn laptop = signIn(user, password, Map.of());
    SignIn phone = signIn(user, password, Map.of());

    HttpResponse<String> list = send(laptop, "GET", SESSIONS_PATH);

    assertEquals(200, list.statusCode(), list.body());
    // Refresh accepts the session cookie as its only credential.
    assertFalse(list.body().contains(phone.sessionId()), list.body());
    assertFalse(list.body().contains(laptop.sessionId()), list.body());
    assertEquals(404, send(laptop, "DELETE", SESSIONS_PATH + "/" + phone.sessionId()).statusCode());
    assertEquals(200, send(phone, "GET", SESSIONS_PATH).statusCode());
  }

  @Test
  void theVerifiedTokenWinsOverAStaleCookie(TestNamespace ns) throws Exception {
    String password = passwordFor(ns);
    User user = createUser(ns, password);
    SignIn laptop = signIn(user, password, Map.of());
    SignIn phone = signIn(user, password, Map.of());
    SignIn tokenOfLaptopWithPhoneCookie = new SignIn(laptop.accessToken(), phone.sessionId());

    HttpResponse<String> response = send(tokenOfLaptopWithPhoneCookie, "DELETE", SESSIONS_PATH);

    assertEquals(200, response.statusCode(), response.body());
    assertEquals(List.of(handleOf(laptop)), idsIn(response));
    assertEquals(401, send(phone, "GET", SESSIONS_PATH).statusCode());
  }

  private record SignIn(String accessToken, String sessionId) {}

  private static SignIn signIn(User user, String password, Map<String, String> headers)
      throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(SdkClients.getServerUrl() + "/v1/auth/login"))
            .header("Content-Type", "application/json")
            .header("X-Forwarded-For", CLIENT_IP)
            .POST(HttpRequest.BodyPublishers.ofString(loginBody(user, password)));
    headers.forEach(request::header);
    HttpResponse<String> response =
        HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode(), response.body());
    String accessToken = JsonUtils.readTree(response.body()).get("accessToken").asText();
    return new SignIn(accessToken, sessionCookieOf(response));
  }

  private static String sessionCookieOf(HttpResponse<String> response) {
    return response.headers().allValues("Set-Cookie").stream()
        .filter(cookie -> cookie.startsWith("OM_SESSION="))
        .map(cookie -> cookie.substring("OM_SESSION=".length()).split(";", 2)[0])
        .findFirst()
        .orElseThrow(() -> new AssertionError("login did not set the session cookie"));
  }

  private static HttpResponse<String> refreshWithCookie(SignIn signIn) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create(SdkClients.getServerUrl() + "/v1/auth/refresh"))
                .header("Cookie", "OM_SESSION=" + signIn.sessionId())
                .POST(HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  private static HttpResponse<String> sendBearerOnly(SignIn signIn, String method, String path)
      throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create(SdkClients.getServerUrl() + path))
                .header("Authorization", "Bearer " + signIn.accessToken())
                .method(method, HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  private static HttpResponse<String> send(SignIn signIn, String method, String path)
      throws Exception {
    // A fresh client per request: a pooled connection the server already closed fails a DELETE,
    // and the JDK only retries GET and HEAD.
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create(SdkClients.getServerUrl() + path))
                .header("Authorization", "Bearer " + signIn.accessToken())
                .header("Cookie", "OM_SESSION=" + signIn.sessionId())
                .method(method, HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  /** The id a sign-in's own list gives its session: the handle used to revoke it. */
  private static String handleOf(SignIn signIn) throws Exception {
    return onlyCurrent(sessionsIn(send(signIn, "GET", SESSIONS_PATH))).get("id").asText();
  }

  private static List<JsonNode> sessionsIn(HttpResponse<String> response) {
    List<JsonNode> sessions = new ArrayList<>();
    JsonUtils.readTree(response.body()).get("data").forEach(sessions::add);
    return sessions;
  }

  private static List<String> idsIn(HttpResponse<String> response) {
    return sessionsIn(response).stream().map(session -> session.get("id").asText()).toList();
  }

  private static JsonNode onlyCurrent(List<JsonNode> sessions) {
    List<JsonNode> current = sessions.stream().filter(s -> s.get("current").asBoolean()).toList();
    assertEquals(1, current.size(), "exactly one session is the caller's");
    return current.getFirst();
  }

  private static String passwordFor(TestNamespace ns) {
    return "Sess!Passw0rd" + ns.uniqueShortId();
  }

  private static User createUser(TestNamespace ns, String password) {
    return createUser(ns, "session", password);
  }

  private static User createUser(TestNamespace ns, String prefix, String password) {
    String name = ns.shortPrefix(prefix);
    return SdkClients.adminClient()
        .users()
        .create(
            new CreateUser()
                .withName(name)
                .withEmail(name + "@example.com")
                .withPassword(password)
                .withConfirmPassword(password)
                .withCreatePasswordType(CreateUser.CreatePasswordType.ADMIN_CREATE)
                .withIsBot(false));
  }

  private static String loginBody(User user, String password) {
    return JsonUtils.pojoToJson(
        new LoginRequest()
            .withEmail(user.getEmail())
            .withPassword(
                Base64.getEncoder().encodeToString(password.getBytes(StandardCharsets.UTF_8))));
  }
}
