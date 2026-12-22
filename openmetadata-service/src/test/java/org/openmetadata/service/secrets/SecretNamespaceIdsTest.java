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

package org.openmetadata.service.secrets;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.services.ServiceType;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.secrets.SecretLedgerNamespaceTest.IdStyle;
import org.openmetadata.service.secrets.SecretsManager.SecretInventory;

/**
 * Ids another prefix or cluster name produced, rebuilt by the deployment that now runs under a
 * different one. They have to match what that deployment wrote character for character.
 */
class SecretNamespaceIdsTest {
  private static final String FERNET_KEY = "-uvd2sz2yfe3XoJZnBk3Aw9o_CjL36hHv_yFJlZL3-g=";
  private static final SecretNamespace OLD = new SecretNamespace("q", "d");
  private static final UUID PIPELINE = UUID.fromString("0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0");

  @ParameterizedTest
  @CsvSource({
    "SLASH,/q/d/database/svc,/q/d/pipeline/0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0,/q/d/bot/ingestion-bot",
    "DASH,qd-database-svc,qd-pipeline-0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0,qd-bot-ingestion-bot",
    "UNDERSCORE,qd_database_svc,qd_pipeline_0f1e2d3c4b5a69788796a5b4c3d2e1f0,qd_bot_ingestionbot"
  })
  void anotherNamespaceBuildsTheRootsThatDeploymentWrote(
      IdStyle style, String serviceRoot, String pipelineRoot, String botRoot) {
    InMemorySecretsManager manager = style.manager("p", "c");

    assertEquals(serviceRoot, manager.serviceRoot(OLD, ServiceType.DATABASE, "svc"));
    assertEquals(pipelineRoot, manager.pipelineRoot(OLD, PIPELINE));
    assertEquals(botRoot, manager.botRoot(OLD, "ingestion-bot"));
  }

  @ParameterizedTest
  @CsvSource({"SLASH,/p/c/workflow/test", "DASH,pc-workflow-test", "UNDERSCORE,pc_workflow_test"})
  void theCurrentNamespaceBuildsTheIdsItAlwaysDid(IdStyle style, String workflowRoot) {
    InMemorySecretsManager manager = style.manager("p", "c");

    assertEquals(workflowRoot, manager.workflowRoot(manager.namespace(), "test"));
    assertEquals(workflowRoot, manager.buildSecretId(true, "workflow", "test"));
  }

  @Test
  void aBotTokenWrittenUnderAnotherNamespaceIsTheBotsOwn() {
    Fernet.getInstance().setFernetKey(FERNET_KEY);
    InMemorySecretsManager old = IdStyle.SLASH.manager(OLD.prefix(), OLD.clusterName());
    InMemorySecretsManager current = IdStyle.SLASH.manager("p", "c");
    AuthenticationMechanism mechanism =
        new AuthenticationMechanism()
            .withAuthType(AuthenticationMechanism.AuthType.JWT)
            .withConfig(
                new JWTAuthMechanism()
                    .withJWTToken("bot-token")
                    .withJWTTokenExpiry(JWTTokenExpiry.Unlimited));
    old.encryptAuthenticationMechanism("ingestion-bot", mechanism);

    SecretInventory inventory = current.secretInventory("ingestion-bot", mechanism, OLD);

    assertEquals(
        Set.of("/q/d/bot/ingestion-bot/config/jwttoken"), current.ownReferences(inventory));
    assertEquals(
        Set.of(),
        current.ownReferences(
            current.secretInventory("ingestion-bot", mechanism, current.namespace())));
  }

  @ParameterizedTest
  @CsvSource({"SLASH,/p/om_prod/", "DASH,pom-prod-", "UNDERSCORE,pomprod_"})
  void storedReferencesCarryTheNamespaceAsTheProviderCleansIt(IdStyle style, String prefix) {
    InMemorySecretsManager manager = style.manager("p", "c");

    assertEquals(prefix, manager.referencePrefix(new SecretNamespace("p", "om.prod")));
  }
}
