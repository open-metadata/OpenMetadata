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
Snowflake models
"""

import urllib
from collections.abc import Generator
from datetime import datetime
from typing import TYPE_CHECKING, Any

if TYPE_CHECKING:
    from metadata.profiler.metrics.system.system import SystemMetricsWindow

from pydantic import BaseModel, ConfigDict, Field, TypeAdapter, field_validator
from requests.utils import quote  # pyright: ignore[reportPrivateImportUsage]
from sqlalchemy import text
from sqlalchemy.orm import Session

from metadata.generated.schema.entity.data.storedProcedure import Language
from metadata.generated.schema.entity.data.table import TableType
from metadata.generated.schema.entity.services.connections.database.snowflakeConnection import (
    SnowflakeConnection,
)
from metadata.ingestion.source.database.snowflake.identifiers import (
    quote_account_usage_schema,
)
from metadata.ingestion.source.database.snowflake.queries import (
    SNOWFLAKE_DYNAMIC_TABLE_REFRESH_HISTORY_QUERY,
    SNOWFLAKE_QUERY_LOG_QUERY,
    build_batched_dynamic_table_refresh_history_query,
    build_batched_query_log_query,
)
from metadata.profiler.metrics.system.dml_operation import DatabaseDMLOperations
from metadata.utils.dict import ExtendedDict
from metadata.utils.logger import ingestion_logger
from metadata.utils.profiler_utils import QueryResult

logger = ingestion_logger()

STORED_PROC_LANGUAGE_MAP = {
    "PYTHON": Language.Python,
    "SQL": Language.SQL,
    "JAVA": Language.Java,
    "JAVASCRIPT": Language.JavaScript,
}


class SnowflakeStoredProcedure(BaseModel):
    """Snowflake stored procedure list query results"""

    name: str = Field(..., alias="NAME")
    owner: str | None = Field(None, alias="OWNER")
    language: str = Field(..., alias="LANGUAGE")
    definition: str | None = Field(None, alias="DEFINITION")
    signature: str | None = Field(None, alias="SIGNATURE", description="Used to build the source URL")
    comment: str | None = Field(None, alias="COMMENT")
    procedure_type: str | None = Field(None, alias="PROCEDURE_TYPE")

    # Update the signature to clean it up on read
    @field_validator("signature")
    def clean_signature(  # pylint: disable=no-self-argument
        cls,  # noqa: N805
        signature,
    ) -> str | None:
        """
        pylint: keeping the approach from pydantic docs

        A signature may look like `(TABLE_NAME VARCHAR, NAME VARCHAR)`
        We want it to keep only `(VARCHAR, VARCHAR).

        This is needed to build the source URL of the procedure, so we'll
        directly parse the quoted signature
        """
        try:
            clean_signature = signature.replace("(", "").replace(")", "")
            if not clean_signature:
                # If removing the () leaves us with nothing, then just return the parenthesis
                return "()"

            signature_list = clean_signature.split(",")
            clean_signature_list = [elem.split(" ")[-1] for elem in signature_list]

            return f"({quote(', '.join(clean_signature_list))})"
        except Exception as exc:
            logger.warning(f"Error cleaning up Stored Procedure signature - [{exc}]")
            return signature

    def unquote_signature(self) -> str | None:
        return urllib.parse.unquote(self.signature) if self.signature else "()"


class SnowflakeStage(BaseModel):
    """Snowflake stage metadata from SHOW STAGES"""

    name: str
    database_name: str
    schema_name: str
    url: str | None = None
    type_: str
    cloud: str | None = None
    comment: str | None = None
    owner: str | None = None


class SnowflakeTable(BaseModel):
    """Models the items returned from the Table, View, Stream and Stage Queries used to get the entities to process.
    :name: Holds the table/view/stream/stage name.
    :deleted: Holds either a datetime if the table was deleted or None.
    """

    name: str
    deleted: datetime | None = None
    type_: TableType | None = None


class SnowflakeTableList(BaseModel):
    """Understands how to return the deleted and not deleted tables/views/streams from a given list."""

    tables: list[SnowflakeTable]

    def get_deleted(self) -> list[SnowflakeTable]:
        return [table for table in self.tables if table.deleted]

    def get_not_deleted(self) -> list[SnowflakeTable]:
        return [table for table in self.tables if not table.deleted]


class SnowflakeQueryLogEntry(BaseModel):
    """Entry for a Snowflake query log at SNOWFLAKE.ACCOUNT_USAGE.QUERY_HISTORY
    More info at: https://docs.snowflake.com/en/sql-reference/account-usage/query_history
    """

    query_id: str
    database_name: str | None = None
    schema_name: str | None = None
    query_type: str
    start_time: datetime
    query_text: str | None = None
    rows_inserted: int | None = None
    rows_updated: int | None = None
    rows_deleted: int | None = None

    @staticmethod
    def get_for_table(session: Session, tablename: str, service_connection_config: SnowflakeConnection):
        rows = session.execute(
            text(
                SNOWFLAKE_QUERY_LOG_QUERY.format(
                    account_usage_schema=quote_account_usage_schema(service_connection_config.accountUsageSchema),
                    tablename=tablename,  # type: ignore
                    insert=DatabaseDMLOperations.INSERT.value,
                    update=DatabaseDMLOperations.UPDATE.value,
                    delete=DatabaseDMLOperations.DELETE.value,
                    merge=DatabaseDMLOperations.MERGE.value,
                )
            )
        )
        return TypeAdapter(list[SnowflakeQueryLogEntry]).validate_python(
            [ExtendedDict(r._asdict()).lower_case_keys() for r in rows]
        )

    @staticmethod
    def stream_for_tables(
        session: Session,
        table_names: list[str],
        service_connection_config: SnowflakeConnection,
        window: "SystemMetricsWindow",
    ) -> Generator["SnowflakeQueryLogEntry", None, None]:
        """Yield the DML of any of `table_names` one row at a time. A busy account logs
        millions of DML per day with arbitrarily long QUERY_TEXT, so the rows are never
        materialized together: the connector downloads result chunks as they are consumed."""
        rows = session.execute(
            text(
                build_batched_query_log_query(
                    account_usage_schema=quote_account_usage_schema(service_connection_config.accountUsageSchema),
                    table_names=table_names,
                    window=window,
                )
            )
        )
        try:
            for row in rows:
                yield SnowflakeQueryLogEntry.model_validate(ExtendedDict(row._asdict()).lower_case_keys())
        finally:
            rows.close()


class SnowflakeQueryResult(QueryResult):
    """Snowflake system metric query result"""

    rows_inserted: int | None = None
    rows_updated: int | None = None
    rows_deleted: int | None = None


class AccessHistoryRow(BaseModel):
    """One row from SNOWFLAKE_ACCESS_HISTORY_LINEAGE — a directed table edge
    with pre-aggregated column pairs (VARIANT) and a representative query text."""

    model_config = ConfigDict(extra="ignore")

    downstream_table: str | None = None
    upstream_table: str | None = None
    column_pairs: Any | None = None
    query_text: str | None = None


class CopyHistoryRow(BaseModel):
    """One row from SNOWFLAKE_COPY_HISTORY_LINEAGE — a stage→table load event."""

    model_config = ConfigDict(extra="ignore")

    downstream_database: str | None = None
    downstream_schema: str | None = None
    downstream_table: str | None = None
    stage_location: str | None = None


class SnowflakeDynamicTableRefreshEntry(BaseModel):
    """Entry for a Snowflake dynamic table refresh from DYNAMIC_TABLE_REFRESH_HISTORY
    More info at: https://docs.snowflake.com/en/sql-reference/functions/dynamic_table_refresh_history
    """

    database_name: str | None = None
    schema_name: str | None = None
    table_name: str
    start_time: datetime
    rows_inserted: int | None = None
    rows_updated: int | None = None
    rows_deleted: int | None = None

    @staticmethod
    def get_for_table(session: Session, tablename: str, service_connection_config: SnowflakeConnection):
        rows = session.execute(
            text(
                SNOWFLAKE_DYNAMIC_TABLE_REFRESH_HISTORY_QUERY.format(
                    account_usage_schema=quote_account_usage_schema(service_connection_config.accountUsageSchema),
                    tablename=tablename,
                )
            )
        )
        return TypeAdapter(list[SnowflakeDynamicTableRefreshEntry]).validate_python(
            [ExtendedDict(r._asdict()).lower_case_keys() for r in rows]
        )

    @staticmethod
    def stream_for_tables(
        session: Session,
        table_names: list[str],
        service_connection_config: SnowflakeConnection,
        window: "SystemMetricsWindow",
    ) -> Generator["SnowflakeDynamicTableRefreshEntry", None, None]:
        """Yield the refreshes of any of the dynamic tables named in `table_names`."""
        rows = session.execute(
            text(
                build_batched_dynamic_table_refresh_history_query(
                    account_usage_schema=quote_account_usage_schema(service_connection_config.accountUsageSchema),
                    table_names=table_names,
                    window=window,
                )
            )
        )
        try:
            for row in rows:
                yield SnowflakeDynamicTableRefreshEntry.model_validate(ExtendedDict(row._asdict()).lower_case_keys())
        finally:
            rows.close()
