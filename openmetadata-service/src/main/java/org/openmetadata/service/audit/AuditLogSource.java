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

package org.openmetadata.service.audit;

import java.util.List;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.consumer.api.ChangeEventConsumer;
import org.openmetadata.service.events.consumer.api.ConsumerDefinition;
import org.openmetadata.service.events.consumer.api.ConsumerSource;
import org.openmetadata.service.events.consumer.api.Priority;

/** The audit log writer, on every server. */
public final class AuditLogSource implements ConsumerSource {
  private static final String VERSION = "1";

  @Override
  public List<ConsumerDefinition> list() {
    return List.of(new ConsumerDefinition(AuditLogWriter.KEY, VERSION, Priority.SYSTEM));
  }

  @Override
  public ChangeEventConsumer build(ConsumerDefinition definition) {
    return new AuditLogWriter(Entity.getAuditLogRepository());
  }
}
