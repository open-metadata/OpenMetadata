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
package org.openmetadata.sdk.fluent.collections;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;

/** A server error while paging reaches the caller with its own type, as every other SDK call. */
class CollectionsKeepServerErrorTypesTest {

  private static final ForbiddenException FORBIDDEN = new ForbiddenException("forbidden");

  @ParameterizedTest
  @ValueSource(
      classes = {
        ChartCollection.class,
        ClassificationCollection.class,
        ContainerCollection.class,
        DashboardCollection.class,
        DashboardDataModelCollection.class,
        DataProductCollection.class,
        DatabaseCollection.class,
        DatabaseSchemaCollection.class,
        DomainCollection.class,
        GlossaryCollection.class,
        GlossaryTermCollection.class,
        MetricCollection.class,
        MlModelCollection.class,
        PipelineCollection.class,
        QueryCollection.class,
        SearchIndexCollection.class,
        StoredProcedureCollection.class,
        TableCollection.class,
        TagCollection.class,
        TeamCollection.class,
        TestCaseCollection.class,
        TestDefinitionCollection.class,
        TestSuiteCollection.class,
        TopicCollection.class,
        UserCollection.class
      })
  void pagingKeepsTheServerErrorType(Class<?> collectionType) throws ReflectiveOperationException {
    Object collection =
        collectionType.getConstructor(OpenMetadataClient.class).newInstance(clientDenyingLists());
    Method loadNextPage = collectionType.getMethod("loadNextPage");

    InvocationTargetException thrown =
        assertThrows(InvocationTargetException.class, () -> loadNextPage.invoke(collection));

    assertSame(FORBIDDEN, thrown.getCause());
  }

  private static OpenMetadataClient clientDenyingLists() {
    return mock(
        OpenMetadataClient.class,
        clientCall ->
            mock(
                clientCall.getMethod().getReturnType(),
                serviceCall -> {
                  if (serviceCall.getMethod().getName().equals("list")) {
                    throw FORBIDDEN;
                  }
                  return null;
                }));
  }
}
