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
Utils module to parse the jsonschema
"""

import json
import traceback
from enum import Enum
from typing import cast

from pydantic import BaseModel

from metadata.generated.schema.type.schema import FieldModel
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()


class JsonSchemaDataTypes(Enum):
    """
    Enum for Json Schema Datatypes
    """

    STRING = "string"
    FLOAT = "number"
    INT = "integer"
    BOOLEAN = "boolean"
    NULL = "null"
    RECORD = "object"
    ARRAY = "array"
    UNKNOWN = "unknown"


def _resolve_data_type(schema: dict) -> JsonSchemaDataTypes:
    """
    Resolve a JSON Schema ``type`` value to a known datatype.

    ``type`` may be a list (e.g. ``["string", "null"]`` for a nullable
    field); the first non-null entry wins. Unrecognized types resolve to
    UNKNOWN instead of raising, so the field is kept rather than dropped.
    See ADR:2026-12-26-json-schema-fields-are-kept-with-a-single-fallback-type.
    """
    if "type" not in schema and "properties" in schema:
        return JsonSchemaDataTypes.RECORD
    raw_type = schema.get("type", JsonSchemaDataTypes.UNKNOWN.value)
    if isinstance(raw_type, list):
        raw_type = next(
            (entry for entry in raw_type if entry != JsonSchemaDataTypes.NULL.value),
            JsonSchemaDataTypes.NULL.value if raw_type else JsonSchemaDataTypes.UNKNOWN.value,
        )
    try:
        return JsonSchemaDataTypes(raw_type)
    except (ValueError, TypeError):
        return JsonSchemaDataTypes.UNKNOWN


def parse_json_schema(schema_text: str, cls: type[BaseModel] = FieldModel) -> list[FieldModel] | None:
    """
    Method to parse the jsonschema
    """
    try:
        json_schema_data = json.loads(schema_text)
        if not isinstance(json_schema_data, dict):
            # Boolean schemas (true/false) are valid JSON Schema; other
            # non-object top levels are not, but keep both as one UNKNOWN
            # field instead of dropping the whole schema.
            return cast("list[FieldModel]", [cls(name="default", dataType=JsonSchemaDataTypes.UNKNOWN.name)])
        field_models = [
            cls(
                name=json_schema_data.get("title", "default"),
                dataType=_resolve_data_type(json_schema_data).name,
                description=json_schema_data.get("description"),
                children=get_json_schema_fields(json_schema_data.get("properties") or {}, cls=cls),
            )
        ]
        return field_models  # noqa: RET504, TRY300
    except Exception as exc:  # pylint: disable=broad-except
        logger.debug(traceback.format_exc())
        logger.warning(f"Unable to parse the jsonschema: {exc}")
    return None


def get_child_models(key, value, field_models, cls: type[BaseModel] = FieldModel):
    """
    Method to parse the child objects in the json schema.
    Handles oneOf union types (e.g., Debezium CDC nullable fields).
    """
    try:
        if not isinstance(value, dict):
            field_models.append(cls(name=key, dataType=JsonSchemaDataTypes.UNKNOWN.name))
            return
        # Handle oneOf union types (e.g., [{"type": "null"}, {"type": "object", "properties": {...}}])
        # Common in Debezium CDC schemas for nullable fields like "after" and "before"
        if "oneOf" in value and isinstance(value["oneOf"], list):
            # Find the non-null object schema in the union
            object_schema = None
            for option in value["oneOf"]:
                if isinstance(option, dict) and _resolve_data_type(option) == JsonSchemaDataTypes.RECORD:
                    object_schema = option
                    break

            if object_schema:
                # Use the object schema's properties and metadata
                cls_obj = cls(
                    name=key,
                    displayName=value.get("title") or object_schema.get("title"),
                    dataType=JsonSchemaDataTypes.RECORD.name,
                    description=value.get("description") or object_schema.get("description"),
                )
                children = get_json_schema_fields(object_schema.get("properties") or {}, cls=cls)
                cls_obj.children = children
                field_models.append(cls_obj)
                return
            # If no object found in oneOf, treat as UNKNOWN
            cls_obj = cls(
                name=key,
                displayName=value.get("title"),
                dataType=JsonSchemaDataTypes.UNKNOWN.name,
                description=value.get("description"),
            )
            field_models.append(cls_obj)
            return

        # Standard type handling. "properties" and "items" are optional in
        # JSON Schema, so default them instead of dropping the field.
        data_type = _resolve_data_type(value)
        cls_obj = cls(
            name=key,
            displayName=value.get("title"),
            dataType=data_type.name,
            description=value.get("description"),
        )
        children = None
        if data_type == JsonSchemaDataTypes.RECORD:
            children = get_json_schema_fields(value.get("properties") or {}, cls=cls)
        if data_type == JsonSchemaDataTypes.ARRAY:
            datatype_display, children = get_json_schema_array_fields(value.get("items") or {}, cls=cls)
            cls_obj.dataTypeDisplay = f"ARRAY<{datatype_display}>"
        cls_obj.children = children
        field_models.append(cls_obj)
    except Exception as exc:  # pylint: disable=broad-except
        logger.debug(traceback.format_exc())
        logger.warning(f"Unable to parse the json schema into models: {exc}")


def get_json_schema_array_fields(
    array_items,
    cls: type[BaseModel] = FieldModel,
) -> tuple[str, list[FieldModel] | None]:
    """
    Recursively convert the parsed array schema into required models
    """
    if not isinstance(array_items, dict):
        return (JsonSchemaDataTypes.UNKNOWN.name, None)
    field_models = []
    items_data_type = _resolve_data_type(array_items)
    if items_data_type == JsonSchemaDataTypes.RECORD:
        for key, value in (array_items.get("properties") or {}).items():
            get_child_models(key, value, field_models, cls)

    return (
        items_data_type.name,
        field_models or None,
    )


def get_json_schema_fields(properties, cls: type[BaseModel] = FieldModel) -> list[FieldModel] | None:
    """
    Recursively convert the parsed schema into required models
    """
    field_models = []
    for key, value in (properties or {}).items():
        get_child_models(key, value, field_models, cls)

    return field_models
