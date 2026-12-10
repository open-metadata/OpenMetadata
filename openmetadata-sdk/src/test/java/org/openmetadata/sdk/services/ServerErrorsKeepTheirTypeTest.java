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
package org.openmetadata.sdk.services;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.JsonProcessingException;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.openmetadata.schema.api.data.UpdateColumn;
import org.openmetadata.schema.entity.data.Spreadsheet;
import org.openmetadata.schema.type.Column;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.sdk.services.dataassets.TableService;
import org.openmetadata.sdk.services.storages.SpreadsheetService;

/**
 * A request the server rejects reaches the caller as the SDK exception for that status, as it does
 * for create() and patch(). Only failures inside the SDK itself, such as an unreadable response, are
 * wrapped.
 */
class ServerErrorsKeepTheirTypeTest {

  private static final UUID ENTITY_ID = UUID.randomUUID();
  private static final String ID = ENTITY_ID.toString();
  private static final String SPREADSHEETS = "/v1/drives/spreadsheets";

  @Mock private HttpClient httpClient;

  @BeforeEach
  void setUp() {
    MockitoAnnotations.openMocks(this);
  }

  @Test
  void updateKeepsTheServersRejection() {
    Spreadsheet stored = new Spreadsheet().withId(ENTITY_ID).withName("orders");
    when(httpClient.execute(
            eq(HttpMethod.GET), eq(SPREADSHEETS + "/" + ID), isNull(), eq(Spreadsheet.class)))
        .thenReturn(stored);
    InvalidRequestException rejection = new InvalidRequestException("Rule validation failed");
    when(httpClient.execute(
            eq(HttpMethod.PATCH),
            eq(SPREADSHEETS + "/" + ID),
            any(),
            eq(Spreadsheet.class),
            isNull()))
        .thenThrow(rejection);

    Spreadsheet changed = new Spreadsheet().withId(ENTITY_ID).withDescription("changed");
    SpreadsheetService spreadsheets = new SpreadsheetService(httpClient);

    assertSame(
        rejection,
        assertThrows(InvalidRequestException.class, () -> spreadsheets.update(ID, changed)));
  }

  @Test
  void columnUpdateKeepsTheServersRejection() {
    ForbiddenException denial = new ForbiddenException("Not allowed");
    when(httpClient.execute(
            eq(HttpMethod.PUT), anyString(), any(), eq(Column.class), any(RequestOptions.class)))
        .thenThrow(denial);

    TableService tables = new TableService(httpClient);

    assertSame(
        denial,
        assertThrows(
            ForbiddenException.class,
            () -> tables.updateColumn("svc.db.schema.table.col", new UpdateColumn())));
  }

  @Test
  void csvImportKeepsTheServersRejection() {
    InvalidRequestException rejection = new InvalidRequestException("Bad CSV header");
    when(httpClient.executeForString(
            eq(HttpMethod.PUT), anyString(), anyString(), any(RequestOptions.class)))
        .thenThrow(rejection);

    TableService tables = new TableService(httpClient);

    assertSame(
        rejection,
        assertThrows(
            InvalidRequestException.class,
            () -> tables.importCsv("svc.db.schema.table", "name\n", true)));
  }

  @Test
  void anUnreadableResponseIsStillWrapped() {
    when(httpClient.executeForString(
            eq(HttpMethod.GET), anyString(), isNull(), any(RequestOptions.class)))
        .thenReturn("not json");

    TableService tables = new TableService(httpClient);
    OpenMetadataException failure =
        assertThrows(OpenMetadataException.class, () -> tables.getColumns(ID));

    assertTrue(failure.getMessage().startsWith("Failed to get columns"), failure.getMessage());
    assertInstanceOf(JsonProcessingException.class, failure.getCause());
  }
}
