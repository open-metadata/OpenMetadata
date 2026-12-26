#  Copyright 2025 OpenMetadata
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
from metadata.ingestion.source.database.iris import compiles  # noqa: F401  registers the IRIS COALESCE
from metadata.ingestion.source.database.iris.connection import IrisConnection
from metadata.ingestion.source.database.iris.lineage import IrisLineageSource
from metadata.ingestion.source.database.iris.metadata import IrisSource
from metadata.ingestion.source.database.iris.sampler import IrisSampler
from metadata.ingestion.source.database.iris.test_suite_interface import IrisTestSuiteInterface
from metadata.utils.importer import get_class_path
from metadata.utils.service_spec.default import DefaultDatabaseSpec

ServiceSpec = DefaultDatabaseSpec(
    metadata_source_class=get_class_path(IrisSource),
    lineage_source_class=get_class_path(IrisLineageSource),
    connection_class=get_class_path(IrisConnection),
    sampler_class=get_class_path(IrisSampler),
    test_suite_class=get_class_path(IrisTestSuiteInterface),
)
