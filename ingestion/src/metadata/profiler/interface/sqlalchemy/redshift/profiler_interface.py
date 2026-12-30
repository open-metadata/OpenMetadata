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

from collections.abc import Iterable
from typing import TYPE_CHECKING, cast

from metadata.generated.schema.entity.data.table import SystemProfile
from metadata.profiler.interface.sqlalchemy.profiler_interface import (
    SQAProfilerInterface,
)
from metadata.profiler.metrics.system.system import System
from metadata.profiler.processor.runner import QueryRunner
from metadata.utils.logger import profiler_interface_registry_logger

if TYPE_CHECKING:
    from metadata.profiler.metrics.system.redshift.system import (
        RedshiftSystemMetricsComputer,
    )

logger = profiler_interface_registry_logger()


class RedshiftProfilerInterface(SQAProfilerInterface):
    """Redshift profiler interface"""

    def _compute_system_metrics(
        self,
        metrics: type[System],
        runner: QueryRunner,
        *args,
        **kwargs,
    ) -> Iterable[SystemProfile]:
        logger.debug(f"Computing {metrics.name()} metric for {runner.table_name}")
        computer = cast("type[RedshiftSystemMetricsComputer]", self.system_metrics_class)
        instance = computer(
            session=runner.session,
            runner=runner,
            window=self.system_metrics_window,
        )
        return instance.get_system_metrics()
