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
package org.openmetadata.service.secrets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.secrets.SecretsManager.SECRET_FIELD_PREFIX;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.schema.entity.services.ServiceType;
import org.openmetadata.schema.security.secrets.Parameters;
import org.openmetadata.schema.services.connections.database.SnowflakeConnection;
import org.openmetadata.service.fernet.Fernet;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.ssm.SsmClient;

/**
 * End-to-end test of {@link AWSSSMSecretsManager} against a real AWS SSM Parameter Store backend
 * emulated by the suite's LocalStack. Exercises the create/update/read/exist/delete paths
 * through the real AWS SDK and the rate limiter.
 *
 * <p>Each method resets the static {@link AWSSSMSecretsManager} instance. The server uses the
 * database secrets manager, so no request reads that instance; the lock only keeps this class's
 * methods in turn.
 */
@ResourceLock(
    value = SharedResourceLocks.AWS_SSM_SECRETS_MANAGER,
    mode = ResourceAccessMode.READ_WRITE)
class AWSSSMSecretsManagerLocalStackIT {

  private static final String FERNET_KEY = "jJ/9sz0g0OHxsfxOoSfdFdmk3ysNmPRnH3TUAbz3IHA=";

  private AWSSSMSecretsManager secretsManager;
  private SsmClient rawClient;

  private boolean borrowedFernetKey;

  @BeforeEach
  void setUp() throws Exception {
    // The server may already hold a key that encrypted data of other tests; only borrow one.
    borrowedFernetKey = !Fernet.getInstance().isKeyDefined();
    if (borrowedFernetKey) {
      Fernet.getInstance().setFernetKey(FERNET_KEY);
    }
    resetSingleton();
    rawClient = newSsmClient();
    secretsManager = AWSSSMSecretsManager.getInstance(localStackConfig());
    secretsManager.setSsmClient(rawClient);
  }

  @AfterEach
  void tearDown() throws Exception {
    if (borrowedFernetKey) {
      Fernet.getInstance().setFernetKey((String) null);
    }
    if (rawClient != null) {
      rawClient.close();
    }
    resetSingleton();
  }

  @Test
  void anOwnedParameterHeldUnderItsArnIsDeletedWithItsOwner() {
    OwnedSecrets owned = secretsManager.ownedSecrets();
    SecretOwner owner = SecretOwner.builder("localstack").id(UUID.randomUUID()).build();
    String parameterName = ownedSecretName(owned, owner);
    String arn = rawClient.getParameter(request -> request.name(parameterName)).parameter().arn();

    owned.delete(Set.of(SECRET_FIELD_PREFIX + arn), owner);

    assertFalse(
        secretsManager.existSecret(parameterName),
        "a parameter held under its ARN must be deleted by its name");
  }

  @Test
  void createReadAndUpdateRoundTripAgainstLocalStack() {
    String parameterName = "/openmetadata/it/ssm-round-trip";

    assertFalse(
        secretsManager.existSecret(parameterName), "a never-created parameter must not exist");

    secretsManager.upsertSecret(parameterName, "first-value");
    assertTrue(secretsManager.existSecret(parameterName), "the stored parameter must now exist");
    assertEquals("first-value", secretsManager.getSecret(parameterName));

    secretsManager.upsertSecret(parameterName, "rotated-value");
    assertEquals(
        "rotated-value",
        secretsManager.getSecret(parameterName),
        "a second upsert must overwrite the existing parameter");
  }

  @Test
  void existSecretReturnsFalseForAGenuinelyMissingParameter() {
    assertFalse(secretsManager.existSecret("/openmetadata/it/ssm-never-created"));
  }

  @Test
  void deleteRemovesTheParameterFromTheStore() {
    String parameterName = "/openmetadata/it/ssm-to-delete";
    secretsManager.upsertSecret(parameterName, "value");
    assertTrue(secretsManager.existSecret(parameterName));

    secretsManager.deleteSecretInternal(parameterName);

    assertFalse(secretsManager.existSecret(parameterName), "a deleted parameter must not exist");
  }

  @Test
  void hardDeletingAMigratedServiceRemovesTheParameterAtItsOldPath() {
    String serviceName = "ssm-fabric-migrated";
    String legacyParameterName =
        secretsManager.buildSecretId(true, "database", serviceName) + "/clientsecret";
    secretsManager.upsertSecret(legacyParameterName, "legacy-client-secret");

    secretsManager.deleteSecretsFromServiceConnectionConfig(
        fabricConnection("secret:" + legacyParameterName),
        "MicrosoftFabric",
        serviceName,
        ServiceType.DATABASE);

    assertFalse(
        secretsManager.existSecret(legacyParameterName),
        "the parameter the moved field still references must be deleted with the service");
  }

  @Test
  void hardDeleteKeepsAParameterTheServiceOnlyReferences() {
    String sharedParameterName = "/shared/vault/ssm-fabric-client-secret";
    secretsManager.upsertSecret(sharedParameterName, "managed-by-the-user");

    secretsManager.deleteSecretsFromServiceConnectionConfig(
        fabricConnection("secret:" + sharedParameterName),
        "MicrosoftFabric",
        "ssm-fabric-shared",
        ServiceType.DATABASE);

    assertTrue(
        secretsManager.existSecret(sharedParameterName),
        "a parameter the user manages outside the service must survive its hard delete");
  }

  private static Map<String, Object> fabricConnection(String clientSecret) {
    return Map.of(
        "hostPort", "fabric.datawarehouse.fabric.microsoft.com",
        "clientId", "client-id",
        "tenantId", "tenant-id",
        "authType", Map.of("clientSecret", clientSecret));
  }

  private SecretsManager.SecretsConfig localStackConfig() {
    Parameters parameters = new Parameters();
    parameters.setAdditionalProperty("region", TestSuiteBootstrap.LOCALSTACK_REGION);
    parameters.setAdditionalProperty("accessKeyId", TestSuiteBootstrap.LOCALSTACK_ACCESS_KEY);
    parameters.setAdditionalProperty("secretAccessKey", TestSuiteBootstrap.LOCALSTACK_SECRET_KEY);
    return new SecretsManager.SecretsConfig(
        "openmetadata", "prefix", List.of("managed-by:openmetadata"), parameters);
  }

  private static SsmClient newSsmClient() {
    return SsmClient.builder()
        .endpointOverride(TestSuiteBootstrap.localStackEndpoint())
        .region(Region.of(TestSuiteBootstrap.LOCALSTACK_REGION))
        .credentialsProvider(
            StaticCredentialsProvider.create(
                AwsBasicCredentials.create(
                    TestSuiteBootstrap.LOCALSTACK_ACCESS_KEY,
                    TestSuiteBootstrap.LOCALSTACK_SECRET_KEY)))
        .build();
  }

  private static String ownedSecretName(OwnedSecrets owned, SecretOwner owner) {
    SnowflakeConnection stored =
        (SnowflakeConnection)
            owned.encrypt(
                new SnowflakeConnection().withPassword("owned"),
                owner,
                List.of("connection"),
                Set.of());
    return Fernet.getInstance()
        .decryptIfApplies(stored.getPassword())
        .substring(SECRET_FIELD_PREFIX.length());
  }

  private static void resetSingleton() throws Exception {
    Field instanceField = AWSSSMSecretsManager.class.getDeclaredField("instance");
    instanceField.setAccessible(true);
    instanceField.set(null, null);
  }
}
