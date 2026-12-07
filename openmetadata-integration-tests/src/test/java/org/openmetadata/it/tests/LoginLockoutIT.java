package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.exception.CatalogExceptionMessage.INVALID_USERNAME_PASSWORD;
import static org.openmetadata.service.exception.CatalogExceptionMessage.MAX_FAILED_LOGIN_ATTEMPT;
import static org.openmetadata.service.jdbi3.UserRepository.AUTH_MECHANISM_FIELD;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.ChangePasswordRequest;
import org.openmetadata.schema.auth.LoginRequest;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.security.AuthenticationException;
import org.openmetadata.service.security.SecurityUtil;
import org.openmetadata.service.security.auth.BasicAuthenticator;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.UserUtil;

/**
 * A user who has forgotten their password has usually locked the account by the time an admin
 * resets it. The new password has to work on the very next login, whichever server serves it and
 * whichever process stored the new password.
 *
 * <p>Logins go over HTTP to the login servlet, which runs the basic authenticator. This suite's
 * server runs the {@code openmetadata} provider, whose REST password endpoints are not backed by
 * that authenticator, so the admin reset calls it in-process instead.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class LoginLockoutIT {
  private static final String WRONG_PASSWORD = "Wr0ng!Passw0rd";

  @Test
  void anAdminResetLetsALockedOutUserSignInWithTheNewPassword(TestNamespace ns) throws Exception {
    String oldPassword = "Old!Passw0rd" + ns.uniqueShortId();
    User user = createUser(ns, oldPassword);
    lockOut(user);
    assertLockedOut(user, oldPassword);

    String newPassword = "New!Passw0rd" + ns.uniqueShortId();
    adminResetsPassword(user, newPassword);

    assertEquals(200, login(user, newPassword).statusCode());
    assertEquals(401, login(user, oldPassword).statusCode());
  }

  /**
   * The sign-in page shows the server's message, so an unknown address and a wrong password must
   * read the same: anything else tells an attacker which addresses are registered.
   */
  @Test
  void anUnknownEmailAndAWrongPasswordGetTheSameAnswer(TestNamespace ns) throws Exception {
    User user = createUser(ns, "Right!Passw0rd" + ns.uniqueShortId());
    String unknownEmail = ns.shortPrefix("nobody") + "@example.com";

    HttpResponse<String> unknownAccount = postLogin(loginBody(unknownEmail, WRONG_PASSWORD));
    HttpResponse<String> wrongPassword = login(user, WRONG_PASSWORD);

    assertEquals(INVALID_USERNAME_PASSWORD, errorMessage(unknownAccount), unknownAccount.body());
    assertEquals(INVALID_USERNAME_PASSWORD, errorMessage(wrongPassword), wrongPassword.body());
    // TODO(#39930): an unknown address still gets 400, a wrong password 401, so the status leaks
    // which addresses are registered. Assert 401 for both once that is fixed.
    assertEquals(4, unknownAccount.statusCode() / 100, unknownAccount.body());
    assertEquals(401, wrongPassword.statusCode());
  }

  @Test
  void aPasswordResetOutsideTheServerLetsALockedOutUserSignIn(TestNamespace ns) throws Exception {
    String oldPassword = "Old!Passw0rd" + ns.uniqueShortId();
    User user = createUser(ns, oldPassword);
    lockOut(user);
    assertLockedOut(user, oldPassword);

    String newPassword = "New!Passw0rd" + ns.uniqueShortId();
    resetPasswordLikeTheOpsCli(user, newPassword);

    assertEquals(200, login(user, newPassword).statusCode());
  }

  @Test
  void aCorrectPasswordClearsTheFailuresBeforeIt(TestNamespace ns) throws Exception {
    String password = "Right!Passw0rd" + ns.uniqueShortId();
    User user = createUser(ns, password);

    failLogins(user, maxLoginFailAttempts() - 1);
    assertEquals(200, login(user, password).statusCode());
    failLogins(user, maxLoginFailAttempts() - 1);

    assertEquals(200, login(user, password).statusCode());
  }

  /** The MCP login form checks the lockout by address, before it loads the account. */
  @Test
  void theLockoutCheckByAddressLiftsWithANewPassword(TestNamespace ns) throws Exception {
    String oldPassword = "Old!Passw0rd" + ns.uniqueShortId();
    User user = createUser(ns, oldPassword);
    lockOut(user);
    BasicAuthenticator authenticator = basicAuthenticator();
    assertThrows(
        AuthenticationException.class, () -> authenticator.checkIfLoginBlocked(user.getEmail()));

    adminResetsPassword(user, "New!Passw0rd" + ns.uniqueShortId());

    assertDoesNotThrow(() -> authenticator.checkIfLoginBlocked(user.getEmail()));
  }

  /** An oversized body is refused before it is read, so it is not a failed attempt either. */
  @Test
  void aLoginBodyOverTheLimitIsRefusedBeforeItIsRead(TestNamespace ns) throws Exception {
    String password = "Right!Passw0rd" + ns.uniqueShortId();
    User user = createUser(ns, password);

    HttpResponse<String> response =
        postLogin(loginBody(user, password) + " ".repeat(SecurityUtil.MAX_LOGIN_BODY_BYTES));

    assertEquals(400, response.statusCode());
    assertTrue(response.body().contains("Invalid login request"), response.body());
    assertEquals(200, login(user, password).statusCode());
  }

  /**
   * A parallel burst of {@code maxLoginFailAttempts} wrong-password logins must trip the lockout
   * exactly the same way a sequential run does. Without the atomic increment in
   * {@code LoginAttemptCache.recordFailedLogin}, a concurrent burst can lose increments
   * (200 threads were observed to count as few as 24), so the counter reaches {@code
   * maxLoginFailAttempts} only after several-fold more actual guesses per window — defeating the
   * brute-force lockout. See {@code LoginAttemptCacheConcurrencyTest} for the unit-level proof;
   * this test confirms the same invariant end-to-end over HTTP against a running server.
   */
  @Test
  void aParallelBurstOfWrongPasswordsTripsTheLockoutAtExactlyMaxAttempt(TestNamespace ns)
      throws Exception {
    String password = "Right!Passw0rd" + ns.uniqueShortId();
    User user = createUser(ns, password);

    // Fire maxLoginFailAttempts wrong-password logins simultaneously, so the read→increment→write
    // race window overlaps across requests. The buggy non-atomic counter loses increments here.
    int parallel = maxLoginFailAttempts();
    ExecutorService pool = Executors.newFixedThreadPool(parallel);
    CyclicBarrier startGun = new CyclicBarrier(parallel);
    CountDownLatch done = new CountDownLatch(parallel);
    List<HttpResponse<String>> responses =
        java.util.Collections.synchronizedList(new ArrayList<>());
    Throwable[] workerFailure = new Throwable[1];
    try {
      for (int i = 0; i < parallel; i++) {
        pool.submit(
            () -> {
              try {
                startGun.await();
                responses.add(login(user, WRONG_PASSWORD));
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                captureFirst(workerFailure, e);
              } catch (Throwable t) {
                captureFirst(workerFailure, t);
              } finally {
                done.countDown();
              }
            });
      }
      assertTrue(done.await(60, TimeUnit.SECONDS), "all parallel logins must complete");
    } finally {
      pool.shutdownNow();
      assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS), "pool must terminate");
    }
    if (workerFailure[0] != null) {
      throw new AssertionError("a parallel login worker failed", workerFailure[0]);
    }

    assertEquals(parallel, responses.size(), "every parallel request must return a response");
    for (HttpResponse<String> response : responses) {
      assertEquals(401, response.statusCode(), "wrong password is rejected");
    }

    // The lockout must have engaged: a subsequent login — even with the right password — is
    // refused with MAX_FAILED_LOGIN_ATTEMPT. Before the fix, the parallel burst could count fewer
    // than maxLoginFailAttempts increments, leaving the account unlocked and the correct password
    // working.
    assertLockedOut(user, password);
  }

  private static void captureFirst(Throwable[] bucket, Throwable t) {
    synchronized (bucket) {
      if (bucket[0] == null) {
        bucket[0] = t;
      }
    }
  }

  private static User createUser(TestNamespace ns, String password) {
    String name = ns.shortPrefix("lockout");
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

  private static void lockOut(User user) throws Exception {
    failLogins(user, maxLoginFailAttempts());
  }

  private static void failLogins(User user, int attempts) throws Exception {
    for (int attempt = 0; attempt < attempts; attempt++) {
      assertEquals(401, login(user, WRONG_PASSWORD).statusCode());
    }
  }

  private static int maxLoginFailAttempts() {
    return SecurityUtil.getLoginConfiguration().getMaxLoginFailAttempts();
  }

  private static void assertLockedOut(User user, String rightPassword) throws Exception {
    HttpResponse<String> response = login(user, rightPassword);
    assertEquals(401, response.statusCode());
    assertTrue(response.body().contains(MAX_FAILED_LOGIN_ATTEMPT), response.body());
  }

  private static BasicAuthenticator basicAuthenticator() {
    BasicAuthenticator authenticator = new BasicAuthenticator();
    authenticator.init(TestSuiteBootstrap.createApplicationConfigCopy());
    return authenticator;
  }

  private static void adminResetsPassword(User user, String newPassword) throws Exception {
    basicAuthenticator()
        .changeUserPwdWithOldPwd(
            null,
            user.getName(),
            new ChangePasswordRequest()
                .withUsername(user.getName())
                .withRequestType(ChangePasswordRequest.RequestType.USER)
                .withNewPassword(newPassword)
                .withConfirmPassword(newPassword));
  }

  /** The same writes as {@code openmetadata-ops reset-password}, which runs in its own process. */
  private static void resetPasswordLikeTheOpsCli(User user, String newPassword) {
    UserRepository users = Entity.getUserRepository();
    Set<String> fields = new HashSet<>(users.getPatchFields().getFieldList());
    fields.add(AUTH_MECHANISM_FIELD);
    User stored = users.getByEmail(null, user.getEmail(), new EntityUtil.Fields(fields));
    User updated = JsonUtils.deepCopy(stored, User.class);
    UserUtil.updateUserWithHashedPwd(updated, newPassword);
    UserUtil.addOrUpdateUser(updated);
  }

  private static HttpResponse<String> login(User user, String password) throws Exception {
    return postLogin(loginBody(user, password));
  }

  /** The text the sign-in page shows: {@code message}, else {@code error} (BasicAuthProvider). */
  private static String errorMessage(HttpResponse<String> response) {
    JsonNode body = JsonUtils.readTree(response.body());
    return body.has("message") ? body.get("message").asText() : body.path("error").asText();
  }

  private static String loginBody(User user, String password) {
    return loginBody(user.getEmail(), password);
  }

  private static String loginBody(String email, String password) {
    return JsonUtils.pojoToJson(
        new LoginRequest()
            .withEmail(email)
            .withPassword(
                Base64.getEncoder().encodeToString(password.getBytes(StandardCharsets.UTF_8))));
  }

  private static HttpResponse<String> postLogin(String body) throws Exception {
    // A fresh client per POST: a pooled connection the server already closed fails a POST, and the
    // JDK only retries GET and HEAD.
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create(SdkClients.getServerUrl() + "/v1/auth/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }
}
