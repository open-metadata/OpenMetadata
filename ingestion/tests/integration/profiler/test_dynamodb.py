import boto3
import pytest

from metadata.generated.schema.entity.data.table import Column, Constraint, DataType, Table
from metadata.generated.schema.entity.services.databaseService import DatabaseService
from metadata.generated.schema.metadataIngestion.databaseServiceAutoClassificationPipeline import (
    AutoClassificationConfigType,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    LogLevels,
    OpenMetadataWorkflowConfig,
    Sink,
    Source,
    SourceConfig,
    WorkflowConfig,
)
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.profiler.adaptors.dynamodb import DynamoDB
from metadata.sampler.nosql.sampler import NoSQLSampler
from metadata.utils.sqa_like_column import SQALikeColumn
from metadata.workflow.classification import AutoClassificationWorkflow
from metadata.workflow.metadata import MetadataWorkflow


@pytest.fixture(autouse=True, scope="module")
def ingest_metadata(db_service: DatabaseService, metadata: OpenMetadata, ingest_sample_data):
    workflow_config = OpenMetadataWorkflowConfig(
        source=Source(
            type=db_service.serviceType.name.lower(),
            serviceName=db_service.fullyQualifiedName.root,
            sourceConfig=SourceConfig(config={}),
            serviceConnection=db_service.connection,
        ),
        sink=Sink(
            type="metadata-rest",
            config={},
        ),
        workflowConfig=WorkflowConfig(openMetadataServerConfig=metadata.config),
    )
    metadata_ingestion = MetadataWorkflow.create(workflow_config)
    metadata_ingestion.execute()
    metadata_ingestion.raise_from_status()
    return


@pytest.fixture(scope="module")
def db_fqn(db_service: DatabaseService):
    return ".".join(
        [
            db_service.fullyQualifiedName.root,
            "default",
            "default",
        ]
    )


def test_primary_key_from_key_schema(db_fqn, metadata):
    """
    test_table is created with a single HASH key `id` of type S. A lone partition key is tagged on
    the column, since DatabaseUtil.validateConstraints rejects a table constraint that repeats it.
    That the table exists at all is the proof the server accepted what we sent.
    """
    table = metadata.get_by_name(entity=Table, fqn=f"{db_fqn}.test_table", fields=["tableConstraints"])

    assert table.tableConstraints is None
    id_column = next(column for column in table.columns if column.name.root == "id")
    assert id_column.constraint == Constraint.PRIMARY_KEY
    # the ids are "1" and "2": inferred from the sample they would be INT, the table declares them S
    assert id_column.dataType == DataType.STRING


def test_sample_data(db_service, db_fqn, metadata):
    workflow_config = {
        "source": {
            "type": db_service.serviceType.name.lower(),
            "serviceName": db_service.fullyQualifiedName.root,
            "serviceConnection": db_service.connection.model_dump(),
            "sourceConfig": {
                "config": {
                    "type": AutoClassificationConfigType.AutoClassification.value,
                    "storeSampleData": True,
                    "enableAutoClassification": False,
                },
            },
        },
        "processor": {
            "type": "orm-profiler",
            "config": {},
        },
        "sink": {
            "type": "metadata-rest",
            "config": {},
        },
        "workflowConfig": {
            "loggerLevel": LogLevels.DEBUG,
            "openMetadataServerConfig": metadata.config.model_dump(),
        },
    }
    profiler_workflow = AutoClassificationWorkflow.create(workflow_config)
    profiler_workflow.execute()
    profiler_workflow.raise_from_status()
    table = metadata.list_entities(
        Table,
        fields=["fullyQualifiedName"],
        params={
            "databaseSchema": db_fqn,
        },
    ).entities[0]
    sample_data = metadata.get_sample_data(table).sampleData
    assert sample_data is not None
    assert len(sample_data.columns) == 2
    assert len(sample_data.rows) == 2
    assert sample_data.rows[0][0] == "Alice"


@pytest.mark.parametrize(
    ("column_names", "expected_items", "server_projection"),
    [
        pytest.param(["name", "name"], [{"name": "Alice"}, {"name": "Bob"}], True, id="repeated-name"),
        pytest.param(["name"], [{"name": "Alice"}, {"name": "Bob"}], True, id="reserved-name"),
        pytest.param(
            [],
            [{"id": "1", "name": "Alice"}, {"id": "2", "name": "Bob"}],
            False,
            id="empty-projection",
        ),
        pytest.param(
            ["name", *(f"column_{i}" for i in range(699))],
            [{"name": "Alice"}, {"name": "Bob"}],
            False,
            id="oversized-projection",
        ),
    ],
)
def test_scan_projection(localstack_container, db_fqn, metadata, column_names, expected_items, server_projection):
    client = boto3.resource(
        "dynamodb",
        region_name="us-east-1",
        endpoint_url=localstack_container.get_url(),
        aws_access_key_id="does-not-matter",
        aws_secret_access_key="does-not-matter",
    )
    table = metadata.get_by_name(entity=Table, fqn=f"{db_fqn}.test_table")
    columns = [Column(name=name, dataType=DataType.STRING) for name in column_names]

    def check_scan_request(params, **_):
        assert params["Limit"] == 1
        assert ("ProjectionExpression" in params) == server_projection
        if server_projection:
            assert params["ExpressionAttributeNames"] == {"#c0": "name"}

    client.meta.client.meta.events.register("before-parameter-build.dynamodb.Scan", check_scan_request)

    items = DynamoDB(client).scan(table, columns, limit=1)

    assert len(items) == 1
    assert items[0] in expected_items


@pytest.mark.parametrize(
    ("selected_names", "expected_requests", "expected_rows"),
    [
        pytest.param(["name"], [("#c0", {"#c0": "name"})], [["Alice"], ["Bob"]], id="cataloged"),
        pytest.param(["id", "name"], [(None, None)], [["1", "Alice"], ["2", "Bob"]], id="mixed-selection"),
    ],
)
def test_sampler_projects_selected_columns(
    db_service, db_fqn, metadata, selected_names, expected_requests, expected_rows
):
    table = metadata.get_by_name(entity=Table, fqn=f"{db_fqn}.test_table")
    if selected_names == ["id", "name"]:
        table = table.model_copy(update={"columns": [column for column in table.columns if column.name.root == "id"]})
    sampler = NoSQLSampler(
        service_connection_config=db_service.connection.config,
        ometa_client=metadata,
        entity=table,
    )
    scan_requests = []

    def capture_scan_request(params, **_):
        scan_requests.append((params.get("ProjectionExpression"), params.get("ExpressionAttributeNames")))

    sampler.connection.meta.client.meta.events.register("before-parameter-build.dynamodb.Scan", capture_scan_request)

    sample = sampler.fetch_sample_data([SQALikeColumn(name=name, type=DataType.STRING) for name in selected_names])

    assert scan_requests == expected_requests
    assert [column.root for column in sample.columns] == selected_names
    assert sorted(sample.rows) == expected_rows
