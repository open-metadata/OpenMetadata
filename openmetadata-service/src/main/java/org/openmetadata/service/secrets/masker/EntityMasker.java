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

package org.openmetadata.service.secrets.masker;

import java.util.Set;
import org.openmetadata.schema.auth.BasicAuthMechanism;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.entity.automations.Workflow;
import org.openmetadata.schema.entity.services.ServiceType;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;

public abstract class EntityMasker {

  // OpenMetadataJWTClientConfig is intentionally NOT exempt: its jwtToken (the token embedded in a
  // server connection) is a @PasswordField and must be masked for non-bot readers. JWTAuthMechanism
  // and BasicAuthMechanism remain exempt because bot auth mechanisms are only ever read by bots.
  protected static final Set<Class<?>> DO_NOT_MASK_CLASSES =
      Set.of(JWTAuthMechanism.class, BasicAuthMechanism.class);

  public abstract Object maskServiceConnectionConfig(
      Object connectionConfig, String connectionType, ServiceType serviceType);

  public abstract void maskAuthenticationMechanism(
      String name, AuthenticationMechanism authenticationMechanism);

  public abstract void maskIngestionPipeline(IngestionPipeline ingestionPipeline);

  public abstract Workflow maskWorkflow(Workflow workflow);

  public abstract Object unmaskServiceConnectionConfig(
      Object connectionConfig,
      Object originalConnectionConfig,
      String connectionType,
      ServiceType serviceType);

  public abstract void unmaskIngestionPipeline(
      IngestionPipeline ingestionPipeline, IngestionPipeline originalIngestionPipeline);

  public abstract void unmaskAuthenticationMechanism(
      String name,
      AuthenticationMechanism authenticationMechanism,
      AuthenticationMechanism originalAuthenticationMechanism);

  public abstract Workflow unmaskWorkflow(Workflow workflow, Workflow originalWorkflow);

  /**
   * Refuses an encrypted value in a secret field of a connection that has nothing stored yet. Only
   * the server encrypts secrets, so a new connection has no stored value one could match. The unmask
   * methods run this check when they are given nothing stored, and otherwise check each field
   * against the value stored for it.
   */
  public abstract void requireNoEncryptedSecrets(
      Object connectionConfig, String connectionType, ServiceType serviceType);

  public abstract void requireNoEncryptedSecrets(IngestionPipeline ingestionPipeline);

  public abstract void requireNoEncryptedSecrets(Workflow workflow);
}
