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
"""
Optional OpenTelemetry export (traces and metrics) for ingestion workflows.

Telemetry is opt-in and configured only through the standard OpenTelemetry
environment variables, so the same image can run with or without a collector:

* OTEL_EXPORTER_OTLP_ENDPOINT (or the _TRACES_/_METRICS_ variants): enables export
* OTEL_EXPORTER_OTLP_PROTOCOL: `grpc` (default) or `http/protobuf`
* OTEL_EXPORTER_OTLP_HEADERS, OTEL_EXPORTER_OTLP_TIMEOUT: read by the exporters
* OTEL_SERVICE_NAME, OTEL_RESOURCE_ATTRIBUTES: read by the SDK `Resource`
* OTEL_SDK_DISABLED=true: force-disable

Requires the `otel` extra (`pip install "openmetadata-ingestion[otel]"`). Without it
every function here is a no-op, so workflows never depend on the SDK being present.

There is deliberately no explicit flush at the end of a workflow: the SDK providers shut
down at interpreter exit and export what they hold then. Flushing as well would send every
metric twice, because the shutdown export repeats the cumulative values. The cost is that
nothing is exported if the process is killed or leaves through `os._exit`.
"""

import os
from contextlib import AbstractContextManager, nullcontext
from typing import Any

from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

DEFAULT_SERVICE_NAME = "openmetadata-ingestion"
INSTRUMENTATION_NAME = "metadata.ingestion"

_ENDPOINT_ENV_VARS = (
    "OTEL_EXPORTER_OTLP_ENDPOINT",
    "OTEL_EXPORTER_OTLP_TRACES_ENDPOINT",
    "OTEL_EXPORTER_OTLP_METRICS_ENDPOINT",
)

_tracer_provider: Any = None
_meter_provider: Any = None
_instruments: dict[str, Any] = {}


def is_telemetry_requested() -> bool:
    """True when the environment asks for OTLP export and does not disable the SDK"""
    if os.getenv("OTEL_SDK_DISABLED", "").strip().lower() == "true":
        return False
    return any(os.getenv(name) for name in _ENDPOINT_ENV_VARS)


def _span_exporter(protocol: str) -> Any:
    if protocol == "http/protobuf":
        from opentelemetry.exporter.otlp.proto.http.trace_exporter import (  # pylint: disable=import-outside-toplevel
            OTLPSpanExporter,
        )
    else:
        from opentelemetry.exporter.otlp.proto.grpc.trace_exporter import (  # pylint: disable=import-outside-toplevel
            OTLPSpanExporter,
        )
    return OTLPSpanExporter()


def _metric_exporter(protocol: str) -> Any:
    if protocol == "http/protobuf":
        from opentelemetry.exporter.otlp.proto.http.metric_exporter import (  # pylint: disable=import-outside-toplevel
            OTLPMetricExporter,
        )
    else:
        from opentelemetry.exporter.otlp.proto.grpc.metric_exporter import (  # pylint: disable=import-outside-toplevel
            OTLPMetricExporter,
        )
    return OTLPMetricExporter()


def setup_telemetry(service_name: str = DEFAULT_SERVICE_NAME) -> bool:
    """
    Install OTLP trace and metric providers when requested via the environment.

    Idempotent. Never raises: a misconfigured or unavailable collector must not fail a workflow.

    :return: True when export is active
    """
    global _tracer_provider, _meter_provider  # noqa: PLW0603

    if _tracer_provider is not None:
        return True
    if not is_telemetry_requested():
        return False

    protocol = os.getenv("OTEL_EXPORTER_OTLP_PROTOCOL", "grpc").strip().lower()
    if protocol not in ("grpc", "http/protobuf"):
        logger.warning("Unsupported OTEL_EXPORTER_OTLP_PROTOCOL [%s]; telemetry disabled.", protocol)
        return False

    try:
        from opentelemetry import metrics, trace  # pylint: disable=import-outside-toplevel
        from opentelemetry.sdk.metrics import MeterProvider  # pylint: disable=import-outside-toplevel
        from opentelemetry.sdk.metrics.export import (  # pylint: disable=import-outside-toplevel
            PeriodicExportingMetricReader,
        )
        from opentelemetry.sdk.resources import SERVICE_NAME, Resource  # pylint: disable=import-outside-toplevel
        from opentelemetry.sdk.trace import TracerProvider  # pylint: disable=import-outside-toplevel
        from opentelemetry.sdk.trace.export import BatchSpanProcessor  # pylint: disable=import-outside-toplevel
    except ImportError:
        logger.warning(
            "OpenTelemetry export was requested but the SDK is not installed. "
            "Install it with `pip install 'openmetadata-ingestion[otel]'`."
        )
        return False

    try:
        # Passing SERVICE_NAME to Resource.create() would override OTEL_SERVICE_NAME and
        # OTEL_RESOURCE_ATTRIBUTES, so the default only applies when the SDK found no name.
        resource = Resource.create()
        if str(resource.attributes.get(SERVICE_NAME, "")).startswith("unknown_service"):
            resource = resource.merge(Resource({SERVICE_NAME: service_name}))

        tracer_provider = TracerProvider(resource=resource)
        tracer_provider.add_span_processor(BatchSpanProcessor(_span_exporter(protocol)))

        meter_provider = MeterProvider(
            resource=resource,
            metric_readers=[PeriodicExportingMetricReader(_metric_exporter(protocol))],
        )

        trace.set_tracer_provider(tracer_provider)
        metrics.set_meter_provider(meter_provider)
    except Exception as exc:  # pylint: disable=broad-except
        logger.warning("Could not initialise OpenTelemetry export: %s", exc)
        logger.debug("OpenTelemetry setup failure", exc_info=True)
        return False

    _tracer_provider = tracer_provider
    _meter_provider = meter_provider
    logger.info("OpenTelemetry export enabled (protocol: %s)", protocol)
    return True


def start_span(name: str, attributes: dict[str, Any] | None = None) -> AbstractContextManager[Any]:
    """Context manager for a span. A no-op context when export is not active."""
    if _tracer_provider is None:
        return nullcontext()
    return _tracer_provider.get_tracer(INSTRUMENTATION_NAME).start_as_current_span(name, attributes=attributes)


def _instrument(kind: str, name: str, unit: str, description: str) -> Any:
    key = f"{kind}:{name}"
    if key not in _instruments:
        meter = _meter_provider.get_meter(INSTRUMENTATION_NAME)
        factory = meter.create_histogram if kind == "histogram" else meter.create_counter
        _instruments[key] = factory(name, unit=unit, description=description)
    return _instruments[key]


def record_workflow_run(
    workflow_type: str,
    state: str,
    duration_seconds: float,
    records: int,
    updated_records: int,
    failures: int,
    warnings: int,
) -> None:
    """
    Emit the end-of-run metrics. Attributes stay low-cardinality on purpose (workflow type and
    final state only): pipeline FQN and run id belong on spans, not on metric series.
    """
    if _meter_provider is None:
        return
    try:
        attributes = {"workflow.type": workflow_type, "workflow.state": state}
        _instrument("counter", "openmetadata.ingestion.workflow.runs", "{run}", "Workflow runs").add(1, attributes)
        _instrument("histogram", "openmetadata.ingestion.workflow.duration", "s", "Workflow execution time").record(
            duration_seconds, attributes
        )
        type_attributes = {"workflow.type": workflow_type}
        for name, value, description in (
            ("openmetadata.ingestion.records", records, "Records processed"),
            ("openmetadata.ingestion.records.updated", updated_records, "Records updated"),
            ("openmetadata.ingestion.failures", failures, "Processing failures"),
            ("openmetadata.ingestion.warnings", warnings, "Processing warnings"),
        ):
            _instrument("counter", name, "{record}", description).add(value, type_attributes)
    except Exception:  # pylint: disable=broad-except
        logger.debug("Could not record workflow metrics", exc_info=True)
