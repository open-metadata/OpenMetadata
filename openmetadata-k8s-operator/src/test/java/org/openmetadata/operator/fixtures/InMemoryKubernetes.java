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

package org.openmetadata.operator.fixtures;

import io.fabric8.kubernetes.api.model.Event;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMixedDispatcher;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import io.fabric8.mockwebserver.Context;
import io.fabric8.mockwebserver.MockWebServer;
import io.fabric8.mockwebserver.ServerRequest;
import io.fabric8.mockwebserver.ServerResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;

/**
 * An in-memory Kubernetes API that stores objects and evaluates label selectors, so label-based
 * pod lookups are tested against real matching rather than mocked client calls. A test can also
 * script the answer to one request path, ahead of the stored objects.
 */
public final class InMemoryKubernetes implements AutoCloseable {

  private final KubernetesMockServer server;
  private final KubernetesClient client;

  private InMemoryKubernetes(KubernetesMockServer server) {
    this.server = server;
    this.client = server.createClient();
  }

  public static InMemoryKubernetes start() {
    Map<ServerRequest, Queue<ServerResponse>> scriptedResponses = new HashMap<>();
    KubernetesMockServer server =
        new KubernetesMockServer(
            new Context(),
            new MockWebServer(),
            scriptedResponses,
            new KubernetesMixedDispatcher(scriptedResponses),
            false);
    server.init();
    return new InMemoryKubernetes(server);
  }

  public KubernetesClient client() {
    return client;
  }

  /** Answers every GET of {@code pathWithQuery} with {@code code} and {@code body} from now on. */
  public void answerGet(String pathWithQuery, int code, Object body) {
    server.expect().get().withPath(pathWithQuery).andReturn(code, body).always();
  }

  public List<String> podNames(String namespace) {
    return client.pods().inNamespace(namespace).list().getItems().stream()
        .map(pod -> pod.getMetadata().getName())
        .sorted()
        .toList();
  }

  public List<Event> events(String namespace, String reason) {
    return client.v1().events().inNamespace(namespace).list().getItems().stream()
        .filter(event -> reason.equals(event.getReason()))
        .toList();
  }

  @Override
  public void close() {
    client.close();
    server.destroy();
  }
}
