"""
Implemetation for the redshift system metrics source
"""

from pydantic import TypeAdapter
from sqlalchemy.orm import Session

from metadata.generated.schema.entity.data.table import SystemProfile
from metadata.ingestion.source.database.redshift.connection import (
    get_redshift_instance_type,
)
from metadata.ingestion.source.database.redshift.models import RedshiftInstanceType
from metadata.ingestion.source.database.redshift.queries import (
    REDSHIFT_SYSTEM_METRICS_QUERY_MAP,
)
from metadata.profiler.metrics.system.dml_operation import DatabaseDMLOperations
from metadata.profiler.metrics.system.system import (
    CacheProvider,
    SystemMetricsComputer,
    SystemMetricsWindow,
    register_system_metrics,
)
from metadata.profiler.orm.registry import PythonDialects
from metadata.profiler.processor.runner import QueryRunner
from metadata.utils.logger import profiler_logger
from metadata.utils.profiler_utils import QueryResult
from metadata.utils.time_utils import datetime_to_timestamp

logger = profiler_logger()


@register_system_metrics(PythonDialects.Redshift)
class RedshiftSystemMetricsComputer(SystemMetricsComputer, CacheProvider):
    """Redshift system metrics source class"""

    def __init__(
        self,
        session: Session,
        runner: QueryRunner,
        window: SystemMetricsWindow,
    ):
        self.session = session
        self.window = window
        self.table = runner.table_name
        self.database = runner.session.get_bind().url.database
        self.schema = runner.schema_name
        self.engine = runner.session.get_bind()

        self.redshift_instance_type = get_redshift_instance_type(self.engine)

    def get_inserts(self) -> list[SystemProfile]:
        queries = self.get_or_update_cache(
            f"{self.database}.{self.schema}.{DatabaseDMLOperations.INSERT.value}",
            self._get_queries,
            operation=DatabaseDMLOperations.INSERT,
            database=self.database,
            schema=self.schema,
        )
        return get_metric_result(queries, self.table)

    def get_deletes(self) -> list[SystemProfile]:
        queries = self.get_or_update_cache(
            f"{self.database}.{self.schema}.{DatabaseDMLOperations.DELETE.value}",
            self._get_queries,
            operation=DatabaseDMLOperations.DELETE,
            database=self.database,
            schema=self.schema,
        )
        return get_metric_result(queries, self.table)

    def get_updates(self) -> list[SystemProfile]:
        queries = self.get_or_update_cache(
            f"{self.database}.{self.schema}.{DatabaseDMLOperations.UPDATE.value}",
            self._get_queries,
            operation=DatabaseDMLOperations.UPDATE,
            database=self.database,
            schema=self.schema,
        )
        return get_metric_result(queries, self.table)

    def _history_filter(self, column: str) -> str:
        return (
            f"{column} >= TIMESTAMP '{self.window.start:%Y-%m-%d} 00:00:00' "
            f"AND {column} < TIMESTAMP '{self.window.end:%Y-%m-%d} 00:00:00'"
        )

    def _get_queries(self, database: str, schema: str, operation: DatabaseDMLOperations) -> list[QueryResult]:
        provisioned = self.redshift_instance_type == RedshiftInstanceType.PROVISIONED
        query_id = "query" if provisioned else "query_id"
        alias, join_type, condition = {
            DatabaseDMLOperations.INSERT: ("si", "LEFT", f"sd.{query_id} is null"),
            DatabaseDMLOperations.DELETE: ("sd", "RIGHT", f"si.{query_id} is null"),
            DatabaseDMLOperations.UPDATE: ("si", "INNER", f"sd.{query_id} is not null"),
        }[operation]
        query = REDSHIFT_SYSTEM_METRICS_QUERY_MAP[self.redshift_instance_type].format(
            alias=alias,
            join_type=join_type,
            condition=condition,
            database=database,
            schema=schema,
            history_filter=self._history_filter("starttime" if provisioned else f"{alias}.start_time"),
        )
        return self._get_query_results(self.session, query, operation.value)


def get_metric_result(ddls: list[QueryResult], table_name: str) -> list[SystemProfile]:
    """Given query results, return the metric result

    Args:
        ddls (List[QueryResult]): list of query results
        table_name (str): table name

    Returns:
        List:
    """
    return TypeAdapter(list[SystemProfile]).validate_python(
        [
            {
                "timestamp": datetime_to_timestamp(ddl.start_time, milliseconds=True),
                "operation": ddl.query_type,
                "rowsAffected": ddl.rows,
            }
            for ddl in ddls
            if ddl.table_name == table_name
        ]
    )
