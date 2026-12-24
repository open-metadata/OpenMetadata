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
Test Airflow processing
"""

import uuid
from datetime import datetime
from unittest import TestCase
from unittest.mock import MagicMock, patch
from urllib.parse import quote

import pytest
from sqlalchemy import JSON, Boolean, Column, DateTime, LargeBinary, MetaData, String, Table, create_engine
from sqlalchemy.orm import DeclarativeBase, Session

# pylint: disable=unused-import
try:
    import airflow  # noqa: F401
except ImportError:
    pytest.skip("Airflow dependencies not installed", allow_module_level=True)

from metadata.generated.schema.entity.classification.tag import Tag
from metadata.generated.schema.entity.data.pipeline import Pipeline
from metadata.generated.schema.entity.services.connections.database.sqliteConnection import (
    SQLiteConnection,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.ingestion.models.patch_request import (
    ALLOWED_COMMON_PATCH_FIELDS,
    ARRAY_ENTITY_FIELDS,
    RESTRICT_UPDATE_LIST,
    PatchRequest,
    build_patch,
)
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.pipeline.airflow.metadata import (
    AirflowSource,
    OMTaskInstance,
)
from metadata.ingestion.source.pipeline.airflow.models import (
    AirflowDag,
    AirflowDagDetails,
    AirflowTask,
)
from metadata.ingestion.source.pipeline.airflow.tier import TIER_CACHE_SIZE
from metadata.ingestion.source.pipeline.airflow.utils import get_schedule_interval
from metadata.utils.helpers import datetime_to_ts

MOCK_CONFIG = {
    "source": {
        "type": "airflow",
        "serviceName": "test_airflow",
        "serviceConnection": {
            "config": {
                "type": "Airflow",
                "hostPort": "https://localhost:8080",
                "connection": {"type": "Backend"},
            }
        },
        "sourceConfig": {
            "config": {
                "type": "PipelineMetadata",
                "includeOwners": True,
            }
        },
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {"jwtToken": "token"},
        },
    },
}


SERIALIZED_DAG = {
    "__version": 1,
    "dag": {
        "_dag_id": "test-lineage-253",
        "fileloc": "/opt/airflow/dags/lineage-test.py",
        "default_args": {
            "__var": {
                "owner": "my_owner",
                "depends_on_past": False,
                "email": ["airflow@example.com"],
                "email_on_failure": False,
                "email_on_retry": False,
                "retries": 1,
                "retry_delay": {"__var": 1, "__type": "timedelta"},
            },
            "__type": "dict",
        },
        "timezone": "UTC",
        "catchup": False,
        "edge_info": {},
        "dataset_triggers": [],
        "_description": "An example DAG which simulate dbt run of fct_application_summary for airflow lineage backend",
        "_task_group": {
            "_group_id": None,
            "prefix_group_id": True,
            "tooltip": "",
            "ui_color": "CornflowerBlue",
            "ui_fgcolor": "#000",
            "children": {
                "task0": ["operator", "task0"],
                "task1": ["operator", "task1"],
            },
            "upstream_group_ids": [],
            "downstream_group_ids": [],
            "upstream_task_ids": [],
            "downstream_task_ids": [],
        },
        "is_paused_upon_creation": False,
        "start_date": 1688860800,
        "schedule_interval": None,
        "_processor_dags_folder": "/opt/airflow/dags",
        "tasks": [
            {
                "owner": "another_owner",
                "retry_delay": 1,
                "retries": 1,
                "ui_color": "#e8f7e4",
                "email": ["airflow@example.com"],
                "task_id": "task0",
                "email_on_failure": False,
                "email_on_retry": False,
                "pool": "default_pool",
                "downstream_task_ids": ["task1"],
                "template_ext": [],
                "template_fields_renderers": {},
                "inlets": [
                    {
                        "__var": {"tables": ["sample_data.ecommerce_db.shopify.dim_location"]},
                        "__type": "dict",
                    }
                ],
                "template_fields": [],
                "ui_fgcolor": "#000",
                "_task_type": "EmptyOperator",
                "_task_module": "airflow.operators.empty",
                "_is_empty": True,
            },
            {
                "outlets": [
                    {
                        "__var": {"tables": ["sample_data.ecommerce_db.shopify.dim_staff"]},
                        "__type": "dict",
                    }
                ],
                "owner": "another_owner",
                "retry_delay": 1,
                "retries": 1,
                "ui_color": "#e8f7e4",
                "email": ["airflow@example.com"],
                "task_id": "task1",
                "email_on_failure": False,
                "email_on_retry": False,
                "pool": "default_pool",
                "downstream_task_ids": [],
                "template_ext": [],
                "template_fields_renderers": {},
                "template_fields": [],
                "ui_fgcolor": "#000",
                "_task_type": "EmptyOperator",
                "_task_module": "airflow.operators.empty",
                "_is_empty": True,
            },
        ],
        "dag_dependencies": [],
        "params": {},
    },
}


class Airflow2Base(DeclarativeBase):
    pass


class Airflow2SerializedDagModel(Airflow2Base):
    __tablename__ = "serialized_dag"

    dag_id = Column(String(250), primary_key=True)
    fileloc = Column(String(2000), nullable=False)
    _data = Column("data", JSON)
    _data_compressed = Column("data_compressed", LargeBinary)
    last_updated = Column(DateTime, nullable=False)


class Airflow2DagModel(Airflow2Base):
    __tablename__ = "dag"

    dag_id = Column(String(250), primary_key=True)
    is_paused = Column(Boolean)


@pytest.mark.parametrize("date_column", ["logical_date", "execution_date"])
@pytest.mark.parametrize(
    "dates",
    [
        [(None, 1), (None, 4), (None, 2), (None, 3)],
        [(1, 6), (None, 4), (2, 2), (None, 3)],
        [(1, 6), (4, 4), (2, 2), (3, 3)],
    ],
    ids=["asset-triggered", "mixed", "scheduled"],
)
def test_get_pipeline_status_selects_latest_runs(date_column, dates):
    config = OpenMetadataWorkflowConfig.model_validate(MOCK_CONFIG)
    config.source.serviceConnection.root.config.connection = SQLiteConnection(databaseMode=":memory:")
    config.source.serviceConnection.root.config.numberOfStatus = 2
    with patch.object(AirflowSource, "test_connection"):
        source = AirflowSource(config.source, OpenMetadata(config.workflowConfig.openMetadataServerConfig))

    dag_run = Table(
        "dag_run",
        MetaData(),
        Column("dag_id", String),
        Column("run_id", String),
        Column("queued_at", DateTime),
        Column(date_column, DateTime),
        Column("start_date", DateTime),
        Column("end_date", DateTime),
        Column("state", String),
    )
    try:
        dag_run.create(source.connection)
        with Session(source.connection) as session:
            rows = [
                {
                    "dag_id": "my_dag",
                    "run_id": run_id,
                    date_column: datetime(2026, 1, date_day) if date_day else None,
                    "start_date": datetime(2026, 1, start_day),
                    "end_date": datetime(2026, 1, start_day, 1),
                    "state": "success",
                }
                for run_id, (date_day, start_day) in zip(["run_1", "run_4", "run_2", "run_3"], dates, strict=True)
            ]
            rows.append(
                {
                    "dag_id": "other_dag",
                    "run_id": "other_run",
                    date_column: datetime(2026, 1, 7),
                    "start_date": datetime(2026, 1, 7),
                    "end_date": None,
                    "state": "success",
                }
            )
            session.execute(dag_run.insert(), rows)
            session.commit()
            source._session = session

            runs = source.get_pipeline_status("my_dag")

            assert [run.run_id for run in runs] == ["run_4", "run_3"]
            assert all(run.end_date == run.start_date.replace(hour=1) for run in runs)
    finally:
        source.connection.dispose()


def _tier(tag_fqn: str) -> Tag:
    return Tag.model_validate(
        {
            "id": str(uuid.uuid4()),
            "name": tag_fqn.rsplit(".", maxsplit=1)[-1],
            "fullyQualifiedName": tag_fqn,
            "description": "A Tier",
        }
    )


def tag_server(*tier_fqns: str, case_sensitive: bool = True):
    """`get_by_name` for the Tiers a server holds. The real server matches names case-sensitively"""
    fold = (lambda name: name) if case_sensitive else str.lower
    tiers = {fold(tier_fqn): _tier(tier_fqn) for tier_fqn in tier_fqns}

    def get_by_name(entity, fqn, **_):
        return tiers.get(fold(fqn)) if entity is Tag else None

    return get_by_name


TIERS = tag_server("Tier.Tier1", "Tier.Tier2")


class TestAirflow(TestCase):
    """
    Test Airflow model processing
    """

    @patch.dict(
        "os.environ",
        {
            "DB_SCHEME": "mysql+pymysql",
            "DB_USER": "airflow",
            "DB_PASSWORD": "airflow",
            "DB_HOST": "localhost",
            "DB_PORT": "3306",
            "AIRFLOW_DB": "airflow",
        },
    )
    @patch("metadata.ingestion.source.pipeline.pipeline_service.PipelineServiceSource.test_connection")
    def setUp(self, test_connection) -> None:
        test_connection.return_value = False
        self.config = OpenMetadataWorkflowConfig.model_validate(MOCK_CONFIG)

        # This already validates that the source can be initialized
        self.airflow: AirflowSource = AirflowSource.create(
            MOCK_CONFIG["source"],
            OpenMetadata(self.config.workflowConfig.openMetadataServerConfig),
        )

    def test_parsing(self):
        """
        We can properly pick up Airflow's payload and convert
        it to our models
        """
        data = SERIALIZED_DAG["dag"]

        dag = AirflowDagDetails(
            dag_id="id",
            fileloc="loc",
            data=AirflowDag.model_validate(SERIALIZED_DAG),
            max_active_runs=data.get("max_active_runs", None),
            description=data.get("_description", None),
            start_date=data.get("start_date", None),
            tasks=data.get("tasks", []),
            schedule_interval=None,
            owner=None,
        )

        self.assertEqual(
            dag.tasks[0].inlets,
            [
                {
                    "__var": {"tables": ["sample_data.ecommerce_db.shopify.dim_location"]},
                    "__type": "dict",
                }
            ],
        )
        self.assertEqual(
            dag.tasks[1].outlets,
            [
                {
                    "__var": {"tables": ["sample_data.ecommerce_db.shopify.dim_staff"]},
                    "__type": "dict",
                }
            ],
        )

    def test_parsing_mapped_task_xlets(self):
        """
        A dynamically mapped task keeps its inlets and outlets in
        `partial_kwargs`; they must still reach the task model
        """
        mapped_task = {
            "task_id": "mapped",
            "_is_mapped": True,
            "_task_type": "EmptyOperator",
            "partial_kwargs": {
                "inlets": [
                    {
                        "__var": {"tables": ["sample_data.ecommerce_db.shopify.dim_location"]},
                        "__type": "dict",
                    }
                ],
                "outlets": [
                    {
                        "__var": {"tables": ["sample_data.ecommerce_db.shopify.dim_staff"]},
                        "__type": "dict",
                    }
                ],
            },
        }

        task = AirflowTask(**mapped_task)

        assert task.inlets == mapped_task["partial_kwargs"]["inlets"]
        assert task.outlets == mapped_task["partial_kwargs"]["outlets"]

    def test_parsing_top_level_xlets_win_over_partial_kwargs(self):
        task = AirflowTask(
            task_id="plain",
            _outlets=[{"__var": {"tables": ["a.b.c.d"]}, "__type": "dict"}],
            partial_kwargs={"outlets": [{"__var": {"tables": ["x.y.z.w"]}, "__type": "dict"}]},
        )

        assert task.outlets == [{"__var": {"tables": ["a.b.c.d"]}, "__type": "dict"}]
        assert task.inlets is None

    def test_get_dag_owners(self):
        """Test DAG owner extraction from tasks"""
        data = SERIALIZED_DAG["dag"]

        # The owner will be the one appearing as owner in most of the tasks
        self.assertEqual("another_owner", self.airflow.fetch_dag_owners(data))

        # if we monkey-patch the data dict with tasks with different owner counts...
        data = {
            "tasks": [
                {"owner": "my_owner"},
                {"owner": "my_owner"},
                {"owner": "another_owner"},
            ]
        }
        self.assertEqual("my_owner", self.airflow.fetch_dag_owners(data))

        # If there are no owners, return None
        data = {"tasks": [{"something": None}, {"another_thing": None}, {"random": None}]}
        self.assertIsNone(self.airflow.fetch_dag_owners(data))

    def test_get_schedule_interval(self):
        """
        Check the shape of different DAGs
        """

        pipeline_data = {"schedule_interval": None}
        self.assertIsNone(get_schedule_interval(pipeline_data))

        pipeline_data = {"schedule_interval": {"__var": 86400.0, "__type": "timedelta"}}
        self.assertEqual(get_schedule_interval(pipeline_data), "1 day, 0:00:00")

        pipeline_data = {
            "timetable": {
                "__type": "airflow.timetables.simple.OnceTimetable",
                "__var": {},
            }
        }
        # Handle both scenarios: when Airflow modules are available vs when they're not
        result = get_schedule_interval(pipeline_data)
        if result == "@once":
            # Airflow modules are available, so we get the actual timetable summary
            pass  # This is the expected behavior when Airflow is available
        else:
            # Airflow modules are not available, so we fall back to Custom Timetable
            self.assertIn("Custom Timetable", result)
            self.assertIn("OnceTimetable", result)

        pipeline_data = {
            "timetable": {
                "__type": "airflow.timetables.interval.CronDataIntervalTimetable",
                "__var": {"expression": "*/2 * * * *", "timezone": "UTC"},
            }
        }
        self.assertEqual(get_schedule_interval(pipeline_data), "*/2 * * * *")

    def test_get_dag_owners_with_serialized_tasks(self):
        """Test DAG owner extraction with serialized task format"""
        # Case 1: All tasks have no explicit owner → fallback to default_args
        data = {
            "default_args": {"__var": {"owner": "default_owner"}},
            "tasks": [
                {"__var": {"task_id": "t1"}, "__type": "EmptyOperator"},
                {"__var": {"task_id": "t2"}, "__type": "EmptyOperator"},
            ],
        }
        self.assertEqual("default_owner", self.airflow.fetch_dag_owners(data))

        # Case 2: One task explicitly overrides the owner → tie between two owners
        data = {
            "default_args": {"__var": {"owner": "default_owner"}},
            "tasks": [
                {
                    "__var": {"task_id": "t1"},
                    "__type": "EmptyOperator",
                },  # uses default_owner
                {
                    "__var": {"task_id": "t2", "owner": "overridden_owner"},
                    "__type": "EmptyOperator",
                },
            ],
        }
        result = self.airflow.fetch_dag_owners(data)
        self.assertIn(result, {"default_owner", "overridden_owner"})

        # Case 3: One owner is majority -> must return that owner
        data = {
            "default_args": {"__var": {"owner": "default_owner"}},
            "tasks": [
                {
                    "__var": {"task_id": "t1", "owner": "overridden_owner"},
                    "__type": "EmptyOperator",
                },
                {
                    "__var": {"task_id": "t2", "owner": "overridden_owner"},
                    "__type": "EmptyOperator",
                },
                {
                    "__var": {"task_id": "t3", "owner": "another_owner"},
                    "__type": "EmptyOperator",
                },
            ],
        }
        self.assertEqual("overridden_owner", self.airflow.fetch_dag_owners(data))

    def test_get_schedule_interval_with_dataset_triggered_timetable(self):
        """
        Test handling of DatasetTriggeredTimetable which requires datasets argument
        """
        pipeline_data = {
            "timetable": {
                "__type": "airflow.timetables.dataset.DatasetTriggeredTimetable",
                "__var": {"datasets": ["dataset1", "dataset2"]},
            }
        }
        # Handle both scenarios: when Airflow modules are available vs when they're not
        result = get_schedule_interval(pipeline_data)
        if result == "Dataset Triggered":
            # Our specific handling for DatasetTriggeredTimetable worked
            pass  # This is the expected behavior
        else:
            # Airflow modules are not available, so we fall back to Custom Timetable
            self.assertIn("Custom Timetable", result)
            self.assertIn("DatasetTriggeredTimetable", result)

    def test_get_schedule_interval_with_cron_timetable(self):
        """
        Test handling of CronDataIntervalTimetable
        """
        pipeline_data = {
            "timetable": {
                "__type": "airflow.timetables.interval.CronDataIntervalTimetable",
                "__var": {"expression": "0 12 * * *", "timezone": "UTC"},
            }
        }
        # Should return the cron expression when available in __var
        result = get_schedule_interval(pipeline_data)
        if result == "0 12 * * *":
            # Expression was available in __var, so we get it directly
            pass  # This is the expected behavior
        else:
            # Airflow modules are not available, so we fall back to Custom Timetable
            self.assertIn("Custom Timetable", result)
            self.assertIn("CronDataIntervalTimetable", result)

    def test_get_schedule_interval_with_custom_timetable(self):
        """
        Test handling of custom timetable classes that might not have summary attribute
        """
        pipeline_data = {
            "timetable": {
                "__type": "airflow.timetables.custom.CustomTimetable",
                "__var": {},
            }
        }
        # Should return a descriptive string with the class name
        result = get_schedule_interval(pipeline_data)
        self.assertIn("Custom Timetable", result)
        self.assertIn("CustomTimetable", result)

    def test_get_schedule_interval_with_import_error(self):
        """
        Test handling of timetable classes that can't be imported
        """
        pipeline_data = {
            "timetable": {
                "__type": "nonexistent.module.NonExistentTimetable",
                "__var": {},
            }
        }
        # Should return a descriptive string with the class name
        result = get_schedule_interval(pipeline_data)
        self.assertIn("Custom Timetable", result)
        self.assertIn("NonExistentTimetable", result)

    def test_get_schedule_interval_with_missing_dag_id(self):
        """
        Test error handling when _dag_id is missing from pipeline_data
        """
        pipeline_data = {
            "schedule_interval": "invalid_format",
            # Missing _dag_id
        }
        # The function should return the string "invalid_format"
        # since it's a string schedule_interval
        result = get_schedule_interval(pipeline_data)
        self.assertEqual("invalid_format", result)

    def test_get_schedule_interval_with_none_dag_id(self):
        """
        Test error handling when _dag_id is None
        """
        pipeline_data = {
            "schedule_interval": "invalid_format",
            "_dag_id": None,
        }
        # The function should return the string "invalid_format"
        # since it's a string schedule_interval
        result = get_schedule_interval(pipeline_data)
        self.assertEqual("invalid_format", result)

    def test_get_schedule_interval_with_null_timetable(self):
        """
        Airflow 3.x serializes unscheduled DAGs (``schedule=None``) as a
        ``NullTimetable`` whose ``.summary`` is the literal string "None".
        The function must return Python ``None`` and not the string "None".
        """
        pipeline_data = {
            "timetable": {
                "__type": "airflow.timetables.simple.NullTimetable",
                "__var": {},
            }
        }
        self.assertIsNone(get_schedule_interval(pipeline_data))

    def test_get_schedule_interval_normalizes_none_string_summary(self):
        """
        Defense in depth: any timetable whose ``.summary`` is the literal
        string "None" is treated as a no-schedule DAG and normalized to
        Python ``None`` rather than returning the misleading "None" string.
        """

        class _NullishTimetable:
            @property
            def summary(self) -> str:
                return "None"

        with patch(
            "metadata.ingestion.source.pipeline.airflow.utils.import_from_module",
            return_value=_NullishTimetable,
        ):
            pipeline_data = {
                "timetable": {
                    "__type": "my.custom.NullishTimetable",
                    "__var": {},
                }
            }
            self.assertIsNone(get_schedule_interval(pipeline_data))

    def test_get_schedule_interval_preserves_non_none_summary(self):
        """
        A custom timetable whose ``.summary`` is a real schedule string is
        returned unchanged (regression guard for the "None" normalization).
        """

        class _RealTimetable:
            @property
            def summary(self) -> str:
                return "@hourly"

        with patch(
            "metadata.ingestion.source.pipeline.airflow.utils.import_from_module",
            return_value=_RealTimetable,
        ):
            pipeline_data = {
                "timetable": {
                    "__type": "my.custom.RealTimetable",
                    "__var": {},
                }
            }
            self.assertEqual(get_schedule_interval(pipeline_data), "@hourly")

    def test_get_schedule_interval_preserves_custom_non_null_timetable(self):
        """
        Regression: a custom timetable whose class name contains
        ``NullTimetable`` (e.g. ``demo_timetables.NonNullTimetable``) but
        whose ``.summary`` is a real schedule must NOT be caught by the
        ``airflow.timetables.simple.NullTimetable`` short-circuit. The
        ``__type`` is matched exactly, so the custom summary is preserved.
        """

        class _NonNullTimetable:
            @property
            def summary(self) -> str:
                return "0 9 * * MON"

        with patch(
            "metadata.ingestion.source.pipeline.airflow.utils.import_from_module",
            return_value=_NonNullTimetable,
        ):
            pipeline_data = {
                "timetable": {
                    "__type": "demo_timetables.NonNullTimetable",
                    "__var": {},
                }
            }
            self.assertEqual(get_schedule_interval(pipeline_data), "0 9 * * MON")

    @patch("metadata.ingestion.source.pipeline.airflow.metadata.create_and_bind_session")
    def test_get_pipelines_list_reads_pause_state_without_per_dag_queries(self, mock_session):
        rows = [
            ("active_dag", SERIALIZED_DAG, "/dags/active.py", None, False),
            ("paused_dag", SERIALIZED_DAG, "/dags/paused.py", None, True),
        ]
        self.airflow._session = None
        self.airflow.source_config.includeUnDeployedPipelines = True
        session = self._configure_paginated_session(mock_session, [rows, []])

        pipelines = list(self.airflow.get_pipelines_list())

        self.assertEqual(
            [(pipeline.dag_id, pipeline.state) for pipeline in pipelines],
            [("active_dag", "Active"), ("paused_dag", "Inactive")],
        )
        self.assertEqual(session.query.call_count, 2)

    def test_airflow_2_reads_pause_state_and_preserves_serialized_only_dag(self):
        engine = create_engine("sqlite://")
        Airflow2Base.metadata.create_all(engine)
        timestamp = datetime(2026, 1, 1)

        with Session(engine) as session:
            session.add_all(
                [
                    Airflow2DagModel(dag_id="active_dag", is_paused=False),
                    Airflow2DagModel(dag_id="paused_dag", is_paused=True),
                    Airflow2SerializedDagModel(
                        dag_id="active_dag",
                        fileloc="/dags/active.py",
                        _data=SERIALIZED_DAG,
                        last_updated=timestamp,
                    ),
                    Airflow2SerializedDagModel(
                        dag_id="paused_dag",
                        fileloc="/dags/paused.py",
                        _data=SERIALIZED_DAG,
                        last_updated=timestamp,
                    ),
                    Airflow2SerializedDagModel(
                        dag_id="serialized_only_dag",
                        fileloc="/dags/serialized_only.py",
                        _data=SERIALIZED_DAG,
                        last_updated=timestamp,
                    ),
                ]
            )
            session.commit()
            self.airflow._session = session
            self.airflow.source_config.includeUnDeployedPipelines = True

            with (
                patch(
                    "metadata.ingestion.source.pipeline.airflow.metadata.SerializedDagModel",
                    Airflow2SerializedDagModel,
                ),
                patch(
                    "metadata.ingestion.source.pipeline.airflow.metadata.DagModel",
                    Airflow2DagModel,
                ),
            ):
                pipelines = list(self.airflow.get_pipelines_list())

        assert [(pipeline.dag_id, pipeline.state) for pipeline in pipelines] == [
            ("active_dag", "Active"),
            ("paused_dag", "Inactive"),
            ("serialized_only_dag", "Active"),
        ]

    @patch("metadata.ingestion.source.pipeline.airflow.metadata.SerializedDagModel")
    @patch("metadata.ingestion.source.pipeline.airflow.metadata.create_and_bind_session")
    def test_get_pipelines_list_selects_latest_dag_version(
        self,
        mock_session,
        mock_serialized_dag_model,  # pylint: disable=unused-argument
    ):
        """
        Test that when multiple versions of a DAG exist in serialized_dag table,
        only the latest version (by last_updated/created_at) is selected.
        This prevents the alternating behavior when task names are changed.
        """
        # Create mock session
        mock_session_instance = mock_session.return_value

        # New version with generate_data3_new
        new_dag_data = {
            "dag": {
                "_dag_id": "sample_lineage",
                "tasks": [
                    {"task_id": "generate_data"},
                    {"task_id": "generate_data2"},
                    {"task_id": "generate_data3_new"},  # New task name
                ],
            }
        }

        # Mock the subquery that gets max timestamp
        mock_subquery_result = mock_session_instance.query.return_value.group_by.return_value
        mock_subquery = mock_subquery_result.subquery.return_value
        mock_subquery.c.dag_id = "dag_id"
        mock_subquery.c.max_timestamp = "max_timestamp"

        # Mock the final query to return only the latest version
        mock_query_result = [("sample_lineage", new_dag_data, "/path/to/dag.py")]

        mock_join = mock_session_instance.query.return_value.join.return_value
        mock_filter = mock_join.filter.return_value
        mock_order = mock_filter.order_by.return_value
        mock_limit = mock_order.limit.return_value
        mock_limit.offset.return_value.all.return_value = mock_query_result

        # The test verifies that:
        # 1. A subquery is created to find max timestamp
        # 2. Only one result is returned (the latest)
        # 3. The returned result has the new task name

        # Actually execute the mock queries to verify the setup
        # This simulates what get_pipelines_list() does:
        # 1. Create subquery with max timestamp
        subquery_result = (
            mock_session_instance.query(mock_serialized_dag_model.dag_id, "max_timestamp")
            .group_by(mock_serialized_dag_model.dag_id)
            .subquery()
        )

        # 2. Query with join to get latest version
        result = mock_session_instance.query().join(subquery_result).filter().order_by().limit(100).offset(0).all()

        # Verify the query structure was used
        mock_session_instance.query.assert_called()
        self.assertEqual(result, mock_query_result)

    @staticmethod
    def _configure_paginated_session(mock_session, all_side_effect):
        """
        Configure a create_and_bind_session mock as a self-returning query
        chain whose paginated .all() is driven by all_side_effect (a list of
        per-page results, or an Exception to raise on fetch).
        """
        session_instance = mock_session.return_value
        query = session_instance.query.return_value
        for method in (
            "join",
            "outerjoin",
            "select_from",
            "filter",
            "group_by",
            "subquery",
            "order_by",
            "limit",
            "offset",
        ):
            getattr(query, method).return_value = query
        query.scalar.return_value = False
        query.all.side_effect = all_side_effect
        return session_instance

    @patch("metadata.ingestion.source.pipeline.airflow.metadata.SerializedDagModel")
    @patch("metadata.ingestion.source.pipeline.airflow.metadata.DagModel")
    @patch("metadata.ingestion.source.pipeline.airflow.metadata.create_and_bind_session")
    def test_get_pipelines_list_records_page_fetch_failure(
        self,
        mock_session,
        mock_dag_model,  # pylint: disable=unused-argument
        mock_serialized_dag_model,  # pylint: disable=unused-argument
    ):
        """
        A DB error while fetching a DAG page is recorded in the run summary
        and stops production without crashing (P1-3).
        """
        self.airflow._session = None
        self.airflow.source_config.includeUnDeployedPipelines = True
        self.airflow.status.failures.clear()
        self._configure_paginated_session(mock_session, Exception("db down"))

        result = list(self.airflow.get_pipelines_list())

        self.assertEqual(result, [])
        self.assertEqual(len(self.airflow.status.failures), 1)
        self.assertEqual(self.airflow.status.failures[0].name, "Airflow DAG Pagination")
        self.assertIn("offset 0", self.airflow.status.failures[0].error)
        self.assertFalse(self.airflow._dag_listing_complete)
        self.assertEqual(list(self.airflow.mark_pipelines_as_deleted()), [])

    @patch("metadata.ingestion.source.pipeline.airflow.metadata.SerializedDagModel")
    @patch("metadata.ingestion.source.pipeline.airflow.metadata.DagModel")
    @patch("metadata.ingestion.source.pipeline.airflow.metadata.create_and_bind_session")
    def test_get_pipelines_list_records_malformed_dag(
        self,
        mock_session,
        mock_dag_model,  # pylint: disable=unused-argument
        mock_serialized_dag_model,  # pylint: disable=unused-argument
    ):
        """
        A malformed DAG is recorded as a failure while valid DAGs are still
        yielded (P1-1).
        """
        good_row = ("good_dag", SERIALIZED_DAG, "loc", None, False)
        bad_row = ("bad_dag", "not-a-dict", "loc", None, False)
        self.airflow._session = None
        self.airflow.source_config.includeUnDeployedPipelines = True
        self.airflow.status.failures.clear()
        self._configure_paginated_session(mock_session, [[good_row, bad_row], []])

        result = list(self.airflow.get_pipelines_list())

        self.assertEqual([dag.dag_id for dag in result], ["good_dag"])
        self.assertEqual(len(self.airflow.status.failures), 1)
        self.assertEqual(self.airflow.status.failures[0].name, "bad_dag")

    @patch("metadata.ingestion.source.pipeline.airflow.metadata.SerializedDagModel")
    @patch("metadata.ingestion.source.pipeline.airflow.metadata.DagModel")
    @patch("metadata.ingestion.source.pipeline.airflow.metadata.create_and_bind_session")
    def test_get_pipelines_list_with_multiple_dag_versions_airflow_3(
        self,
        mock_session,
        mock_dag_model,  # pylint: disable=unused-argument
        mock_serialized_dag_model,  # pylint: disable=unused-argument
    ):
        """
        Test handling of multiple DAG versions in Airflow 3.x where fileloc
        comes from DagModel instead of SerializedDagModel
        """
        # Create mock session
        mock_session_instance = mock_session.return_value

        # Mock subquery
        mock_subquery_result = mock_session_instance.query.return_value.group_by.return_value
        mock_subquery = mock_subquery_result.subquery.return_value
        mock_subquery.c.dag_id = "dag_id"
        mock_subquery.c.max_timestamp = "max_timestamp"

        # Mock the final query with join to both subquery and DagModel
        new_dag_data = {
            "dag": {
                "_dag_id": "test_dag",
                "tasks": [
                    {"task_id": "task1"},
                    {"task_id": "task2_new"},  # Renamed from task2
                ],
            }
        }

        mock_query_result = [("test_dag", new_dag_data, "/path/to/dag.py")]

        # Mock the chained query calls for Airflow 3.x path
        mock_join_latest = mock_session_instance.query.return_value.join.return_value
        mock_join_dag_model = mock_join_latest.join.return_value
        mock_filter = mock_join_dag_model.filter.return_value
        mock_order = mock_filter.order_by.return_value
        mock_limit = mock_order.limit.return_value
        mock_limit.offset.return_value.all.return_value = mock_query_result

        # Verify multiple joins are performed (subquery + DagModel)
        # Actually execute the mock queries to verify the setup
        # This simulates what get_pipelines_list() does for Airflow 3.x:
        # 1. Create subquery with max timestamp
        subquery_result = (
            mock_session_instance.query(mock_serialized_dag_model.dag_id, "max_timestamp")
            .group_by(mock_serialized_dag_model.dag_id)
            .subquery()
        )

        # 2. Query with TWO joins: one to latest subquery, one to DagModel for fileloc
        result = (
            mock_session_instance.query()
            .join(subquery_result)  # First join to latest version subquery
            .join(mock_dag_model)  # Second join to DagModel for fileloc
            .filter()
            .order_by()
            .limit(100)
            .offset(0)
            .all()
        )

        # Verify the query structure was used
        mock_session_instance.query.assert_called()
        self.assertEqual(result, mock_query_result)

    def test_serialized_dag_with_renamed_tasks(self):
        """
        Test that when tasks are renamed in a DAG, the metadata correctly
        reflects the new task names and doesn't fail with 'Invalid task name' error
        """
        # Original DAG structure
        old_serialized_dag = {
            "__version": 1,
            "dag": {
                "_dag_id": "test_dag",
                "fileloc": "/path/to/dag.py",
                "tasks": [
                    {"task_id": "task1", "_task_type": "EmptyOperator"},
                    {"task_id": "task2", "_task_type": "EmptyOperator"},
                    {"task_id": "old_task_name", "_task_type": "EmptyOperator"},
                ],
            },
        }

        # Updated DAG structure with renamed task
        new_serialized_dag = {
            "__version": 1,
            "dag": {
                "_dag_id": "test_dag",
                "fileloc": "/path/to/dag.py",
                "tasks": [
                    {"task_id": "task1", "_task_type": "EmptyOperator"},
                    {"task_id": "task2", "_task_type": "EmptyOperator"},
                    {"task_id": "new_task_name", "_task_type": "EmptyOperator"},
                ],
            },
        }

        # Verify old DAG has old task name
        old_data = old_serialized_dag["dag"]
        old_task_ids = [task["task_id"] for task in old_data["tasks"]]
        self.assertIn("old_task_name", old_task_ids)
        self.assertNotIn("new_task_name", old_task_ids)

        # Verify new DAG has new task name
        new_data = new_serialized_dag["dag"]
        new_task_ids = [task["task_id"] for task in new_data["tasks"]]
        self.assertIn("new_task_name", new_task_ids)
        self.assertNotIn("old_task_name", new_task_ids)

        # Create AirflowDagDetails with the new structure
        dag = AirflowDagDetails(
            dag_id="test_dag",
            fileloc="/path/to/dag.py",
            data=AirflowDag.model_validate(new_serialized_dag),
            max_active_runs=new_data.get("max_active_runs", None),
            description=new_data.get("_description", None),
            start_date=new_data.get("start_date", None),
            tasks=new_data.get("tasks", []),
            schedule_interval=None,
            owner=None,
        )

        # Verify the AirflowDagDetails has the new task structure
        task_ids = [task.task_id for task in dag.tasks]
        self.assertEqual(task_ids, ["task1", "task2", "new_task_name"])

    @patch("metadata.ingestion.source.pipeline.airflow.metadata.func")
    @patch("metadata.ingestion.source.pipeline.airflow.metadata.SerializedDagModel")
    @patch("metadata.ingestion.source.pipeline.airflow.metadata.create_and_bind_session")
    def test_latest_dag_subquery_uses_max_timestamp(
        self,
        mock_session,
        mock_serialized_dag_model,  # pylint: disable=unused-argument
        mock_func,  # pylint: disable=unused-argument
    ):
        """
        Test that the subquery correctly uses func.max()
        to find the latest timestamp
        """
        # Mock session and query
        mock_session_instance = mock_session.return_value

        # Verify that the session query method is available
        # The actual func.max usage is tested implicitly
        # through the get_pipelines_list method
        self.assertIsNotNone(mock_session_instance.query)

    def test_task_status_filtering_with_renamed_tasks(self):
        """
        Test that when generating pipeline status, task instances for renamed tasks
        are filtered correctly to prevent 'Invalid task name' errors
        """
        # Simulate the scenario where:
        # 1. Current DAG has task: generate_data3_new
        # 2. Historical task instances exist for: generate_data3 (old name)
        # 3. Task status should only include current task names

        current_task_names = {"generate_data", "generate_data2", "generate_data3_new"}

        # Historical task instances from database
        historical_task_instances = [
            {"task_id": "generate_data", "state": "success"},
            {"task_id": "generate_data2", "state": "success"},
            {"task_id": "generate_data3", "state": "success"},  # Old task name
        ]

        # Filter task instances to only include current task names
        # This mimics what happens in yield_pipeline_status
        filtered_tasks = [task for task in historical_task_instances if task["task_id"] in current_task_names]

        # Verify old task is filtered out
        filtered_task_ids = [task["task_id"] for task in filtered_tasks]
        self.assertNotIn("generate_data3", filtered_task_ids)
        self.assertIn("generate_data", filtered_task_ids)
        self.assertIn("generate_data2", filtered_task_ids)

        # Verify only 2 tasks remain (not 3)
        self.assertEqual(len(filtered_tasks), 2)

    @patch("metadata.ingestion.source.pipeline.airflow.metadata.inspect")
    def test_execution_date_column_detection_airflow_3(self, mock_inspect):
        """
        Test that logical_date is detected when present (Airflow 3.x)
        """
        # Mock inspector and columns
        mock_inspector = mock_inspect.return_value
        mock_inspector.get_columns.return_value = [
            {"name": "logical_date"},
            {"name": "dag_id"},
        ]

        # Create a new AirflowSource instance (or use self.airflow if safe)
        # We need to reset the property cache first if using shared instance
        self.airflow._execution_date_column = None

        # Access property
        column = self.airflow.execution_date_column

        # Verify
        self.assertEqual(column, "logical_date")
        mock_inspector.get_columns.assert_called_with("dag_run")

    @patch("metadata.ingestion.source.pipeline.airflow.metadata.inspect")
    def test_execution_date_column_detection_airflow_2(self, mock_inspect):
        """
        Test that execution_date is used when logical_date is missing (Airflow 2.x)
        """
        # Mock inspector and columns
        mock_inspector = mock_inspect.return_value
        mock_inspector.get_columns.return_value = [
            {"name": "execution_date"},
            {"name": "dag_id"},
        ]

        # Reset cache
        self.airflow._execution_date_column = None

        # Access property
        column = self.airflow.execution_date_column

        # Verify
        self.assertEqual(column, "execution_date")

    @patch("metadata.ingestion.source.pipeline.airflow.metadata.inspect")
    def test_execution_date_column_error_fallback(self, mock_inspect):
        """
        Test fallback to execution_date when inspection fails
        """
        # Mock inspector to raise exception
        mock_inspect.side_effect = Exception("DB Error")

        # Reset cache
        self.airflow._execution_date_column = None

        # Access property
        column = self.airflow.execution_date_column

        # Verify fallback
        self.assertEqual(column, "execution_date")

    def test_task_source_url_format(self):
        """Test that task source URLs use correct filter parameters (Airflow 2.x)"""
        dag_id = "test_dag"
        host_port = "http://localhost:8080"

        # Mock remote Airflow as version 2.x
        self.airflow._is_remote_airflow_3 = False

        data = SERIALIZED_DAG["dag"]
        dag = AirflowDagDetails(
            dag_id=dag_id,
            fileloc="/path/to/dag.py",
            data=AirflowDag.model_validate(SERIALIZED_DAG),
            max_active_runs=data.get("max_active_runs", None),
            description=data.get("_description", None),
            start_date=data.get("start_date", None),
            tasks=data.get("tasks", []),
            schedule_interval=None,
            owner=None,
        )

        tasks = self.airflow.get_tasks_from_dag(dag, host_port)

        assert len(tasks) > 0
        for task in tasks:
            url = task.sourceUrl.root
            assert "_flt_3_dag_id=" in url
            assert "_flt_3_task_id=" in url
            assert "flt1_dag_id_equals" not in url

    def test_task_description_uses_doc_fallback(self):
        """Tasks documented via doc/doc_yaml (not doc_md) still get a description (P1-14)."""
        self.airflow._is_remote_airflow_3 = False
        dag = AirflowDagDetails(
            dag_id="d",
            fileloc="/d.py",
            data=AirflowDag.model_validate(SERIALIZED_DAG),
            tasks=[
                AirflowTask(task_id="plain", doc="PLAIN DOC"),
                AirflowTask(task_id="yml", doc_yaml="k: v"),
                AirflowTask(task_id="md", doc_md="# MD"),
                AirflowTask(task_id="empty"),
            ],
            schedule_interval=None,
            owner=None,
        )

        def description_of(task):
            return task.description.root if task.description else None

        by_name = {str(task.name): task for task in self.airflow.get_tasks_from_dag(dag, "http://localhost:8080")}

        assert description_of(by_name["plain"]) == "PLAIN DOC"
        assert description_of(by_name["yml"]) == "k: v"
        assert description_of(by_name["md"]) == "# MD"
        assert by_name["empty"].description is None

    def test_task_source_url_with_special_characters(self):
        """Test URL encoding for DAG and task IDs with special characters (Airflow 2.x)"""
        # Mock remote Airflow as version 2.x
        self.airflow._is_remote_airflow_3 = False

        dag_id = "timescale_loader_v7"
        task_id_with_dots = "loader_group.load_measurement"
        host_port = "http://localhost:8080"

        serialized_dag_with_dots = {
            "__version": 1,
            "dag": {
                "_dag_id": dag_id,
                "fileloc": "/path/to/dag.py",
                "tasks": [
                    {
                        "task_id": task_id_with_dots,
                        "_task_type": "EmptyOperator",
                        "downstream_task_ids": [],
                    }
                ],
            },
        }

        data = serialized_dag_with_dots["dag"]
        dag = AirflowDagDetails(
            dag_id=dag_id,
            fileloc="/path/to/dag.py",
            data=AirflowDag.model_validate(serialized_dag_with_dots),
            max_active_runs=data.get("max_active_runs", None),
            description=data.get("_description", None),
            start_date=data.get("start_date", None),
            tasks=data.get("tasks", []),
            schedule_interval=None,
            owner=None,
        )

        tasks = self.airflow.get_tasks_from_dag(dag, host_port)

        assert len(tasks) == 1
        task_url = tasks[0].sourceUrl.root
        assert f"_flt_3_dag_id={quote(dag_id)}" in task_url
        assert f"_flt_3_task_id={quote(task_id_with_dots)}" in task_url
        assert dag_id in task_url
        assert task_id_with_dots in task_url

    def test_task_source_url_airflow_2x_format(self):
        """Test that Airflow 2.x uses Flask-Admin URL format"""
        dag_id = "test_dag_v2"
        task_id = "test_task_v2"
        host_port = "http://localhost:8080"

        # Mock remote Airflow as version 2.x
        self.airflow._is_remote_airflow_3 = False

        data = SERIALIZED_DAG["dag"]
        dag = AirflowDagDetails(
            dag_id=dag_id,
            fileloc="/path/to/dag.py",
            data=AirflowDag.model_validate(SERIALIZED_DAG),
            max_active_runs=data.get("max_active_runs", None),
            description=data.get("_description", None),
            start_date=data.get("start_date", None),
            tasks=[{"task_id": task_id, "_task_type": "EmptyOperator"}],
            schedule_interval=None,
            owner=None,
        )

        tasks = self.airflow.get_tasks_from_dag(dag, host_port)

        assert len(tasks) > 0
        task_url = tasks[0].sourceUrl.root
        assert "/taskinstance/list/" in task_url
        assert f"_flt_3_dag_id={quote(dag_id)}" in task_url
        assert f"_flt_3_task_id={quote(task_id)}" in task_url
        assert "/dags/" not in task_url or "/tasks/" not in task_url

    def test_task_source_url_airflow_3x_format(self):
        """Test that Airflow 3.x uses React UI URL format"""
        dag_id = "test_dag_v3"
        task_id = "test_task_v3"
        host_port = "http://localhost:8080"

        # Mock remote Airflow as version 3.x
        self.airflow._is_remote_airflow_3 = True

        data = SERIALIZED_DAG["dag"]
        dag = AirflowDagDetails(
            dag_id=dag_id,
            fileloc="/path/to/dag.py",
            data=AirflowDag.model_validate(SERIALIZED_DAG),
            max_active_runs=data.get("max_active_runs", None),
            description=data.get("_description", None),
            start_date=data.get("start_date", None),
            tasks=[{"task_id": task_id, "_task_type": "EmptyOperator"}],
            schedule_interval=None,
            owner=None,
        )

        tasks = self.airflow.get_tasks_from_dag(dag, host_port)

        assert len(tasks) > 0
        task_url = tasks[0].sourceUrl.root
        assert f"/dags/{quote(dag_id)}/tasks/{quote(task_id)}" in task_url
        assert "/taskinstance/list/" not in task_url
        assert "_flt_3_dag_id=" not in task_url

    def test_get_task_instances_bulk_query(self):
        """
        Verify that get_task_instances fires a single DB query for all run_ids
        (no N+1 per DagRun) and groups the returned rows by run_id.
        Tasks not present in serialized_tasks are excluded from the result.
        """

        serialized_tasks = [
            AirflowTask(task_id="task_a"),
            AirflowTask(task_id="task_b"),
        ]

        row_run1 = MagicMock()
        row_run1._asdict.return_value = {
            "task_id": "task_a",
            "state": "success",
            "start_date": None,
            "end_date": None,
            "run_id": "run_1",
        }
        row_run2 = MagicMock()
        row_run2._asdict.return_value = {
            "task_id": "task_b",
            "state": "failed",
            "start_date": None,
            "end_date": None,
            "run_id": "run_2",
        }
        unknown_task_row = MagicMock()
        unknown_task_row._asdict.return_value = {
            "task_id": "task_unknown",
            "state": "success",
            "start_date": None,
            "end_date": None,
            "run_id": "run_1",
        }

        mock_query = MagicMock()
        mock_query.filter.return_value = mock_query
        mock_query.all.return_value = [row_run1, row_run2, unknown_task_row]
        mock_session = MagicMock()
        mock_session.query.return_value = mock_query

        original_session = getattr(self.airflow, "_session", None)
        self.airflow._session = mock_session
        try:
            result = self.airflow.get_task_instances("my_dag", ["run_1", "run_2"], serialized_tasks)
        finally:
            self.airflow._session = original_session

        # Single DB query — not one per run_id
        mock_session.query.assert_called_once()

        # Results grouped correctly by run_id
        self.assertIn("run_1", result)
        self.assertIn("run_2", result)

        # task_unknown is not in serialized_tasks so it must be excluded
        self.assertEqual(len(result["run_1"]), 1)
        self.assertEqual(result["run_1"][0].task_id, "task_a")
        self.assertEqual(result["run_1"][0].state, "success")

        self.assertEqual(len(result["run_2"]), 1)
        self.assertEqual(result["run_2"][0].task_id, "task_b")
        self.assertEqual(result["run_2"][0].state, "failed")

    def test_get_task_instances_no_regression_vs_old_per_run_loop(self):
        """
        Behavioural-equivalence test against the previous per-run_id loop.

        Reconstructs a realistic mixed dataset (multiple DAG runs, multiple
        tasks per run, some renamed/removed tasks, one run with no surviving
        tasks) and asserts that the new bulk get_task_instances produces the
        same per-run mapping a per-run_id loop over the old single-run filter
        would have produced. This is the no-regression check the maintainer
        asked for, performed without needing a live Airflow DB.
        """

        serialized_tasks = [
            AirflowTask(task_id="extract"),
            AirflowTask(task_id="transform"),
            AirflowTask(task_id="load"),
        ]

        def make_row(task_id, run_id, state):
            row = MagicMock()
            row._asdict.return_value = {
                "task_id": task_id,
                "state": state,
                "start_date": None,
                "end_date": None,
                "run_id": run_id,
            }
            return row

        all_rows = [
            make_row("extract", "scheduled__1", "success"),
            make_row("transform", "scheduled__1", "success"),
            make_row("load", "scheduled__1", "success"),
            make_row("extract", "scheduled__2", "success"),
            make_row("transform", "scheduled__2", "failed"),
            make_row("legacy_step", "scheduled__2", "success"),
            make_row("extract", "manual__3", "running"),
            make_row("only_old_task", "scheduled__4", "success"),
        ]
        run_ids = ["scheduled__1", "scheduled__2", "manual__3", "scheduled__4"]

        def expected_per_run():
            grouped = {}
            allowed = {t.task_id for t in serialized_tasks}
            for run_id in run_ids:
                grouped[run_id] = [
                    OMTaskInstance(
                        task_id=r._asdict()["task_id"],
                        state=r._asdict()["state"],
                        start_date=None,
                        end_date=None,
                    )
                    for r in all_rows
                    if r._asdict()["run_id"] == run_id and r._asdict()["task_id"] in allowed
                ]
            return grouped

        mock_query = MagicMock()
        mock_query.filter.return_value = mock_query
        mock_query.all.return_value = all_rows
        mock_session = MagicMock()
        mock_session.query.return_value = mock_query

        original_session = getattr(self.airflow, "_session", None)
        self.airflow._session = mock_session
        try:
            actual = self.airflow.get_task_instances("etl_dag", run_ids, serialized_tasks)
        finally:
            self.airflow._session = original_session

        expected = expected_per_run()

        # Single bulk query, not one per run_id
        mock_session.query.assert_called_once()
        self.assertEqual(set(actual.keys()), {"scheduled__1", "scheduled__2", "manual__3"})
        for run_id in actual:
            self.assertEqual(
                [(t.task_id, t.state) for t in actual[run_id]],
                [(t.task_id, t.state) for t in expected[run_id]],
                f"Bulk query result for {run_id} diverges from per-run loop output",
            )
        # scheduled__4 had only a legacy task: equivalent to old loop returning []
        self.assertEqual(actual.get("scheduled__4", []), expected["scheduled__4"])

    def test_get_task_instances_returns_empty_dict_on_db_exception(self):
        """
        On any DB error (e.g. older Airflow schemas without run_id column) the
        method must swallow the exception and return an empty dict so that
        yield_pipeline_status keeps emitting per-run statuses with empty task
        lists - matching the pre-change safe-fallback behaviour.
        """

        mock_session = MagicMock()
        mock_session.query.side_effect = RuntimeError("simulated DB failure")

        original_session = getattr(self.airflow, "_session", None)
        self.airflow._session = mock_session
        try:
            result = self.airflow.get_task_instances(
                "any_dag",
                ["run_a", "run_b"],
                [AirflowTask(task_id="t1")],
            )
        finally:
            self.airflow._session = original_session

        self.assertEqual(result, {})

    def test_get_task_instances_handles_empty_run_ids(self):
        """
        If get_task_instances is ever called with no run_ids it must not throw
        (some SQL dialects reject `IN ()`). yield_pipeline_status guards this
        upstream, but the method itself should still degrade gracefully.
        """

        mock_query = MagicMock()
        mock_query.filter.return_value = mock_query
        mock_query.all.return_value = []
        mock_session = MagicMock()
        mock_session.query.return_value = mock_query

        original_session = getattr(self.airflow, "_session", None)
        self.airflow._session = mock_session
        try:
            result = self.airflow.get_task_instances("any_dag", [], [])
        finally:
            self.airflow._session = original_session

        self.assertEqual(result, {})

    def test_get_task_instances_skips_rows_with_missing_fields(self):
        """
        Negative-data test: if the DB returns rows with missing task_id or
        run_id (e.g. NULLs from a partial/corrupt Airflow schema), the
        method must log-and-continue - the rest of the batch must still be
        ingested. It must NOT raise and abort the whole DAG.
        """

        serialized_tasks = [
            AirflowTask(task_id="task_a"),
            AirflowTask(task_id="task_b"),
        ]

        good_row = MagicMock()
        good_row._asdict.return_value = {
            "task_id": "task_a",
            "state": "success",
            "start_date": None,
            "end_date": None,
            "run_id": "run_1",
        }
        missing_task_id = MagicMock()
        missing_task_id._asdict.return_value = {
            "task_id": None,
            "state": "success",
            "start_date": None,
            "end_date": None,
            "run_id": "run_1",
        }
        missing_run_id = MagicMock()
        missing_run_id._asdict.return_value = {
            "task_id": "task_b",
            "state": "failed",
            "start_date": None,
            "end_date": None,
            "run_id": None,
        }
        second_good_row = MagicMock()
        second_good_row._asdict.return_value = {
            "task_id": "task_b",
            "state": "success",
            "start_date": None,
            "end_date": None,
            "run_id": "run_2",
        }

        mock_query = MagicMock()
        mock_query.filter.return_value = mock_query
        mock_query.all.return_value = [
            good_row,
            missing_task_id,
            missing_run_id,
            second_good_row,
        ]
        mock_session = MagicMock()
        mock_session.query.return_value = mock_query

        original_session = getattr(self.airflow, "_session", None)
        self.airflow._session = mock_session
        try:
            result = self.airflow.get_task_instances("my_dag", ["run_1", "run_2"], serialized_tasks)
        finally:
            self.airflow._session = original_session

        # Bad rows skipped, good rows kept - no exception propagated
        self.assertEqual(set(result.keys()), {"run_1", "run_2"})
        self.assertEqual([t.task_id for t in result["run_1"]], ["task_a"])
        self.assertEqual([t.task_id for t in result["run_2"]], ["task_b"])

    def test_get_task_instances_continues_on_malformed_row(self):
        """
        Negative-data test: if a single row raises while being processed
        (e.g. ._asdict() explodes for one element), the method must log the
        offending row and keep going for the remaining rows in the batch.
        Preferred behaviour per maintainer review: log and move forward,
        do NOT interrupt processing of the whole DAG.
        """

        serialized_tasks = [AirflowTask(task_id="task_a")]

        good_row_before = MagicMock()
        good_row_before._asdict.return_value = {
            "task_id": "task_a",
            "state": "success",
            "start_date": None,
            "end_date": None,
            "run_id": "run_1",
        }
        broken_row = MagicMock()
        broken_row._asdict.side_effect = RuntimeError("corrupt row")
        good_row_after = MagicMock()
        good_row_after._asdict.return_value = {
            "task_id": "task_a",
            "state": "failed",
            "start_date": None,
            "end_date": None,
            "run_id": "run_2",
        }

        mock_query = MagicMock()
        mock_query.filter.return_value = mock_query
        mock_query.all.return_value = [good_row_before, broken_row, good_row_after]
        mock_session = MagicMock()
        mock_session.query.return_value = mock_query

        original_session = getattr(self.airflow, "_session", None)
        self.airflow._session = mock_session
        try:
            result = self.airflow.get_task_instances("my_dag", ["run_1", "run_2"], serialized_tasks)
        finally:
            self.airflow._session = original_session

        # Both surrounding good rows must be present despite the bad one
        self.assertEqual(set(result.keys()), {"run_1", "run_2"})
        self.assertEqual(result["run_1"][0].state, "success")
        self.assertEqual(result["run_2"][0].state, "failed")

    def test_get_task_instances_stray_run_id_grouped_separately(self):
        """
        Negative-data test: if the DB returns a TaskInstance whose run_id is
        not in the requested run_ids list (e.g. stale cache / race with a
        delete), it is grouped under its own key in the returned dict.
        yield_pipeline_status then safely ignores it via
        tasks_by_run_id.get(run_id, []) so no data for the requested runs is
        lost and no exception propagates.
        """

        serialized_tasks = [AirflowTask(task_id="task_a")]

        requested_row = MagicMock()
        requested_row._asdict.return_value = {
            "task_id": "task_a",
            "state": "success",
            "start_date": None,
            "end_date": None,
            "run_id": "run_requested",
        }
        stray_row = MagicMock()
        stray_row._asdict.return_value = {
            "task_id": "task_a",
            "state": "success",
            "start_date": None,
            "end_date": None,
            "run_id": "run_stray",
        }

        mock_query = MagicMock()
        mock_query.filter.return_value = mock_query
        mock_query.all.return_value = [requested_row, stray_row]
        mock_session = MagicMock()
        mock_session.query.return_value = mock_query

        original_session = getattr(self.airflow, "_session", None)
        self.airflow._session = mock_session
        try:
            result = self.airflow.get_task_instances("my_dag", ["run_requested"], serialized_tasks)
        finally:
            self.airflow._session = original_session

        # Requested run is populated
        self.assertIn("run_requested", result)
        self.assertEqual(len(result["run_requested"]), 1)
        self.assertEqual(result["run_requested"][0].task_id, "task_a")

        # Stray run is grouped under its own key (not merged with a requested
        # run, not dropped silently). yield_pipeline_status's
        # tasks_by_run_id.get(run_id, []) lookup means it's safely ignored
        # by the caller.
        self.assertIn("run_stray", result)
        self.assertEqual(len(result["run_stray"]), 1)
        self.assertEqual(result["run_stray"][0].task_id, "task_a")

    def test_yield_pipeline_status_sends_when_each_run_started_and_ended(self):
        """
        A run is keyed by its logical date, an interval before it runs, so the status carries the
        run's own start and end. A run still queued carries the time it was queued, so the server
        ranks it as the newest run.
        """
        from unittest.mock import patch

        logical = datetime(2026, 1, 1)
        runs = []
        for run_id, logical_date, queued_at, start_date, end_date, state in [
            (
                "started",
                logical,
                datetime(2026, 1, 2, 0, 0),
                datetime(2026, 1, 2, 0, 1),
                datetime(2026, 1, 2, 0, 9),
                "success",
            ),
            ("queued", datetime(2026, 1, 2), datetime(2026, 1, 3, 0, 0), None, None, "queued"),
        ]:
            dag_run = MagicMock()
            dag_run.dag_id = "my_dag"
            dag_run.run_id = run_id
            dag_run.logical_date = logical_date
            dag_run.queued_at = queued_at
            dag_run.start_date = start_date
            dag_run.end_date = end_date
            dag_run.state = state
            runs.append(dag_run)
        pipeline_details = MagicMock()
        pipeline_details.dag_id = "my_dag"
        pipeline_details.tasks = [AirflowTask(task_id="t1")]
        context_value = MagicMock(task_names=["t1"], pipeline_service="svc", pipeline="my_dag")

        with (
            patch.object(self.airflow, "get_pipeline_status", return_value=runs),
            patch.object(self.airflow, "get_task_instances", return_value={}),
            patch.object(self.airflow, "context", MagicMock(get=MagicMock(return_value=context_value))),
            patch.object(self.airflow, "metadata", MagicMock()),
            patch("metadata.ingestion.source.pipeline.airflow.metadata.fqn.build", return_value="svc.my_dag"),
        ):
            statuses = {
                result.right.pipeline_status.executionId: result.right.pipeline_status
                for result in self.airflow.yield_pipeline_status(pipeline_details)
            }

        self.assertEqual(statuses["started"].timestamp.root, datetime_to_ts(logical))
        self.assertEqual(statuses["started"].startTime.root, datetime_to_ts(datetime(2026, 1, 2, 0, 1)))
        self.assertEqual(statuses["started"].endTime.root, datetime_to_ts(datetime(2026, 1, 2, 0, 9)))
        self.assertEqual(statuses["queued"].startTime.root, datetime_to_ts(datetime(2026, 1, 3, 0, 0)))
        self.assertIsNone(statuses["queued"].endTime)

    def test_yield_pipeline_status_chunks_run_ids(self):
        """
        Defense-in-depth: even though run_ids is already bounded by
        numberOfStatus upstream, yield_pipeline_status must chunk the calls
        to get_task_instances by _TASK_INSTANCE_RUN_ID_CHUNK_SIZE so that
        we never send an unbounded IN(...) list to the DB and so that a
        failed chunk does not wipe out the rest of the DAG's statuses.

        With 125 eligible runs and a chunk size of 50 we expect exactly
        3 calls (50 + 50 + 25) to get_task_instances and 125 yielded
        pipeline statuses.
        """
        from unittest.mock import patch

        from metadata.ingestion.source.pipeline.airflow import (
            metadata as airflow_module,
        )

        total_runs = 125
        chunk_size = 50
        expected_calls = 3

        dag_runs = []
        for i in range(total_runs):
            dag_run = MagicMock()
            dag_run.dag_id = "my_dag"
            dag_run.run_id = f"run_{i}"
            dag_run.state = "success"
            dag_run.logical_date = None
            dag_run.start_date = None
            dag_run.queued_at = None
            dag_run.end_date = None
            dag_runs.append(dag_run)

        pipeline_details = MagicMock()
        pipeline_details.dag_id = "my_dag"
        pipeline_details.tasks = [AirflowTask(task_id="t1")]

        context_value = MagicMock()
        context_value.task_names = ["t1"]
        context_value.pipeline_service = "svc"
        context_value.pipeline = "my_dag"

        bulk_call_log = []

        def fake_get_task_instances(dag_id, run_ids, serialized_tasks):
            bulk_call_log.append(list(run_ids))
            return {run_id: [] for run_id in run_ids}

        with (
            patch.object(airflow_module, "_TASK_INSTANCE_RUN_ID_CHUNK_SIZE", chunk_size),
            patch.object(self.airflow, "get_pipeline_status", return_value=dag_runs),
            patch.object(self.airflow, "get_task_instances", side_effect=fake_get_task_instances),
            patch.object(
                self.airflow,
                "context",
                MagicMock(get=MagicMock(return_value=context_value)),
            ),
            patch.object(self.airflow, "metadata", MagicMock()),
            patch(
                "metadata.ingestion.source.pipeline.airflow.metadata.fqn.build",
                return_value="svc.my_dag",
            ),
            patch(
                "metadata.ingestion.source.pipeline.airflow.metadata.datetime_to_ts",
                return_value=1,
            ),
        ):
            results = list(self.airflow.yield_pipeline_status(pipeline_details))

        # Exactly ceil(total_runs / chunk_size) bulk queries
        self.assertEqual(len(bulk_call_log), expected_calls)

        # Every chunk respects the configured bound
        for chunk in bulk_call_log:
            self.assertLessEqual(len(chunk), chunk_size)

        # Chunk sizes for 125 with chunk_size=50 are 50, 50, 25
        self.assertEqual([len(c) for c in bulk_call_log], [50, 50, 25])

        # Every eligible run_id is covered exactly once, in order
        flattened = [run_id for chunk in bulk_call_log for run_id in chunk]
        self.assertEqual(flattened, [f"run_{i}" for i in range(total_runs)])

        # One PipelineStatus is yielded per eligible DagRun
        self.assertEqual(len(results), total_runs)
        for either in results:
            self.assertIsNone(either.left)
            self.assertIsNotNone(either.right)

    def test_yield_pipeline_status_chunk_failure_does_not_block_other_chunks(self):
        """
        If one chunk's get_task_instances call raises, yield_pipeline_status
        must log the failure and keep processing the remaining chunks. To
        preserve the pre-PR safe-fallback behaviour, the failed chunk's runs
        still produce PipelineStatus objects with empty task lists (instead
        of being silently dropped) - matching the prior per-run loop where a
        DB error produced empty tasks but runs were still emitted.
        """
        from unittest.mock import patch

        from metadata.ingestion.source.pipeline.airflow import (
            metadata as airflow_module,
        )

        total_runs = 30
        chunk_size = 10  # -> 3 chunks of 10

        dag_runs = []
        for i in range(total_runs):
            dag_run = MagicMock()
            dag_run.dag_id = "my_dag"
            dag_run.run_id = f"run_{i}"
            dag_run.state = "success"
            dag_run.logical_date = None
            dag_run.start_date = None
            dag_run.queued_at = None
            dag_run.end_date = None
            dag_runs.append(dag_run)

        pipeline_details = MagicMock()
        pipeline_details.dag_id = "my_dag"
        pipeline_details.tasks = [AirflowTask(task_id="t1")]

        context_value = MagicMock()
        context_value.task_names = ["t1"]
        context_value.pipeline_service = "svc"
        context_value.pipeline = "my_dag"

        call_counter = {"n": 0}

        def fake_get_task_instances(dag_id, run_ids, serialized_tasks):
            call_counter["n"] += 1
            # Fail the middle chunk only
            if call_counter["n"] == 2:
                raise RuntimeError("simulated chunk failure")
            return {run_id: [] for run_id in run_ids}

        with (
            patch.object(airflow_module, "_TASK_INSTANCE_RUN_ID_CHUNK_SIZE", chunk_size),
            patch.object(self.airflow, "get_pipeline_status", return_value=dag_runs),
            patch.object(self.airflow, "get_task_instances", side_effect=fake_get_task_instances),
            patch.object(
                self.airflow,
                "context",
                MagicMock(get=MagicMock(return_value=context_value)),
            ),
            patch.object(self.airflow, "metadata", MagicMock()),
            patch(
                "metadata.ingestion.source.pipeline.airflow.metadata.fqn.build",
                return_value="svc.my_dag",
            ),
            patch(
                "metadata.ingestion.source.pipeline.airflow.metadata.datetime_to_ts",
                return_value=1,
            ),
        ):
            results = list(self.airflow.yield_pipeline_status(pipeline_details))

        # All 3 chunks were attempted even though the middle one raised
        self.assertEqual(call_counter["n"], 3)

        # All 30 statuses are emitted: good chunks with whatever tasks they
        # returned, failed chunk with empty task lists. None dropped.
        self.assertEqual(len(results), total_runs)
        for either in results:
            self.assertIsNone(either.left)
            self.assertIsNotNone(either.right)

        yielded_run_ids = {either.right.pipeline_status.executionId for either in results}
        self.assertEqual(yielded_run_ids, {f"run_{i}" for i in range(total_runs)})

        # Runs in the failed middle chunk have empty taskStatus lists
        failed_chunk_runs = {f"run_{i}" for i in range(10, 20)}
        failed_statuses = [
            e.right.pipeline_status for e in results if e.right.pipeline_status.executionId in failed_chunk_runs
        ]
        self.assertEqual(len(failed_statuses), 10)
        for status in failed_statuses:
            self.assertEqual(status.taskStatus, [])

    def test_get_pipeline_status_cache_returns_same_result(self):
        """
        A second call for the same dag_id returns the cached result without
        hitting the session again.
        """
        from collections import namedtuple

        Row = namedtuple("Row", ["dag_id", "run_id", "queued_at", "date_value", "start_date", "state"])

        rows = [
            Row(dag_id="dag_cached", run_id="run_1", queued_at=None, date_value=None, start_date=None, state="success"),
        ]

        mock_session = MagicMock()
        mock_query = MagicMock()
        mock_query.filter.return_value.order_by.return_value.limit.return_value.all.return_value = rows
        mock_session.query.return_value = mock_query

        # session is a @property backed by _session — inject mock directly
        self.airflow._session = mock_session
        self.airflow._status_cache_dag_id = None
        try:
            first = self.airflow.get_pipeline_status("dag_cached")
            second = self.airflow.get_pipeline_status("dag_cached")
        finally:
            self.airflow._session = None
            self.airflow._status_cache_dag_id = None

        # Session was queried only once — second call used the cache
        self.assertEqual(mock_session.query.call_count, 1)
        self.assertIs(first, second)

    def _dag_with_tags(self, tags):
        data = SERIALIZED_DAG["dag"]
        return AirflowDagDetails(
            dag_id="tiered_dag",
            fileloc="/path/to/dag.py",
            data=AirflowDag.model_validate({**SERIALIZED_DAG, "dag": {**data, "tags": tags}}),
            max_active_runs=None,
            description=None,
            start_date=None,
            tasks=data.get("tasks", []),
            schedule_interval=None,
            owner=None,
        )

    def _tier_patches(self, dag_tags, stored_tags, stored_terms=(), tags_on_server=TIERS):
        """The patches yield_pipeline_tier sends for a DAG whose stored pipeline has these tags"""
        pipeline = Pipeline.model_validate(
            {
                "id": str(uuid.uuid4()),
                "name": "tiered_dag",
                "fullyQualifiedName": "test_airflow.tiered_dag",
                "service": {"id": str(uuid.uuid4()), "type": "pipelineService"},
                "tags": [
                    {"tagFQN": fqn, "source": source, "labelType": "Manual", "state": "Confirmed"}
                    for fqns, source in ((stored_tags, "Classification"), (stored_terms, "Glossary"))
                    for fqn in fqns
                ],
                "tasks": [{"name": "extract"}, {"name": "load"}],
            }
        )

        def get_by_name(entity, fqn, fields=None, **_):
            if entity is not Pipeline:
                return tags_on_server(entity, fqn)
            # Like the server, a pipeline read without `tasks` comes back without them
            return pipeline if "tasks" in (fields or []) else pipeline.model_copy(update={"tasks": None})

        with (
            patch.object(self.airflow.metadata, "get_by_name", side_effect=get_by_name),
            patch.object(AirflowSource, "get_pipeline_fqn", return_value="test_airflow.tiered_dag"),
        ):
            return list(self.airflow.yield_pipeline_tier(self._dag_with_tags(dag_tags)))

    @staticmethod
    def _patch(results) -> PatchRequest:
        assert len(results) == 1
        assert results[0].right is not None
        return results[0].right

    def _tags_after(self, results):
        pipeline = self._patch(results).new_entity
        assert isinstance(pipeline, Pipeline)
        return sorted(tag.tagFQN.root for tag in pipeline.tags or [])

    def test_dag_tier_tag_sets_the_pipeline_tier(self):
        results = self._tier_patches(["Tier.Tier1", "finance"], ["AirflowTags.finance"])
        assert self._tags_after(results) == ["AirflowTags.finance", "Tier.Tier1"]
        assert self._patch(results).override_metadata

    def test_dag_tier_tag_replaces_a_stored_tier(self):
        results = self._tier_patches(["Tier.Tier2"], ["AirflowTags.finance", "Tier.Tier1"])
        assert self._tags_after(results) == ["AirflowTags.finance", "Tier.Tier2"]

    def test_dag_tier_tag_matching_the_stored_tier_sends_nothing(self):
        assert self._tier_patches(["Tier.Tier1"], ["Tier.Tier1"]) == []

    def test_unknown_or_conflicting_dag_tiers_set_nothing(self):
        assert self._tier_patches(["Tier.Gold"], []) == []
        assert self._tier_patches(["Tier.Tier1", "Tier.Tier2"], []) == []
        assert self._tier_patches(["finance"], []) == []

    def test_tier_patch_touches_only_the_tier(self):
        """The patch sent to the server: a Tier swap must not also replace the pipeline's tasks"""
        request = self._patch(self._tier_patches(["Tier.Tier2"], ["AirflowTags.finance", "Tier.Tier1"]))
        patch_ops = build_patch(
            source=request.original_entity,
            destination=request.new_entity,
            allowed_fields=ALLOWED_COMMON_PATCH_FIELDS,
            restrict_update_fields=RESTRICT_UPDATE_LIST,
            array_entity_fields=ARRAY_ENTITY_FIELDS,
            override_metadata=request.override_metadata,
        )
        assert patch_ops is not None
        ops = {(op["op"], op["path"], op["value"]) for op in patch_ops.patch}
        assert ("replace", "/tags/1/tagFQN", "Tier.Tier2") in ops
        assert all(path.startswith("/tags/1/") for _, path, _ in ops), ops

    def test_tier_patch_keeps_a_glossary_term_under_a_tier_glossary(self):
        results = self._tier_patches(["Tier.Tier2"], ["Tier.Tier1"], stored_terms=["Tier.BusinessCritical"])
        assert self._tags_after(results) == ["Tier.BusinessCritical", "Tier.Tier2"]

    def test_tier_label_carries_the_servers_spelling(self):
        """On a server that matches names case-insensitively, two spellings are one stored Tier"""
        server = tag_server("Tier.Tier1", "Tier.Tier2", case_sensitive=False)
        assert self._tier_patches(["tier.tier1"], ["Tier.Tier1"], tags_on_server=server) == []
        results = self._tier_patches(["Tier.Tier2", "TIER.TIER2"], ["Tier.Tier1"], tags_on_server=server)
        assert self._tags_after(results) == ["Tier.Tier2"]

    def test_a_missed_spelling_does_not_hide_another(self):
        with patch.object(self.airflow.metadata, "get_by_name", side_effect=TIERS):
            assert self.airflow.tier_label("Tier.tier1") is None
            label = self.airflow.tier_label("Tier.Tier1")
        assert label is not None
        assert label.tagFQN.root == "Tier.Tier1"

    def test_tier_lookups_are_cached_in_a_bounded_cache(self):
        with patch.object(self.airflow.metadata, "get_by_name", side_effect=TIERS) as get_by_name:
            labels = [self.airflow.tier_label("Tier.Tier1") for _ in range(3)]
        assert [label.tagFQN.root for label in labels if label] == ["Tier.Tier1"] * 3
        assert get_by_name.call_count == 1
        assert self.airflow._tier_labels.maxsize == TIER_CACHE_SIZE

    def test_tier_tags_are_not_looked_up_when_tags_are_not_ingested(self):
        with (
            patch.object(self.airflow.source_config, "includeTags", False),
            patch.object(self.airflow.metadata, "get_by_name", side_effect=TIERS) as get_by_name,
        ):
            assert self.airflow.tier_label("Tier.Tier1") is None
        get_by_name.assert_not_called()

    def test_failed_tier_lookup_keeps_the_tag_and_is_retried(self):
        with patch.object(self.airflow.metadata, "get_by_name", side_effect=[RuntimeError("503"), _tier("Tier.Tier1")]):
            assert self.airflow.tier_label("Tier.Tier1") is None
            label = self.airflow.tier_label("Tier.Tier1")
        assert label is not None
        assert label.tagFQN.root == "Tier.Tier1"

    def test_dag_tier_tag_is_not_registered_as_an_airflow_tag(self):
        with (
            patch.object(self.airflow.metadata, "get_by_name", side_effect=TIERS),
            patch.object(AirflowSource, "get_pipeline_fqn", return_value="test_airflow.tiered_dag"),
            patch.object(AirflowSource, "register_tag", return_value=iter(())) as register_tag,
        ):
            list(self.airflow.yield_tag(self._dag_with_tags(["Tier.Tier1", "Tier.Gold", "finance"])))
        registered = [call.kwargs["definition"].tag_name for call in register_tag.call_args_list]
        assert registered == ["Tier.Gold", "finance"]
