package org.openmetadata.service.search.indexes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.type.RefreshSchedule;
import org.openmetadata.schema.type.RefreshScheduleKind;
import org.openmetadata.schema.utils.JsonUtils;

class DashboardDataModelIndexTest {

  @Test
  void refreshSchedulesStayOutOfTheSearchDocument() {
    DashboardDataModel model =
        new DashboardDataModel()
            .withName("sales")
            .withRefreshSchedules(
                List.of(
                    new RefreshSchedule()
                        .withKind(RefreshScheduleKind.DATA_REFRESH)
                        .withEnabled(true)
                        .withTimes(Set.of("02:00"))));
    Map<String, Object> doc = JsonUtils.getMap(model);

    new DashboardDataModelIndex(model).removeNonIndexableFields(doc);

    assertFalse(doc.containsKey("refreshSchedules"));
    assertEquals("sales", doc.get("name"));
  }
}
