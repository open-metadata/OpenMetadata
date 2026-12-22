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
DBT utils methods.
"""

import re
import traceback
from datetime import datetime
from typing import Any, Dict, Optional, Tuple, Union  # noqa: UP035
from uuid import UUID

from antlr4.error.Errors import ParseCancellationException

from metadata.generated.schema.entity.data.metric import MetricType
from metadata.generated.schema.entity.data.table import Column, Table
from metadata.generated.schema.entity.domains.domain import Domain
from metadata.generated.schema.entity.teams.team import Team
from metadata.generated.schema.entity.teams.user import User
from metadata.generated.schema.tests.testCase import TestCase
from metadata.generated.schema.tests.testDefinition import EntityType
from metadata.generated.schema.tests.testSuite import TestSuite
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.models.custom_basemodel_validation import replace_separators
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.dbt.constants import (
    NONE_KEYWORDS_LIST,
    CompiledQueriesEnum,
    DbtCommonEnum,
    DbtTestSuccessEnum,
    RawQueriesEnum,
)
from metadata.ingestion.source.database.dbt.models import DbtTestTarget, SnapshotNodeLocation, UpstreamNode
from metadata.utils import entity_link, fqn
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()


def convert_java_to_python_format(java_format: str) -> str:
    """
    Convert Java date/time format pattern to Python strptime format.

    Args:
        java_format: Java format like "yyyy-MM-dd HH:mm:ss"

    Returns:
        Python format like "%Y-%m-%d %H:%M:%S"
    """
    mappings = {
        "yyyy": "%Y",
        "MM": "%m",
        "dd": "%d",
        "HH": "%H",
        "mm": "%M",
        "ss": "%S",
        "SSS": "%f",
        "SSSSSS": "%f",
        "DDD": "%j",
        "MMM": "%b",
        "MMMM": "%B",
    }

    python_format = java_format
    # Sort by length descending to replace longer patterns first
    for java_pat, python_pat in sorted(mappings.items(), key=lambda x: len(x[0]), reverse=True):
        python_format = python_format.replace(java_pat, python_pat)

    return python_format


def validate_email_format(email: str) -> bool:
    """
    Validate email format using the same pattern as OpenMetadata backend.

    Args:
        email: Email address to validate

    Returns:
        True if valid email format
    """
    # Pattern from OpenMetadata basic.json schema
    pattern = r"^[\S.!#$%&\'*+/=?^_`{|}~-]+@\S+\.\S+$"
    return bool(re.match(pattern, email))


def validate_date_time_format(value: str, format_pattern: str, field_type: str) -> Tuple[bool, Optional[str]]:  # noqa: UP006, UP045
    """
    Validate date/time value against configured format pattern.

    Args:
        value: Date/time string to validate
        format_pattern: Java format pattern (e.g., "yyyy-MM-dd")
        field_type: Type of field ("date-cp", "dateTime-cp", or "time-cp")

    Returns:
        Tuple[bool, Optional[str]]: (is_valid, error_message)
    """
    try:
        python_format = convert_java_to_python_format(format_pattern)
        datetime.strptime(value, python_format)
        return True, None  # noqa: TRY300
    except ValueError as exc:
        return (
            False,
            f"Invalid format. Expected '{format_pattern}', example: '2024-01-15'. Error: {str(exc)}",  # noqa: RUF010
        )
    except Exception as exc:
        return False, f"Validation error: {str(exc)}"  # noqa: RUF010


def validate_enum_value(value: Any, config: Optional[Dict]) -> Tuple[bool, Optional[str], Optional[Any]]:  # noqa: UP006, UP045
    """
    Validate enum value against configured allowed values.

    For multi-select enums with invalid values, filters out invalid values
    and returns valid ones with a warning message.

    Args:
        value: Single value or list of values
        config: Enum configuration with "values" and "multiSelect" keys

    Returns:
        Tuple[bool, Optional[str], Optional[Any]]: (is_valid, error_message, filtered_value)
            - is_valid: True if validation passed (has at least some valid values)
            - error_message: Warning or error message, None if no issues
            - filtered_value: The value after filtering invalid entries (for multi-select)
    """
    if not config or "values" not in config:
        return False, "No enum configuration or allowed values found", None

    allowed_values = config.get("values", [])
    multi_select = config.get("multiSelect", False)

    if isinstance(value, list):
        if not multi_select:
            return (
                False,
                f"Multi-select not allowed. Use single value from: {allowed_values}",
                None,
            )

        invalid_values = [v for v in value if v not in allowed_values]
        if invalid_values:
            # For multi-select, log warning but accept valid values
            valid_values = [v for v in value if v in allowed_values]
            if not valid_values:
                # All values are invalid - reject completely
                return (
                    False,
                    f"All values are invalid: {invalid_values}. Allowed values: {allowed_values}",
                    None,
                )
            # Some values are valid - accept with warning and return filtered list
            warning = f"Skipped invalid values: {invalid_values}. Allowed values: {allowed_values}"
            logger.warning(warning)
            return True, warning, valid_values  # ← Return filtered values
        return True, None, value  # All valid
    else:  # noqa: RET505
        if value not in allowed_values:
            return (
                False,
                f"Invalid value '{value}'. Allowed values: {allowed_values}",
                None,
            )
        return True, None, value  # Valid single value


def validate_table_structure(value: Any, config: Optional[Dict]) -> Tuple[bool, Optional[str]]:  # noqa: UP006, UP045
    """
    Validate table-cp structure against configuration.

    Args:
        value: Table object with columns and rows
        config: Table configuration with required columns

    Returns:
        Tuple[bool, Optional[str]]: (is_valid, error_message)
    """
    if "columns" not in value:
        return False, "Missing required 'columns' field"

    if not config or "columns" not in config:
        return False, "No table configuration found"

    defined_columns = set(config.get("columns", []))
    provided_columns = set(value.get("columns", []))

    # Check if columns match exactly
    if provided_columns != defined_columns:
        extra_cols = provided_columns - defined_columns
        missing_cols = defined_columns - provided_columns
        error_parts = []
        if extra_cols:
            error_parts.append(f"Extra columns: {list(extra_cols)}")
        if missing_cols:
            error_parts.append(f"Missing columns: {list(missing_cols)}")
        return (
            False,
            f"Column mismatch. {', '.join(error_parts)}. Required columns: {list(defined_columns)}",
        )

    # Validate rows structure if present
    if "rows" in value:
        for idx, row in enumerate(value["rows"]):
            if not isinstance(row, dict):
                return False, f"Row {idx} must be a dictionary"

            row_keys = set(row.keys())
            if not row_keys.issubset(provided_columns):
                extra_keys = row_keys - provided_columns
                return False, f"Row {idx} contains invalid columns: {list(extra_keys)}"

    return True, None


def validate_time_interval(
    value: Any,
    config: Any | None = None,
    metadata: Optional[OpenMetadata] = None,  # noqa: UP045
) -> Tuple[bool, Optional[str], Any]:  # noqa: UP006, UP045
    """
    Validate and convert timeInterval structure.

    Args:
        value: TimeInterval object with start and end
        config: Optional configuration (not used for timeInterval)
        metadata: Optional OpenMetadata client (not used for timeInterval)

    Returns:
        Tuple[bool, Optional[str], Any]: (is_valid, error_message, converted_value)
    """
    if not isinstance(value, dict):
        return (
            False,
            f"Expected dictionary with 'start' and 'end', got {type(value).__name__}",
            None,
        )

    if "start" not in value or "end" not in value:
        return False, "Missing required 'start' and/or 'end' fields", None

    try:
        start = int(value["start"])
        end = int(value["end"])

        if start > end:
            return (
                False,
                f"Start time ({start}) must be before or equal to end time ({end})",
                None,
            )

        return True, None, value  # noqa: TRY300
    except (ValueError, TypeError) as exc:
        return (
            False,
            f"Invalid timestamp values. Both 'start' and 'end' must be integers: {str(exc)}",  # noqa: RUF010
            None,
        )


def format_validation_error_message(
    field_name: str,
    property_type: str,
    value: Any,
    error_detail: Optional[str] = None,  # noqa: UP045
) -> str:
    """
    Generate helpful error message for validation failures.

    Args:
        field_name: Name of the custom property
        property_type: OpenMetadata type name
        value: The value that failed validation
        error_detail: Specific error details

    Returns:
        Formatted error message
    """
    base_msg = f"Validation failed for custom property '{field_name}' (type: {property_type})"

    if error_detail:
        return f"{base_msg}: {error_detail}. Provided value: {value}"
    else:  # noqa: RET505
        return f"{base_msg}. Provided value: {value} (type: {type(value).__name__})"


def _validate_email_type(
    value: Any,
    config: Any | None,
    metadata: Optional[OpenMetadata] = None,  # noqa: UP045
) -> Tuple[bool, Optional[str], Any]:  # noqa: UP006, UP045
    """Validate and convert email type"""
    if not isinstance(value, str):
        return False, f"Expected email string, got {type(value).__name__}", None
    if not validate_email_format(value):
        return False, "Invalid email format. Expected format: user@domain.com", None
    return True, None, str(value)


def _validate_date_time_type(
    value: Any,
    config: Any | None,
    metadata: Optional[OpenMetadata] = None,  # noqa: UP045
) -> Tuple[bool, Optional[str], Any]:  # noqa: UP006, UP045
    """Validate and convert date/time types"""
    if not isinstance(value, str):
        return False, f"Expected date/time string, got {type(value).__name__}", None
    if config and isinstance(config, str):
        is_valid, error_msg = validate_date_time_format(value, config, "date/time")
        return is_valid, error_msg, str(value) if is_valid else None
    return True, None, str(value)


def _validate_timestamp_type(
    value: Any,
    config: Any | None,
    metadata: Optional[OpenMetadata] = None,  # noqa: UP045
) -> Tuple[bool, Optional[str], Any]:  # noqa: UP006, UP045
    """Validate and convert timestamp type"""
    if not isinstance(value, int):
        return (
            False,
            f"Expected integer timestamp (milliseconds), got {type(value).__name__}",
            None,
        )
    if value < 0:
        return False, "Timestamp cannot be negative", None
    return True, None, int(value)


def _validate_duration_type(
    value: Any,
    config: Any | None,
    metadata: Optional[OpenMetadata] = None,  # noqa: UP045
) -> Tuple[bool, Optional[str], Any]:  # noqa: UP006, UP045
    """Validate and convert ISO 8601 duration format"""
    if not isinstance(value, str):
        return (
            False,
            f"Expected ISO 8601 duration string, got {type(value).__name__}",
            None,
        )
    if not value.startswith("P"):
        return (
            False,
            "Invalid duration format. Expected ISO 8601 format (e.g., 'P23DT23H')",
            None,
        )
    return True, None, str(value)


def _validate_enum_type(
    value: Any,
    config: Any | None,
    metadata: Optional[OpenMetadata] = None,  # noqa: UP045
) -> Tuple[bool, Optional[str], Optional[Any]]:  # noqa: UP006, UP045
    """Validate and convert enum with allowed values"""
    if config and isinstance(config, dict):
        is_valid, error_msg, filtered_value = validate_enum_value(value, config)
        if is_valid:
            converted_value = filtered_value if isinstance(filtered_value, list) else [str(filtered_value)]
            return True, error_msg, converted_value
        return False, error_msg, None
    # Fallback without config
    if not isinstance(value, (str, list)):
        return (
            False,
            f"Expected string or list for enum, got {type(value).__name__}",
            None,
        )
    converted_value = value if isinstance(value, list) else [str(value)]
    return True, None, converted_value


def _validate_table_type(
    value: Any,
    config: Any | None,
    metadata: Optional[OpenMetadata] = None,  # noqa: UP045
) -> Tuple[bool, Optional[str], Any]:  # noqa: UP006, UP045
    """Validate and convert table-cp structure"""
    if not isinstance(value, dict):
        return (
            False,
            f"Expected dictionary with 'columns' field, got {type(value).__name__}",
            None,
        )
    if "columns" not in value:
        return False, "Missing required 'columns' field in table structure", None
    if config and isinstance(config, dict):
        is_valid, error_msg = validate_table_structure(value, config)
        return is_valid, error_msg, value if is_valid else None
    return True, None, value


def _validate_entity_reference_type(
    value: Any,
    config: Any | None,
    metadata: Optional[OpenMetadata] = None,  # noqa: UP045
) -> Tuple[bool, Optional[str], Any]:  # noqa: UP006, UP045
    """
    Validate and convert entity reference format and type.

    Requires object format: {"type": "table", "fqn": "service.db.schema.table"}

    Args:
        value: Entity reference value
        config: List of allowed entity types (e.g., ["table", "databaseSchema", "user"])
        metadata: OpenMetadata client for fetching entity
    """
    if not isinstance(value, dict):
        return (
            False,
            f"Expected dict with 'type' and 'fqn' fields for entity reference, got {type(value).__name__}. "
            f"Example: {{'type': 'user', 'fqn': 'username'}}",
            None,
        )

    if "type" not in value or "fqn" not in value:
        return (
            False,
            "Entity reference object must have 'type' and 'fqn' fields. "
            "Example: {'type': 'table', 'fqn': 'service.db.schema.table'}",
            None,
        )

    entity_type = value.get("type")
    entity_fqn = value.get("fqn")

    if not isinstance(entity_type, str) or not isinstance(entity_fqn, str):
        return False, "Both 'type' and 'fqn' must be strings", None

    if config and isinstance(config, list):  # noqa: SIM102
        if entity_type not in config:
            return (
                False,
                f"Entity type '{entity_type}' is not allowed. Allowed types: {config}",
                None,
            )

    # Convert: fetch entity from OpenMetadata
    if metadata:
        entity = find_entity_by_type_and_fqn(metadata, entity_type, entity_fqn)
        if entity:
            converted = format_entity_reference(entity, entity_type)
            return True, None, converted
        else:  # noqa: RET505
            logger.warning(f"Entity not found: type={entity_type}, fqn={entity_fqn}")
            return (
                False,
                f"Entity not found: type={entity_type}, fqn={entity_fqn}",
                None,
            )

    # Validation passed but no metadata to convert
    return True, None, value


def _validate_entity_reference_list_type(
    value: Any,
    config: Any | None,
    metadata: Optional[OpenMetadata] = None,  # noqa: UP045
) -> Tuple[bool, Optional[str], Any]:  # noqa: UP006, UP045
    """
    Validate and convert entity reference list format and types.

    Args:
        value: List of entity references
        config: List of allowed entity types
        metadata: OpenMetadata client for fetching entities
    """
    if not isinstance(value, list):
        return (
            False,
            f"Expected list of entity references, got {type(value).__name__}",
            None,
        )
    if not value:  # Empty list is valid
        return True, None, []

    # Validate and convert each item in the list
    converted_list = []
    for idx, item in enumerate(value):
        is_valid, error_msg, converted_item = _validate_entity_reference_type(item, config, metadata)
        if not is_valid:
            return False, f"Item {idx}: {error_msg}", None
        if converted_item:
            converted_list.append(converted_item)

    return True, None, converted_list if converted_list else None


# Dictionary mapping of validators for each custom property type
CUSTOM_PROPERTY_TYPE_VALIDATORS = {
    # Basic types - simple type checking with conversion
    "string": lambda v, c, m=None: (
        (True, None, str(v)) if isinstance(v, str) else (False, f"Expected string, got {type(v).__name__}", None)
    ),
    "integer": lambda v, c, m=None: (
        (True, None, int(v))
        if isinstance(v, int) and not isinstance(v, bool)
        else (False, f"Expected integer, got {type(v).__name__}", None)
    ),
    "number": lambda v, c, m=None: (
        (True, None, float(v))
        if isinstance(v, (int, float)) and not isinstance(v, bool)
        else (False, f"Expected number, got {type(v).__name__}", None)
    ),
    "markdown": lambda v, c, m=None: (
        (True, None, str(v))
        if isinstance(v, str)
        else (False, f"Expected markdown string, got {type(v).__name__}", None)
    ),
    "sqlQuery": lambda v, c, m=None: (
        (True, None, str(v))
        if isinstance(v, str)
        else (False, f"Expected SQL query string, got {type(v).__name__}", None)
    ),
    # Types with format validation
    "email": _validate_email_type,
    "date-cp": _validate_date_time_type,
    "dateTime-cp": _validate_date_time_type,
    "time-cp": _validate_date_time_type,
    "timestamp": _validate_timestamp_type,
    "duration": _validate_duration_type,
    "timeInterval": validate_time_interval,
    # Types with configuration-based validation
    "enum": _validate_enum_type,
    "table-cp": _validate_table_type,
    # Entity reference types
    "entityReference": _validate_entity_reference_type,
    "entityReferenceList": _validate_entity_reference_list_type,
}


def validate_custom_property_value(
    property_name: str,
    property_type: str,
    property_config: Optional[Any],  # noqa: UP045
    value: Any,
    metadata: Optional[OpenMetadata] = None,  # noqa: UP045
) -> Tuple[bool, Optional[str], Any]:  # noqa: UP006, UP045
    """
    Comprehensive validation and conversion of custom property value.

    This function validates type compatibility, format constraints, and converts
    values to the format expected by OpenMetadata API for all 16 custom property types.

    For enum types with multi-select, automatically filters out invalid values.
    For entity references, fetches and converts entities from OpenMetadata.

    Args:
        property_name: Name of the custom property
        property_type: OpenMetadata type name (e.g., "string", "date-cp", "email")
        property_config: Configuration for the property (format, enum values, etc.)
        value: The value to validate and convert
        metadata: OpenMetadata client (required for entityReference types)

    Returns:
        Tuple[bool, Optional[str], Any]: (is_valid, error_message, converted_value)
            - is_valid: True if validation passed
            - error_message: Detailed error message if validation failed, None if passed
            - converted_value: The converted value ready for OpenMetadata API
    """
    # Handle None values
    if value is None:
        return False, "Value cannot be None", None

    # Get validator for the property type
    validator = CUSTOM_PROPERTY_TYPE_VALIDATORS.get(property_type)

    if not validator:
        logger.warning(f"Unknown custom property type: {property_type}")
        return False, f"Unknown property type: {property_type}", None

    # Run validation and conversion
    try:
        # All validators now return 3 values: (is_valid, error_msg, converted_value)
        is_valid, error_msg, converted_value = validator(value, property_config, metadata)
        return is_valid, error_msg, converted_value  # noqa: TRY300
    except Exception as exc:
        logger.debug(f"Validation exception for {property_name}: {exc}")
        logger.debug(traceback.format_exc())
        return False, f"Validation error: {str(exc)}", None  # noqa: RUF010


def create_test_case_parameter_definitions(dbt_test):
    """
    Method to create test case parameter definitions
    """
    try:
        if hasattr(dbt_test, "test_metadata"):
            test_case_param_definition = [
                {
                    "name": dbt_test.test_metadata.name,
                    "displayName": dbt_test.test_metadata.name,
                    "required": False,
                }
            ]
            return test_case_param_definition  # noqa: RET504
        if hasattr(dbt_test, "freshness"):
            test_case_param_definition = [
                {
                    "name": "warn_after",
                    "displayName": "warn_after",
                    "required": False,
                },
                {
                    "name": "error_after",
                    "displayName": "error_after",
                    "required": False,
                },
            ]
            return test_case_param_definition  # noqa: RET504
    except Exception as err:  # pylint: disable=broad-except
        logger.debug(traceback.format_exc())
        logger.error(f"Failed to capture tests case parameter definitions for node: {dbt_test} {err}")
    return None


def create_test_case_parameter_values(dbt_test):
    """
    Method to create test case parameter values
    """
    try:
        manifest_node = dbt_test.get(DbtCommonEnum.MANIFEST_NODE.value)
        if hasattr(manifest_node, "test_metadata"):
            values = manifest_node.test_metadata.kwargs.get("values")
            dbt_test_values = ""
            if values:
                dbt_test_values = ",".join(str(value) for value in values)
            test_case_param_values = [{"name": manifest_node.test_metadata.name, "value": dbt_test_values}]
            return test_case_param_values  # noqa: RET504
        if hasattr(manifest_node, "freshness"):
            warn_after = manifest_node.freshness.warn_after
            error_after = manifest_node.freshness.error_after

            test_case_param_values = [
                {
                    "name": "error_after",
                    "value": f"{error_after.count} {error_after.period.value}",
                },
                {
                    "name": "warn_after",
                    "value": f"{warn_after.count} {warn_after.period.value}",
                },
            ]
            return test_case_param_values  # noqa: RET504
    except Exception as err:  # pylint: disable=broad-except
        logger.debug(traceback.format_exc())
        logger.error(f"Failed to capture tests case parameter values for node: {dbt_test} {err}")
    return None


# Raw entity-link names cannot contain these delimiters.
_ENTITY_LINK_FORBIDDEN_CHARS = frozenset("|<>")

# Match whole path segments so SQL quotes inside an identifier stay literal.
_QUOTED_SEGMENT = r'`[^`]+`|"(?:[^"]|"")+"'
_COLUMN_SEGMENT = rf"(?:{_QUOTED_SEGMENT}|[\w$#]+)"
_QUOTED_COLUMN_SEGMENT = re.compile(rf"(^|\.)({_QUOTED_SEGMENT})(?=\.|$)")
_COLUMN_REFERENCE_PATTERN = re.compile(rf"{_COLUMN_SEGMENT}(?:\.{_COLUMN_SEGMENT})*")


def get_manifest_column_name(manifest_node) -> str | None:
    column_name = getattr(manifest_node, "column_name", None)
    if not column_name:
        kwargs = getattr(getattr(manifest_node, "test_metadata", None), "kwargs", None)
        column_name = kwargs.get("column_name") if isinstance(kwargs, dict) else None
    return column_name


def _normalize_column_quotes(column_name: str) -> str:
    def normalize(match: re.Match[str]) -> str:
        separator, segment = match.groups()
        name = segment[1:-1]
        if segment.startswith("`"):
            return separator + fqn.quote_name(replace_separators(name))
        name = replace_separators(name.replace('""', '"'))
        return f'{separator}"{name}"'

    return _QUOTED_COLUMN_SEGMENT.sub(normalize, column_name)


def get_dbt_test_definition_name(manifest_node, entity_type: EntityType) -> str:
    """
    Return the dbt test type (e.g. "unique", "not_null") from
    test_metadata for generic tests. Singular tests and source freshness
    nodes have no test_metadata, so fall back to the node name.

    Suffixed with entity_type so a table-scoped usage of a type (e.g. a
    composite-key "unique" check with no single column) never shares a
    TestDefinition with that same type's column-scoped usage - the two
    have incompatible entityLink shapes and the server rejects the mismatch.
    """
    test_metadata = getattr(manifest_node, "test_metadata", None)
    test_type = getattr(test_metadata, "name", None) if test_metadata else None
    name = test_type or manifest_node.name
    return name if entity_type == EntityType.COLUMN else f"{name}_{entity_type.value.lower()}"


def get_dbt_test_description(manifest_node) -> Optional[str]:  # noqa: UP045
    """
    Return the description of a dbt test node.

    Falls back to the "description" key of the node level ``meta`` dict when the
    node has no description of its own.  dbt only supports a first class
    ``description`` on data tests from 1.9 onwards, so older projects carry it in
    ``config(meta={"description": ...})`` instead, which dbt copies onto
    ``manifest_node.meta`` while parsing.
    """
    description = getattr(manifest_node, "description", None)
    if not description:
        meta = getattr(manifest_node, "meta", None)
        if isinstance(meta, dict):
            description = meta.get("description")
    return description


# Matches a dbt ``ref()``/``source()`` expression, capturing the optional namespace
# (package for ref, source name for source) and the model/table name. Handles ref('t'),
# ref("pkg", "t"), source('s', 't') and the get_where_subquery(...) wrapper dbt adds to
# test_metadata.kwargs['model'].
_DBT_REF_PATTERN = re.compile(r"\b(?:ref|source)\(\s*['\"]([^'\"]+)['\"]\s*(?:,\s*['\"]([^'\"]+)['\"]\s*)?\)")

# Marks a bare dbt name claimed by more than one upstream table. Looking such a name up
# must fall through to the other resolution strategies rather than pick an arbitrary one.
_AMBIGUOUS_NAME = None


def _get_test_kwargs(manifest_node) -> Dict[str, Any]:  # noqa: UP006
    test_metadata = getattr(manifest_node, "test_metadata", None)
    kwargs = getattr(test_metadata, "kwargs", None) if test_metadata else None
    return kwargs if isinstance(kwargs, dict) else {}


def _extract_dbt_reference(reference: Any) -> Optional[Tuple[Optional[str], str]]:  # noqa: UP045, UP006
    """Return ``(namespace, name)`` for a dbt ``ref()``/``source()`` expression.

    ``ref('model')`` yields ``(None, 'model')`` while the two-argument ``ref('pkg', 'model')``
    and ``source('source_name', 'table')`` forms yield their namespace, which disambiguates
    names reused across packages or between a model and a source table.
    """
    match = _DBT_REF_PATTERN.search(str(reference)) if reference else None
    resolved = None
    if match:
        first, second = match.group(1), match.group(2)
        resolved = (first, second) if second else (None, first)
    return resolved


def build_upstream_node(parent_node, parent_fqn: str, table_id: Optional[UUID] = None) -> UpstreamNode:  # noqa: UP045
    """Pair a dbt manifest node with its table FQN, recording the namespace that a
    ``ref('pkg', 'model')`` or ``source('source_name', 'table')`` reference would use."""
    namespace = getattr(parent_node, "source_name", None) or getattr(parent_node, "package_name", None)
    return UpstreamNode(
        name=parent_node.name,
        qualified_name=f"{namespace}.{parent_node.name}" if namespace else None,
        fqn=parent_fqn,
        table_id=table_id,
    )


def build_upstream_name_map(upstream_nodes) -> Dict[str, str]:  # noqa: UP006
    """Index upstream nodes by dbt name so a ``ref()``/``source()`` can be resolved exactly.

    Both the qualified (``namespace.name``) and bare names are indexed. A bare name claimed
    by two different tables is marked ambiguous instead of silently keeping the last one.
    """
    name_map = {}
    for node in upstream_nodes:
        if node.qualified_name:
            name_map[node.qualified_name] = node.fqn
        if node.name in name_map and name_map[node.name] != node.fqn:
            name_map[node.name] = _AMBIGUOUS_NAME
        else:
            name_map.setdefault(node.name, node.fqn)
    return name_map


def _match_fqn_by_table_name(upstream_list, table_name: str) -> Optional[str]:  # noqa: UP045
    """Match on the FQN's table segment, case-insensitively so that warehouses which
    upper-case identifiers (Snowflake) still line up with lower-case dbt model names.

    Returns nothing when several upstreams match, since the choice would be arbitrary.
    """
    suffix = f".{table_name}".lower()
    matches = [fqn for fqn in upstream_list if fqn.lower().endswith(suffix)]
    return matches[0] if len(matches) == 1 else None


def _resolve_upstream_fqn(upstream_list, upstream_by_name, reference) -> Optional[str]:  # noqa: UP045
    """Resolve a dbt ref()/source() expression to one of the test's upstream FQNs.

    Prefers the dbt node name map because ``ref()`` carries the model *name* while the
    upstream FQN is built from the model *alias*; the two diverge whenever a project
    sets ``alias:``, and a suffix match alone then silently fails.
    """
    dbt_reference = _extract_dbt_reference(reference)
    resolved = None
    if dbt_reference:
        namespace, name = dbt_reference
        if namespace:
            resolved = upstream_by_name.get(f"{namespace}.{name}")
        resolved = resolved or upstream_by_name.get(name) or _match_fqn_by_table_name(upstream_list, name)
    return resolved


def _resolve_by_excluding_referenced_table(upstream_list, upstream_by_name, kwargs) -> Optional[str]:  # noqa: UP045
    """Last resort for ``relationships`` tests: the ``to:`` upstream is the referenced
    parent, so if removing it leaves exactly one candidate that must be the tested table."""
    referenced_fqn = _resolve_upstream_fqn(upstream_list, upstream_by_name, kwargs.get("to"))
    candidates = [fqn for fqn in upstream_list if fqn != referenced_fqn] if referenced_fqn else []
    return candidates[0] if len(candidates) == 1 else None


def get_dbt_test_primary_table_fqn(dbt_test) -> Optional[str]:  # noqa: UP045
    """
    Return the FQN of the table a dbt test belongs to.

    A test can have several upstreams (a ``relationships`` test depends on both the
    tested model and the model it references). dbt records the tested model in
    ``test_metadata.kwargs['model']`` and the referenced parent in ``kwargs['to']``,
    and orders ``depends_on.nodes`` parent-first. Falling back to the first upstream
    therefore attaches the test - and its foreign key column - to the referenced table,
    which rejects it with "Invalid column name" (issue #28911).
    """
    manifest_node = dbt_test.get(DbtCommonEnum.MANIFEST_NODE.value)
    upstream_list = dbt_test.get(DbtCommonEnum.UPSTREAM.value) or []
    upstream_by_name = dbt_test.get(DbtCommonEnum.UPSTREAM_BY_NAME.value) or {}
    kwargs = _get_test_kwargs(manifest_node)

    primary_table_fqn = _resolve_upstream_fqn(upstream_list, upstream_by_name, kwargs.get("model"))
    if not primary_table_fqn:
        primary_table_fqn = _resolve_by_excluding_referenced_table(upstream_list, upstream_by_name, kwargs)
    if not primary_table_fqn and upstream_list:
        primary_table_fqn = upstream_list[0]

    return primary_table_fqn


def is_compiled_only_result(dbt_test_result) -> bool:
    """
    Tell a compiled-only run_results entry apart from an executed test result.

    ``dbt run`` and ``dbt docs generate`` list test nodes in run_results.json with
    the *node* status ``success`` and ``message=null`` even though no test SQL ran.
    An executed test instead carries a *test* status (``pass``/``fail``/``warn``/
    ``error``), and dbt leaves ``message`` null for passing tests, so ``message``
    alone cannot be used as the discriminator (issue #29824). ``failures`` would be
    the other signal but it is dropped by ``REQUIRED_RESULTS_KEYS`` before parsing.
    """
    return not dbt_test_result.message and dbt_test_result.status.value == DbtTestSuccessEnum.SUCCESS.value


def _stored_column_path(table_fqn: str, column: Column, supplied_path: str, depth: int) -> str:
    prefix = f"{table_fqn}."
    stored_fqn = model_str(column.fullyQualifiedName) if column.fullyQualifiedName else ""
    if stored_fqn.startswith(prefix):
        return stored_fqn.removeprefix(prefix)
    segments = (
        [fqn.unquote_name(segment) for segment in fqn.split_raw_name(supplied_path)]
        if depth
        else [model_str(column.name)]
    )
    return ".".join(fqn.quote_name(replace_separators(segment)) for segment in segments)


def _find_legacy_test_case(
    metadata: OpenMetadata, table: Table, column: Column, column_name: str, test_name: str
) -> TestCase | None:
    segments = (fqn.unquote_name(segment) for segment in fqn.split_raw_name(column_name))
    if any(char in column_name for char in _ENTITY_LINK_FORBIDDEN_CHARS) or any(
        not segment or replace_separators(segment) != segment for segment in segments
    ):
        return None

    table_fqn = model_str(table.fullyQualifiedName)
    link = entity_link.get_entity_link(Table, fqn=table_fqn, column_name=column_name)
    try:
        legacy_fqn = get_dbt_test_case_fqn(link, test_name)
    except ParseCancellationException:
        return None

    test_case = metadata.get_by_name(TestCase, legacy_fqn, fields=["testDefinition,testSuite"])
    if test_case and test_case.entityLink:
        stored_link = model_str(test_case.entityLink)
        if entity_link.get_table_fqn(stored_link) == table_fqn:
            stored_path = entity_link.get_column_name_or_none(stored_link)
            if entity_link.resolve_column_path(table, stored_path)[0] is column:
                return test_case
    return None


def resolve_dbt_test_target(dbt_test: dict, metadata: OpenMetadata) -> DbtTestTarget:
    """Resolve and retain one test target for all stages processing this dbt record."""
    key = DbtCommonEnum.TEST_TARGET.value
    if key in dbt_test:
        return dbt_test[key]

    manifest_node = dbt_test.get(DbtCommonEnum.MANIFEST_NODE.value)
    table_fqn = get_dbt_test_primary_table_fqn(dbt_test)
    column_name = get_manifest_column_name(manifest_node)
    candidate_path = (
        _normalize_column_quotes(column_name)
        if column_name and "<" not in column_name and "|" not in column_name
        else None
    )
    column_path = None
    if column_name and candidate_path and _COLUMN_REFERENCE_PATTERN.fullmatch(column_name):
        column_path = candidate_path

    existing_case = None
    column_verified = False
    if table_fqn and column_name and candidate_path and column_path is None:
        table = metadata.get_by_name(Table, table_fqn)
        if table and table.columns:
            column, depth = entity_link.resolve_column_path(table, candidate_path)
            if column is None and candidate_path != column_name:
                candidate_path = column_name
                column, depth = entity_link.resolve_column_path(table, candidate_path)
            if column:
                column_verified = True
                column_path = _stored_column_path(table_fqn, column, candidate_path, depth)
                test_name = getattr(manifest_node, "name", None)
                if column_path != column_name and test_name:
                    existing_case = _find_legacy_test_case(metadata, table, column, column_name, test_name)

    link = None
    if existing_case:
        link = model_str(existing_case.entityLink)
    elif table_fqn:
        link = entity_link.get_entity_link(Table, fqn=table_fqn, column_name=column_path)
    target = DbtTestTarget(
        table_fqn=table_fqn,
        column_path=column_path,
        entity_link=link,
        column_verified=column_verified,
        existing_case=existing_case,
    )
    dbt_test[key] = target
    return target


def get_dbt_test_case_fqn(test_entity_link: str, test_case_name: str) -> str:
    """
    FQN the server gives a test case created with this entityLink: the link's table or column FQN,
    with the column path verbatim, then the quoted test name.
    """
    return f"{entity_link.get_table_or_column_fqn(test_entity_link)}{fqn.FQN_SEPARATOR}{fqn.quote_name(test_case_name)}"


def get_dbt_compiled_query(mnode) -> Optional[str]:  # noqa: UP045
    """
    Method to get dbt compiled query
    """
    if hasattr(mnode, CompiledQueriesEnum.COMPILED_CODE.value) and mnode.compiled_code:
        return mnode.compiled_code
    if hasattr(mnode, CompiledQueriesEnum.COMPILED_SQL.value) and mnode.compiled_sql:
        return mnode.compiled_sql
    logger.debug(f"Unable to get DBT compiled query for node - {mnode.name}")
    return None


def get_dbt_raw_query(mnode) -> Optional[str]:  # noqa: UP045
    """
    Method to get dbt raw query
    """
    if hasattr(mnode, RawQueriesEnum.RAW_CODE.value) and mnode.raw_code:
        return mnode.raw_code
    if hasattr(mnode, RawQueriesEnum.RAW_SQL.value) and mnode.raw_sql:
        return mnode.raw_sql
    logger.debug(f"Unable to get DBT raw query for node - {mnode.name}")
    return None


def check_or_create_test_suite(metadata: OpenMetadata, test_entity_link: str) -> Union[TestSuite, EntityReference]:  # noqa: UP007
    """Check if test suite exists, if not create it

    Args:
        entity_link (str): entity link

    Returns:
        TestSuite:
    """
    table_fqn = entity_link.get_table_fqn(test_entity_link)
    return metadata.get_or_create_executable_test_suite(table_fqn)


def check_ephemeral_node(manifest_node) -> bool:
    """
    Check if the manifest node is an ephemeral node
    """
    if (  # noqa: SIM103
        hasattr(manifest_node, "config")
        and manifest_node.config
        and hasattr(manifest_node.config, "materialized")
        and manifest_node.config.materialized == "ephemeral"
    ):
        return True
    return False


def get_dbt_model_name(manifest_node) -> str:
    """
    Get the alias or name of the manifest node
    """
    return manifest_node.alias if hasattr(manifest_node, "alias") and manifest_node.alias else manifest_node.name


def get_source_physical_name(manifest_node) -> str:
    """
    Get the warehouse table name of a dbt source node.

    Sources carry no ``alias``; they name the physical table through ``identifier``, which
    dbt lets you set independently of the logical ``name`` used in ``source()`` calls.
    https://docs.getdbt.com/reference/resource-properties/identifier
    """
    identifier = getattr(manifest_node, "identifier", None)
    return identifier or get_dbt_model_name(manifest_node)


def get_corrected_name(name: Optional[str]):  # noqa: UP045
    """
    Method to fetch correct name
    """
    correct_name = None
    if name:
        correct_name = None if name.lower() in NONE_KEYWORDS_LIST else name
    return correct_name


def get_data_model_path(manifest_node):
    """
    Method to get data model path
    """
    datamodel_path = None
    if manifest_node.original_file_path:
        if hasattr(manifest_node, "root_path") and manifest_node.root_path:
            datamodel_path = f"{manifest_node.root_path}/{manifest_node.original_file_path}"
        else:
            datamodel_path = manifest_node.original_file_path
    return datamodel_path


def get_snapshot_effective_schema_and_database(
    manifest_node: Any,
) -> SnapshotNodeLocation:
    """
    For snapshot nodes, config.target_schema and config.target_database
    override manifest_node.schema_ and manifest_node.database respectively.
    Returns a SnapshotNodeLocation with the resolved schema and database.
    """
    effective_schema: str = manifest_node.schema_
    effective_database: Optional[str] = manifest_node.database  # noqa: UP045
    if hasattr(manifest_node, "config") and manifest_node.config:
        if hasattr(manifest_node.config, "target_schema") and manifest_node.config.target_schema:
            effective_schema = manifest_node.config.target_schema
        if hasattr(manifest_node.config, "target_database") and manifest_node.config.target_database:
            effective_database = manifest_node.config.target_database
    return SnapshotNodeLocation(schema_=effective_schema, database=effective_database)


def find_entity_by_type_and_fqn(metadata: OpenMetadata, entity_type: str, entity_fqn: str) -> Optional[Any]:  # noqa: UP045
    """
    Search for entity by type and FQN.

    NOTE: This assumes entity_type has already been validated against allowed types.
    Validation happens in _validate_entity_reference_type() before calling this.

    Args:
        metadata: OpenMetadata client
        entity_type: Entity type (e.g., "table", "databaseSchema", "user")
        entity_fqn: Fully qualified name of the entity

    Returns:
        Entity object if found, None otherwise
    """
    from metadata.generated.schema.entity.classification.tag import Tag  # noqa: PLC0415
    from metadata.generated.schema.entity.data.container import Container  # noqa: PLC0415
    from metadata.generated.schema.entity.data.dashboard import Dashboard  # noqa: PLC0415
    from metadata.generated.schema.entity.data.dashboardDataModel import (  # noqa: PLC0415
        DashboardDataModel,
    )
    from metadata.generated.schema.entity.data.database import Database  # noqa: PLC0415
    from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema  # noqa: PLC0415
    from metadata.generated.schema.entity.data.glossaryTerm import GlossaryTerm  # noqa: PLC0415
    from metadata.generated.schema.entity.data.metric import Metric  # noqa: PLC0415
    from metadata.generated.schema.entity.data.mlmodel import MlModel  # noqa: PLC0415
    from metadata.generated.schema.entity.data.pipeline import Pipeline  # noqa: PLC0415
    from metadata.generated.schema.entity.data.searchIndex import SearchIndex  # noqa: PLC0415
    from metadata.generated.schema.entity.data.storedProcedure import StoredProcedure  # noqa: PLC0415
    from metadata.generated.schema.entity.data.table import Table  # noqa: PLC0415
    from metadata.generated.schema.entity.data.topic import Topic  # noqa: PLC0415

    # Map entity type names to Python classes
    ENTITY_TYPE_MAP = {  # noqa: N806
        "table": Table,
        "storedProcedure": StoredProcedure,
        "databaseSchema": DatabaseSchema,
        "database": Database,
        "dashboard": Dashboard,
        "dashboardDataModel": DashboardDataModel,
        "pipeline": Pipeline,
        "topic": Topic,
        "container": Container,
        "searchIndex": SearchIndex,
        "mlmodel": MlModel,
        "glossaryTerm": GlossaryTerm,
        "tag": Tag,
        "user": User,
        "team": Team,
        "metric": Metric,
    }

    # Get entity class
    entity_class = ENTITY_TYPE_MAP.get(entity_type)
    if not entity_class:
        logger.warning(f"Unknown entity type: {entity_type}")
        return None

    try:
        # Fetch entity from OpenMetadata by FQN
        entity = metadata.get_by_name(entity=entity_class, fqn=entity_fqn)
        if entity:
            logger.debug(f"Found {entity_type} entity: {entity_fqn}")
            return entity
        else:  # noqa: RET505
            logger.warning(f"{entity_type} entity not found: {entity_fqn}")
            return None
    except Exception as exc:
        logger.warning(f"Error finding {entity_type} entity '{entity_fqn}': {exc}")
        logger.debug(traceback.format_exc())
        return None


def format_entity_reference(entity: Any, entity_type: Optional[str] = None) -> Dict[str, Any]:  # noqa: UP006, UP045
    """
    Formats entity into entityReference structure for OpenMetadata.
    Extracts all Pydantic .root values to ensure JSON serializability.

    Args:
        entity: Entity object from OpenMetadata
        entity_type: Entity type string (e.g., "table", "databaseSchema").
                     If provided, uses this instead of entity.type

    Returns:
        EntityReference dict with all fields as strings/primitives
    """
    # Extract ID (ensure string)
    if hasattr(entity, "id"):
        entity_id = str(entity.id.root) if hasattr(entity.id, "root") else str(entity.id)
    else:
        entity_id = str(entity.get("id", ""))

    # Extract FQN
    if hasattr(entity, "fullyQualifiedName"):
        if hasattr(entity.fullyQualifiedName, "root"):
            entity_fqn = str(entity.fullyQualifiedName.root)
        else:
            entity_fqn = str(entity.fullyQualifiedName)
    else:
        entity_fqn = str(getattr(entity, "name", "Unknown"))

    # Extract name (handle EntityName Pydantic model)
    if hasattr(entity, "name"):
        if hasattr(entity.name, "root"):
            entity_name = str(entity.name.root)
        else:
            entity_name = str(entity.name)
    else:
        entity_name = "Unknown"

    # Extract display name
    if hasattr(entity, "displayName"):
        if hasattr(entity.displayName, "root"):
            display_name = str(entity.displayName.root)
        elif entity.displayName:
            display_name = str(entity.displayName)
        else:
            display_name = entity_name
    else:
        display_name = entity_name

    # Extract description
    description = ""
    if hasattr(entity, "description"):
        if hasattr(entity.description, "root"):
            description = str(entity.description.root) if entity.description.root else ""
        elif entity.description:
            description = str(entity.description)

    # Use provided entity_type, or fall back to entity.type
    if entity_type:
        final_type = entity_type
    else:
        final_type = str(getattr(entity, "type", "unknown"))

    return {
        "id": entity_id,
        "type": final_type,
        "name": entity_name,
        "fullyQualifiedName": entity_fqn,
        "deleted": False,
        "description": description,
        "displayName": display_name,
    }


DBT_METRIC_TYPE_MAP = {
    "simple": MetricType.SIMPLE,
    "ratio": MetricType.RATIO,
    "cumulative": MetricType.CUMULATIVE,
    "derived": MetricType.DERIVED,
    "conversion": MetricType.CONVERSION,
}


def map_dbt_metric_type(dbt_type: str) -> MetricType | None:
    return DBT_METRIC_TYPE_MAP.get(dbt_type)


def find_semantic_model_by_unique_id(semantic_models: dict[str, Any], unique_id: str) -> Any | None:
    return semantic_models.get(unique_id)


def find_semantic_models_for_metric(metric, semantic_models: dict[str, Any]) -> list[Any]:
    depends_on = getattr(metric, "depends_on", None)
    if not depends_on:
        return []
    nodes = getattr(depends_on, "nodes", None) or []
    result = []
    for node_id in nodes:
        if node_id.startswith("semantic_model."):
            sm = find_semantic_model_by_unique_id(semantic_models, node_id)
            if sm:
                result.append(sm)
    return result


def find_semantic_models_transitive(
    metric,
    semantic_models: dict[str, Any],
    all_metrics: dict[str, Any],
    visited_metrics: Optional[set[str]] = None,  # noqa: UP045
) -> list[Any]:
    """Resolve semantic models transitively through sub-metric dependencies.

    ``visited_metrics`` tracks already-traversed metric node ids so a circular
    ``depends_on`` chain in a user-supplied manifest cannot cause unbounded
    recursion.
    """
    direct = find_semantic_models_for_metric(metric, semantic_models)
    if direct:
        return direct
    if visited_metrics is None:
        visited_metrics = set()
    metric_id = getattr(metric, "unique_id", None)
    if metric_id is not None:
        if metric_id in visited_metrics:
            return []
        visited_metrics.add(metric_id)
    depends_on = getattr(metric, "depends_on", None)
    if not depends_on:
        return []
    nodes = getattr(depends_on, "nodes", None) or []
    seen = set()
    result = []
    for node_id in nodes:
        if node_id.startswith("metric.") and node_id in all_metrics and node_id not in visited_metrics:
            sub_metric = all_metrics[node_id]
            for sm in find_semantic_models_transitive(sub_metric, semantic_models, all_metrics, visited_metrics):
                sm_id = getattr(sm, "unique_id", id(sm))
                if sm_id not in seen:
                    seen.add(sm_id)
                    result.append(sm)
    return result


def order_metrics_by_dependency(metrics: dict[str, Any]) -> list[str]:
    """Order metric node ids so a metric is emitted after the metrics it depends on.

    dbt manifests list metrics in arbitrary dict order, so a derived/ratio metric
    can appear before the metric it references. Emitting in dependency order lets
    ``relatedMetrics`` resolve against already-created parents. A DFS post-order
    with a visited guard keeps the traversal safe against circular dependencies.
    """
    name_to_key = {}
    for key, node in metrics.items():
        name = getattr(node, "name", None)
        if name:
            name_to_key[name] = key
    ordered: list[str] = []
    visited: set[str] = set()

    def visit(key: str) -> None:
        if key in visited:
            return
        visited.add(key)
        for dep_name in find_dependent_metric_names(metrics[key]):
            dep_key = name_to_key.get(dep_name)
            if dep_key is not None and dep_key != key:
                visit(dep_key)
        ordered.append(key)

    for key in metrics:
        visit(key)
    return ordered


def find_dependent_metric_names(metric) -> list[str]:
    """Get metric names from depends_on.nodes that are metric references."""
    depends_on = getattr(metric, "depends_on", None)
    if not depends_on:
        return []
    nodes = getattr(depends_on, "nodes", None) or []
    result = []
    for node_id in nodes:
        if node_id.startswith("metric."):
            parts = node_id.split(".")
            if len(parts) >= 3:
                result.append(parts[-1])
    return result


def find_domain_by_name(metadata: OpenMetadata, domain_name: str) -> Optional[Any]:  # noqa: UP045
    """
    Search domain by name
    """
    try:
        domain_entity = metadata.get_by_name(entity=Domain, fqn=domain_name)
        return domain_entity  # noqa: RET504, TRY300
    except Exception as exc:
        logger.warning(f"Error finding domain {domain_name}: {exc}")
        logger.debug(traceback.format_exc())
        return None


def format_domain_reference(domain_entity: Any) -> Optional[Dict[str, Any]]:  # noqa: UP006, UP045
    """
    Formats domain into EntityReference structure
    """
    try:
        domain_id = domain_entity.id.root if hasattr(domain_entity.id, "root") else str(domain_entity.id)
        domain_name = domain_entity.name.root if hasattr(domain_entity.name, "root") else str(domain_entity.name)
        domain_fqn = (
            domain_entity.fullyQualifiedName.root
            if hasattr(domain_entity.fullyQualifiedName, "root")
            else str(domain_entity.fullyQualifiedName)
        )

        return {  # noqa: TRY300
            "id": domain_id,
            "type": "domain",
            "name": domain_name,
            "fullyQualifiedName": domain_fqn,
        }
    except Exception as exc:
        logger.warning(f"Error formatting domain reference: {exc}")
        return None
