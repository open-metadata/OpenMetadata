package org.openmetadata.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Timer;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.mcp.prompts.DefaultPromptsContext;
import org.openmetadata.mcp.tools.DefaultToolContext;
import org.openmetadata.mcp.usage.McpCaller;
import org.openmetadata.mcp.usage.McpUsageRecorder;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.AuthorizerConfiguration;
import org.openmetadata.schema.api.security.jwt.JWTTokenConfiguration;
import org.openmetadata.schema.auth.ServiceTokenType;
import org.openmetadata.schema.entity.app.mcp.McpToolCallUsage;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.service.Entity;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.security.ActivePersonaContext;
import org.openmetadata.service.security.AuthenticationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.JwtFilter;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;
import org.openmetadata.service.security.jwt.JWTTokenGenerator;
import org.openmetadata.service.util.PerRequestContextCleaner;
import org.openmetadata.service.util.RequestEntityCache;

/**
 * The MCP SDK runs each tool and prompt callback on a Reactor bounded-elastic worker that outlives
 * the call. These tests drive successive callbacks through one reused thread to prove that what a
 * call leaves in its thread-local request state cannot reach the next call, whichever way the
 * first one ended.
 */
class McpServerRequestContextTest {
  private static final String BOT = "McpApplicationBot";
  private static final String TOOL = "test_tool";
  // Only the metrics tests call it: the global registry hands every meter seen so far to each new
  // registry, so a shared name would leak series between tests.
  private static final String METRICS_TOOL = "metrics_tool";
  private static final long WAIT_SECONDS = 10;

  private final UUID policyId = UUID.randomUUID();
  private final List<Boolean> cachedAtEntry = new CopyOnWriteArrayList<>();
  private ExecutorService worker;

  @BeforeEach
  void startWorker() {
    worker = Executors.newSingleThreadExecutor();
  }

  @AfterEach
  void stopWorkerAndClearThisThread() {
    worker.shutdownNow();
    PerRequestContextCleaner.clear();
  }

  @Test
  void entityCachedByOneCallIsNotVisibleToTheNextCallOnTheSameThread() throws Exception {
    DefaultToolContext toolContext = toolContextObservingAndCaching();
    McpServer server = serverFor(toolContext, jwtFilterFor("alice"));

    callOnWorker(server);
    callOnWorker(server);

    assertThat(cachedAtEntry).containsExactly(false, false);
    assertThat(onWorker(this::isPolicyCached)).isFalse();
  }

  @Test
  void stateLeftByAnUncleanedThreadIsDroppedBeforeTheCallStarts() throws Exception {
    DefaultToolContext toolContext = toolContextObservingAndCaching();
    McpServer server = serverFor(toolContext, jwtFilterFor("alice"));
    onWorker(
        () -> {
          cachePolicy();
          return null;
        });

    callOnWorker(server);

    assertThat(cachedAtEntry).containsExactly(false);
  }

  @Test
  void toolFailureStillCleansTheThread() throws Exception {
    DefaultToolContext toolContext = mock(DefaultToolContext.class);
    when(toolContext.callToolWithMetadata(any(), any(), anyString(), any(), any()))
        .thenAnswer(
            invocation -> {
              cachePolicy();
              throw new IllegalStateException("tool failed");
            });
    McpServer server = serverFor(toolContext, jwtFilterFor("alice"));

    assertThatThrownBy(() -> callOnWorker(server)).hasRootCauseMessage("tool failed");

    assertThat(onWorker(this::isPolicyCached)).isFalse();
    assertThat(onWorker(ImpersonationContext::getImpersonatedBy)).isNull();
  }

  @Test
  void toolCallIsCountedAndTimedByToolAndOutcomeOnly() {
    DefaultToolContext toolContext = mock(DefaultToolContext.class);
    when(toolContext.callToolWithMetadata(any(), any(), anyString(), any(), any()))
        .thenReturn(validationError(42L));
    PrometheusMeterRegistry meters = attachedMeters();
    try {
      callMetricsTool(serverFor(toolContext, jwtFilterFor("alice")));

      String[] tags =
          metricTags(McpToolMetrics.ERROR, McpToolCallUsage.ErrorCategory.VALIDATION.value());
      Counter calls = meters.get(McpToolMetrics.CALLS).tags(tags).counter();
      assertThat(calls.count()).isEqualTo(1.0);
      assertThat(calls.getId().getTags())
          .extracting(Tag::getKey)
          .containsExactlyInAnyOrder(
              McpToolMetrics.TOOL_TAG,
              McpToolMetrics.OUTCOME_TAG,
              McpToolMetrics.ERROR_CATEGORY_TAG);
      Timer duration = meters.get(McpToolMetrics.DURATION).tags(tags).timer();
      assertThat(duration.totalTime(TimeUnit.MILLISECONDS)).isEqualTo(42.0);
      assertThat(meters.scrape())
          .contains("mcp_tool_calls_total{", "mcp_tool_duration_seconds_bucket{");
    } finally {
      Metrics.removeRegistry(meters);
    }
  }

  @Test
  void successfulToolCallIsCountedAndTimedAsASuccess() {
    DefaultToolContext toolContext = mock(DefaultToolContext.class);
    when(toolContext.callToolWithMetadata(any(), any(), anyString(), any(), any()))
        .thenReturn(successfulOutcome(7L));
    PrometheusMeterRegistry meters = attachedMeters();
    try {
      callMetricsTool(serverFor(toolContext, jwtFilterFor("alice")));

      String[] tags = metricTags(McpToolMetrics.SUCCESS, McpToolMetrics.NO_CATEGORY);
      assertThat(meters.get(McpToolMetrics.CALLS).tags(tags).counter().count()).isEqualTo(1.0);
      Timer duration = meters.get(McpToolMetrics.DURATION).tags(tags).timer();
      assertThat(duration.totalTime(TimeUnit.MILLISECONDS)).isEqualTo(7.0);
    } finally {
      Metrics.removeRegistry(meters);
    }
  }

  @Test
  void refusedToolCallIsCountedButNotTimed() {
    McpServer server = serverFor(mock(DefaultToolContext.class), jwtFilterFor("alice"));
    MCPConfiguration disabled = new MCPConfiguration().withDisabledTools(Set.of(METRICS_TOOL));
    PrometheusMeterRegistry meters = attachedMeters();
    try (MockedStatic<SecurityConfigurationManager> config =
        mockStatic(SecurityConfigurationManager.class)) {
      config.when(SecurityConfigurationManager::getCurrentMcpConfig).thenReturn(disabled);

      callMetricsTool(server);

      String[] tags = metricTags(McpToolMetrics.ERROR, McpToolCallUsage.ErrorCategory.AUTH.value());
      assertThat(meters.get(McpToolMetrics.CALLS).tags(tags).counter().count()).isEqualTo(1.0);
      assertThat(meters.find(McpToolMetrics.DURATION).tags(tags).timer()).isNull();
    } finally {
      Metrics.removeRegistry(meters);
    }
  }

  @Test
  void toolCallThatThrowsIsCountedAsAnErrorWithNoLatency() {
    DefaultToolContext toolContext = mock(DefaultToolContext.class);
    when(toolContext.callToolWithMetadata(any(), any(), anyString(), any(), any()))
        .thenThrow(new IllegalStateException("tool failed"));
    McpServer server = serverFor(toolContext, jwtFilterFor("alice"));
    PrometheusMeterRegistry meters = attachedMeters();
    try {
      assertThatThrownBy(() -> callMetricsTool(server)).hasMessage("tool failed");

      String[] tags = metricTags(McpToolMetrics.ERROR, McpToolMetrics.NO_CATEGORY);
      assertThat(meters.get(McpToolMetrics.CALLS).tags(tags).counter().count()).isEqualTo(1.0);
      assertThat(meters.find(McpToolMetrics.DURATION).tags(tags).timer()).isNull();
    } finally {
      Metrics.removeRegistry(meters);
    }
  }

  @Test
  void authenticationFailureStillCleansTheThread() throws Exception {
    JwtFilter rejecting = mock(JwtFilter.class);
    when(rejecting.getCatalogSecurityContext(anyString()))
        .thenThrow(new IllegalArgumentException("invalid token"));
    McpServer server = serverFor(mock(DefaultToolContext.class), rejecting);
    onWorker(
        () -> {
          cachePolicy();
          ImpersonationContext.setImpersonatedBy("stale-bot");
          return null;
        });

    assertThatThrownBy(() -> callOnWorker(server)).hasRootCauseMessage("invalid token");

    assertThat(onWorker(this::isPolicyCached)).isFalse();
    assertThat(onWorker(ImpersonationContext::getImpersonatedBy)).isNull();
  }

  @Test
  void usageRecordingFailureStillCleansTheThread() {
    DefaultToolContext toolContext = toolContextObservingAndCaching();
    McpServer server = serverFor(toolContext, jwtFilterFor("alice"));

    try (MockedStatic<McpUsageRecorder> usage = mockStatic(McpUsageRecorder.class)) {
      usage
          .when(() -> McpUsageRecorder.record(any(), any(), Mockito.anyBoolean(), any(), any()))
          .thenThrow(new IllegalStateException("usage store down"));

      assertThatThrownBy(() -> callTool(server, "alice")).hasMessageContaining("usage store down");
    }

    assertThat(isPolicyCached()).isFalse();
    assertThat(ImpersonationContext.getImpersonatedBy()).isNull();
  }

  @Test
  void impersonationLeftOnTheThreadNeverReachesTheNextCall() throws Exception {
    List<String> seen = new CopyOnWriteArrayList<>();
    DefaultToolContext toolContext = mock(DefaultToolContext.class);
    when(toolContext.callToolWithMetadata(any(), any(), anyString(), any(), any()))
        .thenAnswer(
            invocation -> {
              seen.add(ImpersonationContext.getImpersonatedBy());
              seen.add(String.valueOf(ImpersonationContext.isValidated("stale-bot", "bob")));
              return successfulOutcome();
            });
    McpServer server = serverFor(toolContext, jwtFilterFor("alice"));
    onWorker(
        () -> {
          ImpersonationContext.setImpersonatedBy("stale-bot");
          ImpersonationContext.markValidated("stale-bot", "bob");
          return null;
        });

    callOnWorker(server);

    assertThat(seen).containsExactly(BOT, "false");
    assertThat(onWorker(ImpersonationContext::getImpersonatedBy)).isNull();
  }

  @Test
  void activePersonaIsResolvedPerCallAndNeverInheritedFromThePreviousOne() throws Exception {
    List<String> personaSeenByTool = new CopyOnWriteArrayList<>();
    DefaultToolContext toolContext = mock(DefaultToolContext.class);
    when(toolContext.callToolWithMetadata(any(), any(), anyString(), any(), any()))
        .thenAnswer(
            invocation -> {
              personaSeenByTool.add(String.valueOf(ActivePersonaContext.getActivePersona()));
              return successfulOutcome();
            });
    JwtFilter jwtFilter = jwtFilterFor("alice");
    when(jwtFilter.getCatalogSecurityContext(anyString(), eq("Data Steward")))
        .thenAnswer(
            invocation -> {
              ActivePersonaContext.setActivePersona("Data Steward");
              return securityContextFor("alice");
            });
    McpServer server = serverFor(toolContext, jwtFilter);

    callOnWorker(
        server, Map.of(AuthEnrichedMcpContextExtractor.ACTIVE_PERSONA_HEADER, "Data Steward"));
    callOnWorker(server);

    assertThat(personaSeenByTool).containsExactly("Data Steward", "null");
    assertThat(onWorker(ActivePersonaContext::getActivePersona)).isNull();
  }

  @Test
  void usageIsAttributedToTheUserOfEachCall() throws Exception {
    JwtFilter jwtFilter = mock(JwtFilter.class);
    CatalogSecurityContext alice = securityContextFor("alice");
    CatalogSecurityContext bob = securityContextFor("bob");
    when(jwtFilter.getCatalogSecurityContext("token-alice")).thenReturn(alice);
    when(jwtFilter.getCatalogSecurityContext("token-bob")).thenReturn(bob);
    McpServer server = serverFor(toolContextObservingAndCaching(), jwtFilter);

    try (MockedStatic<McpUsageRecorder> usage = mockStatic(McpUsageRecorder.class)) {
      callTool(server, "alice");
      callTool(server, "bob");

      usage.verify(
          () -> McpUsageRecorder.record(eq(TOOL), callerNamed("alice"), eq(true), any(), any()));
      usage.verify(
          () -> McpUsageRecorder.record(eq(TOOL), callerNamed("bob"), eq(true), any(), any()));
    }
  }

  @Test
  void promptCallbackStartsAndEndsClean() throws Exception {
    DefaultPromptsContext promptsContext = mock(DefaultPromptsContext.class);
    when(promptsContext.callPrompt(any(), anyString(), any()))
        .thenAnswer(
            invocation -> {
              cachedAtEntry.add(isPolicyCached());
              cachePolicy();
              return McpSchema.GetPromptResult.builder(new ArrayList<>()).description("ok").build();
            });
    McpServer server = new McpServer(mock(DefaultToolContext.class), promptsContext);
    server.jwtFilter = jwtFilterFor("alice");
    McpStatelessServerFeatures.SyncPromptSpecification spec = server.getPrompt(promptNamed("p"));

    onWorker(() -> spec.promptHandler().apply(tokenContext("token"), promptRequest()));
    onWorker(() -> spec.promptHandler().apply(tokenContext("token"), promptRequest()));

    assertThat(cachedAtEntry).containsExactly(false, false);
    assertThat(onWorker(this::isPolicyCached)).isFalse();
  }

  @Test
  void promptFailureStillCleansTheThread() throws Exception {
    DefaultPromptsContext promptsContext = mock(DefaultPromptsContext.class);
    when(promptsContext.callPrompt(any(), anyString(), any()))
        .thenAnswer(
            invocation -> {
              cachePolicy();
              throw new IllegalStateException("prompt failed");
            });
    McpServer server = new McpServer(mock(DefaultToolContext.class), promptsContext);
    server.jwtFilter = jwtFilterFor("alice");
    McpStatelessServerFeatures.SyncPromptSpecification spec = server.getPrompt(promptNamed("p"));

    assertThatThrownBy(
            () ->
                onWorker(() -> spec.promptHandler().apply(tokenContext("token"), promptRequest())))
        .hasRootCauseMessage("prompt failed");

    assertThat(onWorker(this::isPolicyCached)).isFalse();
  }

  @Test
  void promptAuthenticatesWithTheHeaderNotTheArguments() {
    JwtFilter jwtFilter = mock(JwtFilter.class);
    CatalogSecurityContext alice = securityContextFor("alice");
    when(jwtFilter.getCatalogSecurityContext("token-alice")).thenReturn(alice);
    when(jwtFilter.getCatalogSecurityContext("token-bob"))
        .thenThrow(new IllegalArgumentException("body token used"));
    McpServer server = new McpServer(mock(DefaultToolContext.class), new DefaultPromptsContext());
    server.jwtFilter = jwtFilter;
    McpSchema.GetPromptRequest request =
        McpSchema.GetPromptRequest.builder("search_metadata")
            .arguments(Map.of("query", "customer", "Authorization", "token-bob"))
            .build();

    McpSchema.GetPromptResult result =
        server
            .getPrompt(promptNamed("search_metadata"))
            .promptHandler()
            .apply(tokenContext("token-alice"), request);

    assertThat(result.messages()).hasSize(1);
  }

  /**
   * A tool call authenticates the token again, through the filter the server builds for the MCP
   * resource the transport publishes. A token issued for that resource runs the tool; one issued
   * for another resource is refused, and the worker thread is still cleaned.
   * ADR:2026-11-25-mcp-oauth-binds-tokens-to-the-canonical-resource
   */
  @Test
  void toolCallRunsOnlyForATokenIssuedForThisResourceAndCleansTheThread() throws Exception {
    installSigningKey();
    McpServer server = serverFor(toolContextObservingAndCaching(), null);
    server.expectedResourceSupplier = () -> "https://om.example/mcp";
    server.jwtFilter = server.newJwtFilter(authConfig(), mock(AuthorizerConfiguration.class));
    onWorker(
        () -> {
          cachePolicy();
          return null;
        });

    String foreign = accessTokenFor("https://other.example/mcp");
    assertThatThrownBy(
            () -> onWorker(() -> callToolWith(server, TOOL, new HashMap<>(), Map.of(), foreign)))
        .hasRootCauseInstanceOf(AuthenticationException.class);
    assertThat(onWorker(this::isPolicyCached)).isFalse();

    String own = accessTokenFor("https://om.example/mcp");
    McpSchema.CallToolResult result =
        onWorker(() -> callToolWith(server, TOOL, new HashMap<>(), Map.of(), own));
    assertThat(result.isError()).isFalse();
    assertThat(cachedAtEntry).containsExactly(false);
  }

  private static void installSigningKey() throws Exception {
    JWTTokenConfiguration tokenConfig = new JWTTokenConfiguration();
    tokenConfig.setJwtissuer("open-metadata.org");
    tokenConfig.setKeyId("mcp-server-test-key");
    tokenConfig.setRsaprivateKeyFilePath(resourcePath("private_key.der"));
    tokenConfig.setRsapublicKeyFilePath(resourcePath("public_key.der"));
    JWTTokenGenerator.getInstance()
        .init(
            new AuthenticationConfiguration()
                .withTokenValidationAlgorithm(
                    AuthenticationConfiguration.TokenValidationAlgorithm.RS_256),
            tokenConfig);
  }

  private static String resourcePath(String name) throws Exception {
    return Path.of(Thread.currentThread().getContextClassLoader().getResource(name).toURI())
        .toString();
  }

  private static AuthenticationConfiguration authConfig() {
    AuthenticationConfiguration authConfig = mock(AuthenticationConfiguration.class);
    when(authConfig.getPublicKeyUrls()).thenReturn(List.of());
    when(authConfig.getJwtPrincipalClaims()).thenReturn(List.of("sub"));
    when(authConfig.getJwtPrincipalClaimsMapping()).thenReturn(List.of());
    return authConfig;
  }

  /** An access token as {@code UserSSOOAuthProvider.issueAccessToken} mints it. */
  private static String accessTokenFor(String resource) {
    return JWTTokenGenerator.getInstance()
        .generateJWTToken(
            "alice",
            Set.of(),
            false,
            "alice@example.com",
            600,
            false,
            ServiceTokenType.OM_USER,
            List.of("openid"),
            "mcp-client",
            resource)
        .getJWTToken();
  }

  private DefaultToolContext toolContextObservingAndCaching() {
    DefaultToolContext toolContext = mock(DefaultToolContext.class);
    doAnswer(
            invocation -> {
              cachedAtEntry.add(isPolicyCached());
              cachePolicy();
              return successfulOutcome();
            })
        .when(toolContext)
        .callToolWithMetadata(any(), any(), anyString(), any(), any());
    return toolContext;
  }

  private McpServer serverFor(DefaultToolContext toolContext, JwtFilter jwtFilter) {
    McpServer server = new McpServer(toolContext, null);
    server.jwtFilter = jwtFilter;
    server.authorizer = mock(Authorizer.class);
    server.limits = mock(Limits.class);
    return server;
  }

  private static JwtFilter jwtFilterFor(String userName) {
    JwtFilter jwtFilter = mock(JwtFilter.class);
    CatalogSecurityContext securityContext = securityContextFor(userName);
    when(jwtFilter.getCatalogSecurityContext(anyString())).thenReturn(securityContext);
    return jwtFilter;
  }

  private static McpCaller callerNamed(String userName) {
    return argThat(caller -> caller != null && userName.equals(caller.userName()));
  }

  private static CatalogSecurityContext securityContextFor(String userName) {
    CatalogSecurityContext securityContext = mock(CatalogSecurityContext.class);
    when(securityContext.getUserPrincipal()).thenReturn(() -> userName);
    return securityContext;
  }

  private static DefaultToolContext.CallToolOutcome successfulOutcome() {
    return successfulOutcome(0L);
  }

  private static DefaultToolContext.CallToolOutcome successfulOutcome(long latencyMs) {
    McpSchema.CallToolResult result =
        McpSchema.CallToolResult.builder()
            .content(List.of(McpSchema.TextContent.builder("{}").build()))
            .isError(false)
            .build();
    return new DefaultToolContext.CallToolOutcome(result, latencyMs, null);
  }

  private static DefaultToolContext.CallToolOutcome validationError(long latencyMs) {
    McpSchema.CallToolResult result =
        McpSchema.CallToolResult.builder()
            .content(List.of(McpSchema.TextContent.builder("{}").build()))
            .isError(true)
            .build();
    return new DefaultToolContext.CallToolOutcome(
        result, latencyMs, McpToolCallUsage.ErrorCategory.VALIDATION);
  }

  private static PrometheusMeterRegistry attachedMeters() {
    PrometheusMeterRegistry meters = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    Metrics.addRegistry(meters);
    return meters;
  }

  private McpSchema.CallToolResult callMetricsTool(McpServer server) {
    return callToolWith(server, METRICS_TOOL, new HashMap<>(), Map.of(), "token");
  }

  private static String[] metricTags(String outcome, String category) {
    return new String[] {
      McpToolMetrics.TOOL_TAG,
      METRICS_TOOL,
      McpToolMetrics.OUTCOME_TAG,
      outcome,
      McpToolMetrics.ERROR_CATEGORY_TAG,
      category
    };
  }

  private McpSchema.CallToolResult callOnWorker(McpServer server) throws Exception {
    return callOnWorker(server, Map.of());
  }

  private McpSchema.CallToolResult callOnWorker(McpServer server, Map<String, Object> extra)
      throws Exception {
    return onWorker(() -> callToolWith(server, TOOL, new HashMap<>(), extra, "token"));
  }

  private McpSchema.CallToolResult callTool(McpServer server, String userName) {
    return callToolWith(server, TOOL, new HashMap<>(), Map.of(), "token-" + userName);
  }

  private McpSchema.CallToolResult callToolWith(
      McpServer server,
      String toolName,
      Map<String, Object> arguments,
      Map<String, Object> extraContext,
      String token) {
    McpSchema.Tool tool =
        McpSchema.Tool.builder(toolName, Map.of("type", "object")).description("desc").build();
    Map<String, Object> context = new HashMap<>(extraContext);
    context.put(AuthEnrichedMcpContextExtractor.AUTHORIZATION_HEADER, token);
    return server
        .getTool(tool)
        .callHandler()
        .apply(
            transportContext(context),
            McpSchema.CallToolRequest.builder(toolName).arguments(arguments).build());
  }

  private static McpTransportContext transportContext(Map<String, Object> values) {
    return McpTransportContext.create(values);
  }

  private static McpTransportContext tokenContext(String token) {
    return transportContext(Map.of(AuthEnrichedMcpContextExtractor.AUTHORIZATION_HEADER, token));
  }

  private static McpSchema.Prompt promptNamed(String name) {
    return McpSchema.Prompt.builder(name).description("desc").arguments(List.of()).build();
  }

  private static McpSchema.GetPromptRequest promptRequest() {
    return McpSchema.GetPromptRequest.builder("p").arguments(Map.of()).build();
  }

  private <T> T onWorker(Callable<T> action) throws Exception {
    return worker.submit(action).get(WAIT_SECONDS, TimeUnit.SECONDS);
  }

  private void cachePolicy() {
    Policy policy = new Policy().withId(policyId).withName("DataConsumerPolicy");
    RequestEntityCache.putById(Entity.POLICY, policyId, null, null, false, policy, Policy.class);
  }

  private boolean isPolicyCached() {
    return RequestEntityCache.getById(Entity.POLICY, policyId, null, null, false, Policy.class)
        != null;
  }
}
