/*
 *  Copyright 2026 Collate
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
package org.openmetadata.service.rdf.storage;

import static java.net.HttpURLConnection.HTTP_FORBIDDEN;
import static java.net.HttpURLConnection.HTTP_NOT_FOUND;
import static java.net.HttpURLConnection.HTTP_UNAUTHORIZED;

import java.net.http.HttpHeaders;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.apache.jena.atlas.web.HttpException;

/**
 * What a Fuseki dataset guarantees for indexing, read from its {@code OPTIONS /<dataset>/data}
 * response. The OpenMetadata Graph Store extension advertises these guarantees, and a dataset
 * without it is refused: from Jena 6.3.0 stock Fuseki rejects an RDF Thrift row over 100 KB, and
 * indexing uploads entities as RDF Thrift. A guarantee the extension leaves unmet is reported
 * instead. A bound of {@link Long#MAX_VALUE} means the server advertised none, so the client's own
 * upload budget and write deadline apply. The extension also advertises {@code
 * tdb2:unionDefaultGraph}, but {@link UnionDefaultGraphProbe} observes it directly instead.
 */
record FusekiWriteCapabilities(
    long timeoutMillis, long maxBytes, List<String> missingGuarantees, int policyAstVersion) {
  static final String REQUEST_ID = "Fuseki-Request-Id";
  static final String ALLOW = "Allow";
  static final String DEADLINE = "X-OpenMetadata-Write-Timeout-Ms";
  static final String LIMIT = "X-OpenMetadata-Max-Upload-Bytes";
  static final String UNION = "X-OpenMetadata-Union-Default-Graph";
  static final String QUERY = "X-OpenMetadata-Query-Timeout-Ms";
  static final String UPDATE = "X-OpenMetadata-Update-Timeout-Ms";
  static final String POLICY_AST = "X-OpenMetadata-Policy-Ast";

  /** The Policy AST protocol version that adds {@code OWNER_IN_TEAM}. */
  static final int OWNER_IN_TEAM_VERSION = 2;

  private static final String REJECTED_CREDENTIALS =
      "Fuseki rejected the RDF credentials for %s (HTTP 401): check rdf.username and rdf.password";
  private static final String UNAUTHORIZED_USER =
      "The RDF user is not authorized for %s (HTTP 403): grant it write access to this dataset in"
          + " Fuseki's shiro.ini";
  private static final String UNUSABLE_ENDPOINT =
      "Fuseki dataset endpoint %s is not usable (HTTP %d)";
  private static final String READ_ONLY_GRAPH_STORE =
      "Fuseki dataset '%s' at %s is read-only (its Graph Store allows %s): serve its data endpoint"
          + " with fuseki:serviceReadWriteGraphStore, or start Fuseki with --update";
  private static final String EXTENSION_REQUIRED =
      "Fuseki dataset '%s' at %s does not run the OpenMetadata Graph Store extension: run the"
          + " openmetadata/fuseki image with OPENMETADATA_EXTENSION_ENABLED=true, or put the"
          + " extension jar on the classpath of a Fuseki started with FusekiServerPlainCmd. Without it,"
          + " Fuseki 6.3 refuses an RDF Thrift row over 100 KB, so a rebuild would drop every"
          + " entity with a longer description or query";
  private static final String APPEND_METHOD = "POST";

  private static final long NOT_ADVERTISED = Long.MAX_VALUE;
  private static final Pattern POSITIVE_LONG = Pattern.compile("[1-9]\\d{0,17}");
  private static final Pattern POSITIVE_VERSION = Pattern.compile("[1-9]\\d{0,8}");
  private static final Predicate<String> IS_POSITIVE =
      value -> POSITIVE_LONG.matcher(value).matches();

  private static final List<Guarantee> GUARANTEES =
      List.of(
          new Guarantee(
              QUERY,
              IS_POSITIVE,
              "arq:queryTimeout is not set, so abandoned queries keep running on Fuseki"),
          new Guarantee(
              UPDATE,
              IS_POSITIVE,
              "arq:updateTimeout is not set, so an abandoned update keeps holding Fuseki's write"
                  + " lock"),
          new Guarantee(
              DEADLINE,
              IS_POSITIVE,
              "the extension advertised no usable write deadline, so the client deadline applies"),
          new Guarantee(
              LIMIT,
              IS_POSITIVE,
              "the extension advertised no usable upload limit, so the client budget applies"));

  /** The extension sends all of these, so any one of them identifies it. */
  private static final List<String> EXTENSION_HEADERS =
      List.of(DEADLINE, LIMIT, UNION, QUERY, UPDATE, POLICY_AST);

  FusekiWriteCapabilities {
    missingGuarantees = List.copyOf(missingGuarantees);
  }

  FusekiWriteCapabilities(long timeoutMillis, long maxBytes, List<String> missingGuarantees) {
    this(timeoutMillis, maxBytes, missingGuarantees, 0);
  }

  /** The dataset filters SPARQL reads by an {@code X-OpenMetadata-Policy-Ast} header. */
  boolean policyAstSupported() {
    return policyAstVersion > 0;
  }

  /** The dataset understands the {@code OWNER_IN_TEAM} leaf, so large teams go by id. */
  boolean supportsOwnerInTeam() {
    return policyAstVersion >= OWNER_IN_TEAM_VERSION;
  }

  /**
   * Interprets the probe of {@code dataset} on {@code server}. Throws when the dataset cannot be
   * used or lacks the extension; a partially configured extension becomes {@link
   * #missingGuarantees}.
   */
  static FusekiWriteCapabilities negotiate(
      final int status, final HttpHeaders headers, final String server, final String dataset) {
    requireUsableStatus(status, server, dataset);
    requireRegisteredDataset(headers, server, dataset);
    requireWritableGraphStore(headers, server, dataset);
    if (!hasExtension(headers)) {
      throw new RdfStorageUnsupportedException(EXTENSION_REQUIRED.formatted(dataset, server));
    }
    return advertisedBy(headers);
  }

  private static void requireUsableStatus(
      final int status, final String server, final String dataset) {
    if (status / 100 != 2) {
      final String message = unusableStatusMessage(status, server, dataset);
      // The status lets the storage's circuit breaker count a gateway reporting Fuseki down.
      throw new IllegalStateException(
          message, HttpException.builder().statusCode(status).statusLine(message).build());
    }
  }

  private static String unusableStatusMessage(
      final int status, final String server, final String dataset) {
    final String endpoint = server + "/" + dataset;
    return switch (status) {
      case HTTP_UNAUTHORIZED -> REJECTED_CREDENTIALS.formatted(endpoint);
      case HTTP_FORBIDDEN -> UNAUTHORIZED_USER.formatted(endpoint);
      case HTTP_NOT_FOUND -> missingDatasetMessage(server, dataset, "HTTP 404");
      default -> UNUSABLE_ENDPOINT.formatted(endpoint, status);
    };
  }

  /**
   * Jetty answers {@code OPTIONS} with 200 for any path, so a success status alone does not prove a
   * dataset exists; only a Fuseki service handling the request adds the request id.
   */
  private static void requireRegisteredDataset(
      final HttpHeaders headers, final String server, final String dataset) {
    if (!hasExtension(headers) && headers.firstValue(REQUEST_ID).isEmpty()) {
      throw new IllegalStateException(
          missingDatasetMessage(
              server,
              dataset,
              "no "
                  + REQUEST_ID
                  + " on the response: nothing is registered under that name, or the endpoint is"
                  + " not Fuseki"));
    }
  }

  /**
   * Indexing appends through Graph Store POST, and Fuseki's read-only Graph Store leaves POST out of
   * {@code Allow}. A response without the header proves nothing either way, so it is not rejected.
   */
  private static void requireWritableGraphStore(
      final HttpHeaders headers, final String server, final String dataset) {
    final List<String> allowed = headers.allValues(ALLOW);
    if (!allowed.isEmpty() && !allowsAppend(allowed)) {
      throw new IllegalStateException(
          READ_ONLY_GRAPH_STORE.formatted(dataset, server, String.join(",", allowed)));
    }
  }

  private static boolean allowsAppend(final List<String> allowed) {
    return allowed.stream()
        .flatMap(methods -> Arrays.stream(methods.split(",")))
        .map(String::trim)
        .anyMatch(APPEND_METHOD::equalsIgnoreCase);
  }

  private static String missingDatasetMessage(
      final String server, final String dataset, final String evidence) {
    return "Fuseki dataset '%s' does not exist at %s (%s)".formatted(dataset, server, evidence);
  }

  private static boolean hasExtension(final HttpHeaders headers) {
    return EXTENSION_HEADERS.stream().anyMatch(header -> headers.firstValue(header).isPresent());
  }

  private static FusekiWriteCapabilities advertisedBy(final HttpHeaders headers) {
    final List<String> missing =
        GUARANTEES.stream()
            .filter(guarantee -> !guarantee.isMetBy(headers))
            .map(Guarantee::missingGuarantee)
            .toList();
    return new FusekiWriteCapabilities(
        bound(headers, DEADLINE), bound(headers, LIMIT), missing, policyAstVersion(headers));
  }

  private static int policyAstVersion(final HttpHeaders headers) {
    final String value = headers.firstValue(POLICY_AST).orElse("");
    return POSITIVE_VERSION.matcher(value).matches() ? Integer.parseInt(value) : 0;
  }

  private static long bound(final HttpHeaders headers, final String header) {
    final String value = headers.firstValue(header).orElse("");
    return IS_POSITIVE.test(value) ? Long.parseLong(value) : NOT_ADVERTISED;
  }

  private record Guarantee(String header, Predicate<String> isMet, String missingGuarantee) {
    boolean isMetBy(final HttpHeaders headers) {
      return headers.firstValue(header).map(isMet::test).orElse(false);
    }
  }
}
