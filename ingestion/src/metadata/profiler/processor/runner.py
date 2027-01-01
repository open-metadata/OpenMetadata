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
Module in charge of running the queries against
the session.

This is useful to centralise the running logic
and manage behavior such as timeouts.
"""

from collections.abc import Callable, Iterator
from typing import TYPE_CHECKING, Any

from sqlalchemy import Table, inspect, text
from sqlalchemy.orm import Query, Session
from sqlalchemy.sql.elements import ColumnClause
from sqlalchemy.sql.visitors import replacement_traverse

from metadata.utils.helpers import is_safe_sql_query
from metadata.utils.logger import query_runner_logger
from metadata.utils.sqa_utils import (
    get_query_filter_for_runner,
    get_query_group_by_for_runner,
)

if TYPE_CHECKING:
    from pandas import DataFrame
    from sqlalchemy.orm.util import AliasedClass
    from sqlalchemy.sql.selectable import FromClause

    from metadata.generated.schema.entity.data.table import Table as CatalogTable

logger = query_runner_logger()


class PandasRunner:
    """
    Runner for pandas-based data quality tests.

    This class is not a list subclass. It implements __iter__ and __call__ to
    maintain backwards compatibility with existing validators that iterate over
    self.runner as if it were a List[DataFrame]; indexing, slicing and other
    list methods are not supported. It also provides access to the raw
    (unpartitioned, unsampled) dataset via the raw_dataset property.

    Usage:
        - for df in self.runner, self.runner() - works (backwards compatible)
        - self.runner.dataset - returns the processed dataset (same as iterating)
        - self.runner.raw_dataset - returns the raw, unpartitioned/unsampled dataset
    """

    def __init__(
        self,
        dataset: Callable[[], Iterator["DataFrame"]],
        raw_dataset: Callable[[], Iterator["DataFrame"]],
        table_entity: "CatalogTable | None" = None,
    ):
        """Initialize the PandasRunner.

        Args:
            dataset: The processed dataset (may be partitioned/sampled)
            raw_dataset: The raw dataset (unpartitioned, unsampled)
        """
        self.table_entity = table_entity
        self._dataset = dataset
        self._raw_dataset = raw_dataset

    def __call__(self) -> Iterator["DataFrame"]:
        return self._dataset()

    def __iter__(self):
        return iter(self._dataset())

    @property
    def dataset(self) -> Iterator["DataFrame"]:
        """Get the processed dataset (may be partitioned/sampled).

        Returns an iterator over the dataframes, equivalent to calling
        the runner, for API consistency with QueryRunner.
        """
        return self._dataset()

    @property
    def raw_dataset(self) -> Iterator["DataFrame"]:
        """Get the raw dataset (unpartitioned and unsampled)"""
        return self._raw_dataset()

    @classmethod
    def from_dataframe(cls, df: "DataFrame") -> "PandasRunner":
        """Create a PandasRunner from a single DataFrame.

        Args:
            df: The DataFrame to wrap
        Returns:
            A PandasRunner instance
        """
        return cls(
            dataset=lambda: iter((df,)),
            raw_dataset=lambda: iter((df,)),
        )


class QueryRunner:
    """
    Handles the query runs and returns the results
    to the caller.

    The goal of this class is abstract a bit
    how to get the query results. Moreover,
    we can then wrap it up with a timeout
    to make sure that methods executed from this class
    won't take more than X seconds to execute.
    """

    def __init__(
        self,
        session: Session,
        dataset: "type | AliasedClass | FromClause",
        raw_dataset: Table,
        partition_details: dict | None = None,
        profile_sample_query: str | None = None,
    ):
        self._session = session
        self._dataset = dataset
        self.dimension_names: dict[str, str] = {}
        self.test_column_name: str | None = None
        self.test_column_path: tuple[str, ...] | None = None
        self.partition_details = partition_details
        self.profile_sample_query = profile_sample_query
        self.raw_dataset = raw_dataset

    @property
    def table(self) -> Table:
        """Backward compatibility table attribute access"""
        return self.raw_dataset

    @property
    def dataset(self):
        """Dataset attribute access"""
        return self._dataset

    @dataset.setter
    def dataset(self, dataset):
        self._dataset = dataset

    @property
    def _physical_table(self) -> Table:
        return getattr(self.raw_dataset, "__table__", self.raw_dataset)

    @property
    def table_name(self):
        """Table name attribute access"""
        return self._physical_table.name

    def get_table_reference(self) -> str:
        """Logical SQL reference to the unsampled physical table on the execution bind.

        ADR:2026-10-30-rule-library-uses-runner-physical-table
        """
        table = self._physical_table
        if not isinstance(table, Table):
            raise ValueError("Rule Library SQL requires a physical SQLAlchemy Table in raw_dataset")  # noqa: TRY004

        connection = self.session.connection()
        reference = str(
            table.compile(
                dialect=connection.dialect,
                schema_translate_map=connection.get_execution_options().get("schema_translate_map") or {},
                render_schema_translate=True,
                compile_kwargs={"asfrom": True},
            )
        )
        # TextClause's final compilation applies DBAPI percent escaping; keep this fragment logical.
        if connection.dialect.paramstyle in {"format", "pyformat"}:
            reference = reference.replace("%%", "%")
        return reference

    @property
    def schema_name(self):
        """Schema name attribute access"""
        return self._physical_table.schema

    @property
    def session(self):
        """Table name attribute access"""
        return self._session

    @property
    def dialect(self) -> str:
        """Dialect attribute access"""
        return self._session.get_bind().dialect.name

    def _build_query(self, *entities, **kwargs) -> Query:
        """Build query object

        Args:
            *entities: entities to select
            **kwargs: kwargs to pass to the query
        """
        return self._session.query(*entities, **kwargs)

    def _select_from_sample(self, *entities, **kwargs):
        """This method will use the sample data
        and the partitioning logic if available otherwise it will use the raw table.

        Args:
            *entities: entities to select
            **kwargs: kwargs to pass to the query
        """
        filter_ = get_query_filter_for_runner(kwargs)
        group_by_ = get_query_group_by_for_runner(kwargs)

        entities = tuple(self._resolve_sample_entity(entity) for entity in entities)
        query = self._build_query(*entities, **kwargs).select_from(self._dataset)  # type: ignore

        if filter_ is not None:
            query = query.filter(filter_)

        if group_by_ is not None:
            query = query.group_by(*group_by_)

        return query

    def _resolve_sample_entity(self, entity):
        """Bind unbound metric columns to the sampled dataset's column collection."""
        inspected = inspect(self._dataset, raiseerr=True)
        selectable = getattr(inspected, "selectable", None)
        dataset_columns: list[Any] = []
        for collection in (
            getattr(inspected, "c", None),
            getattr(selectable, "c", None),
        ):
            if collection is not None:
                dataset_columns.extend(collection)
        columns_by_name = {column.name: column for column in dataset_columns}
        columns_by_key = {column.key: column for column in dataset_columns}

        def replace(element, **kw: Any):
            if not isinstance(element, ColumnClause) or element.table is not None:
                return None
            resolved_column = columns_by_key.get(element.name)
            if resolved_column is not None:
                return resolved_column
            return columns_by_name.get(element.name)

        return replacement_traverse(entity, {}, replace)

    def _select_from_dataset(self, dataset: type, *entities, **kwargs):
        """This method will use the sample data
        and the partitioning logic if available otherwise it will use the raw table.

        Args:
            *entities: entities to select
            **kwargs: kwargs to pass to the query
        """
        filter_ = get_query_filter_for_runner(kwargs)
        group_by_ = get_query_group_by_for_runner(kwargs)

        query = self._build_query(*entities, **kwargs).select_from(dataset)

        if filter_ is not None:
            query = query.filter(filter_)

        if group_by_ is not None:
            query = query.group_by(*group_by_)

        return query

    def _select_from_user_query(self, *entities, **kwargs):
        """Use the user query to select data from the table

        Args:
            *entities: entities to select
            **kwargs: kwargs to pass to the query
        """
        if not self.profile_sample_query or not is_safe_sql_query(self.profile_sample_query):
            raise RuntimeError("SQL expression is not safe")

        filter_ = get_query_filter_for_runner(kwargs)
        group_by_ = get_query_group_by_for_runner(kwargs)
        user_query = text(self.profile_sample_query).columns(*self._physical_table.c).subquery()

        query = self._build_query(*entities, **kwargs).select_from(user_query)

        if filter_ is not None:
            query = query.filter(filter_)

        if group_by_ is not None:
            query = query.group_by(*group_by_)

        return query

    def select_first_from_table(self, *entities, **kwargs):
        """Select first row from the table. This method will use the raw table and
        omit any sampling or partitioning logic.

        Args:
            *entities: entities to select
            **kwargs: kwargs to pass to the query
        """
        filter_ = get_query_filter_for_runner(kwargs)
        group_by_ = get_query_group_by_for_runner(kwargs)

        if self.profile_sample_query:
            return self._select_from_user_query(*entities, **kwargs).first()
        query = self._build_query(*entities, **kwargs).select_from(self.table)

        if filter_ is not None:
            query = query.filter(filter_)

        if group_by_ is not None:
            query = query.group_by(*group_by_)

        return query.first()

    def select_all_from_table(self, *entities, **kwargs):
        """Select all rows from the table. This method will use the raw table and
        omit any sampling or partitioning logic.

        Args:
            *entities: entities to select
            **kwargs: kwargs to pass to the query
        """
        filter_ = get_query_filter_for_runner(kwargs)
        group_by_ = get_query_group_by_for_runner(kwargs)

        if self.profile_sample_query:
            return self._select_from_user_query(*entities, **kwargs).all()

        query = self._build_query(*entities, **kwargs).select_from(self.table)

        if filter_ is not None:
            query = query.filter(filter_)

        if group_by_ is not None:
            query = query.group_by(*group_by_)

        return query.all()

    def select_first_from_sample(self, *entities, **kwargs):
        """Select first row from the sample data. This method will use the sample data
        and the partitioning logic if available otherwise it will use the raw table.

        Args:
            *entities: entities to select
            **kwargs: kwargs to pass to the query
        """
        return self._select_from_sample(*entities, **kwargs).first()

    def select_all_from_sample(self, *entities, **kwargs):
        """Select all rows from the sample data. This method will use the sample data
        and the partitioning logic if available otherwise it will use the raw table.

        Args:
            *entities: entities to select
            **kwargs: kwargs to pass to the query
        """
        return self._select_from_sample(*entities, **kwargs).all()

    def yield_from_sample(self, *entities, **kwargs):
        """Yield rows from the sample data

        Args:
            *entities: entities to select
            **kwargs: kwargs to pass to the query
        """
        result = self._session.execute(self._select_from_sample(*entities, **kwargs))
        while True:
            rows = result.fetchmany(1000)
            if not rows:
                break
            yield from rows

    def dispatch_query_select_first(self, *entities, **kwargs):
        """Alias for `select_first_from_sample`.
        Note: Kept for backward compatibility

        Args:
            *entities: entities to select
            **kwargs: kwargs to pass to the query
        """
        return self.select_first_from_sample(*entities, **kwargs)

    @staticmethod
    def select_first_from_query(query: Query):
        """Given a query object, return the first row

        Args:
            query (Query): query object
        """
        return query.first()

    @staticmethod
    def select_all_from_query(query: Query):
        """Given a query object, return all the rows

        Args:
            query (Query): query object
        """
        return query.all()
