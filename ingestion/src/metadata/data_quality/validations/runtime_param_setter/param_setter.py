#  Copyright 2024 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Module that defines the RuntimeParameterSetter class."""

from abc import ABC, abstractmethod

from pydantic import BaseModel
from sqlalchemy import literal

from metadata.generated.schema.entity.data.table import Table
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.utils.logger import test_suite_logger

logger = test_suite_logger()


def _compile_with_literals(clause, dialect) -> str:
    """Inline the values. Some dialects escape `%` as `%%` for their driver, but this SQL runs without parameters."""
    compiled = str(clause.compile(dialect=dialect, compile_kwargs={"literal_binds": True}))
    doubles_percents = "%%" in str(literal("%").compile(dialect=dialect, compile_kwargs={"literal_binds": True}))
    return compiled.replace("%%", "%") if doubles_percents else compiled


class RuntimeParameterSetter(ABC):
    """
    Set runtime parameters for a test case. This can be useful for resolving parameters based on the
    state of OpenMetadata entities.
    You can see an example implementation in `TableDiffParamsSetter`.
    """

    def __init__(
        self,
        ometa_client: OpenMetadata,
        service_connection_config,
        table_entity: Table,
        sampler,
    ):
        self.ometa_client = ometa_client
        self.service_connection_config = service_connection_config
        self.table_entity = table_entity
        self.sampler = sampler

    @abstractmethod
    def get_parameters(self, test_case) -> BaseModel:
        raise NotImplementedError

    def compile_partition_filter(self, use_dialect: bool = True) -> str:
        """Render the sampler's partition filter as SQL, in its dialect when `use_dialect`.

        A dialect that cannot render it falls back to the default one.
        """
        where_clause = self.sampler.get_partitioned_query().whereclause
        compiled = None
        if use_dialect:
            try:
                compiled = _compile_with_literals(where_clause, self.sampler.connection.dialect)
            except Exception as exc:
                logger.warning(
                    "Could not compile the partition filter for %s in its dialect, using the default one: %s",
                    model_str(self.table_entity.fullyQualifiedName),
                    exc,
                )
        return compiled or _compile_with_literals(where_clause, None)
