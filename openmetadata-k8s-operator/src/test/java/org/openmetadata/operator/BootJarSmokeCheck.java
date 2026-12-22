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

package org.openmetadata.operator;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import com.cronutils.model.CronType;
import com.cronutils.model.definition.CronDefinitionBuilder;
import com.cronutils.parser.CronParser;
import io.fabric8.kubernetes.client.ConfigBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import io.kubernetes.client.openapi.ApiClient;
import io.kubernetes.client.openapi.apis.VersionApi;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatusType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs against the boot jar alone, from the operator's CI action:
 * {@code java -cp <boot jar> BootJarSmokeCheck.java}. It reaches what the operator reaches at
 * runtime through other libraries or ServiceLoader, which jdeps on the operator's own classes does
 * not see: the fabric8 HTTP client, the Kubernetes Java client, Logback and its config,
 * Prometheus and cron-utils. Not a unit test: surefire's classpath is not the boot jar.
 * ADR:2026-11-30-the-k8s-operator-boot-jar-ships-only-what-the-operator-declares
 */
public final class BootJarSmokeCheck {

  private static final String UNREACHABLE_API_SERVER = "http://127.0.0.1:1";
  private static final String FABRIC8_OKHTTP_CLIENT =
      "io.fabric8.kubernetes.client.okhttp.OkHttpClientImpl";

  private BootJarSmokeCheck() {}

  public static void main(String[] args) {
    checkFabric8UsesOkHttp();
    new VersionApi(new ApiClient());
    check(
        LoggerFactory.getILoggerFactory() instanceof LoggerContext context
            && context.getLogger(Logger.ROOT_LOGGER_NAME).getLevel() == Level.INFO,
        "SLF4J is not bound to Logback with the operator's logback.xml at INFO");
    check("success".equals(PipelineStatusType.SUCCESS.value()), "PipelineStatusType did not load");
    new PrometheusMeterRegistry(PrometheusConfig.DEFAULT).scrape();
    new CronParser(CronDefinitionBuilder.instanceDefinitionFor(CronType.UNIX)).parse("* * * * *");
    System.out.println("The boot jar loads the operator's runtime dependencies.");
  }

  private static void checkFabric8UsesOkHttp() {
    try (KubernetesClient client =
        new KubernetesClientBuilder()
            .withConfig(new ConfigBuilder().withMasterUrl(UNREACHABLE_API_SERVER).build())
            .build()) {
      String httpClient = client.getHttpClient().getClass().getName();
      check(FABRIC8_OKHTTP_CLIENT.equals(httpClient), "fabric8 picked " + httpClient);
    }
  }

  private static void check(boolean passed, String failure) {
    if (!passed) {
      throw new IllegalStateException(failure);
    }
  }
}
