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
import static org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType.Mysql;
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
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.secretsmanager.model.ListSecretsRequest;
import software.amazon.awssdk.services.secretsmanager.model.ListSecretsResponse;
import software.amazon.awssdk.services.secretsmanager.model.SecretListEntry;

/**
 * End-to-end test of {@link AWSSecretsManager} against a real AWS Secrets Manager backend emulated
 * by the suite's LocalStack. Exercises the create/update/read/exist/delete paths and the
 * connection-encrypt flow through the real AWS SDK and the rate limiter, rather than Mockito stand-
 * ins.
 *
 * <p>Each method resets the static {@link AWSSecretsManager} instance. The server uses the database
 * secrets manager, so no request reads that instance; the lock only keeps this class's methods in
 * turn.
 */
@ResourceLock(value = SharedResourceLocks.AWS_SECRETS_MANAGER, mode = ResourceAccessMode.READ_WRITE)
class AWSSecretsManagerLocalStackIT {

  private static final String FERNET_KEY = "jJ/9sz0g0OHxsfxOoSfdFdmk3ysNmPRnH3TUAbz3IHA=";

  private AWSSecretsManager secretsManager;
  private SecretsManagerClient rawClient;

  private boolean borrowedFernetKey;

  @BeforeEach
  void setUp() throws Exception {
    // The server may already hold a key that encrypted data of other tests; only borrow one.
    borrowedFernetKey = !Fernet.getInstance().isKeyDefined();
    if (borrowedFernetKey) {
      Fernet.getInstance().setFernetKey(FERNET_KEY);
    }
    resetSingleton();
    rawClient = newSecretsManagerClient();
    secretsManager = AWSSecretsManager.getInstance(localStackConfig());
    secretsManager.setSecretsClient(rawClient);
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
  void anOwnedSecretHeldUnderItsArnIsDeletedWithItsOwner() {
    OwnedSecrets owned = secretsManager.ownedSecrets();
    SecretOwner owner = SecretOwner.builder("localstack").id(UUID.randomUUID()).build();
    String secretName = ownedSecretName(owned, owner);
    String arn = rawClient.describeSecret(request -> request.secretId(secretName)).arn();

    owned.delete(Set.of(SECRET_FIELD_PREFIX + arn), owner);

    assertFalse(
        secretsManager.existSecret(secretName),
        "a secret held under its ARN must be deleted with its owner");
  }

  @Test
  void createReadAndUpdateRoundTripAgainstLocalStack() {
    String secretName = "/openmetadata/it/round-trip";

    assertFalse(secretsManager.existSecret(secretName), "a never-created secret must not exist");

    secretsManager.upsertSecret(secretName, "first-value");
    assertTrue(secretsManager.existSecret(secretName), "the stored secret must now exist");
    assertEquals("first-value", secretsManager.getSecret(secretName));

    secretsManager.upsertSecret(secretName, "rotated-value");
    assertEquals(
        "rotated-value",
        secretsManager.getSecret(secretName),
        "a second upsert must update the existing secret in place");
  }

  @Test
  void existSecretReturnsFalseForAGenuinelyMissingSecret() {
    assertFalse(secretsManager.existSecret("/openmetadata/it/never-created"));
  }

  @Test
  void deleteRemovesTheSecretFromTheVault() {
    String secretName = "/openmetadata/it/to-delete";
    secretsManager.upsertSecret(secretName, "value");
    assertTrue(secretsManager.existSecret(secretName));

    secretsManager.deleteSecretInternal(secretName);

    assertFalse(secretsManager.existSecret(secretName), "a force-deleted secret must not exist");
  }

  @Test
  void encryptingAConnectionPersistsThePasswordInTheVault() {
    String password = "openmetadata-localstack-secret";
    Map<String, Map<String, String>> mysqlConnection =
        Map.of("authType", Map.of("password", password));

    secretsManager.encryptServiceConnectionConfig(
        mysqlConnection, Mysql.value(), "ls-service", ServiceType.DATABASE);

    ListSecretsResponse listed = rawClient.listSecrets(ListSecretsRequest.builder().build());
    boolean retrievableFromVault =
        listed.secretList().stream()
            .map(SecretListEntry::name)
            .map(secretsManager::getSecret)
            .anyMatch(password::equals);
    assertTrue(
        retrievableFromVault,
        "the connection password must be stored and retrievable from the vault");
  }

  @Test
  void hardDeletingAMigratedServiceRemovesTheSecretAtItsOldPath() {
    String serviceName = "ls-fabric-migrated";
    String legacySecretName =
        secretsManager.buildSecretId(true, "database", serviceName) + "/clientsecret";
    secretsManager.upsertSecret(legacySecretName, "legacy-client-secret");

    secretsManager.deleteSecretsFromServiceConnectionConfig(
        fabricConnection("secret:" + legacySecretName),
        "MicrosoftFabric",
        serviceName,
        ServiceType.DATABASE);

    assertFalse(
        secretsManager.existSecret(legacySecretName),
        "the secret the moved field still references must be deleted with the service");
  }

  @Test
  void hardDeleteKeepsAVaultSecretTheServiceOnlyReferences() {
    String sharedSecretName = "/shared/vault/ls-fabric-client-secret";
    secretsManager.upsertSecret(sharedSecretName, "managed-by-the-user");

    secretsManager.deleteSecretsFromServiceConnectionConfig(
        fabricConnection("secret:" + sharedSecretName),
        "MicrosoftFabric",
        "ls-fabric-shared",
        ServiceType.DATABASE);

    assertTrue(
        secretsManager.existSecret(sharedSecretName),
        "a secret the user manages outside the service must survive its hard delete");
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

  private static SecretsManagerClient newSecretsManagerClient() {
    return SecretsManagerClient.builder()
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
    Field instanceField = AWSSecretsManager.class.getDeclaredField("instance");
    instanceField.setAccessible(true);
    instanceField.set(null, null);
  }
}
