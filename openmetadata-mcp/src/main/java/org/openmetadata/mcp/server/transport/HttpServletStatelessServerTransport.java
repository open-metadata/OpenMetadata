/*
 * Copyright 2024-2024 the original author or authors.
 */

package org.openmetadata.mcp.server.transport;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpStatelessServerHandler;
import io.modelcontextprotocol.server.McpTransportContextExtractor;
import io.modelcontextprotocol.spec.HttpHeaders;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpStatelessServerTransport;
import io.modelcontextprotocol.util.Assert;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;

/**
 * Implementation of an HttpServlet based {@link McpStatelessServerTransport}.
 *
 * @author Christian Tzolov
 * @author Dariusz Jędrzejczyk
 */
@WebServlet(asyncSupported = true)
public class HttpServletStatelessServerTransport extends HttpServlet
    implements McpStatelessServerTransport {

  private static final Logger logger =
      LoggerFactory.getLogger(HttpServletStatelessServerTransport.class);

  public static final String UTF_8 = "UTF-8";

  public static final String APPLICATION_JSON = "application/json";

  public static final String TEXT_EVENT_STREAM = "text/event-stream";

  public static final String ACCEPT = "Accept";

  public static final String FAILED_TO_SEND_ERROR_RESPONSE = "Failed to send error response: {}";

  static final String HEADER_CACHE_CONTROL = "Cache-Control";

  static final String HEADER_CONNECTION = "Connection";

  static final String HEADER_X_ACCEL_BUFFERING = "X-Accel-Buffering";

  static final String CACHE_CONTROL_NO_CACHE = "no-cache";

  static final String CONNECTION_KEEP_ALIVE = "keep-alive";

  static final String X_ACCEL_BUFFERING_NO = "no";

  static final String SSE_DATA_PREFIX = "data: ";

  static final String SSE_LINE_TERMINATOR = "\n";

  static final String SSE_EVENT_TERMINATOR = "\n\n";

  // Largest JSON-RPC message /mcp reads; a bigger body is refused before it is parsed.
  // ADR:2026-11-02-mcp-request-bodies-are-bounded-before-parsing
  static final int MAX_MESSAGE_BODY_BYTES = 4 * 1024 * 1024;

  private static final int MAX_REFUSED_BODY_BYTES = 64 * 1024;

  private final ObjectMapper objectMapper;

  private final McpJsonMapper jsonMapper;

  private final String mcpEndpoint;

  private McpStatelessServerHandler mcpHandler;

  private McpTransportContextExtractor<HttpServletRequest> contextExtractor;

  private volatile boolean isClosing = false;

  HttpServletStatelessServerTransport(
      ObjectMapper objectMapper,
      String mcpEndpoint,
      McpTransportContextExtractor<HttpServletRequest> contextExtractor) {
    Assert.notNull(objectMapper, "objectMapper must not be null");
    Assert.notNull(mcpEndpoint, "mcpEndpoint must not be null");
    Assert.notNull(contextExtractor, "contextExtractor must not be null");

    this.objectMapper = objectMapper;
    this.jsonMapper = McpJsonDefaults.getMapper();
    this.mcpEndpoint = mcpEndpoint;
    this.contextExtractor = contextExtractor;
  }

  @Override
  public void setMcpHandler(McpStatelessServerHandler mcpHandler) {
    this.mcpHandler = mcpHandler;
  }

  @Override
  public Mono<Void> closeGracefully() {
    return Mono.fromRunnable(() -> this.isClosing = true);
  }

  /**
   * The request path without the servlet context path. Under a BASE_PATH the context path is that
   * base path, so the raw request URI never equals the bare MCP routes.
   */
  public static String pathInContext(final HttpServletRequest request) {
    final String requestUri = request.getRequestURI();
    final String contextPath = request.getContextPath();
    return !nullOrEmpty(contextPath) && requestUri.startsWith(contextPath)
        ? requestUri.substring(contextPath.length())
        : requestUri;
  }

  /**
   * Handles GET requests - returns 405 METHOD NOT ALLOWED as stateless transport
   * doesn't support GET requests.
   * @param request The HTTP servlet request
   * @param response The HTTP servlet response
   * @throws ServletException If a servlet-specific error occurs
   * @throws IOException If an I/O error occurs
   */
  @Override
  protected void doGet(HttpServletRequest request, HttpServletResponse response)
      throws ServletException, IOException {
    if (!pathInContext(request).equals(mcpEndpoint)) {
      response.sendError(HttpServletResponse.SC_NOT_FOUND);
      return;
    }
    response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
  }

  /**
   * Handles POST requests for incoming JSON-RPC messages from clients.
   * @param request The HTTP servlet request containing the JSON-RPC message
   * @param response The HTTP servlet response
   * @throws ServletException If a servlet-specific error occurs
   * @throws IOException If an I/O error occurs
   */
  @Override
  protected void doPost(HttpServletRequest request, HttpServletResponse response)
      throws ServletException, IOException {

    if (!pathInContext(request).equals(mcpEndpoint)) {
      skipBody(request);
      response.sendError(HttpServletResponse.SC_NOT_FOUND);
      return;
    }

    if (isClosing) {
      skipBody(request);
      response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Server is shutting down");
      return;
    }

    if (!authenticateRequest(request, response)) {
      return; // Authentication failed, response already set
    }

    McpTransportContext transportContext = this.contextExtractor.extract(request);

    // After authentication, so a client without a token still gets the 401 that starts OAuth
    // discovery. See ADR:2026-11-06-mcp-post-requires-a-json-content-type.
    if (!isJsonContentType(request.getContentType())) {
      skipBody(request);
      responseError(
          response,
          HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE,
          null,
          McpError.builder(McpSchema.ErrorCodes.INVALID_REQUEST)
              .message("Content-Type must be application/json")
              .build());
      return;
    }

    String accept = request.getHeader(ACCEPT);
    boolean acceptsJson = accept != null && accept.contains(APPLICATION_JSON);
    boolean acceptsSse = accept != null && accept.contains(TEXT_EVENT_STREAM);
    if (!acceptsJson && !acceptsSse) {
      skipBody(request);
      responseError(
          response,
          HttpServletResponse.SC_BAD_REQUEST,
          null,
          McpError.builder(McpSchema.ErrorCodes.INVALID_REQUEST)
              .message("Accept header must include application/json or text/event-stream")
              .build());
      return;
    }

    try {
      byte[] body = readBody(request, MAX_MESSAGE_BODY_BYTES);
      if (body == null) {
        responseError(
            response,
            HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE,
            null,
            McpError.builder(McpSchema.ErrorCodes.INVALID_REQUEST)
                .message("Message exceeds " + MAX_MESSAGE_BODY_BYTES + " bytes")
                .build());
        return;
      }

      McpSchema.JSONRPCMessage message =
          McpSchema.deserializeJsonRpcMessage(jsonMapper, new String(body, StandardCharsets.UTF_8));

      if (!supportsProtocolVersion(request.getHeader(HttpHeaders.PROTOCOL_VERSION), message)) {
        responseError(
            response,
            HttpServletResponse.SC_BAD_REQUEST,
            message instanceof McpSchema.JSONRPCRequest refused ? refused.id() : null,
            McpError.builder(McpSchema.ErrorCodes.INVALID_REQUEST)
                .message(
                    "Unsupported "
                        + HttpHeaders.PROTOCOL_VERSION
                        + ". Supported: "
                        + String.join(", ", protocolVersions()))
                .build());
      } else if (message instanceof McpSchema.JSONRPCRequest jsonrpcRequest) {
        try {
          McpSchema.JSONRPCResponse jsonrpcResponse =
              this.mcpHandler
                  .handleRequest(transportContext, jsonrpcRequest)
                  .contextWrite(ctx -> ctx.put(McpTransportContext.KEY, transportContext))
                  .block();

          writeResponse(
              response, jsonMapper.writeValueAsString(jsonrpcResponse), acceptsJson, acceptsSse);
        } catch (Exception e) {
          McpSchema.JSONRPCResponse.JSONRPCError unknownMethod = unknownMethodError(e);
          if (unknownMethod != null) {
            McpSchema.JSONRPCResponse errorResponse =
                new McpSchema.JSONRPCResponse(
                    McpSchema.JSONRPC_VERSION, jsonrpcRequest.id(), null, unknownMethod);
            writeResponse(
                response, jsonMapper.writeValueAsString(errorResponse), acceptsJson, acceptsSse);
          } else {
            logger.error("Failed to handle request", e);
            responseError(
                response,
                HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                jsonrpcRequest.id(),
                McpError.builder(McpSchema.ErrorCodes.INTERNAL_ERROR)
                    .message("Failed to handle request")
                    .build());
          }
        }
      } else if (message instanceof McpSchema.JSONRPCNotification jsonrpcNotification) {
        if (McpSchema.METHOD_NOTIFICATION_INITIALIZED.equals(jsonrpcNotification.method())) {
          response.setStatus(HttpServletResponse.SC_ACCEPTED);
        } else {
          try {
            this.mcpHandler
                .handleNotification(transportContext, jsonrpcNotification)
                .contextWrite(ctx -> ctx.put(McpTransportContext.KEY, transportContext))
                .block();
            response.setStatus(HttpServletResponse.SC_ACCEPTED);
          } catch (Exception e) {
            logger.error("Failed to handle notification", e);
            responseError(
                response,
                HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                null,
                McpError.builder(McpSchema.ErrorCodes.INTERNAL_ERROR)
                    .message("Failed to handle notification")
                    .build());
          }
        }
      } else {
        responseError(
            response,
            HttpServletResponse.SC_BAD_REQUEST,
            null,
            McpError.builder(McpSchema.ErrorCodes.INVALID_REQUEST)
                .message("The server accepts either requests or notifications")
                .build());
      }
    } catch (IllegalArgumentException | IOException e) {
      logger.error("Failed to deserialize message", e);
      responseError(
          response,
          HttpServletResponse.SC_BAD_REQUEST,
          null,
          McpError.builder(McpSchema.ErrorCodes.INVALID_REQUEST)
              .message("Invalid message format")
              .build());
    } catch (Exception e) {
      logger.error("Unexpected error handling message", e);
      responseError(
          response,
          HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
          null,
          McpError.builder(McpSchema.ErrorCodes.INTERNAL_ERROR)
              .message("Internal server error")
              .build());
    }
  }

  /**
   * Reads the request body, stopping one byte past {@code maxBytes}. The count is taken after a
   * gzip body is inflated, so it holds whatever the size on the wire, and it runs before parsing
   * because a limit on the parsed value only applies once Jackson has built the whole document.
   *
   * @return the body, or null when it is longer than {@code maxBytes}
   */
  static byte[] readBody(HttpServletRequest request, int maxBytes) throws IOException {
    byte[] body = request.getInputStream().readNBytes(maxBytes + 1);
    return body.length > maxBytes ? null : body;
  }

  /**
   * Reads the body of a request about to be refused, up to a small limit. Jetty closes a connection
   * answered before its body has arrived, without telling the client, whose next request on it then
   * gets no response. Every refusal that has not read the body calls this first
   * (ADR:2026-12-25-mcp-reads-a-refused-requests-body-before-answering).
   */
  public static void skipBody(HttpServletRequest request) throws IOException {
    readBody(request, MAX_REFUSED_BODY_BYTES);
  }

  /**
   * The rule the SDK's own servlet transports apply: the media type must be
   * application/json, and parameters such as charset are allowed. A missing header fails.
   */
  static boolean isJsonContentType(String contentType) {
    String mediaType = contentType == null ? "" : contentType.split(";", 2)[0].trim();
    return APPLICATION_JSON.equalsIgnoreCase(mediaType);
  }

  /**
   * A message naming a protocol version this transport does not implement is refused, as the
   * 2025-11-25 transport requires. A missing header passes, since the spec says to assume
   * 2025-03-26. {@code initialize} passes because its body negotiates the version.
   * ADR:2026-11-14-mcp-refuses-unsupported-protocol-versions
   */
  private boolean supportsProtocolVersion(String version, McpSchema.JSONRPCMessage message) {
    boolean initialize =
        message instanceof McpSchema.JSONRPCRequest jsonrpcRequest
            && McpSchema.METHOD_INITIALIZE.equals(jsonrpcRequest.method());
    return version == null || initialize || protocolVersions().contains(version);
  }

  /**
   * The SDK relays a handler's own failure inside a JSON-RPC response, so the only error that
   * escapes {@code handleRequest} is METHOD_NOT_FOUND for a method it has no handler for. That is a
   * client mistake, not a server fault: return the -32601 envelope at HTTP 200 instead of a 500.
   */
  private static McpSchema.JSONRPCResponse.JSONRPCError unknownMethodError(Exception e) {
    if (!(e instanceof McpError mcpError)) {
      return null;
    }
    McpSchema.JSONRPCResponse.JSONRPCError error = mcpError.getJsonRpcError();
    boolean unknownMethod = error != null && error.code() == McpSchema.ErrorCodes.METHOD_NOT_FOUND;
    return unknownMethod ? error : null;
  }

  static void writeResponse(
      HttpServletResponse response,
      String jsonResponseText,
      boolean acceptsJson,
      boolean acceptsSse)
      throws IOException {
    if (shouldEmitSse(acceptsJson, acceptsSse)) {
      writeSseResponse(response, jsonResponseText);
    } else {
      writeJsonResponse(response, jsonResponseText);
    }
  }

  /**
   * Sends an error response to the client.
   *
   * <p>Only the JSON-RPC error payload goes out; serializing {@code mcpError} itself would put its
   * stack trace on the wire. See {@link JsonRpcErrorBody}.
   *
   * @param response The HTTP servlet response
   * @param httpCode The HTTP status code
   * @param requestId The id of the request being answered, or null where it is not yet known
   * @param mcpError The MCP error to send
   * @throws IOException If an I/O error occurs
   */
  static void responseError(
      HttpServletResponse response, int httpCode, Object requestId, McpError mcpError)
      throws IOException {
    response.setContentType(APPLICATION_JSON);
    response.setCharacterEncoding(UTF_8);
    response.setStatus(httpCode);
    PrintWriter writer = response.getWriter();
    writer.write(JsonRpcErrorBody.of(requestId, mcpError));
    writer.flush();
  }

  /**
   * Picks the response media type via Accept-header content negotiation. JSON is preferred whenever
   * the client accepts it, because the MCP Streamable HTTP spec has clients send {@code Accept:
   * application/json, text/event-stream} and most (e.g. the ai-sdk Python client) cannot parse an
   * SSE {@code data: } framed body. SSE is emitted only for clients that accept event-stream but
   * NOT JSON (e.g. the Databricks Supervisor Agent client).
   */
  static boolean shouldEmitSse(boolean acceptsJson, boolean acceptsSse) {
    return acceptsSse && !acceptsJson;
  }

  static void writeJsonResponse(HttpServletResponse response, String jsonResponseText)
      throws IOException {
    response.setContentType(APPLICATION_JSON);
    response.setCharacterEncoding(UTF_8);
    response.setStatus(HttpServletResponse.SC_OK);
    PrintWriter writer = response.getWriter();
    writer.write(jsonResponseText);
    writer.flush();
  }

  /**
   * Writes a JSON-RPC response as a one-shot Server-Sent Events stream. Required for MCP
   * Streamable HTTP clients (e.g. Databricks Supervisor Agent's "databricks" v1.0.0 client) that
   * negotiate {@code text/event-stream} via the {@code Accept} header and refuse to parse plain
   * {@code application/json} responses.
   *
   * <p>Per the W3C SSE spec, payloads containing line breaks must prefix every line with
   * {@code data: }. The default {@code McpJsonMapper} produces compact JSON, but this method
   * splits defensively so that any embedded newline (e.g., a literal {@code \n} inside an error
   * message) cannot truncate the event for the client.
   */
  static void writeSseResponse(HttpServletResponse response, String jsonResponseText)
      throws IOException {
    response.setContentType(TEXT_EVENT_STREAM);
    response.setCharacterEncoding(UTF_8);
    response.setHeader(HEADER_CACHE_CONTROL, CACHE_CONTROL_NO_CACHE);
    response.setHeader(HEADER_CONNECTION, CONNECTION_KEEP_ALIVE);
    response.setHeader(HEADER_X_ACCEL_BUFFERING, X_ACCEL_BUFFERING_NO);
    response.setStatus(HttpServletResponse.SC_OK);
    PrintWriter writer = response.getWriter();
    for (String line : jsonResponseText.split("\\R", -1)) {
      writer.write(SSE_DATA_PREFIX);
      writer.write(line);
      writer.write(SSE_LINE_TERMINATOR);
    }
    writer.write(SSE_LINE_TERMINATOR);
    writer.flush();
  }

  /**
   * Cleans up resources when the servlet is being destroyed.
   * <p>
   * This method ensures a graceful shutdown before calling the parent's destroy method.
   */
  @Override
  public void destroy() {
    closeGracefully().block();
    super.destroy();
  }

  /**
   * Create a builder for the server.
   * @return a fresh {@link Builder} instance.
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * Builder for creating instances of {@link HttpServletStatelessServerTransport}.
   * <p>
   * This builder provides a fluent API for configuring and creating instances of
   * HttpServletStatelessServerTransport with custom settings.
   */
  public static class Builder {

    private ObjectMapper objectMapper;

    private String mcpEndpoint = "/mcp";

    private McpTransportContextExtractor<HttpServletRequest> contextExtractor =
        serverRequest -> McpTransportContext.EMPTY;

    private Builder() {
      // used by a static method
    }

    /**
     * Sets the ObjectMapper to use for JSON serialization/deserialization of MCP
     * messages.
     * @param objectMapper The ObjectMapper instance. Must not be null.
     * @return this builder instance
     * @throws IllegalArgumentException if objectMapper is null
     */
    public Builder objectMapper(ObjectMapper objectMapper) {
      Assert.notNull(objectMapper, "ObjectMapper must not be null");
      this.objectMapper = objectMapper;
      return this;
    }

    /**
     * Sets the endpoint URI where clients should send their JSON-RPC messages.
     * @param messageEndpoint The message endpoint URI. Must not be null.
     * @return this builder instance
     * @throws IllegalArgumentException if messageEndpoint is null
     */
    public Builder messageEndpoint(String messageEndpoint) {
      Assert.notNull(messageEndpoint, "Message endpoint must not be null");
      this.mcpEndpoint = messageEndpoint;
      return this;
    }

    /**
     * Sets the context extractor that allows providing the MCP feature
     * implementations to inspect HTTP transport level metadata that was present at
     * HTTP request processing time. This allows to extract custom headers and other
     * useful data for use during execution later on in the process.
     * @param contextExtractor The contextExtractor to fill in a
     * {@link McpTransportContext}.
     * @return this builder instance
     * @throws IllegalArgumentException if contextExtractor is null
     */
    public Builder contextExtractor(
        McpTransportContextExtractor<HttpServletRequest> contextExtractor) {
      Assert.notNull(contextExtractor, "Context extractor must not be null");
      this.contextExtractor = contextExtractor;
      return this;
    }

    /**
     * Builds a new instance of {@link HttpServletStatelessServerTransport} with the
     * configured settings.
     * @return A new HttpServletStatelessServerTransport instance
     * @throws IllegalStateException if required parameters are not set
     */
    public HttpServletStatelessServerTransport build() {
      Assert.notNull(objectMapper, "ObjectMapper must be set");
      Assert.notNull(mcpEndpoint, "Message endpoint must be set");

      return new HttpServletStatelessServerTransport(objectMapper, mcpEndpoint, contextExtractor);
    }
  }

  /**
   * Hook method for authentication. Subclasses can override this to provide
   * authentication.
   * @param request The HTTP servlet request
   * @param response The HTTP servlet response
   * @return true if authentication succeeded, false if it failed
   * @throws ServletException If a servlet-specific error occurs
   * @throws IOException If an I/O error occurs
   */
  protected boolean authenticateRequest(HttpServletRequest request, HttpServletResponse response)
      throws ServletException, IOException {
    // Default implementation does no authentication
    return true;
  }
}
