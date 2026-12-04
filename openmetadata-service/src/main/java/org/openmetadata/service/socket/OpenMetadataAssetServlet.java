/*
 *  Copyright 2021 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.socket;

import static org.openmetadata.service.exception.OMErrorPageHandler.setSecurityHeader;

import io.dropwizard.servlets.assets.AssetServlet;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.jetbrains.annotations.Nullable;
import org.openmetadata.service.config.OMWebConfiguration;
import org.openmetadata.service.config.web.CspHeaderFactory;
import org.openmetadata.service.resources.system.IndexResource;
import org.openmetadata.service.security.CspNonceHandler;

@Slf4j
public class OpenMetadataAssetServlet extends AssetServlet {
  private static final Set<String> STATIC_FILE_EXTENSIONS =
      Set.of(
          "js", "css", "map", "json", "txt", "html", "ico", "png", "jpg", "jpeg", "svg", "gif",
          "webp", "woff", "woff2", "ttf", "eot", "otf", "pdf", "md");
  // Matches Vite's content-hash filename pattern, e.g. `index-Z3O_FBkA.js`,
  // `MyComponent.component-a1b2c3d4.css`. The hash chunk is base64url and at
  // least 8 chars — long enough to make accidental collisions vanishingly
  // unlikely. Anything matching is safe to mark {@code immutable} because the
  // filename changes whenever the content does.
  private static final Pattern HASHED_ASSET =
      Pattern.compile(".*-[A-Za-z0-9_-]{8,}\\.[a-z0-9]+(\\.br|\\.gz)?$");

  private static final String WASM_MEDIA_TYPE = "application/wasm";

  private static final String ASSETS_PREFIX = "/assets/";
  private static final String IMAGES_PREFIX = "/images/";
  private static final String IMMUTABLE_CACHE = "public, max-age=31536000, immutable";

  // The HTML shell points at hash-named JS chunks, so it MUST be re-fetched
  // (or revalidated) on every load — otherwise a fresh deploy lands but the
  // browser keeps the stale shell that references chunks that no longer
  // exist. {@code no-cache} forces revalidation on every load; together
  // with the ETag emitted by {@link IndexResource} the request settles as
  // a 304 with ~150 bytes when nothing changed.
  private static final String REVALIDATE_CACHE = "no-cache, must-revalidate";

  private final OMWebConfiguration webConfiguration;
  private final String basePath;
  private final String resourcePath;

  public OpenMetadataAssetServlet(
      String basePath,
      String resourcePath,
      String uriPath,
      @Nullable String indexFile,
      OMWebConfiguration webConf) {
    super(resourcePath, uriPath, indexFile, "text/html", StandardCharsets.UTF_8);
    this.resourcePath = resourcePath;
    this.webConfiguration = webConf;
    this.basePath = basePath;
  }

  @Override
  protected void doGet(HttpServletRequest req, HttpServletResponse servletResponse)
      throws ServletException, IOException {
    HttpServletResponse resp = withoutWasmCharset(servletResponse);
    setSecurityHeader(webConfiguration, resp);
    applyCacheControl(req, resp);

    if (!staysWithinRoot(resourcePath, requestedPath(req))) {
      resp.sendError(HttpServletResponse.SC_NOT_FOUND);
      return;
    }

    String requestUri = req.getRequestURI();

    // The oidc-client silent-refresh iframe renders a dedicated HTML entry
    // (`silent-callback.html`) rather than the SPA shell, so its bundle
    // graph is exactly `oidc-client` + a tiny bootstrap and never inherits
    // the SPA's `<link rel=modulepreload>` sibling set (which drags in
    // `vendor-antd` — see scenario 7 of SsoScenarios.spec). oidc-client's
    // configured callback URL has no `.html` extension, so intercept the
    // extensionless `/silent-callback` route here — before the SPA
    // fallback catches it — and hand back the pre-built HTML.
    if (isSilentCallbackRoute(requestUri)) {
      writeSilentCallbackHtml(req, resp);
      return;
    }

    if (requestUri.endsWith("/")) {
      final String cspNonce = (String) req.getAttribute(CspNonceHandler.CSP_NONCE_ATTRIBUTE);
      writeIndexHtml(req, resp, cspNonce);
      return;
    }

    String acceptEncoding = req.getHeader("Accept-Encoding");

    // 1. Check for Brotli (br)
    if (supportsEncoding(acceptEncoding, "br")) {
      try {
        String fullResourcePath = getPathToCheck(req, requestUri, ".br");
        if (fullResourcePath != null) {
          URL url = this.getClass().getResource(fullResourcePath);
          if (url != null) {
            serveCompressed(req, resp, requestUri, "br", "br");
            return;
          }
        }
      } catch (Exception e) {
        LOG.debug("Failed to serve Brotli compressed asset for {}: {}", requestUri, e.getMessage());
      }
    }

    // 2. Check for Gzip
    if (supportsEncoding(acceptEncoding, "gzip")) {
      try {
        String fullResourcePath = getPathToCheck(req, requestUri, ".gz");
        if (fullResourcePath != null) {
          URL url = this.getClass().getResource(fullResourcePath);

          if (url != null) {
            serveCompressed(req, resp, requestUri, "gzip", "gz");
            return;
          }
        }
      } catch (Exception e) {
        LOG.debug("Failed to serve Gzip compressed asset for {}: {}", requestUri, e.getMessage());
      }
    }

    super.doGet(req, resp);

    // For SPA routing: serve index.html for 404s that don't look like static asset requests
    if (!resp.isCommitted() && (resp.getStatus() == 404)) {
      if (isSpaRoute(requestUri)) {
        final String cspNonce = (String) req.getAttribute(CspNonceHandler.CSP_NONCE_ATTRIBUTE);
        resp.setStatus(200);
        writeIndexHtml(req, resp, cspNonce);
      } else {
        resp.sendError(404);
      }
    }
  }

  /**
   * Write the SPA shell, honouring {@code If-None-Match} with a 304 when possible.
   *
   * <p>The earlier draft of this method gated on whether {@link CspNonceHandler} had populated
   * a {@code cspNonce} request attribute — but that handler always populates the attribute,
   * even on deployments that never emit a CSP header. The effect was that the ETag path was
   * never taken in practice. Now we gate on whether CSP is <i>actually</i> enforced in a way
   * that depends on the per-request body content (i.e. the configured policy contains the
   * {@code __CSP_NONCE__} placeholder). For everything else — no CSP at all, or a CSP that
   * uses {@code 'self'} / hash-based directives — the nonce attribute in the body is
   * decorative and serving a cached body with a stale nonce against a fresh CSP header
   * cannot cause script execution to fail.
   *
   * <p>The ETag itself describes the stable shell (post-basePath substitution, pre-nonce). It
   * changes when the running JAR's bundled {@code index.html} or {@code basePath} change — i.e.
   * on every deploy — and stays constant within a process otherwise.
   */
  protected void writeIndexHtml(HttpServletRequest req, HttpServletResponse resp, String cspNonce)
      throws IOException {
    // Normalise null → "" once so a subclass returning null doesn't NPE on `.isEmpty()` below.
    String variant = Objects.requireNonNullElse(etagVariant(req), "");
    String etag = withVariant(IndexResource.getIndexEtag(this.basePath), variant);
    if (!variant.isEmpty()) {
      // Per-client discriminator in the ETag means an intermediate cache that keyed on URL alone
      // would serve the wrong body to a request whose cookie differs. Vary: Cookie tells the cache
      // to key on the cookie header too. Subclasses that return a non-empty variant implicitly opt
      // into this.
      resp.setHeader("Vary", "Cookie");
    }
    if (!cspRequiresPerRequestBody()) {
      resp.setHeader("ETag", etag);
      String ifNoneMatch = req.getHeader("If-None-Match");
      if (etag.equals(ifNoneMatch)) {
        resp.setStatus(HttpServletResponse.SC_NOT_MODIFIED);
        return;
      }
    }
    resp.setContentType("text/html");
    resp.getWriter().write(renderIndex(req, IndexResource.getIndexFile(this.basePath, cspNonce)));
  }

  /**
   * Subclass hook: rewrite the rendered index HTML before it goes out. Called with the body
   * returned by {@link IndexResource#getIndexFile(String, String)} (already basePath- and nonce-
   * substituted). Default implementation returns the input unchanged.
   *
   * <p>Any transformation whose output depends on per-request state (headers, cookies, …) MUST
   * also be reflected in {@link #etagVariant(HttpServletRequest)}, else the response will be 304'd
   * with a stale body for subsequent requests.
   */
  protected String renderIndex(HttpServletRequest req, String html) {
    return html;
  }

  /**
   * Subclass hook: contribute a per-request discriminator that becomes part of the ETag (and
   * triggers {@code Vary: Cookie} when non-empty). Return an empty string when there is nothing
   * request-dependent in {@link #renderIndex(HttpServletRequest, String)}.
   *
   * <p>Keep it short — it ends up inside the quoted ETag — and quote-free (safe characters: ASCII
   * letters, digits, {@code -_.}).
   */
  protected String etagVariant(HttpServletRequest req) {
    return "";
  }

  private static String withVariant(String etag, String variant) {
    if (variant == null || variant.isEmpty()) {
      return etag;
    }
    // ETag arrives as a quoted strong validator: `"base64"`. Insert the variant before the closing
    // quote so the result stays a valid quoted-string.
    if (etag.length() >= 2 && etag.charAt(etag.length() - 1) == '"') {
      return etag.substring(0, etag.length() - 1) + "-" + variant + "\"";
    }
    return etag + "-" + variant;
  }

  /**
   * Match extensionless {@code /silent-callback} (with or without the
   * deploy-time base-path prefix). Path-equality — never a substring —
   * to make sure a user-authored route like {@code /silent-callback-help}
   * still falls through to the SPA. The trailing-slash variant is
   * accepted for parity with the SPA fallback's directory-index handling.
   */
  boolean isSilentCallbackRoute(String requestUri) {
    if (requestUri == null) {
      return false;
    }
    String pathToCheck = requestUri;
    String normalizedBasePath =
        basePath.endsWith("/") ? basePath.substring(0, basePath.length() - 1) : basePath;
    if (!"/".equals(normalizedBasePath)
        && !normalizedBasePath.isEmpty()
        && requestUri.startsWith(normalizedBasePath)) {
      pathToCheck = requestUri.substring(normalizedBasePath.length());
    }
    return "/silent-callback".equals(pathToCheck) || "/silent-callback/".equals(pathToCheck);
  }

  /**
   * Serve the Vite-built {@code silent-callback.html} shell. Substitutes
   * {@code ${basePath}} the same way {@link IndexResource#getIndexFile}
   * does for the SPA, so the emitted {@code <script>} tag resolves to the
   * correct deploy-time prefix. Cached by {@link IndexResource} keyed on
   * base path.
   */
  private void writeSilentCallbackHtml(HttpServletRequest req, HttpServletResponse resp)
      throws IOException {
    // Same 304 rule as the SPA shell: skip ETag revalidation when the response body
    // carries a per-request CSP nonce (a cached body would carry a stale one and the
    // browser would refuse to execute the script). Everywhere else the strong ETag
    // makes the second load a ~150-byte 304.
    String etag = IndexResource.getSilentCallbackEtag(this.basePath);
    if (etag != null && !cspRequiresPerRequestBody()) {
      resp.setHeader("ETag", etag);
      String ifNoneMatch = req.getHeader("If-None-Match");
      if (etag.equals(ifNoneMatch)) {
        resp.setStatus(HttpServletResponse.SC_NOT_MODIFIED);
        return;
      }
    }
    final String cspNonce = (String) req.getAttribute(CspNonceHandler.CSP_NONCE_ATTRIBUTE);
    String body = IndexResource.getSilentCallbackFile(this.basePath, cspNonce);
    if (body == null) {
      // UI assets not on classpath (no-ui mode) — behave like the SPA fallback would.
      resp.sendError(HttpServletResponse.SC_NOT_FOUND);
      return;
    }
    resp.setStatus(HttpServletResponse.SC_OK);
    resp.setContentType("text/html");
    resp.getWriter().write(body);
  }

  /**
   * True when the configured CSP policy contains the {@code __CSP_NONCE__} placeholder, which
   * {@link CspNonceHandler} replaces with a fresh per-request value. In that mode the response
   * body's inline scripts must match the header's nonce on every load, so we can't safely 304
   * (the cached body would carry a stale nonce). False on the default deployment (no CSP
   * configured) and on deployments that use {@code 'self'} / hash-based policies.
   */
  private boolean cspRequiresPerRequestBody() {
    if (webConfiguration == null) {
      return false;
    }
    CspHeaderFactory csp = webConfiguration.getCspHeaderFactory();
    if (csp == null) {
      return false;
    }
    return csp.build().values().stream()
        .anyMatch(v -> v != null && v.contains(CspNonceHandler.CSP_NONCE_PLACEHOLDER));
  }

  /**
   * Pick a {@code Cache-Control} policy by path shape.
   *
   * <ul>
   *   <li><b>Hashed assets under {@code /assets/} and {@code /images/}</b> — names are
   *       content-addressed by Vite (e.g. {@code index-Z3O_FBkA.js},
   *       {@code landing-page-header-bg-DcT5-tmD.svg}). The filename changes whenever the body
   *       changes, so the browser can cache forever and not even ask the server again. Emit
   *       {@code public, max-age=31536000, immutable}.
   *   <li><b>SPA HTML / fallback routes</b> — the shell that references the hashed asset names.
   *       Must NOT be long-cached, else a fresh deploy lands and clients keep a stale shell
   *       pointing at chunks that no longer exist. Emit {@code no-cache, must-revalidate} so
   *       the browser revalidates every load; {@link IndexResource} attaches an ETag so the
   *       revalidate settles as a tiny 304 when nothing changed.
   *   <li><b>Unhashed static files</b> (e.g. {@code favicon.ico}, {@code manifest.json}) — fall
   *       through with no explicit Cache-Control so the browser's heuristic kicks in. Adding a
   *       short {@code max-age} here is possible but low-ROI; revisit if logs show high
   *       refetch rates.
   * </ul>
   */
  private void applyCacheControl(HttpServletRequest req, HttpServletResponse resp) {
    String requestUri = req.getRequestURI();
    String pathToCheck = stripBasePath(requestUri);
    if ((pathToCheck.startsWith(ASSETS_PREFIX) || pathToCheck.startsWith(IMAGES_PREFIX))
        && HASHED_ASSET.matcher(pathToCheck).matches()) {
      resp.setHeader("Cache-Control", IMMUTABLE_CACHE);
      return;
    }
    if (requestUri.endsWith("/") || requestUri.endsWith(".html") || isSpaRoute(requestUri)) {
      resp.setHeader("Cache-Control", REVALIDATE_CACHE);
    }
  }

  private String stripBasePath(String requestUri) {
    String normalizedBasePath =
        basePath.endsWith("/") ? basePath.substring(0, basePath.length() - 1) : basePath;
    if (!"/".equals(normalizedBasePath)
        && !normalizedBasePath.isEmpty()
        && requestUri.startsWith(normalizedBasePath)) {
      return requestUri.substring(normalizedBasePath.length());
    }
    return requestUri;
  }

  /**
   * Check whether {@code Accept-Encoding} accepts {@code encoding} with a positive q-value.
   *
   * <p>RFC 7231 §5.3.4: a coding with {@code q=0} (or {@code q=0.0}, {@code q=0.000}) is
   * explicitly refused by the client; any positive q (default {@code 1.0}) means accepted. The
   * previous implementation matched {@code q=0.5} as "disabled" because it did a substring
   * search for {@code "q=0"} — fixed here by parsing the q-value as a double.
   *
   * <p>Coding name match is exact, not prefix — {@code "brand"} no longer matches {@code "br"}.
   * Wildcard ({@code "*"}) is honored as a fallback if no explicit match is present.
   */
  private boolean supportsEncoding(String acceptEncoding, String encoding) {
    if (acceptEncoding == null || acceptEncoding.isEmpty()) {
      return false;
    }
    String target = encoding.toLowerCase(Locale.ROOT);
    boolean wildcardEnabled = false;
    for (String enc : acceptEncoding.toLowerCase(Locale.ROOT).split(",")) {
      String[] parts = enc.trim().split(";");
      String name = parts[0].trim();
      boolean isTarget = name.equals(target);
      boolean isWildcard = name.equals("*");
      if (!isTarget && !isWildcard) {
        continue;
      }
      boolean enabled = parseQValue(parts) > 0.0;
      if (isTarget) {
        return enabled;
      }
      wildcardEnabled = enabled;
    }
    return wildcardEnabled;
  }

  /**
   * Parse the {@code q=} parameter from a split {@code Accept-Encoding} entry. Defaults to
   * {@code 1.0} when no q is present and when q is malformed (RFC 7231 says: ignore the
   * parameter, default applies).
   */
  private static double parseQValue(String[] parts) {
    for (int i = 1; i < parts.length; i++) {
      String param = parts[i].trim();
      if (param.startsWith("q=")) {
        try {
          return Double.parseDouble(param.substring(2).trim());
        } catch (NumberFormatException ignored) {
          // Malformed q — fall through to default 1.0.
        }
      }
    }
    return 1.0;
  }

  /**
   * Whether {@code requestedPath} resolves inside {@code resourceRoot}. A path that normalizes to a
   * location outside the root (for example one carrying parent-directory segments) is rejected so it
   * is answered with 404 like any unknown asset instead of being resolved further. A null or empty
   * path maps to the root itself.
   */
  static boolean staysWithinRoot(String resourceRoot, String requestedPath) {
    if (requestedPath == null || requestedPath.isEmpty()) {
      return true;
    }
    try {
      Path root = Paths.get(resourceRoot).normalize();
      Path resolved = Paths.get(resourceRoot, requestedPath).normalize();
      return resolved.startsWith(root);
    } catch (InvalidPathException e) {
      // A path the filesystem cannot even parse never addresses a real asset; fail closed.
      return false;
    }
  }

  private static String requestedPath(HttpServletRequest req) {
    String servletPath = req.getServletPath() == null ? "" : req.getServletPath();
    String pathInfo = req.getPathInfo() == null ? "" : req.getPathInfo();
    return servletPath + pathInfo;
  }

  private String getPathToCheck(HttpServletRequest req, String requestUri, String extension) {
    String pathToCheck = requestUri;
    String contextPath = req.getContextPath();
    if (contextPath != null && requestUri.startsWith(contextPath)) {
      pathToCheck = requestUri.substring(contextPath.length());
    }

    // Reject path traversal attempts early
    if (pathToCheck.contains("..")) {
      LOG.warn("Path traversal attempt detected in request: {}", requestUri);
      return null;
    }

    String fullPath =
        this.resourcePath + (pathToCheck.startsWith("/") ? "" : "/") + pathToCheck + extension;

    // Validate against path traversal attacks
    try {
      Path normalizedPath = Paths.get(fullPath).normalize();
      Path baseResourcePath = Paths.get(this.resourcePath).normalize();

      // Check path is within resource directory
      if (!normalizedPath.startsWith(baseResourcePath)) {
        LOG.warn("Path traversal attempt detected: {} escaped resource directory", requestUri);
        return null;
      }

      // Additional check: normalized path should not go backwards
      if (normalizedPath.toString().contains("..")) {
        LOG.warn("Path contains .. after normalization: {}", requestUri);
        return null;
      }
    } catch (Exception e) {
      LOG.debug("Path validation failed for {}: {}", requestUri, e.getMessage());
      return null;
    }

    return fullPath;
  }

  private void serveCompressed(
      HttpServletRequest req,
      HttpServletResponse resp,
      String requestUri,
      String contentEncoding,
      String extension)
      throws ServletException, IOException {
    resp.setHeader("Content-Encoding", contentEncoding);
    // Tell intermediate caches the response body varies by Accept-Encoding. Without this a
    // shared cache (CDN, corporate proxy) may serve a brotli body to a client that only sent
    // `Accept-Encoding: gzip` (or vice versa) because it doesn't know the negotiated encoding
    // is request-dependent.
    //
    // Merge rather than overwrite — another filter (CORS, security headers) may have already
    // set `Vary: Origin` or similar. Browsers and shared caches concatenate multiple Vary
    // headers OR a single comma-separated value. We deliberately use the comma-separated
    // form because it's the more conservative choice for older intermediaries.
    appendVaryHeader(resp, "Accept-Encoding");
    String mimeType = req.getServletContext().getMimeType(requestUri);

    HttpServletRequestWrapper compressedReq =
        new HttpServletRequestWrapper(req) {
          @Override
          public String getPathInfo() {
            String pathInfo = super.getPathInfo();
            return pathInfo != null ? pathInfo + "." + extension : null;
          }

          @Override
          public String getRequestURI() {
            return super.getRequestURI() + "." + extension;
          }
        };

    HttpServletResponseWrapper compressedResp =
        new HttpServletResponseWrapper(resp) {
          @Override
          public void setContentType(String type) {
            if (mimeType != null) {
              super.setContentType(mimeType);
            } else {
              super.setContentType(type);
            }
          }
        };

    super.doGet(compressedReq, compressedResp);
  }

  /**
   * Serves WebAssembly with a {@code Content-Type} of exactly {@code application/wasm}.
   *
   * <p>Dropwizard's {@link AssetServlet} sets its default charset on every asset it serves.
   * Browsers ignore a charset on other types, but WebAssembly's streaming compile rejects any
   * {@code Content-Type} other than {@code application/wasm}, parameters included. The browser's
   * DuckDB, which reads CSV uploads, then never starts, and every upload waits for its fallback
   * reader.
   */
  private static HttpServletResponse withoutWasmCharset(HttpServletResponse resp) {
    return new HttpServletResponseWrapper(resp) {
      private boolean wasm;

      @Override
      public void setContentType(String type) {
        wasm = type != null && WASM_MEDIA_TYPE.equalsIgnoreCase(type.split(";", 2)[0].trim());
        super.setContentType(wasm ? WASM_MEDIA_TYPE : type);
      }

      @Override
      public void setCharacterEncoding(String charset) {
        if (!wasm) {
          super.setCharacterEncoding(charset);
        }
      }
    };
  }

  /**
   * Append a value to the {@code Vary} response header without clobbering any existing one.
   *
   * <p>Browsers and shared caches treat {@code Vary} as a comma-separated list (RFC 7231
   * §7.1.4). Reading one header and then calling {@code setHeader} would discard a {@code Vary:
   * Origin} that an upstream CORS filter may already have set; we instead merge all header lines.
   * Dedupe is per-token (split on comma, trim, case-insensitive equals) — a substring check would
   * falsely match {@code Accept} against {@code Accept-Encoding} and would also miss duplicates
   * separated by inconsistent whitespace.
   */
  private static void appendVaryHeader(HttpServletResponse resp, String value) {
    String target = value.trim();
    Map<String, String> tokens = new LinkedHashMap<>();
    Collection<String> existingHeaders = resp.getHeaders("Vary");
    if (existingHeaders != null) {
      for (String header : existingHeaders) {
        if (header == null || header.isBlank()) {
          continue;
        }
        for (String token : header.split(",")) {
          String trimmed = token.trim();
          if (!trimmed.isEmpty()) {
            tokens.putIfAbsent(trimmed.toLowerCase(Locale.ROOT), trimmed);
          }
        }
      }
    }
    tokens.putIfAbsent(target.toLowerCase(Locale.ROOT), target);
    resp.setHeader("Vary", String.join(", ", tokens.values()));
  }

  /**
   * Check if the request URI looks like an SPA route (not a static asset)
   * Static assets typically have file extensions, SPA routes don't
   * @param requestUri The request URI to check
   * @return true if this should be treated as an SPA route, false if it's a static asset
   */
  boolean isSpaRoute(String requestUri) {
    // Remove base path if present
    String pathToCheck = requestUri;
    String normalizedBasePath =
        basePath.endsWith("/") ? basePath.substring(0, basePath.length() - 1) : basePath;

    if (!"/".equals(normalizedBasePath)
        && !normalizedBasePath.isEmpty()
        && requestUri.startsWith(normalizedBasePath)) {
      pathToCheck = requestUri.substring(normalizedBasePath.length());
    }

    // API and OpenAPI routes should never be rewritten to index.html
    if (pathToCheck.startsWith("/api/") || pathToCheck.startsWith("/openapi")) {
      return false;
    }

    // Known static resource directories should not be rewritten.
    if (pathToCheck.startsWith(ASSETS_PREFIX)
        || pathToCheck.startsWith(IMAGES_PREFIX)
        || pathToCheck.startsWith("/favicons/")) {
      return false;
    }

    String fileName = pathToCheck.substring(pathToCheck.lastIndexOf('/') + 1);
    if (fileName.isEmpty()) {
      return true;
    }

    int dotIndex = fileName.lastIndexOf('.');
    if (dotIndex <= 0 || dotIndex == fileName.length() - 1) {
      return true;
    }

    String extension = fileName.substring(dotIndex + 1).toLowerCase(Locale.ROOT);
    return !STATIC_FILE_EXTENSIONS.contains(extension);
  }
}
