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

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;

/**
 * {@link BotUsers} from the stored users, remembered for a while: without it the audit write path
 * issues one user lookup per change event, and a single ingestion run replays the same handful of
 * actors thousands of times.
 */
@Slf4j
public final class StoredBotUsers implements BotUsers {
  private final Cache<String, Boolean> isBot =
      CacheBuilder.newBuilder().maximumSize(1000).expireAfterWrite(10, TimeUnit.MINUTES).build();

  @Override
  public boolean isBot(String userName) {
    boolean bot = false;
    try {
      bot = Boolean.TRUE.equals(isBot.get(userName, () -> lookUp(userName)));
    } catch (ExecutionException e) {
      LOG.debug("Could not resolve user entity for actor type detection: {}", userName);
    }
    return bot;
  }

  /**
   * Swallows the lookup failure rather than propagating it so that an unresolvable actor, a deleted
   * user or a name that never was one, caches as "not a bot" instead of re-querying on every event.
   */
  private static boolean lookUp(String userName) {
    boolean bot = false;
    try {
      User user = Entity.getEntityByName(Entity.USER, userName, "isBot", Include.ALL);
      bot = Boolean.TRUE.equals(user.getIsBot());
    } catch (Exception e) {
      LOG.debug("Could not resolve user entity for actor type detection: {}", userName);
    }
    return bot;
  }
}
