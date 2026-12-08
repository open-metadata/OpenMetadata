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
from metadata.data_quality.interface.pandas.pandas_test_suite_interface import (
    PandasTestSuiteInterface,
)
from metadata.ingestion.source.database.pinecone.connection import PineconeConnection
from metadata.ingestion.source.database.pinecone.metadata import PineconeSource
from metadata.profiler.interface.pandas.pinecone.profiler_interface import (
    PineconeProfilerInterface,
)
from metadata.sampler.pandas.pinecone.sampler import PineconeSampler
from metadata.utils.service_spec.default import DefaultDatabaseSpec

ServiceSpec = DefaultDatabaseSpec(
    metadata_source_class=PineconeSource,  # pyright: ignore[reportArgumentType]
    profiler_class=PineconeProfilerInterface,  # pyright: ignore[reportArgumentType]
    test_suite_class=PandasTestSuiteInterface,  # pyright: ignore[reportArgumentType]
    sampler_class=PineconeSampler,  # pyright: ignore[reportArgumentType]
    connection_class=PineconeConnection,  # pyright: ignore[reportArgumentType]
)
