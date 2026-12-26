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
Interfaces with database for all database engine
supporting sqlalchemy abstraction layer
"""

from typing import cast

from sqlalchemy import Column as SAColumn
from sqlalchemy import inspect, select
from sqlalchemy.orm.util import AliasedClass
from sqlalchemy.sql.selectable import FromClause

from metadata.data_quality.builders.validator_builder import (
    SourceType,
    ValidatorBuilder,
)
from metadata.data_quality.interface.test_suite_interface import TestSuiteInterface
from metadata.data_quality.processor.test_case_runner import TestDefinition
from metadata.generated.schema.entity.data.table import Column, Table
from metadata.generated.schema.entity.services.databaseService import DatabaseConnection
from metadata.generated.schema.tests.testCase import TestCase
from metadata.generated.schema.tests.testDefinition import EntityType
from metadata.ingestion.connections.session import create_and_bind_session
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.mixins.sqalchemy.sqa_mixin import SQAInterfaceMixin
from metadata.profiler.orm.converter.base import resolve_om_column
from metadata.profiler.processor.runner import QueryRunner
from metadata.sampler.sampler_interface import SamplerInterface
from metadata.sampler.sqlalchemy.sampler import ORIGINAL_COLUMN_NAME, original_column_name
from metadata.utils.constants import TEN_MIN
from metadata.utils.entity_link import get_decoded_column
from metadata.utils.fqn import quote_name, split_raw_name, unquote_name
from metadata.utils.logger import test_suite_logger
from metadata.utils.ssl_manager import get_ssl_connection
from metadata.utils.timeout import cls_timeout

logger = test_suite_logger()


class SQATestSuiteInterface(SQAInterfaceMixin, TestSuiteInterface):
    """
    Sequential interface protocol for testSuite and Profiler. This class
    implements specific operations needed to run profiler and test suite workflow
    against a SQAlchemy source.
    """

    def __init__(
        self,
        service_connection_config: DatabaseConnection,
        ometa_client: OpenMetadata,
        sampler: SamplerInterface,
        table_entity: Table = None,
        **kwargs,
    ):
        super().__init__(service_connection_config, ometa_client, sampler, table_entity, **kwargs)
        self.source_type = SourceType.SQL
        self.create_session()

        (
            self.table_sample_query,
            self.table_sample_config,
            self.table_partition_config,
        ) = self._get_table_config()

        self._runner = self._create_runner()

    supports_nested_columns = False

    def _nested_column(self, column: Column) -> SAColumn:
        raise NotImplementedError

    def _with_nested_column(
        self, dataset: type | AliasedClass | FromClause, leaf: Column, required_columns: list[str] | None = None
    ):
        """Project the requested leaf from the sampled STRUCT."""
        selectable = inspect(dataset, raiseerr=True).selectable
        path = model_str(leaf.name)
        segments = split_raw_name(path)
        root = unquote_name(segments[0])
        for parent in selectable.c:
            if original_column_name(parent) == root:
                if parent.name != root:
                    segments[0] = quote_name(parent.name)
                    leaf = leaf.model_copy(update={"name": type(leaf.name)(root=".".join(segments))})
                break
        column = self._nested_column(leaf)
        column.table = selectable
        alias = "_om_nested_0"
        names = {name.casefold() for name in list(selectable.c.keys())}
        names.update(col.name.casefold() for col in selectable.c)
        while alias in names:
            alias += "_"

        def project(columns):
            projected = select(*columns, column.label(alias)).select_from(selectable).subquery()
            for source, target in zip(columns, projected.c, strict=False):
                if ORIGINAL_COLUMN_NAME in getattr(source, "info", {}):
                    target.info[ORIGINAL_COLUMN_NAME] = source.info[ORIGINAL_COLUMN_NAME]
            cast("SAColumn", projected.c[alias]).info = {**column.info, "om_nested_path": path}
            return projected

        # Catalog columns unrelated to the metric may no longer exist in the warehouse.
        required = {get_decoded_column(name) for name in required_columns or []}
        metric = project([col for col in selectable.c if original_column_name(col) in required])
        cast("SAColumn", metric.c[alias]).info["om_failed_row_projection"] = lambda: project(selectable.c)
        return metric, alias

    def _runner_for_test(self, test_case: TestCase, entity_type: str) -> QueryRunner:
        if entity_type != EntityType.COLUMN.value or self.table_entity is None or not self.table_entity.columns:
            return self.runner
        path = get_decoded_column(test_case.entityLink.root)
        resolved = resolve_om_column(self.table_entity, path)
        if resolved is None:
            raise ValueError(f"Cannot find column {path}")

        dataset = self.runner.dataset
        if resolved.depth:
            if not self.supports_nested_columns or resolved.nested_projection is None:
                raise ValueError(f"Nested column {path} is not supported for {self.table_entity.serviceType}")
            column_path = tuple(unquote_name(part) for part in split_raw_name(resolved.nested_projection))
            leaf = resolved.column.model_copy(
                update={"name": type(resolved.column.name)(root=resolved.nested_projection)}
            )
            required_columns = list(test_case.dimensionColumns or [])
            required_columns.extend(
                param.value
                for param in test_case.parameterValues or []
                if param.name in {"latitudeColumnName", "longitudeColumnName"} and param.value
            )
            dataset, column_name = self._with_nested_column(dataset, leaf, required_columns)
        else:
            column_name = model_str(resolved.column.name)
            column_path = (column_name,)
        # Timeout wrappers bind to the runner that owns the query dataset.
        runner = self._create_runner(dataset)
        runner.test_column_name = column_name
        runner.test_column_path = column_path
        if test_case.dimensionColumns:
            decoded_dimensions = {get_decoded_column(name) for name in test_case.dimensionColumns}
            runner.dimension_names = {
                col.name: original_column_name(col)
                for col in inspect(dataset, raiseerr=True).c
                if "om_nested_path" not in getattr(col, "info", {}) and original_column_name(col) in decoded_dimensions
            }
        return runner

    def create_session(self):
        self.session = create_and_bind_session(get_ssl_connection(self.service_connection_config))

    @property
    def dataset(self) -> type | AliasedClass:
        """_summary_

        Returns:
            Union[type, AliasedClass]: _description_
        """
        if not self.sampler:
            raise RuntimeError("You must create a sampler first `<instance>.create_sampler(...)`.")

        return self.sampler.get_dataset()

    @property
    def runner(self) -> QueryRunner:
        """getter method for the QueryRunner object

        Returns:
            QueryRunner: runner object
        """
        return self._runner

    def _create_runner(self, dataset: type | AliasedClass | FromClause | None = None) -> QueryRunner:
        """Create a QueryRunner Instance"""

        return cls_timeout(TEN_MIN)(
            QueryRunner(
                session=self.session,
                dataset=self.dataset if dataset is None else dataset,
                raw_dataset=self.sampler.raw_dataset,
                partition_details=self.table_partition_config,
                profile_sample_query=self.table_sample_query,
            )
        )

    def _get_validator_builder(self, test_case: TestCase, entity_type: str) -> ValidatorBuilder:
        test_definition = self.ometa_client.get_by_name(
            entity=TestDefinition,
            fqn=test_case.testDefinition.fullyQualifiedName,
        )
        if test_definition is None:
            raise ValueError(f"Cannot find TestDefinition for test case {test_case.fullyQualifiedName}")

        return self.validator_builder_class(
            runner=self._runner_for_test(test_case, entity_type),
            test_case=test_case,
            test_definition=test_definition,
            entity_type=entity_type,
            source_type=self.source_type,
        )
