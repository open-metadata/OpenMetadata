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

package org.openmetadata.service.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CacheInvalidationPubSubTest {
  private static final String CHANNEL = "om:cache:invalidate";

  private final AtomicInteger drops = new AtomicInteger();
  private CacheInvalidationPubSub pubSub;

  @BeforeEach
  void setUp() {
    pubSub = new CacheInvalidationPubSub(new CacheConfig());
    pubSub.setResubscribedHandler(drops::incrementAndGet);
  }

  @Test
  void firstSubscribeDropsNothing() {
    pubSub.onSubscribed(CHANNEL);

    assertEquals(0, drops.get());
  }

  @Test
  void resubscribeAfterDisconnectDropsOnce() {
    pubSub.onSubscribed(CHANNEL);
    pubSub.onDisconnected();
    pubSub.onSubscribed(CHANNEL);
    pubSub.onSubscribed(CHANNEL);

    assertEquals(1, drops.get(), "Only the subscribe that ends the gap drops caches");
  }

  @Test
  void anotherChannelDoesNotEndTheGap() {
    pubSub.onDisconnected();
    pubSub.onSubscribed("other");
    pubSub.onSubscribed(CHANNEL);

    assertEquals(1, drops.get());
  }
}
