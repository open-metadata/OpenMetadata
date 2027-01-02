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
# pylint: disable=too-many-lines
"""
Looker source module.
Supports:
- owner
- lineage
- usage

Notes:
- Filtering is applied on the Dashboard title or ID, if the title is missing
"""

import copy
import os
import re
import traceback
from collections.abc import Iterable, Mapping, Sequence
from datetime import datetime
from enum import Enum
from pathlib import Path
from typing import (
    NamedTuple,
    cast,
    get_args,
)

import giturlparse
import lkml
import networkx as nx
from cachetools import LRUCache
from liquid import Template
from looker_sdk.sdk.api40.methods import Looker40SDK
from looker_sdk.sdk.api40.models import Dashboard as LookerDashboard
from looker_sdk.sdk.api40.models import (
    DashboardBase,
    DashboardElement,
    LookmlModel,
    LookmlModelExplore,
    LookmlModelNavExplore,
    Project,
)
from pydantic import ValidationError

from metadata.domain.table_reference import TableReference
from metadata.entity_resolution.table_binding import TableLookup
from metadata.entity_resolution.table_search import get_table_binding_resolution
from metadata.generated.schema.api.data.createChart import CreateChartRequest
from metadata.generated.schema.api.data.createDashboard import CreateDashboardRequest
from metadata.generated.schema.api.data.createDashboardDataModel import (
    CreateDashboardDataModelRequest,
)
from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.entity.data.chart import Chart
from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.entity.data.dashboardDataModel import (
    DashboardDataModel,
    DataModelType,
)
from metadata.generated.schema.entity.data.glossaryTerm import GlossaryTerm
from metadata.generated.schema.entity.data.metric import Metric
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.entity.services.connections.dashboard.lookerConnection import (
    LocalRepositoryPath,
    LookerConnection,
    NoGitCredentials,
)
from metadata.generated.schema.entity.services.dashboardService import (
    DashboardServiceType,
)
from metadata.generated.schema.entity.services.databaseService import DatabaseService
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.security.credentials.bitbucketCredentials import (
    BitBucketCredentials,
)
from metadata.generated.schema.security.credentials.githubCredentials import (
    GitHubCredentials,
)
from metadata.generated.schema.security.credentials.gitlabCredentials import (
    GitlabCredentials,
)
from metadata.generated.schema.type.basic import (
    EntityName,
    FullyQualifiedEntityName,
    Markdown,
    SourceUrl,
)
from metadata.generated.schema.type.entityLineage import ColumnLineage, LineageDetails
from metadata.generated.schema.type.entityLineage import Source as LineageSource
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.generated.schema.type.tagLabel import LabelType, TagLabel, TagSource
from metadata.generated.schema.type.usageRequest import UsageRequest
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.lineage.models import ConnectionTypeDialectMapper, Dialect
from metadata.ingestion.lineage.parser import LineageParser
from metadata.ingestion.lineage.sql_lineage import get_column_fqn
from metadata.ingestion.models.barrier import Barrier
from metadata.ingestion.models.custom_basemodel_validation import replace_separators
from metadata.ingestion.models.delete_entity import DeleteEntity
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.models.ometa_lineage import OMetaFQNLineageRequest
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.progress.modes import ProgressMode
from metadata.ingestion.source.dashboard.dashboard_service import (
    DashboardServiceSource,
    DashboardUsage,
)
from metadata.ingestion.source.dashboard.looker.bulk_parser import BulkLkmlParser
from metadata.ingestion.source.dashboard.looker.columns import get_columns_from_model
from metadata.ingestion.source.dashboard.looker.links import get_path_from_link
from metadata.ingestion.source.dashboard.looker.measures import (
    MeasureCandidate,
    build_metric_request,
    candidates_from_explore,
    candidates_from_view,
    looker_metric_name,
    merge_candidates,
    order_parents_first,
    related_metric_names,
)
from metadata.ingestion.source.dashboard.looker.models import (
    Includes,
    LookMLManifest,
    LookMLRepo,
    LookMlView,
    ViewName,
)
from metadata.ingestion.source.dashboard.looker.utils import _clone_repo
from metadata.ingestion.source.database.column_helpers import truncate_column_name
from metadata.readers.file.api_reader import ReadersCredentials
from metadata.readers.file.base import Reader
from metadata.readers.file.credentials import get_credentials_from_url
from metadata.readers.file.local import LocalReader
from metadata.utils import fqn
from metadata.utils.filters import (
    filter_by_chart,
    filter_by_dashboard,
    filter_by_datamodel,
    filter_by_project,
    filter_pattern_enabled,
)
from metadata.utils.helpers import clean_uri, get_standard_chart_type
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

LIST_DASHBOARD_FIELDS = ["id", "title"]
IMPORTED_PROJECTS_DIR = "imported_projects"

# we need to find the derived references in the SQL query using regex
# https://cloud.google.com/looker/docs/derived-tables#referencing_derived_tables_in_other_derived_tables
DERIVED_REFERENCES = r"\${([\w\s\d_.]+)\.SQL_TABLE_NAME}"

# Here we can update the fields to get further information, such as:
# created_at, updated_at, last_updater_id, deleted_at, deleter_id, favorite_count, last_viewed_at
GET_DASHBOARD_FIELDS = [
    "id",
    "title",
    "dashboard_elements",
    "dashboard_filters",
    "description",
    "folder",
    "user_id",  # Use as owner
]

TEMP_FOLDER_DIRECTORY = os.path.join(os.getcwd(), "tmp")  # noqa: PTH109, PTH118
REPO_TMP_LOCAL_PATH = f"{TEMP_FOLDER_DIRECTORY}/lookml_repos"

LOOKER_TAG_CATEGORY = "LookerTags"
TIER_CLASSIFICATION = "Tier"
_TIER_PREFIX = f"{TIER_CLASSIFICATION}{fqn.FQN_SEPARATOR}"


def split_tier_tags(tags: list[str]) -> tuple[list[str], list[str]]:
    """Split LookML tags into native Looker tags and at most one `Tier.<name>` tier.

    Tier is a mutually exclusive classification, so the server rejects more than one.
    """
    tiers = [tag.removeprefix(_TIER_PREFIX) for tag in tags if tag.startswith(_TIER_PREFIX)]
    if len(tiers) > 1:
        logger.warning("Multiple Tier tags %s found on a Looker asset; using %s", tiers, tiers[0])
    return [tag for tag in tags if not tag.startswith(_TIER_PREFIX)], tiers[:1]


def _first_tier(labels: list[TagLabel]) -> str | None:
    return next((label.tagFQN.root for label in labels if label.tagFQN.root.startswith(_TIER_PREFIX)), None)


# `_views_cache` holds one entry per view name and one per model-scoped view data model, so it
# grows with the number of (model, view) pairs. Cap it explicitly: every cache must be bounded.
VIEWS_CACHE_MAXSIZE = 4096


class _EndOfExplores:
    """Producer-side end-of-stream marker for the bulk data-model stage.

    A stage processor is called once per produced entity and gets no "end of stream" hook,
    but the buffer must be flushed exactly once, after the last explore. `list_datamodels`
    appends this so `yield_bulk_datamodel` can recognise that point.

    It cannot be a `Barrier`: producer yields are the stage processor's *input* and never
    reach the sink, so a Barrier here would be handed to `yield_bulk_datamodel` as `model`
    and flush nothing. The real Barrier is yielded from `_yield_bulk_datamodel_lineage`, on
    the `Either(right=...)` output channel the sink actually reads.

    It replaces a `processed_count >= total_explores` counter: the total was taken from every
    explore in every model, while the producer skips models that fail the filter and explores
    whose fetch raises, so one filtered explore left the count permanently short and
    standalone views were never processed at all.
    """

    __slots__ = ()

    def __repr__(self) -> str:
        return "<end of explores>"


DATAMODEL_LINEAGE_SENTINEL = _EndOfExplores()


class ExploreRef(NamedTuple):
    """The only fields view lineage needs off a `LookmlModelExplore`.

    Deferred lineage keeps one entry per (view, explore) pair until the flush. Holding the
    SDK object there would pin its whole fieldset — measured at ~250 KB per explore — for
    the length of the bulk stage, so a large instance would carry hundreds of MB it never
    reads. A few strings cost ~200 B.
    """

    # Optional to match the SDK, where these fields are `str | None`.
    model_name: str | None
    name: str | None
    project_name: str | None = None


class DeferredView(NamedTuple):
    """A view whose SQL reads views not parsed yet, and where that SQL was read.

    The SQL and the project, model and explore it was read in are kept per use of the view, because
    a view used in several models, or explores, would otherwise keep only the last one's SQL, and its
    retry would read every reference in no model at all.
    """

    view: LookMlView | None
    data_model: DashboardDataModel | None
    sql_query: str
    explore: ExploreRef | None = None


DeferredKey = str | tuple[str, str]


def deferred_key(view_name: str, explore: ExploreRef | None) -> DeferredKey:
    """Where a view waits, and what waits on it: `(model, view)` when it is used in a model, as the same bare
    view name is another view in another model, or just the view name when there is no model."""
    model_name = explore.model_name if explore else None
    return (model_name, view_name) if model_name else view_name


class ScopedReference(Enum):
    """What `_resolve_scoped_reference` returns when the LookML project defines the view but has no SQL for it."""

    UNREADABLE = "unreadable"


def clean_dashboard_name(name: str) -> str:
    """
    Clean incorrect (and known) looker characters in ids
    """
    return name.replace("::", "_")


def build_datamodel_name(model_name: str, explore_name: str) -> str:
    """
    Build the explore name using the model name
    """
    return clean_dashboard_name(model_name + "_" + explore_name)


def find_derived_references(sql_query: str) -> list[str]:
    if sql_query is None:
        return []
    matches = re.findall(DERIVED_REFERENCES, sql_query)
    return matches  # noqa: RET504


def compose_with_view_fields(
    column_lineage: Iterable[tuple[str, str]], fields_by_column: Mapping[str, set[str]]
) -> list[tuple[str, str]]:
    """Turn `(source column, SQL output column)` pairs into `(source column, field)` pairs,
    one for every LookML field reading that output column."""
    return list(
        dict.fromkeys(
            (source_column, field_name)
            for source_column, output_column in column_lineage
            for field_name in sorted(fields_by_column.get(str(output_column).lower(), ()))
        )
    )


class LookerSource(DashboardServiceSource):
    """
    Looker Source Class.

    Its client uses Looker 40 from the SDK: client = looker_sdk.init40()
    """

    # pylint: disable=too-many-instance-attributes, too-many-public-methods

    config: WorkflowSource
    metadata: OpenMetadata
    client: Looker40SDK
    progress_mode = ProgressMode.MANUAL

    def __init__(
        self,
        config: WorkflowSource,
        metadata: OpenMetadata,
    ):
        super().__init__(config, metadata)
        self.today = datetime.now().strftime("%Y-%m-%d")

        self._explores_cache = {}
        self._views_cache: LRUCache[str, DashboardDataModel] = LRUCache(maxsize=VIEWS_CACHE_MAXSIZE)
        # Measures are project-scoped, while `_views_cache` is keyed by view name alone, so two
        # projects declaring an `orders` view would hand each other's metrics the wrong data model.
        self._project_views_cache: dict[tuple[str, str], DashboardDataModel | None] = {}
        self._repo_credentials: ReadersCredentials | None = None
        self._reader_class: type[Reader] | None = None
        self._project_parsers: dict[str, BulkLkmlParser] | None = None
        self._main_lookml_repos: list[LookMLRepo] | None = None
        self._main__lookml_manifest: LookMLManifest | None = None
        self._lookml_constants_map: dict[str, str] = {}
        self._view_data_model: DashboardDataModel | None = None

        self._parsed_views: dict[str, str] | None = {}
        # Deferred views, by `deferred_key`: a view used in several models waits once per model, and the
        # dependency graph holds the same keys, so the chains of two models are never one chain.
        self._unparsed_views: dict[DeferredKey, str] = {}
        # The views, data models and SQL each unparsed view's lineage is built from, once its references
        # are parsed.
        self._unparsed_view_targets: dict[DeferredKey, list[DeferredView]] = {}
        self._derived_dependencies = nx.DiGraph()

        # Data models yielded by the bulk stage but not yet written by the sink. They are
        # resolved in `_yield_bulk_datamodel_lineage`, after the Barrier has flushed them.
        self._pending_explores: list[str] = []
        self._pending_views: list[tuple[str, str, str]] = []
        self._processed_view_names: set[str] = set()
        # View data models yielded by this bulk-write stage, so an `extends` parent shared by
        # several children is only emitted once.
        self._yielded_view_datamodels: set[str] = set()
        self._pending_view_lineage: list[tuple[LookMlView, ExploreRef, str]] = []
        # The explore is the one a view reached only through `extends` is read in, if any.
        self._pending_standalone_lineage: list[tuple[LookMlView, str, str, str, str | None]] = []
        # (data model, explore) pairs of `extends` parents whose lineage is queued above, so a parent reached
        # again from the same explore, or in a loop, is not queued again.
        self._extends_lineage_queued: set[tuple[str, str | None]] = set()

        self._added_lineage: dict = {}

        # LookML measures collected during the write pass, keyed by their identity so the
        # same measure reached through several explores -- or through both the API and the
        # LookML files -- stays one entity. Emitted in `_yield_datamodel_metrics` once the
        # data models they belong to have been resolved.
        self._metric_candidates: dict[tuple[str, str, str], MeasureCandidate] = {}
        self._metric_explores: dict[tuple[str, str, str], list[str]] = {}

        # Measures are read off the explores and views the data-model stage walks, so turning
        # that stage off leaves nothing to collect them from. Said out loud rather than left as
        # a run that reports success and writes no metrics.
        if self.source_config.includeMetrics and not self.source_config.includeDataModels:
            logger.warning(
                "includeMetrics is enabled but includeDataModels is disabled: measures are "
                "discovered from explores and LookML views, so no Metric will be ingested. "
                "Enable includeDataModels to ingest metrics."
            )

    @property
    def _display_url(self) -> str:
        """Return the configured browser URL, falling back to the API URL."""
        return clean_uri(str(self.service_connection.displayUrl or self.service_connection.hostPort))

    @classmethod
    def create(
        cls,
        config_dict: dict,
        metadata: OpenMetadata,
        pipeline_name: str | None = None,
    ) -> "LookerSource":
        config = WorkflowSource.model_validate(config_dict)
        connection: LookerConnection = config.serviceConnection.root.config
        if not isinstance(connection, LookerConnection):
            raise InvalidSourceException(f"Expected LookerConnection, but got {connection}")
        return cls(config, metadata)

    @staticmethod
    def __init_repo(
        credentials: NoGitCredentials
        | LocalRepositoryPath
        | GitHubCredentials
        | BitBucketCredentials
        | GitlabCredentials
        | None,
    ) -> list["LookMLRepo"]:
        repos = []
        if isinstance(credentials, LocalRepositoryPath):
            # For local repository path, use the path directly without cloning
            local_path = Path(credentials.root)
            repo_name = local_path.name
            repos.append(LookMLRepo(name=repo_name, path=str(local_path)))
        elif isinstance(credentials, (GitHubCredentials, BitBucketCredentials, GitlabCredentials)):
            # Support comma-separated repository names
            repository_names = [name.strip() for name in credentials.repositoryName.root.split(",") if name.strip()]

            for repo_name_only in repository_names:
                repo_name = f"{credentials.repositoryOwner.root}/{repo_name_only}"
                repo_path = f"{REPO_TMP_LOCAL_PATH}/{repo_name_only}"

                single_repo_creds = copy.deepcopy(credentials)
                single_repo_creds.repositoryName.root = repo_name_only

                cloned = _clone_repo(
                    repo_name,
                    repo_path,
                    single_repo_creds,
                    overwrite=True,
                )
                repos.append(LookMLRepo(name=repo_name, path=repo_path, cloned=cloned))
        else:
            # For NoGitCredentials or other unsupported types
            raise ValueError(f"Unsupported credential type: {type(credentials)}")  # noqa: TRY004

        return repos

    def __read_manifest(
        self,
        credentials: NoGitCredentials
        | LocalRepositoryPath
        | GitHubCredentials
        | BitBucketCredentials
        | GitlabCredentials
        | None,
        repo: LookMLRepo,
        path="manifest.lkml",
    ) -> LookMLManifest | None:
        file_path = Path(repo.path) / path
        if not file_path.is_file():
            if isinstance(credentials, LocalRepositoryPath):
                logger.warning(
                    f"Manifest file '{path}' not found in local repository at {file_path}. "
                    f"Ensure the manifest file exists in your local LookML repository."
                )
            return None

        with open(file_path, "r", encoding="utf-8") as fle:  # noqa: PTH123
            manifest = LookMLManifest.model_validate(lkml.load(fle))
            if manifest and manifest.remote_dependency:
                remote_name = manifest.remote_dependency["name"]
                remote_git_url = manifest.remote_dependency["url"]

                if isinstance(credentials, LocalRepositoryPath):
                    # For local repository path, warn about remote dependencies
                    logger.warning(
                        f"Remote dependency '{remote_name}' found in manifest. "
                        f"When using localRepositoryPath, remote dependencies are not automatically fetched. "
                        f"If needed, manually place the dependency in the '{IMPORTED_PROJECTS_DIR}/{remote_name}' directory within your local repository."
                    )
                else:
                    # For remote repositories, clone the dependency as before
                    url_parsed = giturlparse.parse(remote_git_url)
                    _clone_repo(
                        f"{url_parsed.owner}/{url_parsed.repo}",  # type: ignore
                        f"{repo.path}/{IMPORTED_PROJECTS_DIR}/{remote_name}",
                        credentials,
                    )

            return manifest

    def prepare(self):
        if self.service_connection.gitCredentials:
            credentials = self.service_connection.gitCredentials
            self._main_lookml_repos = self.__init_repo(credentials)
            for repo in self._main_lookml_repos:
                if not repo.cloned:
                    self.datamodel_listing.mark_failed()
                    self.status.failed(
                        StackTraceError(
                            name=repo.name,
                            error=f"Could not clone LookML repository [{repo.name}]: its views are not ingested"
                            " and no data model is marked deleted in this run.",
                            stackTrace=None,
                        )
                    )
            if self._main_lookml_repos:
                # Read manifest from the first repository (primary repository)
                self._main__lookml_manifest = self.__read_manifest(credentials, self._main_lookml_repos[0])
                if self._main__lookml_manifest and self._main__lookml_manifest.constants:
                    self._lookml_constants_map = {
                        c["name"]: c.get("value", "") for c in self._main__lookml_manifest.constants
                    }

    @property
    def parser(self) -> dict[str, BulkLkmlParser] | None:
        if self.repository_credentials:
            return self._project_parsers
        return None

    @parser.setter
    def parser(self, all_lookml_models: Sequence[LookmlModel]) -> None:
        """
        Initialize the project parsers.

        Each LookML model is linked to a Looker Project. Each project can be
        hosted in different GitHub repositories.

        Here we will prepare the Readers for each project and the LookML parser.

        We are assuming that each Git repo is based under the same owner
        and can be accessed with the same token. If we have
        any errors obtaining the git project information, we will default
        to the incoming GitHub Credentials.

        Since BulkLkmlParser uses Singleton pattern, we create ONE parser per project
        that aggregates views from all repositories.
        """
        if self.repository_credentials and self._main_lookml_repos:
            # Deduplicated but *ordered*, following the models: `yield_standalone_datamodels`
            # takes the first project, and a set's iteration order changes between processes
            # (string hashing is randomised), which would give every standalone view's
            # measures a different hashed Metric name on each run. Following the model order
            # also keeps that project paired with the `_all_lookml_models[0]` name the same
            # method uses.
            # A model with no project name has no repository to parse, so it is skipped rather
            # than keyed under None.
            all_projects = dict.fromkeys(
                project_name for model in all_lookml_models if (project_name := model.project_name)
            )
            self._project_parsers: dict[str, BulkLkmlParser] = {}

            # Create readers for all repositories
            primary_reader = self.reader(Path(self._main_lookml_repos[0].path))
            additional_readers = [self.reader(Path(repo.path)) for repo in self._main_lookml_repos[1:]]

            # For each project, create a single parser with all readers
            for project_name in all_projects:
                parser = BulkLkmlParser(reader=primary_reader, additional_readers=additional_readers)
                self._project_parsers[project_name] = parser

            logger.info(f"We found the following parsers:\n {self._project_parsers}")

    def get_lookml_project_credentials(self, project_name: str) -> ReadersCredentials:
        """
        Given a lookml project, get its git URL and build the credentials
        """
        try:
            project: Project = self.client.project(project_id=project_name)
            return get_credentials_from_url(original=self.repository_credentials, url=project.git_remote_url)
        except Exception as err:
            logger.error(f"Error trying to build project credentials - [{err}]. We'll use the default ones.")
            return self.repository_credentials

    @property
    def reader(self) -> type[Reader] | None:
        """
        Depending on the type of the credentials we'll need a different reader
        """
        if not self._reader_class and self.service_connection.gitCredentials:
            # Credentials from Github/Gitlab/Bitbucket will process by LocalReader
            self._reader_class = LocalReader

        return self._reader_class

    @property
    def repository_credentials(self) -> ReadersCredentials | None:
        """
        Check if the credentials are informed and return them.

        We either get GitHubCredentials or `NoGitHubCredentials`
        """
        if not self._repo_credentials:  # noqa: SIM102
            if self.service_connection.gitCredentials and (
                isinstance(self.service_connection.gitCredentials, get_args(ReadersCredentials))  # noqa: SIM101
                or isinstance(self.service_connection.gitCredentials, LocalRepositoryPath)
            ):
                self._repo_credentials = self.service_connection.gitCredentials

        return self._repo_credentials

    def list_datamodels(self) -> Iterable:
        """
        Fetch explores with the SDK.

        Yields `LookmlModelExplore`s followed by `DATAMODEL_LINEAGE_SENTINEL`, hence the
        untyped `Iterable`.
        """
        if self.source_config.includeDataModels:
            # First, pick up all the LookML Models
            try:
                all_lookml_models: Sequence[LookmlModel] = self.client.all_lookml_models()
                lookml_models: list[LookmlModel] = []
                for model in all_lookml_models:
                    project_name = model.project_name or ""
                    if filter_by_project(self.source_config.projectFilterPattern, project_name):
                        self.status.filter(model.name or project_name, f"Project [{project_name}] filtered out.")
                        continue
                    lookml_models.append(model)

                # Then, gather their information and build the parser
                self.parser = lookml_models

                # Store the models for later processing of standalone views
                self._all_lookml_models = lookml_models

                manual = self.progress_tracking.manual
                manual.set_total(
                    DashboardDataModel.__name__,
                    self._reconcilable_explore_total(lookml_models),
                )
                manual.mark_reconcilable(DashboardDataModel.__name__)

                # Finally, iterate through them to ingest Explores and Views
                yield from self.fetch_lookml_explores(lookml_models)

            except Exception as err:
                logger.debug(traceback.format_exc())
                logger.error(f"Unexpected error fetching LookML models - {err}")

            # Always close the stream, even when the explore fetch blew up: standalone
            # views and the lineage of whatever was yielded still need to be drawn.
            yield DATAMODEL_LINEAGE_SENTINEL

    def _reconcilable_explore_total(self, all_lookml_models: Sequence[LookmlModel]) -> int:
        """Count the explores that ``fetch_lookml_explores`` would actually
        yield, i.e. those whose model and composite datamodel name survive the
        dataModelFilterPattern. This is the DashboardDataModel progress total."""
        total = 0
        for model in all_lookml_models:
            model_name = model.name
            explores = model.explores
            if not model_name or not explores:
                continue
            if filter_by_datamodel(self.source_config.dataModelFilterPattern, model_name):
                continue
            for explore in explores:
                explore_name = explore.name
                if explore_name and not filter_by_datamodel(
                    self.source_config.dataModelFilterPattern,
                    build_datamodel_name(model_name, explore_name),
                ):
                    total += 1
        return total

    def fetch_lookml_explores(self, all_lookml_models: Sequence[LookmlModel]) -> Iterable[LookmlModelExplore]:
        """
        Based on the LookML models, iterate over the explores
        they contain and filter if needed
        """
        # Then, fetch the explores for each of them
        for lookml_model in all_lookml_models:
            # Each LookML model have a list of explores we'll be ingesting
            for explore_nav in cast(Sequence[LookmlModelNavExplore], lookml_model.explores) or []:  # noqa: TC006
                if filter_by_datamodel(self.source_config.dataModelFilterPattern, lookml_model.name):
                    self.status.filter(lookml_model.name, "Data model (Explore) filtered out.")
                    continue

                try:
                    explore = self.client.lookml_model_explore(
                        lookml_model_name=lookml_model.name,
                        explore_name=explore_nav.name,
                    )
                    yield explore
                except Exception as err:
                    logger.debug(traceback.format_exc())
                    logger.warning(
                        f"Error fetching LookML Explore [{explore_nav.name}] in model [{lookml_model.name}] - {err}"
                    )

    def yield_standalone_datamodels(
        self,
    ) -> Iterable[Either[CreateDashboardDataModelRequest]]:
        """
        Post-process method to ingest all views from the cloned repository that
        haven't been processed yet. This allows ingesting standalone views that
        are not associated with any explore.

        This is called as a post-process step after all explores have been processed.

        Standalone views are not attached to any model, so we attribute them to the first
        known project/model. Liquid `sql_table_name` conditions on `_model._name` may
        therefore resolve the wrong branch when a repository hosts more than one model.
        """
        if not self.repository_credentials or not self._project_parsers:
            return

        if not hasattr(self, "_all_lookml_models") or not self._all_lookml_models:
            return

        logger.info("Processing all standalone views from cloned repositories")

        # Use the first project for standalone views
        first_project = list(self._project_parsers.keys())[0] if self._project_parsers else None  # noqa: RUF015
        if not first_project:
            return

        # Get the first model name for naming purposes. An unnamed model would otherwise
        # build data models called "None_<view>_view".
        first_model_name = (self._all_lookml_models[0].name if self._all_lookml_models else None) or "default"

        project_parser = self._project_parsers.get(first_project)
        if not project_parser:
            return

        # Iterate through all cached views
        for view_name, view in project_parser._views_cache.items():
            # Skip if view was already processed. `_views_cache` is only filled after the
            # Barrier flush, so the explore pass records its views here as it goes.
            if view_name in self._processed_view_names:
                logger.debug(f"View [{view_name}] already processed, skipping")
                continue

            # Check if filtered
            if filter_by_datamodel(self.source_config.dataModelFilterPattern, view_name):
                self.status.filter(view_name, "Data model (View) filtered out.")
                continue

            try:
                logger.info(f"Processing standalone view: {view_name}")

                if view.tags and self.source_config.includeTags:
                    yield from self.yield_data_model_tags(view.tags or [])

                datamodel_view_name = f"{first_model_name}_{view.name}_view"

                data_model_request = CreateDashboardDataModelRequest(
                    name=EntityName(datamodel_view_name),
                    displayName=view.name,
                    description=(Markdown(view.description) if view.description else None),
                    service=self.context.get().dashboard_service,
                    tags=self._looker_tag_labels(
                        entity_type=DashboardDataModel,
                        entity_fqn=fqn._build(
                            vars(self.context.get())["dashboard_service"], "model", datamodel_view_name
                        ),
                        tags=view.tags or [],
                    ),
                    dataModelType=DataModelType.LookMlView.value,
                    serviceType=DashboardServiceType.Looker.value,
                    columns=get_columns_from_model(view),
                    sql=project_parser.parsed_files.get(Includes(view.source_file)),
                    project=first_project,
                    sourceUrl=SourceUrl(f"{self._display_url}/projects/{first_project}/files/{view.source_file}")
                    if view.source_file and first_project
                    else None,
                )

                yield Either(right=data_model_request)
                self.progress_tracking.manual.track(DashboardDataModel.__name__)
                self.register_record_datamodel(datamodel_request=data_model_request)

                self._collect_view_measures(view, first_project)

                # Resolution and lineage are deferred to `_yield_bulk_datamodel_lineage`,
                # once the Barrier has committed this request.
                self._pending_views.append((first_project, view.name, datamodel_view_name))
                self._processed_view_names.add(view.name)
                self._pending_standalone_lineage.append(
                    (view, first_project, first_model_name, datamodel_view_name, None)
                )

            except ValidationError as err:
                yield Either(
                    left=StackTraceError(
                        name=view_name,
                        error=f"Validation error yielding standalone view [{view_name}]: {err}",
                        stackTrace=traceback.format_exc(),
                    )
                )
            except Exception as err:
                yield Either(
                    left=StackTraceError(
                        name=view_name,
                        error=f"Error yielding standalone view [{view_name}]: {err}",
                        stackTrace=traceback.format_exc(),
                    )
                )

    def _build_data_model(self, data_model_name):
        fqn_datamodel = fqn.build(
            self.metadata,
            DashboardDataModel,
            service_name=self.context.get().dashboard_service,
            data_model_name=data_model_name,
        )

        _datamodel = self.metadata.get_by_name(
            entity=DashboardDataModel,
            fqn=fqn_datamodel,
            fields=["*"],
        )
        return _datamodel  # noqa: RET504

    def yield_data_model_tags(self, tags: list[str]) -> Iterable[Either[OMetaTagAndClassification]]:
        """
        Method to yield tags related to specific dashboards
        """
        native_tags, _ = split_tier_tags(tags or [])
        if native_tags and self.source_config.includeTags:
            yield from self.yield_tag_definitions(
                tags=native_tags,
                classification_name=LOOKER_TAG_CATEGORY,
                tag_description="Looker Tag",
                classification_description="Tags associated with looker entities",
            )

    def _looker_tag_labels(
        self, entity_type: type[DashboardDataModel] | type[Metric], entity_fqn: str, tags: list[str] | None
    ) -> list[TagLabel] | None:
        """Labels for LookML tags: `Tier.<name>` maps to the existing Tier tag, the rest to LookerTags."""
        native_tags, tier = split_tier_tags(tags or [])
        if tier and self.source_config.includeTags:
            tier = self._tier_the_server_accepts(entity_type, entity_fqn, tier)
        labels = (
            self.get_tag_labels(entity_fqn=entity_fqn, tags=native_tags, classification_name=LOOKER_TAG_CATEGORY) or []
        ) + (self.get_tag_labels(entity_fqn=entity_fqn, tags=tier, classification_name=TIER_CLASSIFICATION) or [])
        return labels or None

    def _tier_the_server_accepts(
        self, entity_type: type[DashboardDataModel] | type[Metric], entity_fqn: str, tier: list[str]
    ) -> list[str]:
        """Tier is mutually exclusive, and the server rejects the whole entity when the LookML Tier meets a
        different one it keeps: one of the asset's glossary terms, or the asset's own unless the write
        replaces it. ADR:2026-12-14-a-lookml-tier-tag-sets-the-asset-tier-and-a-different-stored-tier-wins"""
        lookml_tier = f"{_TIER_PREFIX}{tier[0]}"
        try:
            own_tier, term_tier = self._stored_tiers(entity_type, entity_fqn)
        except Exception as exc:
            logger.warning("Could not read the stored Tier of %s, skipping its LookML Tier: %s", entity_fqn, exc)
            return []
        # Only data models go through the bulk API, which honours overrideMetadata; a Metric's PUT merges.
        replaces_own_tier = self.source_config.overrideMetadata and entity_type is not Metric
        if term_tier not in (None, lookml_tier):
            logger.info(
                "Skipping LookML %s on %s: a glossary term on it carries %s", lookml_tier, entity_fqn, term_tier
            )
            return []
        if own_tier not in (None, lookml_tier) and not replaces_own_tier:
            logger.info(
                "Keeping Tier %s on %s instead of LookML's %s; remove it in OpenMetadata to apply LookML's",
                own_tier,
                entity_fqn,
                lookml_tier,
            )
            return []
        return tier

    def _stored_tiers(
        self, entity_type: type[DashboardDataModel] | type[Metric], entity_fqn: str
    ) -> tuple[str | None, str | None]:
        """The asset's own Tier and the Tier one of its glossary terms carries, as the server checks them:
        Derived labels (inherited from the service) are ignored, and term tags are read from the terms
        because the server derives them whatever glossary propagation is set to."""
        # include="all": restoring a soft-deleted asset merges its stored tags the same way.
        stored = self.metadata.get_by_name(entity=entity_type, fqn=entity_fqn, fields=["tags"], include="all")
        own_labels = [
            label for label in (stored.tags if stored else None) or [] if label.labelType != LabelType.Derived
        ]
        own_tier = _first_tier(own_labels)
        term_tier = None
        for label in own_labels:
            if term_tier is None and label.source == TagSource.Glossary:
                term = self.metadata.get_by_name(entity=GlossaryTerm, fqn=label.tagFQN.root, fields=["tags"])
                term_tier = _first_tier((term.tags if term else None) or [])
        return own_tier, term_tier

    def yield_bulk_datamodel(self, model: LookmlModelExplore) -> Iterable[Either[CreateDashboardDataModelRequest]]:
        """
        Get the Explore and View information and prepare the model creation request.

        This stage only *writes*: the created data models are still buffered in the sink,
        so nothing here may read them back. Resolution and lineage happen once the
        producer's sentinel arrives, in `_yield_bulk_datamodel_lineage`.
        """
        if model is DATAMODEL_LINEAGE_SENTINEL:
            yield from self._yield_bulk_datamodel_lineage()
            return

        try:
            datamodel_name = build_datamodel_name(model.model_name, model.name)
            if filter_by_datamodel(self.source_config.dataModelFilterPattern, datamodel_name):
                self.status.filter(datamodel_name, "Data model filtered out.")
            else:
                if model.tags and self.source_config.includeTags:
                    yield from self.yield_data_model_tags(model.tags or [])
                explore_datamodel = CreateDashboardDataModelRequest(
                    name=EntityName(datamodel_name),
                    displayName=model.name,
                    description=(Markdown(model.description) if model.description else None),
                    service=self.context.get().dashboard_service,
                    tags=self._looker_tag_labels(
                        entity_type=DashboardDataModel,
                        entity_fqn=fqn._build(vars(self.context.get())["dashboard_service"], "model", datamodel_name),
                        tags=model.tags or [],
                    ),
                    dataModelType=DataModelType.LookMlExplore.value,
                    serviceType=DashboardServiceType.Looker.value,
                    columns=get_columns_from_model(model),
                    sql=self._get_explore_sql(model),
                    # In Looker, you need to create Explores and Views within a Project
                    project=model.project_name,
                    sourceUrl=SourceUrl(f"{self._display_url}/explore/{model.model_name}/{model.name}"),
                )
                yield Either(right=explore_datamodel)
                self.progress_tracking.manual.track(DashboardDataModel.__name__)
                self.register_record_datamodel(datamodel_request=explore_datamodel)

                self._collect_explore_measures(model, datamodel_name)

                # Resolved after the Barrier flush; see `_resolve_pending_datamodels`.
                self._pending_explores.append(explore_datamodel.name.root)

                # We can get VIEWs from the JOINs to know the dependencies
                # We will only try and fetch if we have the credentials
                if self.repository_credentials:
                    logger.info(
                        f"Repository credentials are present, processing views of explore model {datamodel_name}"
                    )
                    if model.joins:
                        logger.info(f"Joins are present, processing views of explore model {datamodel_name}")
                    for view in model.joins:
                        if filter_by_datamodel(self.source_config.dataModelFilterPattern, view.name):
                            self.status.filter(view.name, "Data model (View) filtered out.")
                            continue
                        view_name = view.from_ if view.from_ else view.name
                        yield from self._process_view(view_name=ViewName(view_name), explore=model)
                    if model.view_name:
                        logger.info(
                            f"View name is present, processing view {model.view_name} of explore model {datamodel_name}"
                        )
                        yield from self._process_view(view_name=ViewName(model.view_name), explore=model)

        except ValidationError as err:
            yield Either(
                left=StackTraceError(
                    name=model.name,
                    error=f"Validation error yielding Data Model [{model.name}]: {err}",
                    stackTrace=traceback.format_exc(),
                )
            )
        except Exception as err:
            yield Either(
                left=StackTraceError(
                    name=model.name,
                    error=f"Wild error yielding Data Model [{model.name}]: {err}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def _yield_bulk_datamodel_lineage(self) -> Iterable[Either]:
        """Close the bulk data-model stage: write what is left, then draw lineage.

        Standalone views are yielded here too, so a single Barrier covers every data
        model of the stage. Resolving them all up front also means view-to-view
        `extends` lineage can find its parents in `_views_cache`.
        """
        yield from self.yield_standalone_datamodels()

        # The data models above are still in the sink's bulk buffer. Commit them before
        # anything looks them up by name, or every lookup below comes back empty.
        yield Either(right=Barrier(reason="looker_datamodel_lineage_flush"))  # pyright: ignore[reportCallIssue]

        resolved = self._resolve_pending_datamodels()

        for view, explore, datamodel_view_name in self._pending_view_lineage:
            self._view_data_model = resolved.get(datamodel_view_name)
            yield from self.add_view_lineage(view, explore)
        self._pending_view_lineage = []

        for view, project_name, model_name, datamodel_view_name, explore_name in self._pending_standalone_lineage:
            self._view_data_model = resolved.get(datamodel_view_name)
            yield from self._add_standalone_view_lineage(view, project_name, model_name, explore_name)
        self._pending_standalone_lineage = []

        # A view handler can return before its own retry, e.g. for a view that resolves
        # through a derived reference. Retry once more so no deferred view loses its lineage.
        if self._unparsed_views:
            yield from self.build_lineage_for_unparsed_views()

        # Last: metrics need the resolved data models, for `assets` and as their lineage source.
        yield from self._yield_datamodel_metrics()

    def _resolve_pending_datamodels(self) -> dict[str, DashboardDataModel | None]:
        """Fetch the data models written by this stage, keyed by their data model name.

        A view joined from several explores is yielded once per explore, so the same
        name is fetched only once and the caches keep the last-writer-wins semantics
        the interleaved implementation had.
        """
        resolved: dict[str, DashboardDataModel | None] = {}

        def resolve(data_model_name: str) -> DashboardDataModel | None:
            if data_model_name not in resolved:
                try:
                    resolved[data_model_name] = self._build_data_model(data_model_name)
                except Exception as err:
                    # One flaky lookup must not cost every other view its lineage; the
                    # None lands in the caches and the lineage builders skip that view.
                    logger.warning("Error fetching data model [%s]: %s", data_model_name, err)
                    logger.debug(traceback.format_exc())
                    resolved[data_model_name] = None
            return resolved[data_model_name]

        for datamodel_name in self._pending_explores:
            self._explores_cache[datamodel_name] = resolve(datamodel_name)
        self._pending_explores = []

        for project_name, view_name, datamodel_view_name in self._pending_views:
            data_model = resolve(datamodel_view_name)
            self._views_cache[datamodel_view_name] = data_model
            self._views_cache[view_name] = data_model
            self._project_views_cache[(project_name, view_name)] = data_model
        self._pending_views = []

        return resolved

    # ------------------------------------------------------------------
    # LookML measures -> Metric entities
    # ------------------------------------------------------------------

    def _collect_explore_measures(self, model: LookmlModelExplore, datamodel_name: str) -> None:
        """Collect the measures an explore exposes.

        This is the only measure source that needs no git credentials, so it is what makes
        metric ingestion work on every Looker deployment. Each candidate also remembers the
        explore, which becomes one of the metric's assets.
        """
        if not self.source_config.includeMetrics:
            return
        try:
            candidates = candidates_from_explore(model, model.project_name or "")
            merge_candidates(self._metric_candidates, candidates)
            for candidate in candidates:
                explores = self._metric_explores.setdefault(candidate.key, [])
                if datamodel_name not in explores:
                    explores.append(datamodel_name)
        except Exception as err:
            logger.debug(traceback.format_exc())
            logger.warning("Error collecting measures of explore [%s]: %s", model.name, err)

    def _collect_view_measures(self, view: LookMlView, project_name: str | None) -> None:
        """Collect the measures a LookML view declares.

        These replace whatever the API reported for the same measure: the LookML file is where
        the exact filter syntax and the raw `sql` survive.
        """
        if not self.source_config.includeMetrics:
            return
        try:
            merge_candidates(self._metric_candidates, candidates_from_view(view, project_name or ""))
        except Exception as err:
            logger.debug(traceback.format_exc())
            logger.warning("Error collecting measures of view [%s]: %s", view.name, err)

    def _metric_assets(self, candidate: MeasureCandidate) -> list[EntityReference]:
        """Data models the measure belongs to: the view that declares it, then the explores
        that expose it. The defining view comes first so it reads as the metric's home."""
        assets: list[EntityReference] = []
        seen: set[str] = set()
        data_models = [
            self._project_views_cache.get((candidate.project, candidate.view)),
            *(self._explores_cache.get(name) for name in self._metric_explores.get(candidate.key, [])),
        ]
        for data_model in data_models:
            if data_model is not None and str(data_model.id.root) not in seen:
                seen.add(str(data_model.id.root))
                # `name`/`fullyQualifiedName` are cosmetic -- the server repopulates the
                # reference from the id -- but they make the emitted request readable in logs.
                # Guarded because `model_str(None)` would write the string "None".
                assets.append(
                    EntityReference(
                        id=data_model.id,
                        type="dashboardDataModel",
                        name=model_str(data_model.name) if data_model.name else None,
                        fullyQualifiedName=(
                            model_str(data_model.fullyQualifiedName) if data_model.fullyQualifiedName else None
                        ),
                    )
                )
        return assets

    def _yield_datamodel_metrics(self) -> Iterable[Either]:
        """Emit one Metric per collected LookML measure, plus its lineage.

        Runs at the very end of the bulk data-model stage: `assets` needs the data models to
        have been written and read back, which only happened after the Barrier.
        """
        if not self.source_config.includeMetrics or not self._metric_candidates:
            return

        service = self.context.get().dashboard_service  # pyright: ignore[reportAttributeAccessIssue]
        logger.info("Emitting %d LookML measure(s) as Metric entities", len(self._metric_candidates))

        # The server resolves `relatedMetrics` when the metric is created, so a reference may
        # only name a metric already written. `order_parents_first` is what arranges that;
        # the membership test is the backstop for a reference cycle, which no ordering can
        # satisfy and which would otherwise fail the whole request.
        emitted: set[str] = set()

        for candidate in order_parents_first(self._metric_candidates):
            try:
                if candidate.tags and self.source_config.includeTags:
                    yield from self.yield_data_model_tags(candidate.tags)

                related = [
                    name
                    for name in related_metric_names(service, candidate, self._metric_candidates)
                    if name in emitted
                ]
                metric_request = build_metric_request(
                    service,
                    candidate,
                    assets=self._metric_assets(candidate),
                    related_metrics=related,
                    tag_labels=self._looker_tag_labels(
                        entity_type=Metric,
                        entity_fqn=fqn.quote_name(
                            looker_metric_name(service, candidate.project, candidate.view, candidate.name)
                        ),
                        tags=candidate.tags,
                    ),
                )
                yield Either(right=metric_request)  # pyright: ignore[reportCallIssue]

                metric_name = model_str(metric_request.name)
                emitted.add(metric_name)
                for edge in self._yield_metric_lineage(candidate, metric_name, related):
                    yield from self.yield_lineage_request(edge)
            except Exception as err:
                yield Either(  # pyright: ignore[reportCallIssue]
                    left=StackTraceError(
                        name=f"{candidate.view}.{candidate.name}",
                        error=f"Error yielding Metric for LookML measure [{candidate.view}.{candidate.name}]: {err}",
                        stackTrace=traceback.format_exc(),
                    )
                )

    def _yield_metric_lineage(
        self,
        candidate: MeasureCandidate,
        metric_name: str,
        related: list[str],
    ) -> Iterable[Either]:
        """Metric -> Metric and View -> Metric edges for one measure.

        A LookML measure is a field of the view that declares it: the view's data model is its
        source, and the view's own Table -> View lineage carries the path on to the physical
        columns -- including through a derived table, whose `${TABLE}` is the derived SQL rather
        than any warehouse table. Explores only expose the measure, so they stay `assets`.

        Both ends are addressed by FQN: a Metric's FQN is its name, so the server can resolve either
        end without us reading the entity back for its id.
        """
        for parent_name in related:
            yield Either(  # pyright: ignore[reportCallIssue]
                right=OMetaFQNLineageRequest(
                    from_entity_fqn=parent_name,
                    from_entity_type="metric",
                    to_entity_fqn=metric_name,
                    to_entity_type="metric",
                    lineage_details=LineageDetails(source=LineageSource.DashboardLineage),
                )
            )

        view_data_model = self._project_views_cache.get((candidate.project, candidate.view))
        if view_data_model is None:
            return

        # The measure is itself a column of the view (`get_columns_from_model`). A Metric has
        # `measures`, not columns, so the server accepts exactly one column endpoint on it: the
        # metric's own FQN (`LineageRepository.getChildrenNames`, case METRIC). Addressing the
        # measure as `<metric>.measure.<name>` gets every entry dropped by
        # `validateLineageDetails`, which answers 200 and stores nothing.
        column_name = truncate_column_name(candidate.name)
        from_columns = [
            FullyQualifiedEntityName(model_str(column.fullyQualifiedName))
            for column in view_data_model.columns or []
            if model_str(column.name) == column_name and column.fullyQualifiedName
        ]
        yield Either(  # pyright: ignore[reportCallIssue]
            right=OMetaFQNLineageRequest(
                from_entity_fqn=model_str(view_data_model.fullyQualifiedName),
                from_entity_type="dashboardDataModel",
                to_entity_fqn=metric_name,
                to_entity_type="metric",
                lineage_details=LineageDetails(
                    source=LineageSource.DashboardLineage,
                    columnsLineage=[
                        ColumnLineage(fromColumns=from_columns, toColumn=FullyQualifiedEntityName(metric_name))
                    ]
                    if from_columns
                    else None,
                ),
            )
        )

    def _get_explore_sql(self, explore: LookmlModelExplore) -> str | None:
        """
        If github creds are sent, we can pick the explore
        file definition and add it here
        """
        # Only look to parse if creds are in
        if self.repository_credentials:
            try:
                project_parser = self.parser.get(explore.project_name)
                if project_parser:
                    explore_sql = project_parser.parsed_files.get(Includes(get_path_from_link(explore.lookml_link)))
                    logger.debug(f"Explore SQL for project {explore.project_name}: \n{explore_sql}")
                    return explore_sql
            except Exception as err:
                logger.warning(f"Exception getting the model sql: {err}")

        return None

    @staticmethod
    def _find_project_view(
        project_parser: BulkLkmlParser,
        view_name: ViewName,
        model_name: str | None = None,
    ) -> LookMlView | None:
        if model_name:
            return project_parser.find_view(view_name=view_name, model_name=model_name)
        return project_parser.find_view(view_name=view_name)

    def _resolve_extended_view_model(
        self,
        extended_view_name: str,
        model_name: str | None,
    ) -> DashboardDataModel | None:
        extended_datamodel_name = f"{build_datamodel_name(model_name, extended_view_name)}_view" if model_name else None
        if (
            extended_datamodel_name
            and (same_model := self._views_cache.get(extended_datamodel_name))
            # `_views_cache` is also keyed by bare view name, so a view of another model whose
            # name happens to collide with this data model name can sit under this key.
            and model_str(same_model.name) == extended_datamodel_name
        ):
            return same_model

        cached = self._views_cache.get(extended_view_name)
        # With a model, only its own data model is acceptable under the bare view name: a view of
        # another model may be named like this data model, or be resolved last.
        if cached is not None and (not extended_datamodel_name or model_str(cached.name) == extended_datamodel_name):
            return cached

        if extended_datamodel_name:
            try:
                resolved = self._build_data_model(extended_datamodel_name)
                if resolved:
                    self._views_cache[extended_datamodel_name] = resolved
                    return resolved
            except Exception:
                logger.debug(
                    "Extended view [%s] not found in cache or OpenMetadata",
                    extended_view_name,
                )

        return None

    def _build_view_datamodel_request(
        self,
        view: LookMlView,
        project_parser: BulkLkmlParser,
        project_name: str | None,
        model_name: str,
    ) -> CreateDashboardDataModelRequest:
        datamodel_view_name = build_datamodel_name(model_name, view.name) + "_view"
        return CreateDashboardDataModelRequest(
            name=EntityName(datamodel_view_name),
            displayName=view.name,
            description=(Markdown(view.description) if view.description else None),
            service=self.context.get().dashboard_service,
            tags=self._looker_tag_labels(
                entity_type=DashboardDataModel,
                entity_fqn=fqn._build(vars(self.context.get())["dashboard_service"], "model", datamodel_view_name),
                tags=view.tags or [],
            ),
            dataModelType=DataModelType.LookMlView.value,
            serviceType=DashboardServiceType.Looker.value,
            columns=get_columns_from_model(view),
            sql=project_parser.parsed_files.get(Includes(view.source_file)),
            # In Looker, you need to create Explores and Views within a Project
            project=project_name,
            sourceUrl=SourceUrl(f"{self._display_url}/projects/{project_name}/files/{view.source_file}")
            if view.source_file and project_name
            else None,
        )

    def _yield_extends_parent_datamodels(
        self,
        view: LookMlView,
        project_parser: BulkLkmlParser,
        project_name: str | None,
        model_name: str | None,
        explore_name: str | None = None,
    ) -> Iterable[Either[CreateDashboardDataModelRequest]]:
        """Emit the `extends` parents of `view` as model-scoped view data models.

        A parent reachable only through `extends` is never joined by an explore, so the explore
        pass never emits it and the extends lineage has no parent data model to point at. The
        request is yielded inside the bulk-write stage, so the Barrier commits it with the
        child and `_resolve_pending_datamodels` fills `_views_cache` before lineage runs.
        The parents of a parent are emitted the same way, so a chain is created in full.

        The parent's own table and `extends` lineage is queued for `explore_name`, the explore reaching it
        through the child, since its `sql_table_name` may branch on `_explore._name`. A parent an explore
        emitted already is queued as well, without being emitted again: a view's data model reads the
        tables of every explore using it, whichever of them is processed first.
        """
        if not model_name:
            return
        for extends_list in view.extends__all or []:
            for extended_view_name in extends_list:
                parent = self._find_project_view(project_parser, ViewName(extended_view_name), model_name)
                if parent is None:
                    continue
                if filter_by_datamodel(self.source_config.dataModelFilterPattern, parent.name):
                    self.status.filter(parent.name, "Data model (View) filtered out.")
                    continue
                datamodel_view_name = build_datamodel_name(model_name, parent.name) + "_view"
                if datamodel_view_name not in self._yielded_view_datamodels:
                    data_model_request = self._build_view_datamodel_request(
                        parent, project_parser, project_name, model_name
                    )
                    yield Either(right=data_model_request)
                    self.register_record_datamodel(datamodel_request=data_model_request)
                    self._yielded_view_datamodels.add(datamodel_view_name)
                    self._collect_view_measures(parent, project_name)
                    self._pending_views.append((project_name or "", parent.name, datamodel_view_name))
                    # `_processed_view_names` is only read by `yield_standalone_datamodels` (a single
                    # first-model pass keyed on bare view names), never by `_process_view`: recording
                    # the parent here stops that pass from emitting a second, first-model-scoped copy
                    # of a view this model already emitted, while other models' explore passes still
                    # build their own `<model>_<parent>_view` data models.
                    self._processed_view_names.add(parent.name)
                if (datamodel_view_name, explore_name) in self._extends_lineage_queued:
                    continue
                self._extends_lineage_queued.add((datamodel_view_name, explore_name))
                # The parent's own table and `extends` lineage belongs to this data model; the
                # standalone pass would have emitted it, but the mark above stops that pass from
                # creating the model again, so queue the lineage here.
                self._pending_standalone_lineage.append(
                    (parent, project_name or "", model_name, datamodel_view_name, explore_name)
                )
                # The parent may extend further (`child -> middle -> orders`), and nothing else
                # emits those ancestors for this model when another model explores them.
                yield from self._yield_extends_parent_datamodels(
                    parent, project_parser, project_name, model_name, explore_name
                )

    def _process_view(
        self, view_name: ViewName, explore: LookmlModelExplore
    ) -> Iterable[Either[CreateDashboardDataModelRequest]]:
        """
        For each view referenced in the JOIN of the explore,
        We first load the explore file from GitHub, then:
        1. Fetch the view from the GitHub files (search in includes)
        2. Yield the view as a dashboard Model
        3. Yield the lineage between the View -> Explore and Source -> View
        Every visited view, will be cached so that we don't need to process
        everything again.
        """

        project_parser = self.parser.get(explore.project_name)
        if project_parser:
            view: LookMlView | None = self._find_project_view(
                project_parser, view_name=view_name, model_name=explore.model_name
            )

            if view:
                if view.tags and self.source_config.includeTags:
                    yield from self.yield_data_model_tags(view.tags or [])
                datamodel_view_name = build_datamodel_name(explore.model_name, view.name) + "_view"
                data_model_request = self._build_view_datamodel_request(
                    view, project_parser, explore.project_name, explore.model_name
                )
                yield Either(right=data_model_request)
                self.register_record_datamodel(datamodel_request=data_model_request)
                self._yielded_view_datamodels.add(datamodel_view_name)

                self._collect_view_measures(view, explore.project_name)

                # Resolution and lineage are deferred to `_yield_bulk_datamodel_lineage`,
                # once the Barrier has committed this request.
                self._pending_views.append((explore.project_name or "", view.name, datamodel_view_name))
                self._processed_view_names.add(view.name)
                self._pending_view_lineage.append(
                    (view, ExploreRef(explore.model_name, explore.name, explore.project_name), datamodel_view_name)
                )

                yield from self._yield_extends_parent_datamodels(
                    view, project_parser, explore.project_name, explore.model_name, explore.name
                )
            else:
                logger.warning(
                    f"Cannot find the view [{view_name}] in the configured repositories. "
                    "It may be defined in an imported project not listed in 'additionalRepositories'."
                )

    def _resolve_scoped_reference(
        self,
        view_name: str,
        referenced_name: str,
        project_name: str | None,
        model_name: str | None,
        explore_name: str | None,
        visited: frozenset[str] = frozenset(),
    ) -> str | ScopedReference | None:
        """
        What `${referenced_name.SQL_TABLE_NAME}` reads for `view_name` in `model_name`: its table
        name, or its derived SQL.

        None when the LookML project can't tell, because it doesn't define the view at all, e.g. a
        view of an imported project that isn't configured.
        `ScopedReference.UNREADABLE` when it defines the view but there is nothing to read: the view
        is the one being read or is being expanded already, or its own references can't be resolved.
        What the views parsed so far hold for it is no answer then, as it is whichever model's came last.

        `_parsed_views` is keyed by bare view name and holds whichever model's view was processed
        last, so it can't tell two models' refinements of the same view apart.
        """
        project_parser = (self.parser or {}).get(project_name) if project_name and model_name else None
        if (
            project_parser is None
            or self._find_project_view(project_parser, ViewName(referenced_name), model_name) is None
        ):
            return None
        if referenced_name == view_name or referenced_name in visited:
            return ScopedReference.UNREADABLE
        table_name, derived_sql = self._resolve_view_reference(
            view_name, f"${{{referenced_name}.SQL_TABLE_NAME}}", project_name, model_name, explore_name, visited
        )
        if derived_sql is not None:
            return derived_sql
        return self._clean_table_name(table_name) if table_name else ScopedReference.UNREADABLE

    def replace_derived_references(
        self,
        sql_query,
        view_name: str | None = None,
        project_name: str | None = None,
        model_name: str | None = None,
        explore_name: str | None = None,
        visited: frozenset[str] = frozenset(),
    ):
        """
        Replace all derived references with the parsed views sql query
        will replace the derived references in the SQL query using regex
        for e.g. It will replace ${view_name.SQL_TABLE_NAME} with the parsed view query for view_name
        https://cloud.google.com/looker/docs/derived-tables#referencing_derived_tables_in_other_derived_tables

        When the view being processed and its model are given, a reference is read from that model's
        view definitions, so it doesn't depend on which model's view was parsed last. A view the
        project defines but that can't be read, e.g. one whose own references can't be resolved or that
        loops back to a view being expanded, is left as it is: the views parsed so far would give
        another model's version of it. Only a view the project doesn't define, or no model at all,
        reads the views parsed so far. `visited` holds the views being expanded.
        """

        def replacement(match: re.Match[str]) -> str:
            # from `${view_name.SQL_TABLE_NAME}` we want the `view_name`.
            # match.group(1) will give us the `view_name`
            referenced_name = match.group(1)
            scoped = (
                self._resolve_scoped_reference(
                    view_name or "", referenced_name, project_name, model_name, explore_name, visited
                )
                if model_name
                else None
            )
            if scoped is None:
                scoped = self._parsed_views.get(referenced_name)
            return match.group(0) if scoped is None or scoped is ScopedReference.UNREADABLE else f"({scoped})"

        try:
            sql_query = re.sub(DERIVED_REFERENCES, replacement, sql_query)
        except Exception as e:
            logger.warning(f"Something went wrong while replacing derived view references: {e}")
        return sql_query

    def _resolve_view_reference(
        self,
        view_name: str,
        sql_table_name: str,
        project_name: str | None,
        model_name: str | None,
        explore_name: str | None = None,
        visited: frozenset[str] = frozenset(),
    ) -> tuple[str | None, str | None]:
        """
        Follow `sql_table_name: ${other_view.SQL_TABLE_NAME} ;;` to what the other view reads.

        The referenced view is read from the LookML project rather than from what this run has
        already processed, so the result doesn't depend on view order, and its `sql_table_name`
        is rendered in this view's model and explore, since its Liquid may branch on them.
        The same goes for the references inside the SQL it reads. `visited` holds the views
        already being expanded by the caller.
        Returns `(table_name, derived_sql)`; both are None when the reference can't be resolved.
        """
        seen = {view_name, *visited}
        while match := re.fullmatch(rf"\s*{DERIVED_REFERENCES}\s*", sql_table_name):
            referenced_name = match.group(1)
            project_parser = (self.parser or {}).get(project_name) if project_name else None
            referenced = (
                self._find_project_view(project_parser, ViewName(referenced_name), model_name)
                if project_parser
                else None
            )
            if referenced is None or referenced_name in seen:
                logger.warning(
                    "View [%s] reads the table of view [%s], which can't be resolved. Skipping its lineage.",
                    view_name,
                    referenced_name,
                )
                return None, None
            seen.add(referenced_name)
            if referenced.sql_table_name:
                sql_table_name = self._resolve_sql_table_name(
                    referenced.sql_table_name,
                    model_name,
                    explore_name=explore_name,
                    view_name=referenced_name,
                )
                continue
            derived_sql = referenced.derived_table.sql if referenced.derived_table else None
            if not derived_sql:
                logger.warning("View [%s] has neither sql_table_name nor derived SQL.", referenced_name)
                return None, None
            derived_sql = self.replace_derived_references(
                self._resolve_lookml_constants(derived_sql, strip_unresolved=False),
                referenced_name,
                project_name,
                model_name,
                explore_name,
                frozenset(seen),
            )
            if find_derived_references(derived_sql):
                logger.warning(
                    "Not all references are replaced for view [%s] read by view [%s]. Skipping its lineage.",
                    referenced_name,
                    view_name,
                )
                return None, None
            return None, derived_sql
        # Looker accepts a parenthesised subquery as `sql_table_name`; it is SQL, not a table name
        if (stripped := sql_table_name.strip()).startswith("(") and stripped.endswith(")"):
            return None, self.replace_derived_references(
                stripped, view_name, project_name, model_name, explore_name, frozenset(seen)
            )
        return sql_table_name, None

    def build_lineage_for_unparsed_views(self) -> Iterable[Either[AddLineageRequest]]:
        """
        build lineage by parsing the unparsed views containing derived references

        Each use of a view is retried with the SQL and the project, model and explore it was read
        in, so a reference is read the way it was the first time, and a view used in several models
        isn't built from another model's SQL. The views are ordered by `(model, view)`, so the views
        of one model never wait on another model's views of the same name: two models whose `a` and `b`
        read each other the other way round are two chains, not a loop.
        """
        try:
            # Doing a reversed topological sort to process the views in the right order. Views reading each
            # other in a loop have no order among themselves and are never built, so each loop is one step,
            # and doesn't stop the views waiting on nothing of it, in any model.
            condensed = nx.condensation(self._derived_dependencies)
            order = [key for step in nx.topological_sort(condensed) for key in condensed.nodes[step]["members"]]
            for key in reversed(order):
                if key not in self._unparsed_views:
                    # Skip if nothing waits on it, e.g. it is a referenced view not seen yet
                    continue
                view_name = key[1] if isinstance(key, tuple) else key
                waiting = self._unparsed_view_targets.get(key) or [
                    DeferredView(None, self._view_data_model, self._unparsed_views[key])
                ]
                ready: list[tuple[DeferredView, str]] = []
                still_waiting: list[DeferredView] = []
                for deferred in waiting:
                    explore = deferred.explore or ExploreRef(None, None)
                    sql_query = self.replace_derived_references(
                        deferred.sql_query, view_name, explore.project_name, explore.model_name, explore.name
                    )
                    if view_references := find_derived_references(sql_query):
                        # There are still derived references in the view query
                        logger.debug(f"Views {view_references} not found for {view_name}. Skipping.")
                        still_waiting.append(deferred)
                    else:
                        ready.append((deferred, sql_query))
                if not ready:
                    continue
                self._parsed_views[view_name] = ready[-1][1]
                if still_waiting:
                    self._unparsed_view_targets[key] = still_waiting
                else:
                    del self._unparsed_views[key]
                    self._unparsed_view_targets.pop(key, None)
                # The lineage goes to each waiting view's data model, not to the one being processed now
                current_data_model = self._view_data_model
                try:
                    for deferred, sql_query in ready:
                        self._view_data_model = deferred.data_model
                        yield from self._build_lineage_for_view(view_name, sql_query, deferred.view)
                finally:
                    self._view_data_model = current_data_model

        except Exception as err:
            yield Either(
                left=StackTraceError(
                    name="parse_unparsed_views",
                    error=f"Error parsing unparsed views: {err}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def _lineage_for_view_sql(
        self, view: LookMlView, sql_query: str, explore: ExploreRef
    ) -> Iterable[Either[AddLineageRequest]]:
        """Build lineage from the SQL a view reads, or defer the view until the views it references are parsed"""
        if view_references := find_derived_references(sql_query):
            self._defer_view(view, sql_query, view_references, explore)
            logger.warning("Not all references are replaced for view [%s]. Parsing it later.", view.name)
        else:
            yield from self._build_lineage_for_view(view.name, sql_query, view)

    def _defer_view(
        self, view: LookMlView, sql_query: str, view_references: list[str], explore: ExploreRef | None = None
    ) -> None:
        """
        Keep a view whose SQL reads views not parsed yet, to build its lineage once they are.
        `explore` is where its SQL was read, which is where the retry reads it again.
        """
        self._add_dependency_edge(view.name, view_references, explore)
        key = deferred_key(view.name, explore)
        self._unparsed_views[key] = sql_query
        self._unparsed_view_targets.setdefault(key, []).append(
            DeferredView(view, self._view_data_model, sql_query, explore)
        )

    def _add_dependency_edge(self, view_name: str, view_references: list[str], explore: ExploreRef | None = None):
        """
        Add a dependency edge between the view and the derived reference, both in the model of `explore`
        """
        for dependent_view_name in view_references:
            self._derived_dependencies.add_edge(
                deferred_key(view_name, explore), deferred_key(dependent_view_name, explore)
            )

    def _extract_column_lineage(self, view: LookMlView) -> list[tuple[str, str]]:
        """
        Extract column level lineage from a LookML view.
        Returns a list of tuples containing (source_column, target_column)
        """
        logger.debug(f"Extracting column lineage for view: {view.name}")
        column_lineage = []
        try:
            # Build a map: field_name → sql block
            field_sql_map = {}
            for field_type in ["dimensions", "measures", "dimension_groups"]:
                for field in getattr(view, field_type, []):
                    if hasattr(field, "sql") and field.sql is not None:
                        field_sql_map[field.name] = field.sql

            # Regex to extract ${TABLE}.col and ${field}. The identifier may be delimited,
            # and the delimiter is dialect specific: Snowflake uses ", Databricks/BigQuery `,
            # and MSSQL []. Delimited names keep their original case and may contain spaces.
            table_col_pattern = re.compile(
                r'\$\{TABLE\}\.(?:"([^"]+)"|`([^`]+)`|\[([^\]]+)\]|([a-zA-Z_][a-zA-Z0-9_]*))'
            )
            dimension_ref_pattern = re.compile(r"\$\{(?!TABLE\})([a-zA-Z_][a-zA-Z0-9_]*)\}")

            # Recursive resolver
            def resolve(field_name, visited=None):
                if visited is None:
                    visited = set()
                if field_name in visited:
                    return set()
                visited.add(field_name)

                sql = field_sql_map.get(field_name, "")
                source_cols = {
                    next(group for group in match.groups() if group) for match in table_col_pattern.finditer(sql)
                }
                dimension_refs = dimension_ref_pattern.findall(sql)

                for ref in dimension_refs:
                    source_cols.update(resolve(ref, visited))

                return source_cols

            # Build lineage for each field
            for field_name, sql in field_sql_map.items():
                try:
                    if not sql:  # Skip if sql is None or empty
                        continue
                    source_cols = resolve(field_name)
                    for source_col in source_cols:
                        column_lineage.append((source_col, field_name))  # noqa: PERF401
                except Exception as err:
                    logger.warning(f"Error processing field {field_name}: {err}")
                    logger.debug(traceback.format_exc())
                    continue

            return column_lineage  # noqa: TRY300
        except Exception as e:
            logger.warning(f"Error extracting column lineage: {e}")
            logger.debug(traceback.format_exc())
            return []

    def _get_explore_column_lineage(self, explore_model: LookmlModelExplore) -> list[ColumnLineage] | None:
        """
        Build the lineage between the view and the explore
        """
        processed_column_lineage = []
        for field in explore_model.columns or []:
            try:
                # Look for fields with format view_name.col
                field_name = field.name.root
                if "." not in field_name:
                    logger.debug(f"Field [{field_name}] does not have a view name. Skipping.")
                    continue

                view_name, col_name = field_name.split(".")
                if view_name != self._view_data_model.displayName:
                    logger.debug(
                        f"View name [{view_name}] do not match the view name"
                        f"[{self._view_data_model.displayName}] Skipping."
                    )
                    continue

                # Add lineage from view column to explore column
                view_col = None
                for col in self._view_data_model.columns:
                    if (col.displayName and col.displayName.lower() == col_name.lower()) or (
                        col.name.root.lower() == col_name.lower()
                    ):
                        view_col = col
                        break
                from_column = view_col.fullyQualifiedName.root if view_col else None
                to_column = self._get_data_model_column_fqn(
                    data_model_entity=explore_model, column=str(field.name.root)
                )

                if from_column and to_column:
                    processed_column_lineage.append(ColumnLineage(fromColumns=[from_column], toColumn=to_column))
            except Exception as err:
                logger.warning(
                    "Error processing column lineage for explore_model"
                    f"[{explore_model.name}] field [{field.name}]: {err}"
                )
                logger.debug(traceback.format_exc())
                continue
        return processed_column_lineage

    def _add_standalone_view_lineage(  # noqa: C901
        self, view: LookMlView, project_name: str, model_name: str, explore_name: str | None = None
    ) -> Iterable[Either[AddLineageRequest]]:
        """
        Add lineage for standalone views that are not associated with explores.
        This handles view-to-table lineage and view-to-view lineage via extends.
        `explore_name` is the explore a view reached only through `extends` is read in, if any.
        """
        try:
            # `_yield_bulk_datamodel_lineage` resolves and sets `_view_data_model` after
            # the Barrier flush; a miss means the data model never made it to the server.
            if not self._view_data_model:
                logger.warning(
                    "Skipping lineage for standalone view [%s]: its data model [%s_%s_view] "
                    "was not found in OpenMetadata.",
                    view.name,
                    model_name,
                    view.name,
                )
                return

            # Handle view-to-view lineage via extends
            if view.extends__all:
                for extended_views_list in view.extends__all:
                    for extended_view_name in extended_views_list:
                        extended_datamodel_name = f"{model_name}_{extended_view_name}_view"
                        extended_view_model = self._resolve_extended_view_model(
                            extended_view_name=extended_view_name,
                            model_name=model_name,
                        )

                        # If not in cache, try to fetch from OpenMetadata
                        if not extended_view_model:
                            try:
                                extended_view_model = self._build_data_model(extended_datamodel_name)
                                if extended_view_model:
                                    logger.debug(
                                        f"Extended view [{extended_view_name}] found in OpenMetadata for standalone view [{view.name}]"
                                    )
                            except Exception:
                                logger.debug(
                                    f"Extended view [{extended_view_name}] not found in cache or OpenMetadata for standalone view [{view.name}]"
                                )

                        if extended_view_model:
                            logger.debug(
                                f"Building lineage from extended view {extended_view_name} to standalone view {self._view_data_model.name}"
                            )
                            yield self._get_add_lineage_request(
                                from_entity=extended_view_model,
                                to_entity=self._view_data_model,
                                column_lineage=[],
                            )

            db_service_prefixes = self.get_db_service_prefixes()

            if view.sql_table_name:
                sql_table_name = self._resolve_sql_table_name(
                    view.sql_table_name, model_name, explore_name=explore_name, view_name=view.name
                )
                sql_table_name, derived_sql = self._resolve_view_reference(
                    view.name, sql_table_name, project_name, model_name, explore_name
                )
                if derived_sql is not None:
                    yield from self._lineage_for_view_sql(
                        view, derived_sql, ExploreRef(model_name, explore_name, project_name)
                    )
                if sql_table_name is None:
                    return

                # Column lineage only depends on the view definition, so resolve it once
                column_lineage = self._extract_column_lineage(view)

                for db_service_prefix in db_service_prefixes or []:
                    db_service_name, *_ = self.parse_db_service_prefix(db_service_prefix)
                    dialect = self._get_db_dialect(db_service_name)
                    source_table_name = self._clean_table_name(sql_table_name, dialect)
                    self._parsed_views[view.name] = source_table_name

                    yield from self.build_lineage_requests(
                        source=source_table_name,
                        db_service_prefix=db_service_prefix,
                        to_entity=self._view_data_model,
                        column_lineage=column_lineage,
                    )

            elif view.derived_table:
                sql_query = view.derived_table.sql
                if not sql_query:
                    return
                sql_query = self._resolve_lookml_constants(sql_query, strip_unresolved=False)
                if find_derived_references(sql_query):
                    sql_query = self.replace_derived_references(
                        sql_query, view.name, project_name, model_name, explore_name
                    )
                    if view_references := find_derived_references(sql_query):
                        self._defer_view(
                            view, sql_query, view_references, ExploreRef(model_name, explore_name, project_name)
                        )
                        logger.warning(
                            f"Not all references are replaced for standalone view [{view.name}]. Parsing it later."
                        )
                        return
                logger.debug(f"Processing standalone view [{view.name}] with SQL: \n[{sql_query}]")
                yield from self._build_lineage_for_view(view.name, sql_query, view)

            if self._unparsed_views:
                yield from self.build_lineage_for_unparsed_views()

        except Exception as err:
            yield Either(
                left=StackTraceError(
                    name=view.name,
                    error=f"Error yielding lineage for standalone view [{view.name}]: {type(err).__name__}: {err}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def add_view_lineage(  # noqa: C901
        self,
        view: LookMlView,
        explore: LookmlModelExplore | ExploreRef,
    ) -> Iterable[Either[AddLineageRequest]]:
        """
        Add the lineage source -> view -> explore
        """
        try:
            # `_yield_bulk_datamodel_lineage` resolves and sets `_view_data_model` after
            # the Barrier flush; a miss means the data model never made it to the server.
            if not self._view_data_model:
                logger.warning(
                    "Skipping lineage for view [%s] of explore [%s]: its data model was not found in OpenMetadata.",
                    view.name,
                    explore.name,
                )
                return

            # This is the name we store in the cache
            explore_name = build_datamodel_name(explore.model_name, explore.name)
            explore_model = self._explores_cache.get(explore_name)

            # TODO: column-level lineage parsing the explore columns with the format `view_name.col`
            # Now the context has the newly created view
            if explore_model:
                logger.debug(
                    f"Building lineage request for view {self._view_data_model.name} to explore {explore_model.name}"
                )
                column_lineage = self._get_explore_column_lineage(explore_model)
                yield self._get_add_lineage_request(
                    from_entity=self._view_data_model,
                    to_entity=explore_model,
                    column_lineage=column_lineage,
                )

            else:
                logger.info(
                    f"Could not find model for explore [{explore.model_name}: {explore.name}] in the cache"
                    " while processing view lineage."
                )

            # Handle view-to-view lineage via extends
            if view.extends__all:
                for extended_views_list in view.extends__all:
                    for extended_view_name in extended_views_list:
                        extended_datamodel_name = f"{explore.model_name}_{extended_view_name}_view"
                        extended_view_model = self._resolve_extended_view_model(
                            extended_view_name=extended_view_name,
                            model_name=explore.model_name,
                        )

                        # If not in cache, try to fetch from OpenMetadata
                        if not extended_view_model:
                            try:
                                extended_view_model = self._build_data_model(extended_datamodel_name)
                                if extended_view_model:
                                    logger.debug(
                                        f"Extended view [{extended_view_name}] found in OpenMetadata for view [{view.name}]"
                                    )
                            except Exception:
                                logger.debug(
                                    f"Extended view [{extended_view_name}] not found in cache or OpenMetadata for view [{view.name}]"
                                )

                        if extended_view_model:
                            logger.debug(
                                f"Building lineage from extended view {extended_view_name} to view {self._view_data_model.name}"
                            )
                            yield self._get_add_lineage_request(
                                from_entity=extended_view_model,
                                to_entity=self._view_data_model,
                                column_lineage=[],
                            )

            db_service_prefixes = self.get_db_service_prefixes()

            if view.sql_table_name:
                sql_table_name = self._resolve_sql_table_name(
                    view.sql_table_name,
                    explore.model_name,
                    explore_name=explore.name,
                    view_name=view.name,
                )
                sql_table_name, derived_sql = self._resolve_view_reference(
                    view.name,
                    sql_table_name,
                    explore.project_name,
                    explore.model_name,
                    explore.name,
                )
                if derived_sql is not None:
                    yield from self._lineage_for_view_sql(
                        view, derived_sql, ExploreRef(explore.model_name, explore.name, explore.project_name)
                    )
                if sql_table_name is None:
                    return

                # Column lineage only depends on the view definition, so resolve it once
                column_lineage = self._extract_column_lineage(view)

                for db_service_prefix in db_service_prefixes or []:
                    db_service_name, *_ = self.parse_db_service_prefix(db_service_prefix)
                    dialect = self._get_db_dialect(db_service_name)
                    source_table_name = self._clean_table_name(sql_table_name, dialect)
                    self._parsed_views[view.name] = source_table_name

                    # View to the source is only there if we are informing the dbServiceNames
                    yield from self.build_lineage_requests(
                        source=source_table_name,
                        db_service_prefix=db_service_prefix,
                        to_entity=self._view_data_model,
                        column_lineage=column_lineage,
                    )

            elif view.derived_table:
                sql_query = view.derived_table.sql
                if not sql_query:
                    return
                sql_query = self._resolve_lookml_constants(sql_query, strip_unresolved=False)
                if find_derived_references(sql_query):
                    sql_query = self.replace_derived_references(
                        sql_query, view.name, explore.project_name, explore.model_name, explore.name
                    )
                    # If we still have derived references, we cannot process the view
                    if view_references := find_derived_references(sql_query):
                        self._defer_view(
                            view,
                            sql_query,
                            view_references,
                            ExploreRef(explore.model_name, explore.name, explore.project_name),
                        )
                        logger.warning(f"Not all references are replaced for view [{view.name}]. Parsing it later.")
                        return
                logger.debug(f"Processing view [{view.name}] with SQL: \n[{sql_query}]")
                yield from self._build_lineage_for_view(view.name, sql_query, view)

            if self._unparsed_views:
                yield from self.build_lineage_for_unparsed_views()

        except Exception as err:
            yield Either(
                left=StackTraceError(
                    name=view.name,
                    error=f"Error to yield lineage details for view [{view.name}]: {type(err).__name__}: {err}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def _fields_by_table_column(self, view: LookMlView) -> dict[str, set[str]]:
        """Map each column of the view's table, lower-cased, to the LookML fields reading it.

        The data model's columns are the view's fields, so a table column reaches the data model
        only through the fields reading it. A field whose SQL names no column keeps the match on
        its own name: Looker reads a field without `sql` as `${TABLE}.<field>`.
        ADR:2026-11-27-looker-view-column-lineage-reaches-the-fields-reading-each-column"""
        column_lineage = self._extract_column_lineage(view)
        mapped_fields = {field_name for _, field_name in column_lineage}
        fields_by_column: dict[str, set[str]] = {}
        for table_column, field_name in column_lineage:
            fields_by_column.setdefault(table_column.lower(), set()).add(field_name)
        for field in (*view.dimensions, *view.dimension_groups, *view.measures):
            if field.name not in mapped_fields:
                fields_by_column.setdefault(field.name.lower(), set()).add(field.name)
        return fields_by_column

    def _build_lineage_for_view(
        self, view_name: str, sql_query: str, view: LookMlView | None = None
    ) -> Iterable[Either[AddLineageRequest]]:
        """
        Parse the SQL query and build lineage for the view.

        The SQL names the columns it outputs, but the data model is named after the LookML fields
        of `view`, so each output column is carried to the fields reading it.
        """
        # The field mapping only depends on the view definition, so resolve it once
        fields_by_column = self._fields_by_table_column(view) if view is not None else None
        for db_service_prefix in self.get_db_service_prefixes() or []:
            db_service_name, *_ = self.parse_db_service_prefix(db_service_prefix)
            lineage_parser = LineageParser(
                f"create view {view_name} as {sql_query}",
                self._get_db_dialect(db_service_name),
                timeout_seconds=30,
                parser_type=self.get_query_parser_type(),
            )
            if lineage_parser.source_tables:
                self._parsed_views[view_name] = sql_query
                for from_table_name in lineage_parser.source_tables:
                    # Process column level lineage
                    column_lineage = []
                    for column_tuple in lineage_parser.column_lineage or []:
                        if (
                            column_tuple
                            and hasattr(column_tuple[0], "parent")
                            and column_tuple[0].parent == from_table_name
                        ):
                            column_lineage.append(  # noqa: PERF401
                                (
                                    (
                                        column_tuple[0].raw_name
                                        if hasattr(column_tuple[0], "raw_name")
                                        else column_tuple[0]
                                    ),
                                    (
                                        column_tuple[-1].raw_name
                                        if hasattr(column_tuple[-1], "raw_name")
                                        else column_tuple[-1]
                                    ),
                                )
                            )
                    if fields_by_column is not None:
                        column_lineage = compose_with_view_fields(column_lineage, fields_by_column)
                    yield from self.build_lineage_requests(
                        source=str(from_table_name),
                        db_service_prefix=db_service_prefix,
                        to_entity=self._view_data_model,
                        column_lineage=column_lineage if column_lineage else None,
                    )

    def _get_db_dialect(self, db_service_name) -> Dialect:
        db_service = self.metadata.get_by_name(DatabaseService, db_service_name)
        return ConnectionTypeDialectMapper.dialect_of(db_service.connection.config.type.value)

    def get_dashboards_list(self) -> list[DashboardBase]:
        """
        Get List of all dashboards
        """
        if not self.source_config.includeOwners:
            logger.debug("Skipping owner information as includeOwners is False")
        try:
            dashboards = list(self.client.all_dashboards(fields=",".join(LIST_DASHBOARD_FIELDS)))
            kept = [
                dashboard
                for dashboard in dashboards
                if not filter_by_dashboard(
                    self.source_config.dashboardFilterPattern,
                    self.get_dashboard_name(dashboard),
                )
            ]
            manual = self.progress_tracking.manual
            if filter_pattern_enabled(self.source_config.projectFilterPattern):
                # projectFilterPattern is applied downstream in the base
                # get_dashboard (needs per-dashboard project detail), so the
                # kept count over-counts — show a running count instead of a
                # bar stuck below 100%.
                manual.mark_reconcilable(Dashboard.__name__)
            else:
                manual.set_total(Dashboard.__name__, len(kept))
        except Exception as err:
            logger.debug(traceback.format_exc())
            logger.error(f"Wild error trying to obtain dashboard list {err}")
            # If we cannot list the dashboards, let's blow up
            raise err  # noqa: TRY201
        else:
            return dashboards

    def get_dashboard_name(self, dashboard: DashboardBase) -> str:
        """
        Get Dashboard Title. This will be used for filtering.
        If the title is not present, we'll send the ID
        """
        return dashboard.title or dashboard.id

    def get_dashboard_details(self, dashboard: DashboardBase) -> LookerDashboard:
        """
        Get Dashboard Details
        """
        fields = GET_DASHBOARD_FIELDS.copy()
        if self.source_config.includeUsage:
            fields.append("view_count")
        return self.client.dashboard(dashboard_id=dashboard.id, fields=",".join(fields))

    def get_owner_ref(self, dashboard_details: LookerDashboard) -> EntityReferenceList | None:
        """Get dashboard owner

        Store the visited users in the _owners_ref cache, even if we found them
        in OM or not.

        If the user has not yet been visited, store it and return from cache.

        Args:
            dashboard_details: LookerDashboard
        Returns:
            Optional[EntityReference]
        """
        try:
            if not self.source_config.includeOwners:
                return None
            if dashboard_details.user_id is not None:
                dashboard_owner = self.client.user(dashboard_details.user_id)
                if dashboard_owner.email:
                    return self.metadata.get_reference_by_email(dashboard_owner.email.lower())
        except Exception as err:
            logger.debug(traceback.format_exc())
            logger.warning(f"Could not fetch owner data due to {err}")

        return None

    def yield_dashboard(self, dashboard_details: LookerDashboard) -> Iterable[Either[CreateDashboardRequest]]:
        """
        Method to Get Dashboard Entity
        """
        dashboard_request = CreateDashboardRequest(
            name=EntityName(clean_dashboard_name(dashboard_details.id)),
            displayName=dashboard_details.title,
            description=(Markdown(dashboard_details.description) if dashboard_details.description else None),
            charts=[
                FullyQualifiedEntityName(
                    fqn.build(
                        self.metadata,
                        entity_type=Chart,
                        service_name=self.context.get().dashboard_service,
                        chart_name=chart,
                    )
                )
                for chart in self.context.get().charts or []
            ],
            # Dashboards are created from the UI directly. They are not linked to a project
            # like LookML assets, but rather just organised in folders.
            project=self.get_project_name(dashboard_details),
            sourceUrl=SourceUrl(f"{self._display_url}/dashboards/{dashboard_details.id}"),
            service=self.context.get().dashboard_service,
            owners=self.get_owner_ref(dashboard_details=dashboard_details),
        )
        yield Either(right=dashboard_request)
        self.progress_tracking.manual.track(Dashboard.__name__)
        self.register_record(dashboard_request=dashboard_request)

    def get_project_name(self, dashboard_details: LookerDashboard) -> str | None:
        """
        Get dashboard project if the folder is informed
        """
        try:
            return dashboard_details.folder.name
        except Exception as exc:
            logger.debug(f"Cannot get folder name from dashboard [{dashboard_details.title}] - [{exc}]")
        return None

    @staticmethod
    def _clean_table_name(table_name: str, dialect: Dialect = Dialect.ANSI) -> str:
        """
        sql_table_names might be renamed when defining
        an explore. E.g., customers as cust
        :param table_name: explore table name
        :return: clean table name
        """

        clean_table_name = table_name.lower().split(" as ")[0].strip()
        if dialect == Dialect.BIGQUERY:
            clean_table_name = clean_table_name.strip("`")
        elif dialect == Dialect.DATABRICKS:
            clean_table_name = clean_table_name.replace("`", "").strip()
        return clean_table_name

    def _resolve_lookml_constants(self, text: str, strip_unresolved: bool = True) -> str:
        """Replace @{constant_name} references with values from manifest constants.
        When strip_unresolved=True (default, for sql_table_name), unresolved constants
        are removed and leftover dots cleaned up so the table name is still usable.
        When strip_unresolved=False (for derived_table SQL), unresolved constants are
        left as-is to avoid producing invalid SQL.
        """
        if "@{" not in text:
            return text

        def replace_constant(match):
            const_name = match.group(1)
            if strip_unresolved:
                return self._lookml_constants_map.get(const_name, "")
            return self._lookml_constants_map.get(const_name, match.group(0))

        # Match LookML constant syntax: @{constant_name} where names are ASCII alphanumeric + underscore
        resolved = re.sub(r"@\{([a-zA-Z0-9_]+)\}", replace_constant, text)

        return self._strip_dangling_dots(resolved) if strip_unresolved else resolved

    def _resolve_sql_table_name(
        self,
        sql_table_name: str,
        model_name: str | None = None,
        explore_name: str | None = None,
        view_name: str | None = None,
    ) -> str:
        """Resolve constants and Liquid in a `sql_table_name`, then tidy the dots left behind.

        A constant's value may itself be Liquid, e.g. a branch on `_user_attributes` that renders
        empty outside Looker, so `@{dataset}.orders` only becomes `.orders` once rendered.
        """
        rendered = self._render_table_name(
            self._resolve_lookml_constants(sql_table_name),
            model_name,
            explore_name=explore_name,
            view_name=view_name,
        )
        return self._strip_dangling_dots(rendered)

    @staticmethod
    def _strip_dangling_dots(table_name: str) -> str:
        """Drop the dots an empty constant leaves next to its neighbours: `.orders`, `ds..orders`,
        `` `.orders` ``, `` ``.ds.orders ``. A backtick only counts as opening a quoted part at the
        start or after a dot, so the dot in `` `proj`.ds `` stays."""
        name = re.sub(r"(^|\.)``\.?", r"\1", table_name.strip())
        name = re.sub(r"\.{2,}", ".", name)
        name = re.sub(r"(^|\.)`\.+", r"\1`", name)
        name = re.sub(r"\.+`($|\.)", r"`\1", name)
        return name.strip(".")

    @staticmethod
    def _render_table_name(
        table_name: str,
        model_name: str | None = None,
        explore_name: str | None = None,
        view_name: str | None = None,
    ) -> str:
        """
        sql_table_names might contain Liquid templates
        when defining an explore. e.g,:
        sql_table_name:
            {% if openmetadata %}
                event
            {% elsif event.created_week._in_query %}
                event_by_week
            {% else %}
                event
            {% endif %} ;;
        we should render the template and give the option
        to render a specific value during metadata ingestion
        using the "openmetadata" context argument. Looker also exposes the current
        model, explore and view to Liquid as `_model._name`, `_explore._name` and
        `_view._name`, and sql_table_name commonly branches on them.
        :param table_name: table name with possible templating
        :param model_name: current LookML model name
        :param explore_name: current Explore name
        :param view_name: current LookML view name
        :return: rendered table name
        """
        try:
            context: dict[str, object] = {"openmetadata": True}
            for scope, name in (("_model", model_name), ("_explore", explore_name), ("_view", view_name)):
                if name:
                    context[scope] = {"_name": name}
            template = Template(table_name)
            sql_table_name = template.render(context)
        except Exception:
            sql_table_name = table_name
        return sql_table_name

    @staticmethod
    def get_chart_source_mapping(
        dashboard_details: LookerDashboard,
    ) -> dict[str, set[str]]:
        """
        Map each chart ID to its set of explore names.
        """
        chart_explore_map: dict[str, set[str]] = {}

        for chart in cast(Iterable[DashboardElement], dashboard_details.dashboard_elements):  # noqa: TC006
            if not chart.id:
                continue
            explores: set[str] = set()
            if chart.query and chart.query.view:
                explores.add(build_datamodel_name(chart.query.model, chart.query.view))
            if chart.look and chart.look.query and chart.look.query.view:
                explores.add(build_datamodel_name(chart.look.query.model, chart.look.query.view))
            if chart.result_maker and chart.result_maker.query and chart.result_maker.query.view:
                explores.add(build_datamodel_name(chart.result_maker.query.model, chart.result_maker.query.view))
            if explores:
                chart_explore_map[chart.id] = explores

        return chart_explore_map

    @staticmethod
    def get_dashboard_sources(dashboard_details: LookerDashboard) -> set[str]:
        """
        Set explores to build lineage for the processed dashboard
        """
        dashboard_sources: set[str] = set()
        chart_explore_map = LookerSource.get_chart_source_mapping(dashboard_details)
        for explores in chart_explore_map.values():
            dashboard_sources.update(explores)
        return dashboard_sources

    def get_explore(self, explore_name: str) -> DashboardDataModel | None:
        """
        Get the dashboard model from cache or API
        """
        return self._explores_cache.get(explore_name) or self.metadata.get_by_name(
            entity=DashboardDataModel,
            fqn=fqn.build(
                self.metadata,
                entity_type=DashboardDataModel,
                service_name=self.context.get().dashboard_service,
                data_model_name=explore_name,
            ),
        )

    def yield_dashboard_lineage_details(
        self,
        dashboard_details: LookerDashboard,
        db_service_prefix: str | None = None,
    ) -> Iterable[Either[AddLineageRequest]]:
        """
        Get lineage between data models, charts, and dashboards.

        We build:
        - Explore (DataModel) -> Dashboard lineage
        - Explore (DataModel) -> Chart lineage, unless the pipeline disables direct chart lineage

        We look at:
        - chart.query
        - chart.look (chart.look.query)
        - chart.result_maker
        """

        try:
            chart_explore_map = self.get_chart_source_mapping(dashboard_details)

            # Collect all unique explores across all charts
            all_explores: set[str] = set()
            for explores in chart_explore_map.values():
                all_explores.update(explores)

            # Yield Explore -> Dashboard lineage
            dashboard_fqn = fqn.build(
                self.metadata,
                entity_type=Dashboard,
                service_name=self.context.get().dashboard_service,
                dashboard_name=self.context.get().dashboard,
            )
            dashboard_entity = self.metadata.get_by_name(entity=Dashboard, fqn=dashboard_fqn)
            if dashboard_entity:
                for explore_name in all_explores:
                    cached_explore = self.get_explore(explore_name)
                    if cached_explore:
                        yield self._get_add_lineage_request(
                            from_entity=cached_explore,
                            to_entity=dashboard_entity,
                        )

            if not self.include_direct_chart_lineage:
                return

            # Yield Explore -> Chart lineage
            for chart_id, explore_names in chart_explore_map.items():
                try:
                    chart_fqn = fqn.build(
                        self.metadata,
                        entity_type=Chart,
                        service_name=self.context.get().dashboard_service,
                        # Match the encoded chart name used during chart creation.
                        chart_name=replace_separators(chart_id),
                    )
                    chart_entity = self.metadata.get_by_name(entity=Chart, fqn=chart_fqn)
                    if not chart_entity:
                        continue

                    for explore_name in explore_names:
                        cached_explore = self.get_explore(explore_name)
                        if cached_explore:
                            yield self._get_add_lineage_request(
                                from_entity=cached_explore,
                                to_entity=chart_entity,
                            )
                except Exception as err:
                    logger.debug(traceback.format_exc())
                    logger.warning(f"Error yielding chart lineage for chart [{chart_id}]: {err}")

        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=dashboard_details.title,
                    error=f"Unexpected exception yielding lineage from dashboard [{dashboard_details.title}]: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def _process_and_validate_column_lineage(
        self,
        column_lineage: list[tuple[str, str]] | None,
        from_entity: Table,
        to_entity: Dashboard | DashboardDataModel,
    ) -> list[ColumnLineage]:
        """
        Process and validate column lineage
        """
        processed_column_lineage = []
        if column_lineage:
            for column_tuple in column_lineage or []:
                try:
                    if len(column_tuple) < 2:
                        logger.debug(f"Skipping invalid column tuple: {column_tuple}")
                        continue

                    source_col = column_tuple[0]
                    target_col = column_tuple[-1]

                    if not source_col or not target_col:
                        logger.debug(
                            f"Skipping column tuple with empty values: source={source_col}, "
                            f"target={target_col}, to_entity={to_entity.name}"
                        )
                        continue

                    from_column = get_column_fqn(table_entity=from_entity, column=str(source_col))
                    to_column = self._get_data_model_column_fqn(
                        data_model_entity=to_entity,
                        column=str(target_col),
                    )
                    if from_column and to_column:
                        processed_column_lineage.append(
                            ColumnLineage(
                                fromColumns=[from_column],
                                toColumn=to_column,
                            )
                        )
                except Exception as err:
                    logger.warning(f"Error processing column lineage {column_tuple}: {err}")
                    logger.debug(traceback.format_exc())
                    continue
        return processed_column_lineage

    def _resolve_source_table(self, source: str, db_service_prefix: str) -> Table | None:
        matches = self._resolve_source_tables(source, db_service_prefix)
        if len(matches) == 1:
            return matches[0]
        if matches:
            logger.warning("Ambiguous reference %s; skipping singular Looker attachment", source)
        return None

    def _resolve_source_tables(self, source: str, db_service_prefix: str) -> list[Table]:
        """Resolve complete source references within one configured service prefix."""
        source_elements = fqn.split_table_name(table_name=source)

        (
            db_service_name,
            prefix_database_name,
            prefix_schema_name,
            prefix_table_name,
        ) = self.parse_db_service_prefix(db_service_prefix)

        table_name = prefix_table_name or source_elements["table"]
        if not table_name:
            return []

        for database_name in [source_elements["database"], None]:
            if (
                (prefix_database_name and database_name and prefix_database_name.lower() != database_name.lower())
                or (
                    prefix_schema_name
                    and source_elements["database_schema"]
                    and prefix_schema_name.lower() != source_elements["database_schema"].lower()
                )
                or (
                    prefix_table_name
                    and source_elements["table"]
                    and prefix_table_name.lower() != source_elements["table"].lower()
                )
            ):
                continue

            resolution = get_table_binding_resolution(self.metadata, db_service_name)
            matches = resolution.resolve(
                TableReference(
                    prefix_database_name or database_name,
                    prefix_schema_name or source_elements["database_schema"],
                    table_name,
                ),
                service_name=db_service_name,
                lookup=TableLookup.FQN,
            )
            if matches:
                return list(matches)

        return []

    def build_lineage_request(
        self,
        source: str,
        db_service_prefix: str,
        to_entity: Dashboard | DashboardDataModel,
        column_lineage: list[tuple[str, str]] | None = None,
    ) -> Either[AddLineageRequest] | None:
        """
        Once we have a list of origin data sources, check their components
        and build the lineage request.

        Args:
            source: table name from the source list
            db_service_prefix: db service prefix from the config
            to_entity: Dashboard Entity being used
        """
        logger.debug(f"Building lineage request for {source} to {to_entity.name}")

        from_entity = self._resolve_source_table(source, db_service_prefix)
        if from_entity is None:
            return None

        return self._lineage_request_for_source(from_entity, to_entity, column_lineage)

    def build_lineage_requests(
        self,
        source: str,
        db_service_prefix: str,
        to_entity: Dashboard | DashboardDataModel,
        column_lineage: list[tuple[str, str]] | None = None,
    ) -> Iterable[Either[AddLineageRequest]]:
        tables = self._resolve_source_tables(source, db_service_prefix)
        for table in tables:
            request = self._lineage_request_for_source(table, to_entity, None if "*" in source else column_lineage)
            if request:
                yield request

    def _lineage_request_for_source(self, from_entity, to_entity, column_lineage):
        if from_entity.id.root not in self._added_lineage:
            self._added_lineage[from_entity.id.root] = []
        if to_entity.id.root not in self._added_lineage[from_entity.id.root]:
            self._added_lineage[from_entity.id.root].append(to_entity.id.root)
            processed_column_lineage = self._process_and_validate_column_lineage(column_lineage, from_entity, to_entity)
            return self._get_add_lineage_request(
                to_entity=to_entity,
                from_entity=from_entity,
                column_lineage=processed_column_lineage,
            )

        return None

    def yield_dashboard_chart(self, dashboard_details: LookerDashboard) -> Iterable[Either[CreateChartRequest]]:
        """
        Method to fetch charts linked to dashboard
        """
        for chart in dashboard_details.dashboard_elements:
            try:
                if filter_by_chart(
                    chart_filter_pattern=self.source_config.chartFilterPattern,
                    chart_name=chart.id,
                ):
                    self.status.filter(chart.id, "Chart filtered out")
                    continue

                if not chart.id:
                    logger.debug(f"Found chart {chart} without id. Skipping.")
                    continue

                description = self.build_chart_description(chart)
                if chart.query is not None:
                    source_url = chart.query.share_url
                elif getattr(chart.result_maker, "query", None) is not None:
                    source_url = chart.result_maker.query.share_url
                elif chart.merge_result_id is not None:
                    source_url = f"{self._display_url}/merge?mid={chart.merge_result_id}"
                else:
                    source_url = f"{self._display_url}/dashboards/{dashboard_details.id}"
                chart_request = CreateChartRequest(
                    name=EntityName(chart.id),
                    displayName=chart.title or chart.id,
                    description=Markdown(description) if description else None,
                    chartType=get_standard_chart_type(chart.type).value,
                    sourceUrl=SourceUrl(source_url),
                    service=self.context.get().dashboard_service,
                )
                yield Either(right=chart_request)
                self.register_record_chart(chart_request=chart_request)

            except Exception as exc:
                yield Either(
                    left=StackTraceError(
                        name=chart.id,
                        error=f"Error creating chart [{chart}]: {exc}",
                        stackTrace=traceback.format_exc(),
                    )
                )

    @staticmethod
    def build_chart_description(chart: DashboardElement) -> str | None:
        """
        Chart descriptions will be based on the subtitle + note_text, if exists.
        If the chart is a text tile, we will add the text as the chart description as well.
        This should keep the dashboard searchable without breaking the original metadata structure.
        """

        # If the string is None or empty, filter it out.
        try:
            return "; ".join(
                filter(
                    lambda string: string,
                    [chart.subtitle_text, chart.body_text, chart.note_text],
                )
                or []
            )
        except Exception as err:
            logger.debug(traceback.format_exc())
            logger.error(f"Error getting chart description: {err}")
            return None

    def yield_dashboard_usage(  # pylint: disable=W0221
        self, dashboard_details: LookerDashboard
    ) -> Iterable[Either[DashboardUsage]]:
        """
        The dashboard.view_count gives us the total number of views. However, we need to
        pass the views for each day (execution).

        In this function we will first validate if the usageSummary
        returns us some usage for today's date. If so, we will stop the
        execution.

        Otherwise, we will add the difference between the usage from the last time
        the usage was reported and today's view_count from the dashboard.

        Example usage summary from OM API:
        "usageSummary": {
            "dailyStats": {
                "count": 51,
                "percentileRank": 0.0
            },
            "date": "2022-06-23",
            "monthlyStats": {
                "count": 105,
                "percentileRank": 0.0
            },
            "weeklyStats": {
                "count": 105,
                "percentileRank": 0.0
            }
        },
        :param dashboard_details: Looker Dashboard
        :return: UsageRequest, if not computed
        """
        if not self.source_config.includeUsage:
            return

        dashboard_name = self.context.get().dashboard

        try:
            dashboard_fqn = fqn.build(
                metadata=self.metadata,
                entity_type=Dashboard,
                service_name=self.context.get().dashboard_service,
                dashboard_name=dashboard_name,
            )

            dashboard: Dashboard = self.metadata.get_by_name(
                entity=Dashboard,
                fqn=dashboard_fqn,
                fields=["usageSummary"],
            )

            current_views = dashboard_details.view_count

            if not current_views:
                logger.debug(f"No usage to report for {dashboard_details.title}")

            if not dashboard.usageSummary:
                logger.info(f"Yielding fresh usage for {dashboard.fullyQualifiedName.root}")
                yield Either(
                    right=DashboardUsage(
                        dashboard=dashboard,
                        usage=UsageRequest(date=self.today, count=current_views),
                    )
                )

            elif str(dashboard.usageSummary.date.root) != self.today or not dashboard.usageSummary.dailyStats.count:
                latest_usage = dashboard.usageSummary.dailyStats.count

                new_usage = current_views - latest_usage
                if new_usage < 0:
                    logger.warning(
                        f"Wrong computation of usage difference for {dashboard.fullyQualifiedName.root}."
                        f" Got new_usage={new_usage}."
                    )
                    return

                logger.info(f"Yielding new usage for {dashboard.fullyQualifiedName.root}")
                yield Either(
                    right=DashboardUsage(
                        dashboard=dashboard,
                        usage=UsageRequest(date=self.today, count=current_views - latest_usage),
                    )
                )

            else:
                logger.debug(f"Latest usage {dashboard.usageSummary} vs. today {self.today}. Nothing to compute.")
                logger.info(f"Usage already informed for {dashboard.fullyQualifiedName.root}")

        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=f"{dashboard_name} Usage",
                    error=f"Exception computing dashboard usage for {dashboard_name}: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def mark_datamodels_as_deleted(self) -> Iterable[Either[DeleteEntity]]:
        """
        Views are only seen in the LookML repositories, so when one fails to clone every view it
        holds goes unseen and would be deleted. Such a run deletes no data model.
        See ADR:2026-12-07-a-looker-run-that-could-not-clone-every-repository-deletes-no-data-models.
        """
        if self.source_config.markDeletedDataModels and self.datamodel_listing.has_failed:
            logger.warning(
                "A LookML repository could not be cloned, so data models missing from this run are not marked deleted."
            )
        else:
            yield from super().mark_datamodels_as_deleted()

    def close(self):
        self.metadata.compute_percentile(Dashboard, self.today)
        super().close()
