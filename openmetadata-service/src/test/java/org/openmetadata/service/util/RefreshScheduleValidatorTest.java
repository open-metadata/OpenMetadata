package org.openmetadata.service.util;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.type.RefreshSchedule;
import org.openmetadata.schema.type.RefreshScheduleKind;
import org.openmetadata.service.exception.BadRequestException;

class RefreshScheduleValidatorTest {

  @Test
  void validSchedulesKeepTheirTimesAndStoreTrimmedZones() {
    RefreshSchedule daily = dataRefresh("00:00", "23:59").withTimezone(" Asia/Kolkata ");
    RefreshSchedule cache =
        new RefreshSchedule().withKind(RefreshScheduleKind.CACHE_REFRESH).withIntervalMinutes(1);

    RefreshScheduleValidator.validate(List.of(daily, cache));

    assertEquals("Asia/Kolkata", daily.getTimezone());
    assertEquals(new LinkedHashSet<>(List.of("00:00", "23:59")), daily.getTimes());
    assertNull(cache.getTimezone());
  }

  @Test
  void absentOrEmptySchedulesAreValid() {
    assertDoesNotThrow(() -> RefreshScheduleValidator.validate(null));
    assertDoesNotThrow(() -> RefreshScheduleValidator.validate(List.of()));
  }

  @Test
  void scheduleWithoutKindIsRejected() {
    List<RefreshSchedule> schedules = List.of(new RefreshSchedule().withTimezone("UTC"));

    BadRequestException error =
        assertThrows(BadRequestException.class, () -> RefreshScheduleValidator.validate(schedules));

    assertTrue(error.getMessage().contains("kind"), error.getMessage());
  }

  @Test
  void nullScheduleIsRejected() {
    List<RefreshSchedule> schedules = Arrays.asList(dataRefresh("02:00"), null);

    BadRequestException error =
        assertThrows(BadRequestException.class, () -> RefreshScheduleValidator.validate(schedules));

    assertTrue(error.getMessage().contains("null"), error.getMessage());
  }

  @ParameterizedTest
  @ValueSource(ints = {0, -15})
  void intervalBelowOneMinuteIsRejected(int intervalMinutes) {
    List<RefreshSchedule> schedules =
        List.of(
            new RefreshSchedule()
                .withKind(RefreshScheduleKind.CACHE_REFRESH)
                .withIntervalMinutes(intervalMinutes));

    BadRequestException error =
        assertThrows(BadRequestException.class, () -> RefreshScheduleValidator.validate(schedules));

    assertTrue(error.getMessage().contains(String.valueOf(intervalMinutes)), error.getMessage());
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"2:00", "24:00", "12:60", "02:00:00", " 02:00", "noon", ""})
  void timeThatIsNotTwentyFourHourHhMmIsRejected(String time) {
    List<RefreshSchedule> schedules = List.of(dataRefresh("02:00", time));

    BadRequestException error =
        assertThrows(BadRequestException.class, () -> RefreshScheduleValidator.validate(schedules));

    assertTrue(error.getMessage().contains("'" + time + "'"), error.getMessage());
  }

  @Test
  void zoneThatIsNotIanaIsRejected() {
    List<RefreshSchedule> schedules =
        List.of(dataRefresh("02:00").withTimezone("W. Europe Standard Time"));

    BadRequestException error =
        assertThrows(BadRequestException.class, () -> RefreshScheduleValidator.validate(schedules));

    assertTrue(error.getMessage().contains("Invalid timezone"), error.getMessage());
  }

  private static RefreshSchedule dataRefresh(String... times) {
    return new RefreshSchedule()
        .withKind(RefreshScheduleKind.DATA_REFRESH)
        .withTimes(new LinkedHashSet<>(Arrays.asList(times)));
  }
}
