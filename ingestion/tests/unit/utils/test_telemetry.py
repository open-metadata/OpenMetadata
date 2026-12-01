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
import http.server
import json
import logging
import os
import subprocess
import sys
import threading

import pytest

from metadata.utils import telemetry
from metadata.utils.logger import JsonLogFormatter

OTEL_ENV = (
    "OTEL_EXPORTER_OTLP_ENDPOINT",
    "OTEL_EXPORTER_OTLP_TRACES_ENDPOINT",
    "OTEL_EXPORTER_OTLP_METRICS_ENDPOINT",
    "OTEL_SDK_DISABLED",
    "OTEL_EXPORTER_OTLP_PROTOCOL",
)


@pytest.fixture(autouse=True)
def clean_state(monkeypatch):
    for name in OTEL_ENV:
        monkeypatch.delenv(name, raising=False)
    monkeypatch.setattr(telemetry, "_tracer_provider", None)
    monkeypatch.setattr(telemetry, "_meter_provider", None)
    monkeypatch.setattr(telemetry, "_instruments", {})


def test_disabled_without_endpoint():
    assert telemetry.setup_telemetry() is False
    with telemetry.start_span("noop"):
        pass
    telemetry.record_workflow_run("MetadataWorkflow", "success", 1.0, 1, 0, 0, 0)


def test_sdk_disabled_flag_wins(monkeypatch):
    monkeypatch.setenv("OTEL_EXPORTER_OTLP_ENDPOINT", "http://localhost:4317")
    monkeypatch.setenv("OTEL_SDK_DISABLED", "true")
    assert telemetry.is_telemetry_requested() is False


def test_unsupported_protocol_disables(monkeypatch):
    monkeypatch.setenv("OTEL_EXPORTER_OTLP_ENDPOINT", "http://localhost:4317")
    monkeypatch.setenv("OTEL_EXPORTER_OTLP_PROTOCOL", "carrier-pigeon")
    assert telemetry.setup_telemetry() is False


def test_spans_metrics_and_log_correlation(monkeypatch):
    pytest.importorskip("opentelemetry.sdk")
    from opentelemetry.sdk.metrics import MeterProvider
    from opentelemetry.sdk.metrics.export import InMemoryMetricReader
    from opentelemetry.sdk.trace import TracerProvider
    from opentelemetry.sdk.trace.export import SimpleSpanProcessor
    from opentelemetry.sdk.trace.export.in_memory_span_exporter import InMemorySpanExporter

    spans = InMemorySpanExporter()
    tracer_provider = TracerProvider()
    tracer_provider.add_span_processor(SimpleSpanProcessor(spans))
    reader = InMemoryMetricReader()
    monkeypatch.setattr(telemetry, "_tracer_provider", tracer_provider)
    monkeypatch.setattr(telemetry, "_meter_provider", MeterProvider(metric_readers=[reader]))

    record = logging.LogRecord("metadata.Test", logging.INFO, __file__, 1, "in span", (), None)
    with telemetry.start_span("workflow.execute", {"workflow.type": "MetadataWorkflow"}):
        logged = json.loads(JsonLogFormatter().format(record))
    telemetry.record_workflow_run("MetadataWorkflow", "success", 2.5, 10, 1, 2, 3)

    (span,) = spans.get_finished_spans()
    assert span.name == "workflow.execute"
    assert logged["trace_id"] == format(span.context.trace_id, "032x")
    assert logged["span_id"] == format(span.context.span_id, "016x")

    names = {
        metric.name
        for rm in reader.get_metrics_data().resource_metrics
        for sm in rm.scope_metrics
        for metric in sm.metrics
    }
    assert {
        "openmetadata.ingestion.workflow.runs",
        "openmetadata.ingestion.workflow.duration",
        "openmetadata.ingestion.records",
        "openmetadata.ingestion.failures",
    } <= names


@pytest.mark.parametrize(
    "env, expected",
    [
        ({}, "openmetadata-ingestion"),
        ({"OTEL_SERVICE_NAME": "from-env"}, "from-env"),
        ({"OTEL_RESOURCE_ATTRIBUTES": "service.name=from-attrs"}, "from-attrs"),
    ],
)
def test_service_name_default_does_not_override_env(monkeypatch, env, expected):
    pytest.importorskip("opentelemetry.sdk")
    monkeypatch.setenv("OTEL_EXPORTER_OTLP_ENDPOINT", "http://127.0.0.1:4318")
    monkeypatch.setenv("OTEL_EXPORTER_OTLP_PROTOCOL", "http/protobuf")
    for name in ("OTEL_SERVICE_NAME", "OTEL_RESOURCE_ATTRIBUTES"):
        monkeypatch.delenv(name, raising=False)
    for name, value in env.items():
        monkeypatch.setenv(name, value)

    assert telemetry.setup_telemetry() is True
    assert telemetry._tracer_provider.resource.attributes["service.name"] == expected


def test_setup_is_idempotent(monkeypatch):
    pytest.importorskip("opentelemetry.sdk")
    pytest.importorskip("opentelemetry.exporter.otlp.proto.http")
    monkeypatch.setenv("OTEL_EXPORTER_OTLP_ENDPOINT", "http://127.0.0.1:4318")
    monkeypatch.setenv("OTEL_EXPORTER_OTLP_PROTOCOL", "http/protobuf")

    assert telemetry.setup_telemetry() is True
    provider = telemetry._tracer_provider

    assert telemetry.setup_telemetry() is True
    assert telemetry._tracer_provider is provider


def test_grpc_is_the_default_protocol():
    pytest.importorskip("opentelemetry.exporter.otlp.proto.grpc")

    span_exporter = telemetry._span_exporter("grpc")
    metric_exporter = telemetry._metric_exporter("grpc")
    try:
        assert type(span_exporter).__module__.startswith("opentelemetry.exporter.otlp.proto.grpc")
        assert type(metric_exporter).__module__.startswith("opentelemetry.exporter.otlp.proto.grpc")
    finally:
        span_exporter.shutdown()
        metric_exporter.shutdown()


def test_missing_sdk_disables_telemetry(monkeypatch, caplog):
    monkeypatch.setenv("OTEL_EXPORTER_OTLP_ENDPOINT", "http://127.0.0.1:4318")
    monkeypatch.setitem(sys.modules, "opentelemetry.sdk.trace", None)

    with caplog.at_level(logging.WARNING):
        assert telemetry.setup_telemetry() is False

    assert "SDK is not installed" in caplog.text
    assert telemetry._tracer_provider is None


def test_setup_failure_never_raises(monkeypatch, caplog):
    pytest.importorskip("opentelemetry.sdk")
    monkeypatch.setenv("OTEL_EXPORTER_OTLP_ENDPOINT", "http://127.0.0.1:4318")
    monkeypatch.setenv("OTEL_EXPORTER_OTLP_PROTOCOL", "http/protobuf")

    def broken_exporter(_protocol):
        raise RuntimeError("collector config is broken")

    monkeypatch.setattr(telemetry, "_span_exporter", broken_exporter)

    with caplog.at_level(logging.WARNING):
        assert telemetry.setup_telemetry() is False

    assert "Could not initialise OpenTelemetry export" in caplog.text
    assert telemetry._tracer_provider is None
    assert telemetry._meter_provider is None


def test_workflow_instruments_are_created_once():
    pytest.importorskip("opentelemetry.sdk")
    from opentelemetry.sdk.metrics import MeterProvider

    telemetry._meter_provider = MeterProvider()

    telemetry.record_workflow_run("MetadataWorkflow", "success", 1.0, 1, 0, 0, 0)
    created = dict(telemetry._instruments)
    telemetry.record_workflow_run("MetadataWorkflow", "failure", 2.0, 2, 0, 1, 0)

    assert len(created) == 6
    assert telemetry._instruments == created


def test_recording_failure_never_raises():
    class BrokenMeterProvider:
        def get_meter(self, *_args, **_kwargs):
            raise RuntimeError("meter is broken")

    telemetry._meter_provider = BrokenMeterProvider()

    telemetry.record_workflow_run("MetadataWorkflow", "success", 1.0, 1, 0, 0, 0)


def test_each_signal_is_exported_once_per_process():
    pytest.importorskip("opentelemetry.sdk")
    pytest.importorskip("opentelemetry.exporter.otlp.proto.http")
    received: list[str] = []

    class Receiver(http.server.BaseHTTPRequestHandler):
        def do_POST(self):
            self.rfile.read(int(self.headers["Content-Length"]))
            received.append(self.path)
            self.send_response(200)
            self.send_header("Content-Length", "0")
            self.end_headers()

        def log_message(self, *args):
            pass

    server = http.server.HTTPServer(("127.0.0.1", 0), Receiver)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    script = (
        "from metadata.utils import telemetry\n"
        "telemetry.setup_telemetry()\n"
        "with telemetry.start_span('workflow.execute'):\n"
        "    pass\n"
        "telemetry.record_workflow_run('MetadataWorkflow', 'success', 1.0, 1, 0, 0, 0)\n"
    )
    env = {
        **os.environ,
        "OTEL_EXPORTER_OTLP_ENDPOINT": f"http://127.0.0.1:{server.server_port}",
        "OTEL_EXPORTER_OTLP_PROTOCOL": "http/protobuf",
    }
    try:
        subprocess.run([sys.executable, "-c", script], env=env, check=True, timeout=120)
    finally:
        server.shutdown()

    assert received.count("/v1/metrics") == 1
    assert received.count("/v1/traces") == 1
