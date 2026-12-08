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
Pinecone test suite interface.

Data quality tests run over the same bounded read of a namespace as the profiler. A row
count does not need that read: Pinecone's namespace statistics hold the exact count, so the
row-count tests answer from them and say they measured the whole namespace.
"""

from __future__ import annotations

from typing import TYPE_CHECKING

from metadata.data_quality.interface.pandas.pandas_test_suite_interface import (
    PandasTestSuiteInterface,
)
from metadata.data_quality.validations.table.pandas.tableRowCountToBeBetween import (
    TableRowCountToBeBetweenValidator,
)
from metadata.data_quality.validations.table.pandas.tableRowCountToEqual import (
    TableRowCountToEqualValidator,
)
from metadata.profiler.metrics.registry import Metrics
from metadata.profiler.processor.runner import PandasRunner

if TYPE_CHECKING:
    from metadata.data_quality.builders.validator_builder import ValidatorBuilder
    from metadata.generated.schema.tests.testCase import TestCase
    from metadata.sampler.pandas.pinecone.sampler import PineconeSampler


class NamespaceRunner(PandasRunner):
    """The read of a namespace, together with the namespace's record count from Pinecone's statistics."""

    def __init__(self, *args, record_count: int | None, **kwargs) -> None:
        super().__init__(*args, **kwargs)
        self.record_count = record_count


NAMESPACE_COUNT_SCOPE = "Evaluated on the whole namespace, whose record count comes from Pinecone's statistics."


class NamespaceRowCount:
    """Answers the row count from the namespace's statistics rather than from the records read."""

    # The count is the namespace's, not the read's, so the result records no sample.
    BYPASSES_SAMPLER = True

    def evaluation_scope_sentence(self) -> str:
        """Say where the count comes from; the base wording for a bypassed sampler is about SQL."""
        return NAMESPACE_COUNT_SCOPE

    def _run_results(self, metric: Metrics) -> int | None:
        record_count = getattr(self.runner, "record_count", None)  # pyright: ignore[reportAttributeAccessIssue]
        if metric == Metrics.rowCount and record_count is not None:
            return record_count
        return super()._run_results(metric)  # pyright: ignore[reportAttributeAccessIssue]


class NamespaceRowCountToBeBetweenValidator(NamespaceRowCount, TableRowCountToBeBetweenValidator):
    """tableRowCountToBeBetween over the namespace's record count."""


class NamespaceRowCountToEqualValidator(NamespaceRowCount, TableRowCountToEqualValidator):
    """tableRowCountToEqual over the namespace's record count."""


NAMESPACE_VALIDATORS = {
    TableRowCountToBeBetweenValidator: NamespaceRowCountToBeBetweenValidator,
    TableRowCountToEqualValidator: NamespaceRowCountToEqualValidator,
}


class PineconeTestSuiteInterface(PandasTestSuiteInterface):
    """Runs data quality tests on a Pinecone namespace."""

    sampler: PineconeSampler

    def __init__(self, *args, **kwargs) -> None:
        super().__init__(*args, **kwargs)
        stats = self.sampler.namespace_stats()
        self._runner = NamespaceRunner(
            dataset=self.sampler.get_dataset(),
            raw_dataset=self.sampler.raw_dataset,
            record_count=stats.record_count if stats else None,
        )

    def _get_validator_builder(self, test_case: TestCase, entity_type: str) -> ValidatorBuilder:
        builder = super()._get_validator_builder(test_case, entity_type)
        namespace_validator = NAMESPACE_VALIDATORS.get(builder.validator_cls)
        if namespace_validator is not None:
            builder.validator_cls = namespace_validator
            builder.reset()
        return builder
