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
REST Auth & Client for Apache Superset
"""

import io
import json
import traceback
import zipfile

import yaml
from cachetools import LRUCache

from metadata.generated.schema.entity.services.connections.dashboard.supersetConnection import (
    SupersetConnection,
)
from metadata.ingestion.connections.source_api_client import TrackedREST
from metadata.ingestion.ometa.auth_provider import AuthenticationProvider
from metadata.ingestion.ometa.client import ClientConfig
from metadata.ingestion.source.dashboard.superset.models import (
    FetchedDashboard,
    ListDatabaseResult,
    SupersetChart,
    SupersetDashboardCount,
    SupersetDatasource,
)
from metadata.utils.helpers import clean_uri
from metadata.utils.logger import ometa_logger
from metadata.utils.ssl_registry import get_verify_ssl_fn

logger = ometa_logger()


class SupersetAuthenticationProvider(AuthenticationProvider):
    """
    Handle SuperSet Auth
    """

    def __init__(self, config: SupersetConnection):
        self.config = config
        self.service_connection = self.config
        get_verify_ssl = get_verify_ssl_fn(config.connection.verifySSL)
        client_config = ClientConfig(
            base_url=clean_uri(config.hostPort),
            api_version="api/v1",
            auth_token=lambda: ("no_token", 0),
            auth_header="Authorization",
            allow_redirects=True,
            verify=get_verify_ssl(config.connection.sslConfig),
        )
        self.client = TrackedREST(client_config, source_name="superset")
        self.generated_auth_token = None
        self.expiry = None
        super().__init__()

    @classmethod
    def create(cls, config: SupersetConnection):
        return cls(config)

    def auth_token(self) -> None:
        login_request = self._login_request()
        login_response = self.client.post("/security/login", login_request)
        self.generated_auth_token = login_response["access_token"]
        self.expiry = 0

    def _login_request(self) -> str:
        auth_request = {
            "username": self.service_connection.connection.username,
            "password": self.service_connection.connection.password.get_secret_value(),
            "refresh": True,
            "provider": self.service_connection.connection.provider.value,
        }
        return json.dumps(auth_request)

    def get_access_token(self):
        self.auth_token()
        return self.generated_auth_token, self.expiry


class SupersetAPIClient:
    """
    Superset client wrapper using the REST helper class
    """

    client: TrackedREST
    _auth_provider: AuthenticationProvider

    def __init__(self, config: SupersetConnection):
        self.config = config
        self._auth_provider = SupersetAuthenticationProvider.create(config)
        get_verify_ssl = get_verify_ssl_fn(config.connection.verifySSL)
        client_config = ClientConfig(
            base_url=clean_uri(config.hostPort),
            api_version="api/v1",
            auth_token=self._auth_provider.get_access_token,
            auth_header="Authorization",
            allow_redirects=True,
            verify=get_verify_ssl(config.connection.sslConfig),
        )
        self.client = TrackedREST(client_config, source_name="superset")
        self._datasource_cache = LRUCache(maxsize=512)
        self._database_cache = LRUCache(maxsize=512)
        self._dashboard_export_disabled = False

    def get_dashboard_count(self) -> int:
        resp_dashboards = self.client.get("/dashboard/?q=(page:0,page_size:1)")
        if resp_dashboards:
            dashboard_count = SupersetDashboardCount(**resp_dashboards)
            return dashboard_count.count
        return 0

    def fetch_total_dashboards(self) -> int:
        """
        Fetch total dashboard

        Returns:
            int
        """
        try:
            return self.get_dashboard_count()
        except Exception:
            logger.debug(traceback.format_exc())
            logger.warning("Failed to fetch the dashboard count")
        return 0

    def fetch_dashboards(self, current_page: int, page_size: int) -> SupersetDashboardCount:
        """
        Fetch dashboards

        Args:
            current_page (int): current page number
            page_size (int): total number of pages

        Returns:
            requests.Response
        """

        try:
            dashboard_response = self.client.get(f"/dashboard/?q=(page:{current_page},page_size:{page_size})")
            if dashboard_response:
                dashboard_list = SupersetDashboardCount(**dashboard_response)
                return dashboard_list  # noqa: RET504
        except Exception:
            logger.debug(traceback.format_exc())
            logger.warning("Failed to fetch the dashboard list")
        return SupersetDashboardCount()

    def fetch_dashboard(self, dashboard_id: int) -> FetchedDashboard:
        """
        Fetch individual dashboard details including position_json
        This is needed for Superset 5.0.0+ where position_json was removed from list endpoint

        Args:
            dashboard_id (int): dashboard ID

        Returns:
            FetchedDashboard: Dashboard details
        """
        try:
            response = self.client.get(f"/dashboard/{dashboard_id}")
            if response:
                dashboard = FetchedDashboard(**response)
                return dashboard  # noqa: RET504
        except Exception:
            logger.debug(traceback.format_exc())
            logger.warning(f"Failed to fetch dashboard {dashboard_id}")
        return FetchedDashboard()

    def get_chart_count(self) -> int:
        resp_chart = self.client.get("/chart/?q=(page:0,page_size:1)")
        if resp_chart:
            chart_count = SupersetChart(**resp_chart)
            return chart_count.count
        return 0

    def fetch_total_charts(self) -> int:
        """
        Fetch the total number of charts

        Returns:
             int
        """
        try:
            return self.get_chart_count()
        except Exception:
            logger.debug(traceback.format_exc())
            logger.warning("Failed to fetch the chart count")
        return 0

    def fetch_charts(self, current_page: int, page_size: int) -> SupersetChart:
        """
        Fetch charts

        Args:
            current_page (str):
            page_size (str):

        Returns:
            requests.Response
        """

        try:
            chart_response = self.client.get(f"/chart/?q=(page:{current_page},page_size:{page_size})")
            if chart_response:
                chart_list = SupersetChart(**chart_response)
                return chart_list  # noqa: RET504
        except Exception:
            logger.debug(traceback.format_exc())
            logger.warning("Failed to fetch the charts list")
        return SupersetChart()

    def fetch_charts_with_id(self, chart_id: str):
        response = self.client.get(f"/chart/{chart_id}")
        return response  # noqa: RET504

    def fetch_datasource(self, datasource_id: str) -> SupersetDatasource:
        """
        Fetch data source

        Args:
            datasource_id (str):
        Returns:
            requests.Response
        """
        # Cache only real responses; a transient failure must stay retryable, not
        # poison the id with an empty result for the rest of the run.
        if datasource_id in self._datasource_cache:
            return self._datasource_cache[datasource_id]
        try:
            datasource_response = self.client.get(f"/dataset/{datasource_id}")
            if datasource_response:
                datasource_list = SupersetDatasource(**datasource_response)
                self._datasource_cache[datasource_id] = datasource_list
                return datasource_list
        except Exception:
            logger.debug(traceback.format_exc())
            logger.warning("Failed to fetch the datasource list")

        return SupersetDatasource()

    def fetch_database(self, database_id: str) -> ListDatabaseResult:
        """
        Fetch database

        Args:
            database_id (str):
        Returns:
            requests.Response
        """
        # Cache only real responses; keep transient failures retryable.
        if database_id in self._database_cache:
            return self._database_cache[database_id]
        try:
            database_response = self.client.get(f"/database/{database_id}")
            if database_response:
                database_list = ListDatabaseResult(**database_response)
                self._database_cache[database_id] = database_list
                return database_list
        except Exception:
            logger.debug(traceback.format_exc())
            logger.warning("Failed to fetch the database list")
        return ListDatabaseResult()

    def fetch_dashboard_description(self, dashboard_id: int) -> str | None:
        """
        Read a dashboard description from its export bundle.

        The dashboard REST endpoints do not return the description; only the
        export bundle (dashboards/*.yaml) carries it. Any failure (missing
        export permission, unexpected bundle) returns None so dashboard
        ingestion continues without a description.
        """
        if getattr(self, "_dashboard_export_disabled", False):
            return None
        try:
            # No retries: a description is optional, and the default retry
            # budget would stall ingestion minutes per dashboard on a 503/504.
            response = self.client.get_raw(f"/dashboard/export/?q=!({dashboard_id})", retries=0)
            if response is None or response.status_code != 200:
                if response is not None and response.status_code in (401, 403):
                    self._dashboard_export_disabled = True
                    logger.warning(
                        f"Superset dashboard export was refused ({response.status_code}); "
                        "ingesting dashboards without descriptions"
                    )
                else:
                    logger.warning(
                        f"Could not export Superset dashboard {dashboard_id} for its description; "
                        "ingesting it without one"
                    )
                return None
            with zipfile.ZipFile(io.BytesIO(response.content)) as bundle:
                for name in bundle.namelist():
                    # Real bundles nest files under dashboard_export_<ts>/
                    if "/dashboards/" in f"/{name}" and name.endswith((".yaml", ".yml")):
                        if bundle.getinfo(name).file_size > 1_000_000:
                            return None
                        parsed = yaml.safe_load(bundle.read(name)) or {}
                        description = parsed.get("description")
                        return description.strip() if isinstance(description, str) and description.strip() else None
        except Exception:
            logger.debug(traceback.format_exc())
            logger.warning(f"Failed to read description for Superset dashboard {dashboard_id} from export bundle")
        return None
