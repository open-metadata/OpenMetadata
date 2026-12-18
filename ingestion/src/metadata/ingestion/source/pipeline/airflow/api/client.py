#  Copyright 2025 Collate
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
Client to interact with the Airflow REST API
"""

import traceback
from urllib.parse import quote

from requests.exceptions import ConnectionError as RequestsConnectionError
from requests.exceptions import HTTPError

from metadata.generated.schema.entity.services.connections.pipeline.airflowConnection import (
    AirflowConnection,
)
from metadata.generated.schema.entity.utils.common.accessTokenConfig import AccessToken
from metadata.generated.schema.entity.utils.common.basicAuthConfig import BasicAuth
from metadata.generated.schema.entity.utils.common.gcpCredentialsConfig import (
    GcpServiceAccount,
)
from metadata.generated.schema.entity.utils.common.mwaaAuthConfig import (
    MwaaAuthentication,
)
from metadata.ingestion.connections.source_api_client import TrackedREST
from metadata.ingestion.connections.test_connections import SourceConnectionException
from metadata.ingestion.ometa.client import ClientConfig, LimitsException
from metadata.ingestion.source.pipeline.airflow.api.auth import (
    build_access_token_callback,
    build_basic_auth_callback,
    build_gcp_token_callback,
)
from metadata.ingestion.source.pipeline.airflow.api.exceptions import AirflowApiResponseError
from metadata.ingestion.source.pipeline.airflow.api.models import (
    AirflowApiDagDetails,
    AirflowApiDagRun,
    AirflowApiTask,
    AirflowApiTaskInstance,
)
from metadata.ingestion.source.pipeline.airflow.api.mwaa import MWAAClient
from metadata.utils.helpers import clean_uri
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

# Retry budget for the test call, summing to 6s. The client defaults (retry=3,
# retry_wait=30) sleep ~180s on a 504, over the step budget.
TEST_MAX_RETRIES = 2
TEST_RETRY_WAIT_SECONDS = 2


class AirflowApiClient:
    """
    Client to interact with the Airflow REST API (v1 for Airflow 2.x, v2 for Airflow 3.x)
    """

    def __init__(self, config: AirflowConnection):
        self.config = config
        self._detected_version: str | None = None

        rest_config = config.connection
        auth_config = rest_config.authConfig

        # Check if this is MWAA (AWS credentials)
        if isinstance(auth_config, MwaaAuthentication):
            # Use MWAA client for AWS managed Airflow
            environment_name = auth_config.mwaaConfig.mwaaEnvironmentName
            self.mwaa_client = MWAAClient(auth_config.mwaaConfig.awsConfig, environment_name)
            self.client = None  # No need for TrackedREST client with MWAA
        else:
            # Use standard REST client for other authentication types
            self.mwaa_client = None
            auth_token_mode = "Bearer"
            # getattr() avoids the union-type attribute-access errors that direct
            # rest_config.verifySSL access raises against the connection-config Union.
            _verify_value = getattr(rest_config, "verifySSL", None)
            verify_ssl: bool = True if _verify_value is None else bool(_verify_value)

            if isinstance(auth_config, AccessToken):
                auth_token_fn = build_access_token_callback(auth_config.token.get_secret_value())
            elif isinstance(auth_config, BasicAuth):
                auth_token_fn, auth_token_mode = build_basic_auth_callback(
                    host=clean_uri(str(config.hostPort)),
                    username=auth_config.username,
                    password=auth_config.password.get_secret_value(),
                    verify=verify_ssl,
                )
            elif isinstance(auth_config, GcpServiceAccount):
                auth_token_fn = build_gcp_token_callback(auth_config.credentials)
            else:
                auth_token_fn = None

            client_config = ClientConfig(
                base_url=clean_uri(str(config.hostPort)),
                api_version="api",
                auth_header="Authorization" if auth_token_fn else None,
                auth_token=auth_token_fn,
                auth_token_mode=auth_token_mode,
                verify=verify_ssl,
                retry_codes=[503, 504],
            )
            self.client = TrackedREST(client_config, source_name="airflow_api")

    @property
    def _rest(self) -> TrackedREST:
        """The REST client. ``client`` is None on the MWAA flavour, which reaches
        Airflow through the AWS SDK instead - callers must branch on ``mwaa_client``
        before reading this."""
        if self.client is None:
            raise SourceConnectionException("No Airflow REST client: this is an MWAA connection")
        return self.client

    @property
    def api_version(self) -> str:
        if self._detected_version:
            return self._detected_version

        # Use MWAA client - no version detection needed
        if self.mwaa_client:
            self._detected_version = "v1"  # MWAA handles versioning internally
            return self._detected_version

        rest_config = self.config.connection
        configured = str(rest_config.apiVersion.value) if rest_config.apiVersion else "auto"
        if configured != "auto":
            self._detected_version = configured
            return self._detected_version

        self._detected_version = self._detect_api_version()
        return self._detected_version

    def _detect_api_version(self) -> str:
        for version in ("v2", "v1"):
            try:
                self.client.get(f"/{version}/version")
                return version  # noqa: TRY300
            except HTTPError as exc:
                if exc.response is not None and exc.response.status_code in (401, 403):
                    raise
                logger.debug(traceback.format_exc())
            except (RequestsConnectionError, TimeoutError, OSError):
                raise
            except Exception:
                logger.debug(traceback.format_exc())
        logger.warning("Could not detect Airflow API version, defaulting to v1")
        return "v1"

    @property
    def _prefix(self) -> str:
        return f"/{self.api_version}"

    @property
    def _date_field(self) -> str:
        return "logical_date" if self.api_version == "v2" else "execution_date"

    def _parse_response(self, response):
        """Parse response, handling both dict and Response objects"""
        if hasattr(response, "json"):
            try:
                return response.json()
            except Exception as exc:
                logger.error(f"Failed to parse JSON response: {exc}")
                logger.warning(f"Response content type: {response.headers.get('content-type')}")
                logger.debug(f"Response status code: {response.status_code}")
                logger.debug(f"Response text: {response.text[:500]}")
                return {}
        return response

    def get_version(self) -> dict:
        if self.mwaa_client:
            return self.mwaa_client.get_version()

        response = self.client.get(f"{self._prefix}/version")
        return self._parse_response(response)

    def test_get_version(self) -> dict:
        """Prove the host really is Airflow, for the test-connection gate.

        Unlike ``get_version``, which is lenient over REST (parses to ``{}``, so a
        200 HTML page passes) and a stub over MWAA: REST reads via ``get_raw`` so a
        bad status/body raises, MWAA makes a real ``invoke_rest_api`` call.
        """
        if self.mwaa_client:
            return self.mwaa_client.test_get_version()

        try:
            response = self._rest.get_raw(
                f"{self._prefix}/version", retry_wait=TEST_RETRY_WAIT_SECONDS, retries=TEST_MAX_RETRIES
            )
        except LimitsException as rate_limited:
            # A 429 surfaces as LimitsException, raised with no message, so its
            # errorLog would be blank. Its cause is the driver's real HTTPError,
            # which carries the status and a readable message - surface that.
            if rate_limited.__cause__ is not None:
                raise rate_limited.__cause__ from None
            raise
        response.raise_for_status()
        return response.json()

    def list_dags(self, limit: int = 100, offset: int = 0) -> dict:
        if self.mwaa_client:
            return self.mwaa_client.list_dags(limit=limit, offset=offset)

        response = self.client.get(f"{self._prefix}/dags?limit={limit}&offset={offset}")
        return self._parse_response(response)

    def get_dags_count(self) -> int | None:
        try:
            response = self.list_dags(limit=1)
            total_entries = response.get("total_entries")
            if isinstance(total_entries, int):
                return total_entries
        except Exception as exc:
            logger.debug(f"Could not fetch DAG count: {exc}")
        return None

    def get_dag_tasks(self, dag_id: str) -> dict:
        if self.mwaa_client:
            return self.mwaa_client.get_dag_tasks(dag_id)

        response = self.client.get(f"{self._prefix}/dags/{quote(dag_id, safe='')}/tasks")
        return self._parse_response(response)

    def list_dag_runs(self, dag_id: str, limit: int = 10) -> dict:
        if self.mwaa_client:
            return self.mwaa_client.list_dag_runs(dag_id, limit=limit)

        response = self.client.get(
            f"{self._prefix}/dags/{quote(dag_id, safe='')}/dagRuns?limit={limit}&order_by=-{self._date_field}"
        )
        return self._parse_response(response)

    def get_task_instances(self, dag_id: str, dag_run_id: str) -> dict:
        if self.mwaa_client:
            return self.mwaa_client.get_task_instances(dag_id, dag_run_id)

        response = self.client.get(
            f"{self._prefix}/dags/{quote(dag_id, safe='')}/dagRuns/{quote(dag_run_id, safe='')}/taskInstances"
        )
        return self._parse_response(response)

    def _paginate(self, path: str, key: str, limit: int = 100) -> list[dict]:
        result: list[dict] = []
        offset = 0
        while True:
            separator = "&" if "?" in path else "?"
            response = self.client.get(f"{path}{separator}limit={limit}&offset={offset}")

            response = self._parse_response(response)
            if not isinstance(response, dict) or not isinstance(response.get(key), list):
                raise AirflowApiResponseError(f"Invalid paginated response for {path} at offset={offset}")

            page = response[key]
            total_entries = response.get("total_entries")
            if total_entries is not None and type(total_entries) is not int:
                raise AirflowApiResponseError(f"Invalid paginated response for {path} at offset={offset}")
            if not page:
                if total_entries is not None and offset < total_entries:
                    raise AirflowApiResponseError(f"Invalid paginated response for {path} at offset={offset}")
                break
            result.extend(page)
            offset += len(page)

            if total_entries is not None and offset >= total_entries:
                break
        return result

    def get_all_dags(self) -> list[dict]:
        if self.mwaa_client:
            return self.mwaa_client.get_all_dags()

        return self._paginate(f"{self._prefix}/dags", key="dags")

    def build_dag_details(self, dag_data: dict) -> AirflowApiDagDetails:
        if self.mwaa_client:
            return self.mwaa_client.build_dag_details(dag_data)

        dag_id = dag_data["dag_id"]

        tags_raw = dag_data.get("tags") or []
        tags = []
        for tag in tags_raw:
            if isinstance(tag, dict):
                name = tag.get("name")
            elif isinstance(tag, str):
                name = tag
            else:
                continue
            if name:
                tags.append(str(name))

        owners = dag_data.get("owners") or []

        if self.api_version == "v2":
            schedule = dag_data.get("timetable_summary")
        else:
            schedule = dag_data.get("schedule_interval")
            if isinstance(schedule, dict):
                schedule = schedule.get("value")

        # Airflow reports the literal string "None" as the schedule for
        # unscheduled DAGs (e.g. `timetable_summary` on the v2 API, backed by
        # NullTimetable whose `.summary` is "None"). Normalize it to None.
        if schedule == "None":
            schedule = None

        task_response = self.get_dag_tasks(dag_id)
        if not isinstance(task_response, dict) or not isinstance(task_response.get("tasks"), list):
            raise AirflowApiResponseError(f"Invalid tasks response for DAG {dag_id}")
        tasks_data = task_response["tasks"]

        tasks = [
            AirflowApiTask(
                task_id=t["task_id"],
                downstream_task_ids=t.get("downstream_task_ids"),
                owner=t.get("owner"),
                doc_md=t.get("doc_md"),
                start_date=t.get("start_date"),
                end_date=t.get("end_date"),
                class_ref=t.get("class_ref"),
            )
            for t in tasks_data
        ]

        return AirflowApiDagDetails(
            dag_id=dag_id,
            description=dag_data.get("description"),
            fileloc=dag_data.get("fileloc") or dag_data.get("file_loc"),
            is_paused=dag_data.get("is_paused"),
            owners=owners,
            tags=tags,
            schedule_interval=schedule,
            max_active_runs=dag_data.get("max_active_runs"),
            start_date=dag_data.get("start_date"),
            tasks=tasks,
        )

    def get_dag_runs(self, dag_id: str, limit: int = 10) -> list[AirflowApiDagRun]:
        if self.mwaa_client:
            return self.mwaa_client.get_dag_runs(dag_id, limit=limit)

        try:
            response = self.list_dag_runs(dag_id, limit=limit)
            runs_data = response.get("dag_runs", [])
        except Exception as exc:
            logger.warning(f"Could not fetch dag runs for {dag_id}: {exc}")
            return []

        result = []
        for run in runs_data:
            execution_date = run.get("logical_date") or run.get("execution_date")
            result.append(
                AirflowApiDagRun(
                    dag_run_id=run.get("dag_run_id", ""),
                    state=run.get("state"),
                    execution_date=execution_date,
                    queued_at=run.get("queued_at"),
                    start_date=run.get("start_date"),
                    end_date=run.get("end_date"),
                )
            )
        return result

    def get_task_instances_for_run(self, dag_id: str, dag_run_id: str) -> list[AirflowApiTaskInstance]:
        if self.mwaa_client:
            return self.mwaa_client.get_task_instances_for_run(dag_id, dag_run_id)

        try:
            path = f"{self._prefix}/dags/{quote(dag_id, safe='')}/dagRuns/{quote(dag_run_id, safe='')}/taskInstances"
            instances_data = self._paginate(path, key="task_instances")
        except Exception as exc:
            logger.warning(f"Could not fetch task instances for {dag_id}/{dag_run_id}: {exc}")
            return []

        return [
            AirflowApiTaskInstance(
                task_id=ti.get("task_id", ""),
                state=ti.get("state"),
                start_date=ti.get("start_date"),
                end_date=ti.get("end_date"),
            )
            for ti in instances_data
        ]
