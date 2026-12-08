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

"""Extract bounded, verified Snowflake modification observations from history."""

import re
from collections.abc import Mapping, Sequence
from datetime import datetime
from functools import lru_cache
from typing import Annotated, Any

from pydantic import AwareDatetime, BaseModel, Field, Json, StrictInt, ValidationError
from sqlalchemy import text
from sqlalchemy.engine import Connection, Engine
from sqlalchemy.exc import SQLAlchemyError

from metadata.ingestion.source.database.snowflake.identifiers import quote_account_usage_schema, quote_identifier
from metadata.ingestion.source.database.snowflake.queries import _snowflake_string_literal
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

HISTORY_LOOKBACK_DAYS = 7
MAX_HISTORY_ROWS = 10_000
MAX_TRANSACTION_DESCRIPTIONS = 500
TRANSACTION_CACHE_SIZE = 512
_DATA_QUERY_TYPES = frozenset({"INSERT", "UPDATE", "DELETE", "MERGE"})
_COLUMN_QUERY_TYPES = frozenset({"ALTER", "ALTER_TABLE", "ALTER_TABLE_ADD_COLUMN", "ALTER_TABLE_DROP_COLUMN"})
_TransactionId = Annotated[StrictInt, Field(ge=-(2**63), le=2**63 - 1)]


class _ModifiedObject(BaseModel):
    object_domain: str = Field(alias="objectDomain")
    object_id: StrictInt = Field(alias="objectId")

    def is_table(self, table_id: int) -> bool:
        return self.object_domain.casefold() == "table" and self.object_id == table_id


class _DdlObject(BaseModel):
    object_domain: str | None = Field(default=None, alias="objectDomain")
    object_id: StrictInt | None = Field(default=None, alias="objectId")
    operation_type: str | None = Field(default=None, alias="operationType")
    properties: dict[str, Any] = Field(default_factory=dict)

    def changes_columns(self, table_id: int) -> bool:
        if self.object_domain != "Table" or self.object_id != table_id or self.operation_type != "ALTER":
            return False
        columns = self.properties.get("columns")
        if isinstance(columns, dict):
            return any(
                isinstance(name, str) and name not in ("", "TRUNCATED") and _changed_column(value)
                for name, value in columns.items()
            )
        if isinstance(columns, list):
            return any(
                _changed_column(value) and value.get("objectName") not in (None, "", "TRUNCATED") for value in columns
            )
        return False


def _changed_column(column: object) -> bool:
    if not isinstance(column, dict) or column.get("subOperationType") not in {"ADD", "DROP"}:
        return False
    column_id = column.get("objectId")
    if isinstance(column_id, dict):
        column_id = column_id.get("value")
    return isinstance(column_id, int) and not isinstance(column_id, bool) and column_id > 0


class _HistoryEvent(BaseModel):
    table_name: str
    table_id: Annotated[StrictInt, Field(gt=0)]
    source_created_at: AwareDatetime | None = None
    current_created_at: AwareDatetime | None = None
    query_id: str
    query_type: str
    query_text: str | None = None
    execution_status: str
    start_time: AwareDatetime
    end_time: AwareDatetime
    transaction_id: _TransactionId | None = None
    rows_inserted: int | None = None
    rows_updated: int | None = None
    rows_deleted: int | None = None
    objects_modified: Json[list[_ModifiedObject] | None] | list[_ModifiedObject] | None = None
    object_modified_by_ddl: Json[_DdlObject | None] | _DdlObject | None = None

    def is_data_change(self) -> bool:
        modified = self.objects_modified or []
        return (
            self.query_type in _DATA_QUERY_TYPES
            and self.transaction_id not in (None, 0)
            and sum(value or 0 for value in (self.rows_inserted, self.rows_updated, self.rows_deleted)) > 0
            and len(modified) == 1
            and modified[0].is_table(self.table_id)
        )

    def is_structural_change(self) -> bool:
        query_text = self.query_text or ""
        return (
            self.query_type in _COLUMN_QUERY_TYPES
            and bool(query_text.strip())
            and re.search(r"\bIF\b", query_text, flags=re.IGNORECASE) is None
            and self.object_modified_by_ddl is not None
            and self.object_modified_by_ddl.changes_columns(self.table_id)
        )


class _TransactionDescription(BaseModel):
    id: _TransactionId
    state: str
    ended_on: AwareDatetime | None = None


def get_lifecycle_history_query(account_usage_schema: str, database_name: str, schema_name: str) -> str:
    """Resolve history targets by physical identity, rather than query session context."""
    account_usage = quote_account_usage_schema(account_usage_schema)
    return f"""
SELECT
    t.TABLE_NAME AS "table_name",
    t.TABLE_ID AS "table_id",
    t.CREATED AS "source_created_at",
    current_tables.CREATED AS "current_created_at",
    q.QUERY_ID AS "query_id",
    q.QUERY_TYPE AS "query_type",
    q.QUERY_TEXT AS "query_text",
    q.EXECUTION_STATUS AS "execution_status",
    q.START_TIME AS "start_time",
    q.END_TIME AS "end_time",
    q.TRANSACTION_ID AS "transaction_id",
    q.ROWS_INSERTED AS "rows_inserted",
    q.ROWS_UPDATED AS "rows_updated",
    q.ROWS_DELETED AS "rows_deleted",
    a.OBJECTS_MODIFIED AS "objects_modified",
    a.OBJECT_MODIFIED_BY_DDL AS "object_modified_by_ddl"
FROM {account_usage}.ACCESS_HISTORY a
JOIN {account_usage}.QUERY_HISTORY q ON q.QUERY_ID = a.QUERY_ID
JOIN {account_usage}.TABLES t ON (
    (ARRAY_SIZE(a.OBJECTS_MODIFIED) = 1
        AND TRY_TO_NUMBER(a.OBJECTS_MODIFIED[0]:objectId::STRING) = t.TABLE_ID)
    OR TRY_TO_NUMBER(a.OBJECT_MODIFIED_BY_DDL:objectId::STRING) = t.TABLE_ID
)
JOIN {quote_identifier(database_name)}.INFORMATION_SCHEMA.TABLES current_tables ON
    t.TABLE_CATALOG = current_tables.TABLE_CATALOG
    AND t.TABLE_SCHEMA = current_tables.TABLE_SCHEMA
    AND t.TABLE_NAME = current_tables.TABLE_NAME
    AND t.CREATED = current_tables.CREATED
WHERE t.TABLE_CATALOG = {_snowflake_string_literal(database_name)}
    AND t.TABLE_SCHEMA = {_snowflake_string_literal(schema_name)}
    AND t.DELETED IS NULL
    AND t.TABLE_TYPE = 'BASE TABLE'
    AND a.QUERY_START_TIME >= DATEADD(day, -{HISTORY_LOOKBACK_DAYS}, CURRENT_TIMESTAMP())
    AND q.START_TIME >= DATEADD(day, -{HISTORY_LOOKBACK_DAYS}, CURRENT_TIMESTAMP())
    AND UPPER(q.EXECUTION_STATUS) = 'SUCCESS'
    AND q.QUERY_TYPE IN ('INSERT', 'UPDATE', 'DELETE', 'MERGE', 'ALTER', 'ALTER_TABLE', 'ALTER_TABLE_ADD_COLUMN', 'ALTER_TABLE_DROP_COLUMN')
ORDER BY q.END_TIME DESC, q.QUERY_ID, t.TABLE_ID
LIMIT {MAX_HISTORY_ROWS + 1}
"""


def read_updated_at(
    engine: Engine, account_usage_schema: str, database_name: str, schema_name: str
) -> dict[str, datetime]:
    """Return latest verified observations; unavailable history supplies no update."""
    query = get_lifecycle_history_query(account_usage_schema, database_name, schema_name)
    try:
        with engine.connect() as connection:
            result = connection.execute(text(query))
            try:
                rows = result.mappings().fetchmany(MAX_HISTORY_ROWS + 1)
            finally:
                result.close()
            if len(rows) > MAX_HISTORY_ROWS:
                logger.warning(
                    "Snowflake lifecycle history exceeded %s rows for %s.%s; updates omitted",
                    MAX_HISTORY_ROWS,
                    database_name,
                    schema_name,
                )
                return {}
            return _verified_updates(connection=connection, rows=rows)
    except SQLAlchemyError as exc:
        logger.warning(
            "Snowflake lifecycle history unavailable for %s.%s; updates omitted: %s", database_name, schema_name, exc
        )
        return {}


def _verified_updates(connection: Connection, rows: Sequence[Mapping[str, Any]]) -> dict[str, datetime]:
    descriptions = 0
    unavailable = 0
    invalid = 0
    exhausted = False

    @lru_cache(maxsize=TRANSACTION_CACHE_SIZE)
    def committed_at(transaction_id: int) -> datetime | None:
        nonlocal descriptions, unavailable, exhausted
        if descriptions >= MAX_TRANSACTION_DESCRIPTIONS:
            exhausted = True
            return None
        descriptions += 1
        try:
            result = connection.execute(text(f"DESCRIBE TRANSACTION {transaction_id}"))
            try:
                row = result.mappings().first()
            finally:
                result.close()
            if row is None:
                unavailable += 1
                return None
            transaction = _TransactionDescription.model_validate(row)
        except (SQLAlchemyError, ValidationError):
            unavailable += 1
            return None
        if transaction.id == transaction_id and transaction.state == "committed":
            return transaction.ended_on
        return None

    updates: dict[str, datetime] = {}
    for row in rows:
        try:
            event = _HistoryEvent.model_validate(row)
        except ValidationError:
            invalid += 1
            continue
        if event.execution_status.casefold() != "success" or event.end_time < event.start_time:
            continue
        if (
            event.source_created_at is None
            or event.current_created_at is None
            or event.source_created_at != event.current_created_at
            or event.start_time < event.source_created_at
        ):
            continue
        updated_at = None
        if event.is_structural_change():
            updated_at = event.end_time
        if event.is_data_change() and event.transaction_id is not None:
            updated_at = committed_at(event.transaction_id)
        if updated_at is not None and updated_at >= event.start_time:
            previous = updates.get(event.table_name)
            if previous is None or updated_at > previous:
                updates[event.table_name] = updated_at
    if unavailable or invalid or exhausted:
        logger.warning(
            "Snowflake lifecycle history omitted unverified observations: %s unavailable transactions, %s invalid records, transaction budget exhausted=%s",
            unavailable,
            invalid,
            exhausted,
        )
    return updates
