#  Copyright 2022 Collate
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
Validation logic for Custom Pydantic BaseModel
"""

import logging
import re
from collections.abc import Callable
from enum import Enum
from typing import Any

logger = logging.getLogger("metadata")

RESTRICTED_KEYWORDS = ["::", ">"]
RESERVED_COLON_KEYWORD = "__reserved__colon__"
RESERVED_ARROW_KEYWORD = "__reserved__arrow__"
RESERVED_QUOTE_KEYWORD = "__reserved__quote__"
RESERVED_NEWLINE_KEYWORD = "__reserved__newline__"
RESERVED_CARRIAGE_RETURN_KEYWORD = "__reserved__carriage_return__"
RESERVED_TAB_KEYWORD = "__reserved__tab__"
# The server refuses every control character in a name, so the ones without a keyword above are
# stored by their hex code: ADR:2026-11-01-openlineage-fields-resolve-against-stored-columns
CONTROL_CHARACTER = re.compile(r"[\x00-\x1f]")
RESERVED_CONTROL_KEYWORD = re.compile(r"__reserved__x([01][0-9a-f])__")


class TransformDirection(Enum):
    """Direction of name transformation"""

    ENCODE = "encode"  # For storage (Create operations) - replace separators
    DECODE = "decode"  # For display (Fetch operations) - revert separators


def is_service_level_create_model(model_name: str) -> bool:
    """
    Check if a model is a Service-level Create model that should NOT be transformed.
    Service-level models follow the pattern: Create*ServiceRequest where * is the service name
    This is scalable and requires no maintenance for new services.
    """
    if not model_name.startswith("Create") or not model_name.endswith("ServiceRequest"):
        return False

    # Extract the middle part (service name) - must not be empty
    # "CreateServiceRequest" -> middle = "" (invalid)
    # "CreateDatabaseServiceRequest" -> middle = "Database" (valid)
    middle = model_name[6:-14]  # Remove "Create" (6 chars) and "ServiceRequest" (14 chars)
    return len(middle) > 0


# Explicit configuration for entity name transformations
# This dictionary will be populated lazily to avoid circular imports
TRANSFORMABLE_ENTITIES: dict[Any, dict[str, Any]] = {}


def _initialize_transformable_entities():
    """Initialize the transformable entities dictionary lazily to avoid circular imports"""
    # Import all model classes here to avoid circular dependency at module load time
    from metadata.generated.schema.api.data.createDashboardDataModel import (
        CreateDashboardDataModelRequest,
    )
    from metadata.generated.schema.api.data.createTable import CreateTableRequest
    from metadata.generated.schema.entity.data.dashboardDataModel import (
        DashboardDataModel,
    )
    from metadata.generated.schema.entity.data.table import (
        ColumnName,
        ColumnProfile,
        DataModel,
        Table,
        TableData,
    )
    from metadata.profiler.api.models import ProfilerResponse
    from metadata.utils.entity_link import CustomColumnName

    # Now populate the dictionary with the imported classes
    TRANSFORMABLE_ENTITIES.update(
        {
            # Fetch models - decode reserved keywords back to original characters
            Table: {
                "fields": {"name", "columns", "children", "tableConstraints", "dataModel"},
                "direction": TransformDirection.DECODE,
            },
            DashboardDataModel: {
                "fields": {"name", "columns", "children"},
                "direction": TransformDirection.DECODE,
            },
            CustomColumnName: {
                "fields": {"root"},
                "direction": TransformDirection.DECODE,
            },
            # Create/Store models - encode special characters to reserved keywords
            ProfilerResponse: {
                "fields": {"name", "profile"},
                "direction": TransformDirection.ENCODE,
            },
            TableData: {"fields": {"columns"}, "direction": TransformDirection.ENCODE},
            ColumnName: {"fields": {"root"}, "direction": TransformDirection.ENCODE},
            # Sent standalone via PUT /tables/{id}/dataModel, so it must be encoded; when it
            # comes back nested in a fetched Table, the Table DECODE reverts it
            DataModel: {"fields": {"columns"}, "direction": TransformDirection.ENCODE},
            CreateTableRequest: {
                "fields": {"name", "columns", "children", "tableConstraints"},
                "direction": TransformDirection.ENCODE,
            },
            CreateDashboardDataModelRequest: {
                "fields": {"name", "columns", "children"},
                "direction": TransformDirection.ENCODE,
            },
            ColumnProfile: {
                "fields": {"name"},
                "direction": TransformDirection.ENCODE,
            },
        }
    )


def revert_separators(value):
    reverted = (
        value.replace(RESERVED_COLON_KEYWORD, "::")
        .replace(RESERVED_ARROW_KEYWORD, ">")
        .replace(RESERVED_QUOTE_KEYWORD, '"')
        .replace(RESERVED_NEWLINE_KEYWORD, "\n")
        .replace(RESERVED_CARRIAGE_RETURN_KEYWORD, "\r")
        .replace(RESERVED_TAB_KEYWORD, "\t")
    )
    return RESERVED_CONTROL_KEYWORD.sub(lambda match: chr(int(match.group(1), 16)), reverted)


def replace_separators(value):
    replaced = (
        value.replace("::", RESERVED_COLON_KEYWORD)
        .replace(">", RESERVED_ARROW_KEYWORD)
        .replace('"', RESERVED_QUOTE_KEYWORD)
        .replace("\n", RESERVED_NEWLINE_KEYWORD)
        .replace("\r", RESERVED_CARRIAGE_RETURN_KEYWORD)
        .replace("\t", RESERVED_TAB_KEYWORD)
    )
    return CONTROL_CHARACTER.sub(lambda match: f"__reserved__x{ord(match.group()):02x}__", replaced)


def get_entity_config(model: Any | None) -> dict[str, Any] | None:
    """Get transformation configuration for entity"""
    _initialize_transformable_entities()  # Ensure entities are loaded
    return TRANSFORMABLE_ENTITIES.get(model)


def get_transformer(model: Any | None) -> Callable | None:
    """Get the appropriate transformer function for model"""
    config = get_entity_config(model)
    if not config:
        return None

    direction = config.get("direction")
    if direction == TransformDirection.ENCODE:
        return replace_separators
    elif direction == TransformDirection.DECODE:  # noqa: RET505
        return revert_separators
    return None


def readable_name(value: str) -> str:
    """The source name as a person reads it: a control character has no visible form, so it shows as a space"""
    return CONTROL_CHARACTER.sub(" ", value)


def keep_source_name_as_display_name(obj, source_name: str, stored_name: str, transformer) -> None:
    """When encoding changed a name, keep the source name as the display name, unless one is already set:
    ADR:2026-12-18-an-encoded-name-keeps-its-source-name-as-display-name"""
    encoded = transformer == replace_separators and source_name != stored_name
    if encoded and hasattr(obj, "displayName") and not obj.displayName:
        obj.displayName = readable_name(source_name)


def transform_all_names(obj, transformer):
    """Transform all name fields recursively"""
    if not obj:
        return

    # Transform name field if it exists (supports both obj.name.root and obj.root)
    name = getattr(obj, "name", None)
    if name and hasattr(name, "root") and name.root is not None:
        source_name = name.root
        name.root = transformer(source_name)
        keep_source_name_as_display_name(obj, source_name, name.root, transformer)
    elif hasattr(obj, "root") and obj.root is not None:
        obj.root = transformer(obj.root)

    # A tag request references its classification by name, so the
    # classification must be transformed like the classification name
    # itself. Otherwise a classification containing "::" is stored
    # encoded while the tag request still points at the raw name.
    classification = getattr(obj, "classification", None)
    if classification and hasattr(classification, "root") and isinstance(classification.root, str):
        classification.root = transformer(classification.root)
    elif isinstance(classification, str) and transformer == replace_separators:
        obj.classification = transformer(classification)

    # Transform nested collections in a single loop each
    for attr_name in ["columns", "children"]:
        if hasattr(obj, attr_name):
            attr_value = getattr(obj, attr_name)
            if attr_value is not None:
                for item in attr_value:
                    transform_all_names(item, transformer)

    # Transform table constraints
    if hasattr(obj, "tableConstraints"):
        table_constraints = getattr(obj, "tableConstraints")  # noqa: B009
        if table_constraints is not None:
            for constraint in table_constraints:
                if hasattr(constraint, "columns"):
                    constraint.columns = [transformer(col) for col in constraint.columns]

    # Transform table data model columns
    if hasattr(obj, "dataModel"):
        data_model = getattr(obj, "dataModel")  # noqa: B009
        if data_model is not None:
            transform_all_names(data_model, transformer)

    if transformer == replace_separators and type(name) == str:  # noqa: E721
        obj.name = transformer(name)
        keep_source_name_as_display_name(obj, name, obj.name, transformer)


def transform_entity_names(entity: Any, model: Any | None) -> Any:
    """Transform entity names"""
    model_name = model.__name__
    if not entity or (model_name.startswith("Create") and is_service_level_create_model(model_name)):
        return entity

    # Root attribute handling
    if hasattr(entity, "root") and entity.root is not None:
        entity.root = (
            replace_separators(entity.root) if model_name.startswith("Create") else revert_separators(entity.root)
        )
        return entity

    # Get model-specific transformer
    transformer = get_transformer(model)
    if not transformer:
        # Fallback to original logic for backward compatibility
        transformer = replace_separators if model_name.startswith("Create") else revert_separators

    transform_all_names(entity, transformer)
    return entity
