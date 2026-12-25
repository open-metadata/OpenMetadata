/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file
 *  except in compliance with the License. You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software distributed under the
 *  License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND,
 *  either express or implied. See the License for the specific language governing permissions
 *  and limitations under the License.
 */
package org.openmetadata.sdk.fluent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * A fake {@link HttpClient}: records every request and answers each (method, path) with the
 * response object it was given. A request with no canned response fails loudly.
 */
final class RecordingHttpClient implements HttpClient {

  private record Request(String line, Object body, RequestOptions options) {}

  private final Map<String, Object> responses = new HashMap<>();
  private final List<Request> requests = new ArrayList<>();

  RecordingHttpClient respond(HttpMethod method, String path, Object response) {
    responses.put(method + " " + path, response);
    return this;
  }

  /** Each request sent, as "METHOD path", in order. */
  List<String> requestLines() {
    return requests.stream().map(Request::line).toList();
  }

  <T> T lastBody(Class<T> type) {
    return type.cast(requests.getLast().body());
  }

  Map<String, String> lastQueryParams() {
    RequestOptions options = requests.getLast().options();
    return options == null ? Map.of() : options.getQueryParams();
  }

  @Override
  public <T> T execute(HttpMethod method, String path, Object requestBody, Class<T> responseClass) {
    return execute(method, path, requestBody, responseClass, null);
  }

  @Override
  public <T> T execute(
      HttpMethod method,
      String path,
      Object requestBody,
      Class<T> responseClass,
      RequestOptions options) {
    String line = method + " " + path;
    requests.add(new Request(line, requestBody, options));
    if (!responses.containsKey(line)) {
      throw new IllegalStateException("No canned response for " + line);
    }
    return responseClass.cast(responses.get(line));
  }

  @Override
  public <T> CompletableFuture<T> executeAsync(
      HttpMethod method, String path, Object requestBody, Class<T> responseClass) {
    throw new UnsupportedOperationException();
  }

  @Override
  public <T> CompletableFuture<T> executeAsync(
      HttpMethod method,
      String path,
      Object requestBody,
      Class<T> responseClass,
      RequestOptions options) {
    throw new UnsupportedOperationException();
  }

  @Override
  public String executeForString(HttpMethod method, String path, Object requestBody) {
    throw new UnsupportedOperationException();
  }

  @Override
  public String executeForString(
      HttpMethod method, String path, Object requestBody, RequestOptions options) {
    throw new UnsupportedOperationException();
  }

  @Override
  public CompletableFuture<String> executeForStringAsync(
      HttpMethod method, String path, Object requestBody) {
    throw new UnsupportedOperationException();
  }

  @Override
  public CompletableFuture<String> executeForStringAsync(
      HttpMethod method, String path, Object requestBody, RequestOptions options) {
    throw new UnsupportedOperationException();
  }
}
