#  Copyright 2026 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""
Power BI refresh schedules in OpenMetadata's form.

Days and times come back sorted and times zero-padded, so an unchanged schedule yields an unchanged
request and no new version of the data model.
ADR:2026-12-21-data-models-carry-source-refresh-schedules
"""

import re

from metadata.generated.schema.type.refreshSchedule import RefreshSchedule, RefreshScheduleKind, Time, Weekday
from metadata.ingestion.source.dashboard.powerbi.models import (
    Dataset,
    PowerBIDirectQueryRefreshSchedule,
    PowerBIRefreshSchedule,
)
from metadata.ingestion.source.dashboard.powerbi.windows_zones import WINDOWS_TO_IANA_ZONES
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

# CLDR maps the Windows id "UTC" to Etc/UTC. Both name one zone, and "UTC" is the id Power BI reports.
UTC = "UTC"
TIME_OF_DAY = re.compile(r"(\d{1,2}):(\d{2})")


class UnreadableScheduleError(ValueError):
    """A schedule value OpenMetadata cannot represent."""


def to_refresh_schedule(
    schedule: PowerBIRefreshSchedule | PowerBIDirectQueryRefreshSchedule, dataset_id: str
) -> RefreshSchedule | None:
    """OpenMetadata's form of a Power BI schedule, or None when Power BI reported one it cannot read."""
    try:
        return _converted(schedule)
    except UnreadableScheduleError as exc:
        logger.warning(
            "Could not read the refresh schedule Power BI reported for dataset %s (%s); "
            "leaving its stored schedule unchanged.",
            dataset_id,
            exc,
        )
        return None


def scanned_refresh_schedules(dataset: Dataset) -> list[RefreshSchedule] | None:
    """The schedules the admin scan reported for the model; None leaves the stored ones in place.

    The scan leaves out schedules that are not enabled, so a model that imports its data and has none
    in the scan is recorded as not scheduled.
    """
    reported = [schedule for schedule in (dataset.refreshSchedule, dataset.directQueryRefreshSchedule) if schedule]
    if not reported:
        return (
            [RefreshSchedule(kind=RefreshScheduleKind.DataRefresh, enabled=False)]
            if _imports_its_data(dataset)
            else None
        )
    readable = [schedule for raw in reported if (schedule := to_refresh_schedule(raw, dataset.id)) is not None]
    return readable if len(readable) == len(reported) else None


def iana_zone(windows_zone: str | None) -> str | None:
    """The IANA id of a Windows zone id, or None when CLDR does not map it."""
    return UTC if windows_zone == UTC else WINDOWS_TO_IANA_ZONES.get(windows_zone or "")


def _converted(schedule: PowerBIRefreshSchedule | PowerBIDirectQueryRefreshSchedule) -> RefreshSchedule:
    if schedule.unreadable:
        raise UnreadableScheduleError("it is not the documented shape")
    is_cache_refresh = isinstance(schedule, PowerBIDirectQueryRefreshSchedule)
    return RefreshSchedule(
        kind=RefreshScheduleKind.CacheRefresh if is_cache_refresh else RefreshScheduleKind.DataRefresh,
        enabled=schedule.enabled if isinstance(schedule, PowerBIRefreshSchedule) else None,
        days=_weekdays(schedule.days),
        times=_times_of_day(schedule.times),
        intervalMinutes=(
            _interval_minutes(schedule.frequency) if isinstance(schedule, PowerBIDirectQueryRefreshSchedule) else None
        ),
        timezone=iana_zone(schedule.localTimeZoneId),
        sourceTimezone=schedule.localTimeZoneId,
    )


def _weekdays(days: list[str] | None) -> list[Weekday] | None:
    try:
        reported = {Weekday(day) for day in days or []}
    except ValueError as exc:
        raise UnreadableScheduleError(f"days {days} are not weekday names") from exc
    return [day for day in Weekday if day in reported] or None


def _times_of_day(times: list[str] | None) -> list[Time] | None:
    return [Time(time) for time in sorted({_zero_padded(time) for time in times or []})] or None


def _zero_padded(time: str) -> str:
    match = TIME_OF_DAY.fullmatch(time)
    if match is None or int(match[1]) > 23 or int(match[2]) > 59:
        raise UnreadableScheduleError(f"time {time!r} is not a 24-hour HH:mm time")
    return f"{int(match[1]):02d}:{match[2]}"


def _interval_minutes(frequency: int | None) -> int | None:
    if frequency is not None and frequency < 1:
        raise UnreadableScheduleError(f"refresh interval {frequency} is not a positive number of minutes")
    return frequency


def _imports_its_data(dataset: Dataset) -> bool:
    return (dataset.contentProviderType or "").endswith("ImportMode")
