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
"""Build a dbt workflow invocation that reads its artifacts from local files."""

from __future__ import annotations

from typing import TYPE_CHECKING, Any

from metadata.generated.schema.metadataIngestion.dbtPipeline import DbtPipeline

from ...runtime.cli import WorkflowInvocation

if TYPE_CHECKING:
    from collections.abc import Mapping

    from ...server import ServerConfig
    from .artifacts import DbtArtifacts


def dbt_invocation(
    *, service_name: str, artifacts: DbtArtifacts, server: ServerConfig, options: Mapping[str, Any]
) -> WorkflowInvocation:
    r"""Attach dbt metadata to the tables a database workflow already ingested under `service_name`.

    dbt has no connection of its own: the workflow resolves every model to a table of the
    named database service, so that service must have been ingested and indexed first.
    \`options\` are the other DbtPipeline fields; the generated model validates them.
    """
    if "dbtConfigSource" in options:
        raise ValueError("the artifacts set dbtConfigSource; pass the other options only")
    source_config = DbtPipeline.model_validate({**options, "dbtConfigSource": artifacts.local_config()})
    return WorkflowInvocation(
        "ingest",
        {
            "source": {
                "type": "dbt",
                "serviceName": service_name,
                "sourceConfig": {"config": source_config.model_dump(mode="json", exclude_none=True)},
            },
            "sink": server.to_sink_config_dict(),
            "workflowConfig": server.to_workflow_config_dict(),
        },
    )
