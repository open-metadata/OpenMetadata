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
package org.openmetadata.service.jdbi3;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.HandleCallback;
import org.jdbi.v3.sqlobject.transaction.TransactionalCallback;
import org.mockito.ArgumentMatchers;

/** Lets a mocked {@link CollectionDAO} run repository transactions on the calling thread. */
public final class InlineTransactions {
  private InlineTransactions() {}

  public static void runOn(final CollectionDAO collectionDAO) {
    final Handle handle = mock(Handle.class);
    lenient()
        .when(collectionDAO.withHandle(any()))
        .thenAnswer(
            invocation ->
                invocation.<HandleCallback<Object, Exception>>getArgument(0).withHandle(handle));
    lenient()
        .when(
            collectionDAO.inTransaction(
                ArgumentMatchers
                    .<TransactionalCallback<Object, CollectionDAO, RuntimeException>>any()))
        .thenAnswer(
            invocation ->
                invocation
                    .<TransactionalCallback<Object, CollectionDAO, RuntimeException>>getArgument(0)
                    .inTransaction(collectionDAO));
  }
}
