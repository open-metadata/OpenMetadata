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
SQA validator for column value to be at expected location test case
"""

from collections.abc import Iterator
from typing import cast

from metadata.data_quality.validations.column.base.columnValuesToBeAtExpectedLocation import (
    BaseColumnValuesToBeAtExpectedLocationValidator,
)
from metadata.data_quality.validations.mixins.sqa_validator_mixin import (
    SQAValidatorMixin,
)
from metadata.profiler.processor.runner import QueryRunner
from metadata.utils.logger import test_suite_logger

logger = test_suite_logger()


class ColumnValuesToBeAtExpectedLocationValidator(BaseColumnValuesToBeAtExpectedLocationValidator, SQAValidatorMixin):
    """Validator for column value to be at expected location test case"""

    def _fetch_data(self, columns: list[str]) -> Iterator:
        """Fetch data from the runner object"""
        self.runner = cast(QueryRunner, self.runner)  # noqa: TC006
        reference = self._reference_name
        names = list(dict.fromkeys(columns))
        selected = [self.get_column() if name == reference else self.get_column(name) for name in names]
        # SQL aliases are local to the sample. The location check indexes by the configured names.
        for row in self.runner.yield_from_sample(*selected):
            yield dict(zip(names, row, strict=True))
