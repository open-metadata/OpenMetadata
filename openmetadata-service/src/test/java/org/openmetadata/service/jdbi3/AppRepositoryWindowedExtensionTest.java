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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppExtension;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.app.mcp.McpToolCallUsage;
import org.openmetadata.schema.exception.JsonParsingException;

/**
 * A later release may add fields to MCP usage rows while servers of this one still read them,
 * here and in Collate's billing and telemetry readers.
 */
class AppRepositoryWindowedExtensionTest {
  private static final String ROW_FROM_A_LATER_RELEASE =
      "{\"extension\":\"limits\",\"toolName\":\"search_metadata\",\"userName\":\"alice\","
          + "\"timestamp\":1000,\"tokenType\":\"PERSONAL_ACCESS\"}";

  @Test
  void anMcpUsageRowWithAFieldThisReleaseDoesNotKnowStillReads() throws Exception {
    final List<McpToolCallUsage> rows =
        repositoryReturning(ROW_FROM_A_LATER_RELEASE)
            .listAppExtensionInWindowByName(
                new App().withName("McpApplication"),
                0L,
                2000L,
                10,
                0,
                McpToolCallUsage.class,
                AppExtension.ExtensionType.LIMITS);

    assertThat(rows).singleElement().extracting(McpToolCallUsage::getUserName).isEqualTo("alice");
  }

  @Test
  void otherExtensionsStayStrict() {
    assertThatThrownBy(
            () ->
                AppRepository.readWindowedExtension(
                    "{\"appId\":\"00000000-0000-0000-0000-000000000001\",\"unexpected\":1}",
                    AppRunRecord.class))
        .isInstanceOf(JsonParsingException.class);
  }

  private static AppRepository repositoryReturning(final String row) throws Exception {
    final TimeSeriesDAOs.AppExtensionTimeSeries rows =
        mock(TimeSeriesDAOs.AppExtensionTimeSeries.class);
    when(rows.listAppExtensionInWindowByName(
            anyString(), anyInt(), anyInt(), anyLong(), anyLong(), anyString()))
        .thenReturn(List.of(row));
    final CollectionDAO collections = mock(CollectionDAO.class);
    when(collections.appExtensionTimeSeriesDao()).thenReturn(rows);
    final AppRepository repository = RealMethodRepositories.of(AppRepository.class, App.class);
    final Field daoCollection = EntityRepository.class.getDeclaredField("daoCollection");
    daoCollection.setAccessible(true);
    daoCollection.set(repository, collections);
    return repository;
  }
}
