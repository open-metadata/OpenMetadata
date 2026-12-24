package org.openmetadata.sdk.services.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

class ChangeEventServiceTest {
  private static final String EMPTY_PAGE_WITH_CURSOR =
      "{\"data\":[],\"paging\":{\"after\":\"NDA=\"}}";

  @Test
  void listSendsTheCursorOfThePreviousPage() throws Exception {
    final HttpClient httpClient = mock(HttpClient.class);
    when(httpClient.executeForString(eq(HttpMethod.GET), eq("/v1/events"), isNull(), any()))
        .thenReturn(EMPTY_PAGE_WITH_CURSOR);
    final ChangeEventService service = new ChangeEventService(httpClient);

    final ListResponse<ChangeEvent> first =
        service.list(
            new ListParams().addFilter("entityUpdated", "table").addFilter("timestamp", "5"));
    service.list(
        new ListParams()
            .addFilter("entityUpdated", "table")
            .addFilter("timestamp", "5")
            .setAfter(first.getPaging().getAfter()));

    final ArgumentCaptor<RequestOptions> options = ArgumentCaptor.forClass(RequestOptions.class);
    verify(httpClient, times(2))
        .executeForString(eq(HttpMethod.GET), eq("/v1/events"), isNull(), options.capture());
    assertEquals(
        Map.of("entityUpdated", "table", "timestamp", "5", "after", "NDA="),
        options.getAllValues().get(1).getQueryParams());
  }
}
