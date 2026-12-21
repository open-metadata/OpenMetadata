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
"""Power BI refresh schedules on data models, from the admin scan or the per-model schedule endpoints."""

import logging
from functools import partial

import pytest
from requests.exceptions import Timeout

from metadata.generated.schema.type.refreshSchedule import RefreshSchedule, RefreshScheduleKind, Weekday
from metadata.ingestion.source.dashboard.powerbi.models import (
    Dataset,
    Group,
    PowerBIDirectQueryRefreshSchedule,
    PowerBIRefreshSchedule,
)
from metadata.ingestion.source.dashboard.powerbi.refresh_schedules import (
    scanned_refresh_schedules,
    to_refresh_schedule,
)
from metadata.utils.logger import METADATA_LOGGER

from ._powerbi_http import (  # noqa: TID252
    DATASET_ID,
    WORKSPACE_ID,
    build_powerbi_source,
    ingest_models,
)

DATASET_PATH = f"/v1.0/myorg/groups/{WORKSPACE_ID}/datasets/{DATASET_ID}"
HISTORY_PATH = f"{DATASET_PATH}/refreshes"
SCHEDULE_PATH = f"{DATASET_PATH}/refreshSchedule"
CACHE_SCHEDULE_PATH = f"{DATASET_PATH}/directQueryRefreshSchedule"
EMPTY_HISTORY = (200, {"value": []})
ADMIN_APIS = {"useAdminApis": True}
MEMBER_APIS = {"useAdminApis": False}
EVERY_DAY = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"]
NOT_SCHEDULED = RefreshSchedule(kind=RefreshScheduleKind.DataRefresh, enabled=False)


@pytest.fixture
def powerbi_over_http(monkeypatch):
    return partial(build_powerbi_source, monkeypatch)


def schedule_paths(calls):
    return [path for _, path, _ in calls if path in (SCHEDULE_PATH, CACHE_SCHEDULE_PATH)]


def test_scheduled_refresh_is_sorted_padded_and_given_an_iana_zone():
    schedule = PowerBIRefreshSchedule.model_validate(
        {
            "days": ["Friday", "Monday", "Friday"],
            "times": ["14:30", "7:00"],
            "enabled": True,
            "localTimeZoneId": "W. Europe Standard Time",
            "notifyOption": "MailOnFailure",
        }
    )

    assert to_refresh_schedule(schedule, DATASET_ID) == RefreshSchedule(
        kind=RefreshScheduleKind.DataRefresh,
        enabled=True,
        days=[Weekday.Monday, Weekday.Friday],
        times=["07:00", "14:30"],
        timezone="Europe/Berlin",
        sourceTimezone="W. Europe Standard Time",
    )


def test_every_day_comes_back_in_weekday_order():
    schedule = PowerBIRefreshSchedule.model_validate({"days": EVERY_DAY, "times": ["02:00"], "localTimeZoneId": "UTC"})

    result = to_refresh_schedule(schedule, DATASET_ID)

    assert result is not None
    assert result.days == list(Weekday)


def test_utc_keeps_the_id_power_bi_and_the_server_use():
    schedule = PowerBIRefreshSchedule.model_validate({"times": ["02:00"], "localTimeZoneId": "UTC"})

    result = to_refresh_schedule(schedule, DATASET_ID)

    assert result is not None
    assert (result.timezone, result.sourceTimezone) == ("UTC", "UTC")


def test_windows_zone_cldr_does_not_map_keeps_only_the_source_id():
    schedule = PowerBIRefreshSchedule.model_validate({"times": ["02:00"], "localTimeZoneId": "Mars Standard Time"})

    result = to_refresh_schedule(schedule, DATASET_ID)

    assert result is not None
    assert (result.timezone, result.sourceTimezone) == (None, "Mars Standard Time")


def test_never_configured_scheduled_refresh_has_no_days_or_times():
    schedule = PowerBIRefreshSchedule.model_validate(
        {"days": [], "times": [], "enabled": False, "localTimeZoneId": "UTC"}
    )

    assert to_refresh_schedule(schedule, DATASET_ID) == RefreshSchedule(
        kind=RefreshScheduleKind.DataRefresh, enabled=False, timezone="UTC", sourceTimezone="UTC"
    )


@pytest.mark.parametrize(
    ("payload", "expected"),
    [
        (
            {"frequency": 60, "days": [], "times": [], "localTimeZoneId": "UTC"},
            RefreshSchedule(
                kind=RefreshScheduleKind.CacheRefresh, intervalMinutes=60, timezone="UTC", sourceTimezone="UTC"
            ),
        ),
        (
            {"frequency": None, "days": ["Sunday", "Saturday"], "times": ["23:30"], "localTimeZoneId": "UTC"},
            RefreshSchedule(
                kind=RefreshScheduleKind.CacheRefresh,
                days=[Weekday.Saturday, Weekday.Sunday],
                times=["23:30"],
                timezone="UTC",
                sourceTimezone="UTC",
            ),
        ),
    ],
    ids=["interval", "fixed-times"],
)
def test_query_cache_refresh(payload, expected):
    schedule = PowerBIDirectQueryRefreshSchedule.model_validate(payload)

    assert to_refresh_schedule(schedule, DATASET_ID) == expected


@pytest.mark.parametrize(
    "schedule",
    [
        PowerBIRefreshSchedule.model_validate({"days": ["Funday"], "times": ["02:00"]}),
        PowerBIRefreshSchedule.model_validate({"days": ["Monday"], "times": ["25:00"]}),
        PowerBIRefreshSchedule.model_validate({"days": ["Monday"], "times": ["noon"]}),
        PowerBIRefreshSchedule.model_validate({"days": "Monday"}),
        PowerBIRefreshSchedule.model_validate("weekly"),
        PowerBIDirectQueryRefreshSchedule.model_validate({"frequency": 0}),
    ],
    ids=["unknown-day", "hour-out-of-range", "not-a-time", "days-not-a-list", "not-an-object", "zero-interval"],
)
def test_unreadable_schedule_is_dropped_with_a_warning(schedule, caplog):
    with caplog.at_level(logging.WARNING, logger=METADATA_LOGGER):
        result = to_refresh_schedule(schedule, DATASET_ID)

    assert result is None
    assert any(record.levelno == logging.WARNING and DATASET_ID in record.getMessage() for record in caplog.records), (
        caplog.messages
    )


def test_scan_reports_both_kinds_data_refresh_first():
    dataset = Dataset.model_validate(
        {
            "id": DATASET_ID,
            "contentProviderType": "PbixInCompositeMode",
            "directQueryRefreshSchedule": {"frequency": 15, "localTimeZoneId": "UTC"},
            "refreshSchedule": {"days": ["Monday"], "times": ["02:00"], "enabled": True, "localTimeZoneId": "UTC"},
        }
    )

    schedules = scanned_refresh_schedules(dataset)

    assert schedules is not None
    assert [schedule.kind for schedule in schedules] == [
        RefreshScheduleKind.DataRefresh,
        RefreshScheduleKind.CacheRefresh,
    ]


@pytest.mark.parametrize("content_provider_type", ["PbixInImportMode", "InImportMode"])
def test_import_model_the_scan_reports_no_schedule_for_is_not_scheduled(content_provider_type):
    dataset = Dataset.model_validate({"id": DATASET_ID, "contentProviderType": content_provider_type})

    assert scanned_refresh_schedules(dataset) == [NOT_SCHEDULED]


@pytest.mark.parametrize("content_provider_type", ["PbixInDirectQueryMode", "PbixInCompositeMode", "RealTime", None])
def test_scan_claims_nothing_for_other_models_without_a_schedule(content_provider_type):
    dataset = Dataset.model_validate({"id": DATASET_ID, "contentProviderType": content_provider_type})

    assert scanned_refresh_schedules(dataset) is None


def test_unreadable_scan_schedule_keeps_the_stored_schedule_rather_than_claiming_none():
    dataset = Dataset.model_validate(
        {"id": DATASET_ID, "contentProviderType": "PbixInImportMode", "refreshSchedule": {"days": "Monday"}}
    )

    assert scanned_refresh_schedules(dataset) is None


def test_unreadable_scan_schedule_keeps_its_model_and_workspace():
    workspace = Group.model_validate(
        {"id": WORKSPACE_ID, "datasets": [{"id": DATASET_ID, "refreshSchedule": "weekly"}, {"id": "costs"}]}
    )

    assert [dataset.id for dataset in workspace.datasets or []] == [DATASET_ID, "costs"]


def test_admin_mode_puts_the_scanned_schedule_on_the_model_without_extra_calls(powerbi_over_http):
    source, calls = powerbi_over_http({HISTORY_PATH: EMPTY_HISTORY}, connection=ADMIN_APIS)
    dataset = Dataset.model_validate(
        {
            "id": DATASET_ID,
            "name": "Revenue",
            "contentProviderType": "PbixInImportMode",
            "refreshSchedule": {"days": EVERY_DAY, "times": ["15:28"], "enabled": True, "localTimeZoneId": "UTC"},
        }
    )

    model = ingest_models(source, datasets=[dataset])[DATASET_ID]

    assert model.refreshSchedules == [
        RefreshSchedule(
            kind=RefreshScheduleKind.DataRefresh,
            enabled=True,
            days=list(Weekday),
            times=["15:28"],
            timezone="UTC",
            sourceTimezone="UTC",
        )
    ]
    assert calls == [("GET", HISTORY_PATH, {"$top": 60})]


def test_admin_mode_import_model_without_a_scanned_schedule_is_not_scheduled(powerbi_over_http):
    source, _ = powerbi_over_http({HISTORY_PATH: EMPTY_HISTORY}, connection=ADMIN_APIS)
    dataset = Dataset.model_validate({"id": DATASET_ID, "name": "Revenue", "contentProviderType": "PbixInImportMode"})

    assert ingest_models(source, datasets=[dataset])[DATASET_ID].refreshSchedules == [NOT_SCHEDULED]


@pytest.mark.parametrize(
    ("is_refreshable", "path", "payload", "expected"),
    [
        (
            True,
            SCHEDULE_PATH,
            {"days": ["Monday"], "times": ["02:00"], "enabled": False, "localTimeZoneId": "UTC"},
            RefreshSchedule(
                kind=RefreshScheduleKind.DataRefresh,
                enabled=False,
                days=[Weekday.Monday],
                times=["02:00"],
                timezone="UTC",
                sourceTimezone="UTC",
            ),
        ),
        (
            False,
            CACHE_SCHEDULE_PATH,
            {"frequency": 60, "days": [], "times": [], "localTimeZoneId": "UTC"},
            RefreshSchedule(
                kind=RefreshScheduleKind.CacheRefresh, intervalMinutes=60, timezone="UTC", sourceTimezone="UTC"
            ),
        ),
    ],
    ids=["imports-its-data", "queries-its-source"],
)
def test_member_mode_reads_the_schedule_kind_the_model_has(powerbi_over_http, is_refreshable, path, payload, expected):
    body = {"@odata.context": "https://api.powerbi.com/v1.0/myorg/$metadata#schedule", **payload}
    source, calls = powerbi_over_http({path: (200, body), HISTORY_PATH: EMPTY_HISTORY}, connection=MEMBER_APIS)

    model = ingest_models(source, datasets=[Dataset(id=DATASET_ID, name="Revenue", isRefreshable=is_refreshable)])[
        DATASET_ID
    ]

    assert model.refreshSchedules == [expected]
    assert schedule_paths(calls) == [path]


def test_member_mode_model_without_a_refreshable_flag_gets_no_schedule_call(powerbi_over_http):
    source, calls = powerbi_over_http({HISTORY_PATH: EMPTY_HISTORY}, connection=MEMBER_APIS)

    model = ingest_models(source, datasets=[Dataset(id=DATASET_ID, name="Revenue")])[DATASET_ID]

    assert model.refreshSchedules is None
    assert schedule_paths(calls) == []


@pytest.mark.parametrize(
    ("response", "level"),
    [
        ((401, {"error": {"code": "TokenExpired"}}), logging.INFO),
        ((403, {"error": {"code": "PowerBINotAuthorizedException"}}), logging.INFO),
        ((400, {"error": {"code": "InvalidRequest"}}), logging.DEBUG),
        ((404, {"error": {"code": "ItemNotFound"}}), logging.DEBUG),
        ((415, {"error": {"message": "This API can only be called on a Model-based dataset"}}), logging.DEBUG),
    ],
    ids=["unauthorized", "forbidden", "bad-request", "not-found", "unsupported"],
)
def test_schedule_the_identity_cannot_read_is_left_out_without_a_run_summary_warning(
    powerbi_over_http, caplog, response, level
):
    source, _ = powerbi_over_http({SCHEDULE_PATH: response, HISTORY_PATH: EMPTY_HISTORY}, connection=MEMBER_APIS)

    with caplog.at_level(logging.DEBUG, logger=METADATA_LOGGER):
        model = ingest_models(source, datasets=[Dataset(id=DATASET_ID, name="Revenue", isRefreshable=True)])[DATASET_ID]

    assert model.refreshSchedules is None
    assert source.status.warnings == []
    schedule_lines = [
        record
        for record in caplog.records
        if "refresh schedule" in record.getMessage() and DATASET_ID in record.getMessage()
    ]
    assert [record.levelno for record in schedule_lines] == [level], [r.getMessage() for r in schedule_lines]


@pytest.mark.parametrize(
    ("response", "advice"),
    [
        ((500, {"error": {"code": "InternalServerError"}}), "availability"),
        (Timeout("request timed out"), "availability"),
        ((200, {"days": "Monday", "times": ["02:00"]}), "could not read the refresh schedule"),
    ],
    ids=["server-error", "transport-error", "unreadable"],
)
def test_failed_schedule_read_reaches_the_run_summary(powerbi_over_http, monkeypatch, response, advice):
    source, _ = powerbi_over_http({SCHEDULE_PATH: response, HISTORY_PATH: EMPTY_HISTORY}, connection=MEMBER_APIS)
    monkeypatch.setattr("metadata.ingestion.ometa.client.time.sleep", lambda _: None)

    model = ingest_models(source, datasets=[Dataset(id=DATASET_ID, name="Revenue", isRefreshable=True)])[DATASET_ID]

    assert model.refreshSchedules is None
    reasons = [reason for warning in source.status.warnings for reason in warning.values()]
    assert len(reasons) == 1, reasons
    assert DATASET_ID in reasons[0] and advice in reasons[0].lower(), reasons[0]


def test_throttled_schedule_read_stops_the_remaining_schedule_reads(powerbi_over_http, monkeypatch):
    costs_path = f"/v1.0/myorg/groups/{WORKSPACE_ID}/datasets/costs"
    source, calls = powerbi_over_http(
        {
            SCHEDULE_PATH: (429, {"error": {"code": "TooManyRequests"}}),
            HISTORY_PATH: EMPTY_HISTORY,
            f"{costs_path}/refreshes": EMPTY_HISTORY,
        },
        connection=MEMBER_APIS,
    )
    waits = []
    monkeypatch.setattr("metadata.ingestion.ometa.client.time.sleep", waits.append)

    models = ingest_models(
        source,
        datasets=[
            Dataset(id=DATASET_ID, name="Revenue", isRefreshable=True),
            Dataset(id="costs", name="Costs", isRefreshable=True),
        ],
    )

    assert all(model.refreshSchedules is None for model in models.values())
    assert schedule_paths(calls) == [SCHEDULE_PATH]
    assert ("GET", f"{costs_path}/refreshes", {"$top": 60}) in calls
    assert waits == []
    assert len(source.status.warnings) == 1
