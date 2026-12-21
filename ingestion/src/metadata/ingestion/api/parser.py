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
Helper to parse workflow configurations
"""

from enum import Enum
from typing import TypeVar

from pydantic import BaseModel, ValidationError

from metadata.generated.schema.entity.automations.workflow import (
    Workflow as AutomationWorkflow,
)
from metadata.generated.schema.entity.services.apiService import (
    ApiConnection,
    ApiServiceType,
)
from metadata.generated.schema.entity.services.dashboardService import (
    DashboardConnection,
    DashboardServiceType,
)
from metadata.generated.schema.entity.services.databaseService import (
    DatabaseConnection,
    DatabaseServiceType,
)
from metadata.generated.schema.entity.services.driveService import (
    DriveConnection,
    DriveServiceType,
)
from metadata.generated.schema.entity.services.ingestionPipelines.ingestionPipeline import (
    IngestionPipeline,
)
from metadata.generated.schema.entity.services.messagingService import (
    MessagingConnection,
    MessagingServiceType,
)
from metadata.generated.schema.entity.services.metadataService import (
    MetadataConnection,
    MetadataServiceType,
)
from metadata.generated.schema.entity.services.mlmodelService import (
    MlModelConnection,
    MlModelServiceType,
)
from metadata.generated.schema.entity.services.pipelineService import (
    PipelineConnection,
    PipelineServiceType,
)
from metadata.generated.schema.entity.services.searchService import (
    SearchConnection,
    SearchServiceType,
)
from metadata.generated.schema.entity.services.securityService import (
    SecurityConnection,
    SecurityServiceType,
)
from metadata.generated.schema.entity.services.serviceType import ServiceType
from metadata.generated.schema.entity.services.storageService import (
    StorageConnection,
    StorageServiceType,
)
from metadata.generated.schema.metadataIngestion.apiServiceMetadataPipeline import (
    ApiMetadataConfigType,
    ApiServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardMetadataConfigType,
    DashboardServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.databaseServiceAutoClassificationPipeline import (
    DatabaseServiceAutoClassificationPipeline,
)
from metadata.generated.schema.metadataIngestion.databaseServiceMetadataPipeline import (
    DatabaseMetadataConfigType,
    DatabaseServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.databaseServiceProfilerPipeline import (
    DatabaseServiceProfilerPipeline,
    ProfilerConfigType,
)
from metadata.generated.schema.metadataIngestion.databaseServiceQueryUsagePipeline import (
    DatabaseServiceQueryUsagePipeline,
    DatabaseUsageConfigType,
)
from metadata.generated.schema.metadataIngestion.dbtconfig.dbtAzureConfig import (
    DbtAzureConfig,
)
from metadata.generated.schema.metadataIngestion.dbtconfig.dbtCloudConfig import (
    DbtCloudConfig,
)
from metadata.generated.schema.metadataIngestion.dbtconfig.dbtGCSConfig import (
    DbtGcsConfig,
)
from metadata.generated.schema.metadataIngestion.dbtconfig.dbtHttpConfig import (
    DbtHttpConfig,
)
from metadata.generated.schema.metadataIngestion.dbtconfig.dbtLocalConfig import (
    DbtLocalConfig,
)
from metadata.generated.schema.metadataIngestion.dbtconfig.dbtS3Config import (
    DbtS3Config,
)
from metadata.generated.schema.metadataIngestion.dbtPipeline import (
    DbtConfigType,
    DbtPipeline,
)
from metadata.generated.schema.metadataIngestion.driveServiceMetadataPipeline import (
    DriveMetadataConfigType,
    DriveServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.messagingServiceAutoClassificationPipeline import (
    MessagingServiceAutoClassificationPipeline,
)
from metadata.generated.schema.metadataIngestion.messagingServiceMetadataPipeline import (
    MessagingMetadataConfigType,
    MessagingServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.mlmodelServiceMetadataPipeline import (
    MlModelMetadataConfigType,
    MlModelServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.pipelineServiceMetadataPipeline import (
    PipelineMetadataConfigType,
    PipelineServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.searchServiceMetadataPipeline import (
    SearchMetadataConfigType,
    SearchServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.securityServiceMetadataPipeline import (
    SecurityMetadataConfigType,
    SecurityServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.storageServiceAutoClassificationPipeline import (
    StorageServiceAutoClassificationPipeline,
)
from metadata.generated.schema.metadataIngestion.storageServiceMetadataPipeline import (
    StorageMetadataConfigType,
    StorageServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
    WorkflowConfig,
)
from metadata.utils.class_helper import get_service_type_from_source_type
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

T = TypeVar("T", bound=BaseModel)

# Sources which contain inner connections to validate
HAS_INNER_CONNECTION = {"Airflow"}

# Build a service type map dynamically from JSON Schema covered types
SERVICE_TYPE_MAP = {
    "Backend": PipelineConnection,  # For Airflow backend
    **{service: ApiConnection for service in ApiServiceType.__members__},  # noqa: C420
    **{service: DatabaseConnection for service in DatabaseServiceType.__members__},  # noqa: C420
    **{service: DashboardConnection for service in DashboardServiceType.__members__},  # noqa: C420
    **{service: MessagingConnection for service in MessagingServiceType.__members__},  # noqa: C420
    **{service: MetadataConnection for service in MetadataServiceType.__members__},  # noqa: C420
    **{service: PipelineConnection for service in PipelineServiceType.__members__},  # noqa: C420
    **{service: MlModelConnection for service in MlModelServiceType.__members__},  # noqa: C420
    **{service: StorageConnection for service in StorageServiceType.__members__},  # noqa: C420
    **{service: SearchConnection for service in SearchServiceType.__members__},  # noqa: C420
    **{service: SecurityConnection for service in SecurityServiceType.__members__},  # noqa: C420
    **{service: DriveConnection for service in DriveServiceType.__members__},  # noqa: C420
}

SOURCE_CONFIG_CLASS_MAP = {
    ApiMetadataConfigType.ApiMetadata.value: ApiServiceMetadataPipeline,
    DashboardMetadataConfigType.DashboardMetadata.value: DashboardServiceMetadataPipeline,
    ProfilerConfigType.Profiler.value: DatabaseServiceProfilerPipeline,
    DatabaseUsageConfigType.DatabaseUsage.value: DatabaseServiceQueryUsagePipeline,
    MessagingMetadataConfigType.MessagingMetadata.value: MessagingServiceMetadataPipeline,
    PipelineMetadataConfigType.PipelineMetadata.value: PipelineServiceMetadataPipeline,
    MlModelMetadataConfigType.MlModelMetadata.value: MlModelServiceMetadataPipeline,
    DatabaseMetadataConfigType.DatabaseMetadata.value: DatabaseServiceMetadataPipeline,
    StorageMetadataConfigType.StorageMetadata.value: StorageServiceMetadataPipeline,
    SearchMetadataConfigType.SearchMetadata.value: SearchServiceMetadataPipeline,
    SecurityMetadataConfigType.SecurityMetadata.value: SecurityServiceMetadataPipeline,
    DriveMetadataConfigType.DriveMetadata.value: DriveServiceMetadataPipeline,
    DbtConfigType.DBT.value: DbtPipeline,
}

DBT_CONFIG_TYPE_MAP = {
    "cloud": DbtCloudConfig,
    "local": DbtLocalConfig,
    "http": DbtHttpConfig,
    "s3": DbtS3Config,
    "gcs": DbtGcsConfig,
    "azure": DbtAzureConfig,
}


class ParsingConfigurationError(Exception):
    """A parsing configuration error has happened"""


class InvalidWorkflowException(Exception):  # noqa: N818
    """
    Raise when encountering errors with the workflow configuration
    """


def get_service_type(
    source_type: str,
) -> (
    type[ApiConnection]
    | type[DashboardConnection]
    | type[DatabaseConnection]
    | type[MessagingConnection]
    | type[MetadataConnection]
    | type[PipelineConnection]
    | type[MlModelConnection]
    | type[DriveConnection]
):
    """
    Return the service type for a source string
    :param source_type: source string
    :return: service connection type
    """
    service_tye = SERVICE_TYPE_MAP.get(source_type)

    if service_tye:
        return service_tye

    raise ValueError(f"Cannot find the service type of {source_type}")


def get_source_config_class(
    source_config_type: str,
) -> (
    type[ApiServiceMetadataPipeline]
    | type[DashboardServiceMetadataPipeline]
    | type[DatabaseServiceProfilerPipeline]
    | type[DatabaseServiceQueryUsagePipeline]
    | type[MessagingServiceMetadataPipeline]
    | type[PipelineServiceMetadataPipeline]
    | type[MlModelServiceMetadataPipeline]
    | type[DatabaseServiceMetadataPipeline]
    | type[DriveServiceMetadataPipeline]
    | type[DbtPipeline]
):
    """
    Return the source config type for a source string
    :param source_config_type: source config type string
    :return: source config class
    """
    source_config_class = SOURCE_CONFIG_CLASS_MAP.get(source_config_type)

    if source_config_class:
        return source_config_class

    raise ValueError(
        f"Cannot determine the sourceConfig type for type {source_config_type}. "
        f"Verify the sourceConfig spelling and that it is supported."
    )


def get_connection_class(
    source_type: str,
    service_type: type[ApiConnection]
    | type[DashboardConnection]
    | type[DatabaseConnection]
    | type[MessagingConnection]
    | type[MetadataConnection]
    | type[PipelineConnection]
    | type[MlModelConnection]
    | type[DriveConnection],
) -> type[T]:
    """
    Build the connection class path, import and return it.

    Handles connection module imports with automatic fallback for services
    that use all-lowercase naming (SAS, SQLite, SSAS) instead of camelCase.

    :param source_type: e.g., Glue, SAS, BigQuery
    :param service_type: e.g., DatabaseConnection
    :return: e.g., GlueConnection, SASConnection
    """
    module_path = ".".join(service_type.__module__.split(".")[:-1])
    connection_path = service_type.__name__.lower().replace("connection", "")
    class_name = source_type + "Connection"

    connection_module = source_type[0].lower() + source_type[1:] + "Connection"
    class_path = f"{module_path}.connections.{connection_path}.{connection_module}"

    try:
        return getattr(
            __import__(class_path, globals(), locals(), [class_name]),
            class_name,
        )
    except (ImportError, ModuleNotFoundError):
        # Fallback to all-lowercase for services with non-standard naming (SAS, SQLite, SSAS)
        connection_module = source_type.lower() + "Connection"
        class_path = f"{module_path}.connections.{connection_path}.{connection_module}"
        return getattr(
            __import__(class_path, globals(), locals(), [class_name]),
            class_name,
        )


def _parse_validation_err(validation_error: ValidationError) -> str:
    """
    Convert the validation error into a message to log
    """
    extra_fields = [
        (
            f"Extra parameter '{err.get('loc')[0]}'"
            if len(err.get("loc")) == 1
            else f"Extra parameter in {err.get('loc')}"
        )
        for err in validation_error.errors()
        if err.get("type") == "extra_forbidden"
    ]

    missing_fields = [
        (
            f"Missing parameter '{err.get('loc')[0]}'"
            if len(err.get("loc")) == 1
            else f"Missing parameter in {err.get('loc')}"
        )
        for err in validation_error.errors()
        if err.get("type") == "missing"
    ]

    invalid_fields = [
        (
            f"Invalid parameter value for '{err.get('loc')[0]}'"
            if len(err.get("loc")) == 1
            else f"Invalid parameter value for {err.get('loc')}"
        )
        for err in validation_error.errors()
        if err.get("type") not in ("missing", "extra_forbidden")
    ]

    return "\t - " + "\n\t - ".join(extra_fields + missing_fields + invalid_fields)


def _config_parsing_error(object_name: str, validation_error: ValidationError) -> ParsingConfigurationError:
    """
    Build the error raised when a configuration does not parse, listing the fields that failed
    """
    return ParsingConfigurationError(
        f"We encountered an error parsing the configuration of your {object_name}.\n"
        "You might need to review your config based on the original cause of this failure:\n"
        f"{_parse_validation_err(validation_error)}"
    )


def _unsafe_parse_config(config: dict, cls: type[T], message: str) -> None:
    """
    Given a config dictionary and the class it should match,
    try to parse it or log the given message
    """
    logger.debug("Parsing message: [%s]", message)
    # Parse the service connection dictionary with the scoped class
    try:
        cls.model_validate(config)
    except ValidationError as err:
        logger.debug(
            "The supported properties for %s are %s",
            cls.__name__,
            list(cls.model_fields.keys()),
        )
        raise err  # noqa: TRY201


def _unsafe_parse_dbt_config(config: dict, cls: type[T], message: str) -> None:
    """
    Given a config dictionary and the class it should match,
    try to parse it or log the given message
    """
    logger.debug("Parsing message: [%s]", message)
    try:
        # Parse the oneOf config types of dbt to check
        dbt_config_type = config["dbtConfigSource"]["dbtConfigType"]
        dbt_config_class = DBT_CONFIG_TYPE_MAP.get(dbt_config_type)
        dbt_config_class.model_validate(config["dbtConfigSource"])

        # Parse the entire dbtPipeline object
        cls.model_validate(config)
    except ValidationError as err:
        logger.debug(
            "The supported properties for %s are %s",
            cls.__name__,
            list(cls.model_fields.keys()),
        )
        raise err  # noqa: TRY201


def _parse_inner_connection(config_dict: dict) -> None:
    """
    Parse the inner connection of the flagged connectors

    :param config_dict: JSON configuration
    """
    inner_source_type = config_dict["type"]
    inner_service_type = get_service_type(inner_source_type)
    inner_connection_class = get_connection_class(inner_source_type, inner_service_type)
    _unsafe_parse_config(
        config=config_dict,
        cls=inner_connection_class,
        message="Error parsing the inner service connection",
    )


def parse_service_connection(config_dict: dict) -> None:
    """
    Parse the service connection and raise any scoped
    errors during the validation process

    :param config_dict: JSON configuration
    """
    # Unsafe access to the keys. Allow a KeyError if the config is not well formatted
    if config_dict["source"].get("serviceConnection"):
        source_type = config_dict["source"]["serviceConnection"]["config"].get("type")
        if source_type is None:
            raise InvalidWorkflowException("Missing type in the serviceConnection config")

        service_type = get_service_type(source_type)
        connection_class = get_connection_class(source_type, service_type)
        logger.debug("Parsing workflow configuration with %s", connection_class.__name__)

        if source_type in HAS_INNER_CONNECTION:
            # We will first parse the inner `connection` configuration
            _parse_inner_connection(
                config_dict["source"]["serviceConnection"]["config"]["connection"]["config"]["connection"]
            )

        # Parse the service connection dictionary with the scoped class
        _unsafe_parse_config(
            config=config_dict["source"]["serviceConnection"]["config"],
            cls=connection_class,
            message="Error parsing the service connection",
        )


def parse_source_config(config_dict: dict) -> None:
    """
    Parse the sourceConfig to help catch any config
    misconfigurations

    :param config_dict: JSON configuration
    """
    # Parse the source config
    source_config_type = config_dict["source"]["sourceConfig"]["config"].get("type")

    if source_config_type is None:
        raise InvalidWorkflowException("Missing type in the sourceConfig config")

    source_config_class = get_source_config_class(source_config_type)

    if source_config_class == DbtPipeline:
        _unsafe_parse_dbt_config(
            config=config_dict["source"]["sourceConfig"]["config"],
            cls=source_config_class,
            message="Error parsing the dbt source config",
        )

    _unsafe_parse_config(
        config=config_dict["source"]["sourceConfig"]["config"],
        cls=source_config_class,
        message="Error parsing the source config",
    )


def parse_workflow_source(config_dict: dict) -> None:
    """
    Validate the parsing of the source in the config dict.
    This is our first stop as most issues happen when
    passing the source information.

    :param config_dict: JSON configuration
    """
    parse_service_connection(config_dict)
    parse_source_config(config_dict)


SPACY_MODEL_ANY_LANGUAGE_ERROR = (
    "'spacyModel' cannot be set when 'classificationLanguage' is 'any'. "
    "Select a specific classification language or omit 'spacyModel' so each language uses its default model."
)


def _normalized_classification_language(value: object) -> str | None:
    raw = value.value if isinstance(value, Enum) else value
    if not isinstance(raw, str):
        return None
    normalized = raw.strip().lower()
    return normalized or None


def _validate_auto_classification_config(config_obj: object) -> None:
    if isinstance(
        config_obj,
        (
            DatabaseServiceAutoClassificationPipeline,
            StorageServiceAutoClassificationPipeline,
            MessagingServiceAutoClassificationPipeline,
        ),
    ):
        language = config_obj.classificationLanguage
        spacy_model = config_obj.spacyModel
    elif isinstance(config_obj, dict) and (
        config_obj.get("type") == "AutoClassification"
        or "classificationLanguage" in config_obj
        or "spacyModel" in config_obj
    ):
        language = config_obj.get("classificationLanguage")
        spacy_model = config_obj.get("spacyModel")
    else:
        return

    if _normalized_classification_language(language) == "any" and spacy_model is not None:
        raise ParsingConfigurationError(SPACY_MODEL_ANY_LANGUAGE_ERROR)


def _extract_workflow_source_config(config_dict: object) -> object:
    if not isinstance(config_dict, dict):
        return None
    source = config_dict.get("source")
    if not isinstance(source, dict):
        return None
    source_config = source.get("sourceConfig")
    if not isinstance(source_config, dict):
        return None
    return source_config.get("config")


def _extract_pipeline_source_config(config_dict: object) -> object:
    if not isinstance(config_dict, dict):
        return None
    source_config = config_dict.get("sourceConfig")
    if not isinstance(source_config, dict):
        return None
    return source_config.get("config")


def _preprocess_auto_classification_config(config_dict: dict) -> None:
    """
    Preprocess AutoClassification configs to ensure correct type before Pydantic validation.

    When sourceConfig.config has type="AutoClassification", we need to determine if it's
    a Storage, Messaging, or Database classification pipeline and pre-validate with the correct class.
    This prevents Pydantic from defaulting to the wrong union member.

    :param config_dict: Workflow config dict (mutated in place)
    """
    try:
        source_config_type = config_dict.get("source", {}).get("sourceConfig", {}).get("config", {}).get("type")

        if source_config_type == "AutoClassification":
            source_type = config_dict["source"].get("type")

            if not source_type:
                return

            service_type = get_service_type_from_source_type(source_type)

            if service_type == ServiceType.Storage:
                pipeline_class = StorageServiceAutoClassificationPipeline
            elif service_type == ServiceType.Messaging:
                pipeline_class = MessagingServiceAutoClassificationPipeline
            elif service_type == ServiceType.Database:
                pipeline_class = DatabaseServiceAutoClassificationPipeline
            else:
                return

            config_data = config_dict["source"]["sourceConfig"]["config"]
            validated_config = pipeline_class.model_validate(config_data)

            config_dict["source"]["sourceConfig"]["config"] = validated_config

    except (KeyError, AttributeError, ValidationError) as exc:
        logger.debug(f"Could not preprocess auto-classification config: {exc}")


def parse_workflow_config_gracefully(
    config_dict: dict,
) -> OpenMetadataWorkflowConfig:
    """
    This function either correctly parses the pydantic class, or
    throws a scoped error while fetching the required source connection
    class.

    If there is a validation error, two things can happen:
    - We find out the ValidationError scoping the search to serviceConnection, sourceConfig or securityConfig
    - There is something strange going on with the config, and we find another wild Exception.

    Therefore, we first need to catch any ValidationError and raise that immediately (this is the expected case).
    Otherwise, we throw a message and raise the original ValidationError to point to the root cause.

    :param config_dict: JSON workflow config
    :return:workflow config or scoped error
    """

    _validate_auto_classification_config(_extract_workflow_source_config(config_dict))
    _preprocess_auto_classification_config(config_dict)

    try:
        workflow_config = OpenMetadataWorkflowConfig.model_validate(config_dict)
        _validate_auto_classification_config(
            workflow_config.source.sourceConfig.config
            if workflow_config.source and workflow_config.source.sourceConfig
            else None
        )
        return workflow_config  # noqa: TRY300

    except ValidationError as original_error:
        try:
            parse_workflow_source(config_dict)
            WorkflowConfig.model_validate(config_dict["workflowConfig"])
        except (ValidationError, InvalidWorkflowException) as scoped_error:
            if isinstance(scoped_error, ValidationError):
                # Let's catch validations of internal Workflow models, not the Workflow itself
                raise _config_parsing_error(scoped_error.title or "workflow", scoped_error)  # noqa: B904
            raise scoped_error  # noqa: TRY201
        except Exception:  # Let's just raise the original error if any internal logic fails
            raise _config_parsing_error("workflow", original_error)  # noqa: B904

        # The scoped checks only cover the source and workflowConfig, so the failure is elsewhere
        # (sink, processor, stage, bulkSink or a top-level key): report the original error.
        raise _config_parsing_error("workflow", original_error) from original_error


def parse_ingestion_pipeline_config_gracefully(
    config_dict: dict,
) -> IngestionPipeline:
    """
    This function either correctly parses the pydantic class, or
    throws a scoped error while fetching the required source connection
    class.

    :param config_dict: JSON ingestion pipeline config
    :return:Ingestion Pipeline config or scoped error
    """

    _validate_auto_classification_config(_extract_pipeline_source_config(config_dict))

    try:
        ingestion_pipeline = IngestionPipeline.model_validate(config_dict)
        _validate_auto_classification_config(
            ingestion_pipeline.sourceConfig.config if ingestion_pipeline.sourceConfig else None
        )
        return ingestion_pipeline  # noqa: TRY300

    except ValidationError as original_error:
        source_config = _extract_pipeline_source_config(config_dict)
        if isinstance(source_config, dict):
            _parse_pipeline_source_config(source_config)

        # The sourceConfig is valid or missing, so the original error is the one to report
        raise _config_parsing_error("Ingestion Pipeline", original_error) from original_error


def _parse_pipeline_source_config(source_config: dict) -> None:
    """
    Parse the sourceConfig of an ingestion pipeline with the class its type points to
    """
    source_config_type = source_config.get("type")

    if source_config_type is None:
        raise InvalidWorkflowException("Missing type in the sourceConfig config")

    _unsafe_parse_config(
        config=source_config,
        cls=get_source_config_class(source_config_type),
        message="Error parsing the source config",
    )


def _extract_automation_connection_config(config_dict: object) -> object:
    if not isinstance(config_dict, dict):
        return None
    request = config_dict.get("request")
    if not isinstance(request, dict):
        return None
    connection = request.get("connection")
    if not isinstance(connection, dict):
        return None
    return connection.get("config")


def _parse_automation_connection_config(connection_config: dict) -> None:
    """
    Parse the connection of an automation workflow with the class its type points to
    """
    source_type = connection_config.get("type")

    if source_type is None:
        raise InvalidWorkflowException("Missing type in the connection config")

    service_type = get_service_type(source_type)
    connection_class = get_connection_class(source_type, service_type)
    logger.debug("Parsing workflow configuration with %s", connection_class.__name__)

    inner_connection = connection_config.get("connection")
    if source_type in HAS_INNER_CONNECTION and isinstance(inner_connection, dict):
        # We will first parse the inner `connection` configuration
        _parse_inner_connection(inner_connection)

    # Parse the service connection dictionary with the scoped class
    _unsafe_parse_config(
        config=connection_config,
        cls=connection_class,
        message="Error parsing the service connection",
    )


def parse_automation_workflow_gracefully(
    config_dict: dict,
) -> AutomationWorkflow:
    """
    This function either correctly parses the pydantic class, or
    throws a scoped error while fetching the required source connection
    class.

    :param config_dict: JSON AutomationWorkflow config
    :return: AutomationWorkflow config or scoped error
    """

    try:
        automation_workflow = AutomationWorkflow.model_validate(config_dict)
        return automation_workflow  # noqa: RET504, TRY300

    except ValidationError as original_error:
        connection_config = _extract_automation_connection_config(config_dict)
        if isinstance(connection_config, dict):
            _parse_automation_connection_config(connection_config)

        # The connection is valid or missing, so the original error is the one to report
        raise _config_parsing_error("Automation Workflow", original_error) from original_error
