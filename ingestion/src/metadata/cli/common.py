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
Handle workflow execution
"""

import json
import logging
from collections.abc import Iterator
from pathlib import Path
from typing import Any

from pydantic import BaseModel, RootModel

from metadata.ingestion.api.parser import parse_workflow_config_gracefully
from metadata.ingestion.models.secret_masker import SECRET_MASK
from metadata.utils.logger import cli_logger
from metadata.workflow.base import BaseWorkflow


def parse_and_log_workflow_config(config_dict: dict[str, Any]):
    """Parse a workflow config, then log it with every secret field masked whatever its length.

    Logged after parsing, so its secret values are registered for masking everywhere else, and
    before the workflow is built, which may fail and resets the log level `--debug` set."""
    config = parse_workflow_config_gracefully(config_dict)
    log_workflow_config(config)
    return config


def log_workflow_config(config: BaseModel) -> None:
    """Log the parsed config. A typed secret field shows the mask whatever its length. A free-form
    map, a dict-typed field or the extra keys of a model, cannot be classified by the schema and
    holds credentials in practice (`ssl_key_password`, a proxy URL, a Kafka setting), so its values
    show the mask too, with their keys kept. Built only when the line is logged, with `--debug`."""
    logger = cli_logger()
    if logger.isEnabledFor(logging.DEBUG):
        dumped = json.loads(config.model_dump_json(context={"mask_secrets": True}))
        for path, whole_map in _free_form_paths(config):
            _hide(dumped, path, whole_map)
        logger.debug("Using workflow config:\n%s", json.dumps(dumped))


def _free_form_paths(node: Any, path: tuple = ()) -> Iterator[tuple[tuple, bool]]:
    """Yield (path, True) for a dict-typed value and (path, False) for one extra key of a model."""
    if isinstance(node, RootModel):
        yield from _free_form_paths(node.root, path)
    elif isinstance(node, BaseModel):
        for name in type(node).model_fields:
            yield from _free_form_paths(getattr(node, name), (*path, name))
        for key in node.model_extra or {}:
            yield (*path, key), False
    elif isinstance(node, dict) and path:
        yield path, True
    elif isinstance(node, (list, tuple)):
        for index, item in enumerate(node):
            yield from _free_form_paths(item, (*path, index))


def _hide(dumped: Any, path: tuple, whole_map: bool) -> None:
    *parents, last = path
    parent = dumped
    for step in parents:
        parent = _child(parent, step)
    target = _child(parent, last)
    if whole_map and isinstance(target, dict):
        parent[last] = dict.fromkeys(target, SECRET_MASK)
    elif not whole_map and target is not None:
        parent[last] = SECRET_MASK


def _child(node: Any, step: Any) -> Any:
    if isinstance(node, dict):
        return node.get(step)
    if isinstance(node, list) and isinstance(step, int) and step < len(node):
        return node[step]
    return None


def execute_workflow(
    workflow: BaseWorkflow,
    config_dict: dict[str, Any],
    status_file: Path | None = None,
) -> None:
    """Execute the workflow, write status file if requested, raise on failure if configured."""
    try:
        workflow.execute()
    finally:
        workflow.stop()
        if status_file is not None:
            workflow.write_status_file(status_file)
    if config_dict.get("workflowConfig", {}).get("raiseOnError", True):
        workflow.raise_from_status()
