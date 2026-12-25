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

from airflow.models import DagRun
from flask import Response, jsonify, make_response

from metadata.generated.schema.entity.services.ingestionPipelines.ingestionPipeline import (
    PipelineStatus,
)
from metadata.utils.helpers import datetime_to_ts
from openmetadata_managed_apis.utils.pipeline_run_id import pipeline_run_id


class ApiResponse:
    """
    Helper class to respond API calls
    """

    STATUS_OK = 200
    STATUS_BAD_REQUEST = 400
    STATUS_UNAUTHORIZED = 401
    STATUS_NOT_FOUND = 404
    STATUS_CONFLICT = 409
    STATUS_SERVER_ERROR = 500
    UNEXPECTED_ERROR = "An unexpected problem occurred"

    @staticmethod
    def standard_response(status, response_obj) -> Response:
        # jsonify pins Content-Type to application/json so callers that
        # interpolate user-controlled values into the payload cannot have
        # their response rendered as HTML.
        return make_response(jsonify(response_obj), status)

    @staticmethod
    def success(response_obj: dict | None | list | None = None):
        response_body = response_obj if response_obj is not None else {}
        return ApiResponse.standard_response(ApiResponse.STATUS_OK, response_body)

    @staticmethod
    def error(status, error):
        if not isinstance(status, int):
            status = ApiResponse.STATUS_SERVER_ERROR
        if status >= ApiResponse.STATUS_SERVER_ERROR:
            error = ApiResponse.UNEXPECTED_ERROR
        return ApiResponse.standard_response(status, {"error": error})

    @staticmethod
    def bad_request(error):
        return ApiResponse.error(ApiResponse.STATUS_BAD_REQUEST, error)

    @staticmethod
    def not_found(error="Resource not found"):
        return ApiResponse.error(ApiResponse.STATUS_NOT_FOUND, error)

    @staticmethod
    def unauthorized(error="Not authorized to access this resource"):
        return ApiResponse.error(ApiResponse.STATUS_UNAUTHORIZED, error)

    @staticmethod
    def server_error():
        return ApiResponse.error(ApiResponse.STATUS_SERVER_ERROR, ApiResponse.UNEXPECTED_ERROR)


class ResponseFormat:
    """
    Handle how to manage responses
    """

    @staticmethod
    def format_dag_run_state(dag_run: DagRun) -> PipelineStatus:
        """
        Build the pipeline status
        """
        # Airflow 3.x uses logical_date instead of execution_date
        logical_date = getattr(dag_run, "logical_date", None) or getattr(dag_run, "execution_date", None)
        return PipelineStatus(
            pipelineState=dag_run.get_state(),
            runId=str(pipeline_run_id(dag_run.dag_id, dag_run.run_id)),
            startDate=datetime_to_ts(dag_run.start_date),
            endDate=datetime_to_ts(dag_run.end_date),
            timestamp=datetime_to_ts(logical_date),
        )
