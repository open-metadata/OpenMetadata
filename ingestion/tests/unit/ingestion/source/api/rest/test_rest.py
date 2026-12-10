#  Copyright 2024 Collate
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
Test REST/OpenAPI.
"""

import json
from copy import deepcopy
from io import BytesIO
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import MagicMock, patch

import pytest
from pydantic import AnyUrl
from pydantic_core import Url

from metadata.generated.schema.api.data.createAPICollection import (
    CreateAPICollectionRequest,
)
from metadata.generated.schema.api.data.createAPIEndpoint import (
    CreateAPIEndpointRequest,
)
from metadata.generated.schema.entity.data.apiEndpoint import ApiRequestMethod
from metadata.generated.schema.entity.services.apiService import (
    ApiConnection,
    ApiService,
    ApiServiceType,
)
from metadata.generated.schema.entity.services.connections.api.openAPISchemaS3 import (
    OpenAPISchemaS3,
)
from metadata.generated.schema.entity.services.connections.api.openAPISchemaURL import (
    OpenAPISchemaURL,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.security.credentials.awsCredentials import AWSCredentials
from metadata.generated.schema.type.basic import (
    EntityName,
    FullyQualifiedEntityName,
    Markdown,
)
from metadata.generated.schema.type.schema import DataTypeTopic
from metadata.ingestion.api.models import Either
from metadata.ingestion.models.barrier import Barrier
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.sink.metadata_rest import (
    MetadataRestSink,
    MetadataRestSinkConfig,
)
from metadata.ingestion.source.api.rest.metadata import RestSource
from metadata.ingestion.source.api.rest.models import RESTCollection, RESTEndpoint
from metadata.ingestion.source.api.rest.parser import (
    OpenAPIParseError,
    _parse_s3_url,
    parse_openapi_schema_from_s3,
)

LOCAL_OPENAPI_SCHEMA_PATH = str(Path(__file__).resolve().parents[6] / "examples" / "openapi" / "sample.json")

mock_rest_config = {
    "source": {
        "type": "rest",
        "serviceName": "openapi_rest",
        "serviceConnection": {
            "config": {
                "type": "Rest",
                "openAPISchemaConnection": {"openAPISchemaFilePath": LOCAL_OPENAPI_SCHEMA_PATH},
                "docURL": "https://petstore3.swagger.io/",
            }
        },
        "sourceConfig": {
            "config": {
                "type": "ApiMetadata",
            }
        },
    },
    "sink": {
        "type": "metadata-rest",
        "config": {},
    },
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {
                "jwtToken": "eyJraWQiOiJHYjM4OWEtOWY3Ni1nZGpzLWE5MmotMDI0MmJrOTQzNTYiLCJ0eXAiOiJKV1QiLCJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJhZG1pbiIsImlzQm90IjpmYWxzZSwiaXNzIjoib3Blbi1tZXRhZGF0YS5vcmciLCJpYXQiOjE2NjM5Mzg0NjIsImVtYWlsIjoiYWRtaW5Ab3Blbm1ldGFkYXRhLm9yZyJ9.tS8um_5DKu7HgzGBzS1VTA5uUjKWOCU0B_j08WXBiEC0mr0zNREkqVfwFDD-d24HlNEbrqioLsBuFRiwIWKc1m_ZlVQbG7P36RUxhuv2vbSp80FKyNM-Tj93FDzq91jsyNmsQhyNv_fNr3TXfzzSPjHt8Go0FMMP66weoKMgW2PbXlhVKwEuXUHyakLLzewm9UMeQaEiRzhiTMU3UkLXcKbYEJJvfNFcLwSl9W8JCO_l0Yj3ud-qt_nQYEZwqW6u5nfdQllN133iikV4fM5QZsMCnm8Rq1mvLR0y9bmJiD7fwM1tmJ791TUWqmKaTnP49U493VanKpUAfzIiOiIbhg"
            },
        }
    },
}
MOCK_COLLECTIONS = [
    RESTCollection(
        name=EntityName(root="pet"),
        display_name=None,
        description=Markdown(root="Everything about your Pets"),
        url=None,
    ),
    RESTCollection(
        name=EntityName(root="store"),
        display_name=None,
        description=Markdown(root="Access to Petstore orders"),
        url=None,
    ),
    RESTCollection(
        name=EntityName(root="user"),
        display_name=None,
        description=Markdown(root="Operations about user"),
        url=None,
    ),
]
MOCK_SINGLE_COLLECTION = RESTCollection(
    name=EntityName(root="store"),
    display_name=None,
    description=Markdown(root="Access to Petstore orders"),
    url=Url("https://petstore3.swagger.io/#/store"),
)
MOCK_SINGLE_ENDPOINT = RESTEndpoint(
    name="/store/order/post",
    display_name="/store/order",
    description=Markdown(root="Place a new order in the store."),
    url=None,
    operationId="placeOrder",
)

MOCK_API_SERVICE = ApiService(
    id="c3eb265f-5445-4ad3-ba5e-797d3a3071bb",
    name="openapi_rest",
    fullyQualifiedName=FullyQualifiedEntityName("openapi_rest"),
    connection=ApiConnection(),
    serviceType=ApiServiceType.Rest,
)
EXPECTED_COLLECTION_REQUEST = [
    Either(
        right=CreateAPICollectionRequest(
            name=EntityName(root="pet"),
            description=Markdown(root="Everything about your Pets"),
            endpointURL=Url("https://petstore3.swagger.io/#/pet"),
            service=FullyQualifiedEntityName(root="openapi_rest"),
        )
    )
]
MOCK_STORE_URL = AnyUrl("https://petstore3.swagger.io/#/store")
MOCK_STORE_ORDER_URL = AnyUrl("https://petstore3.swagger.io/#/store/placeOrder")

# Mock data for testing process_schema_fields
MOCK_SCHEMA_RESPONSE_SIMPLE = {
    "components": {
        "schemas": {
            "User": {
                "type": "object",
                "properties": {
                    "id": {"type": "integer"},
                    "name": {"type": "string"},
                    "email": {"type": "string"},
                },
            }
        }
    }
}

MOCK_SCHEMA_RESPONSE_WITH_ARRAY = {
    "components": {
        "schemas": {
            "User": {
                "type": "object",
                "properties": {
                    "id": {"type": "integer"},
                    "name": {"type": "string"},
                    "tags": {
                        "type": "array",
                        "items": {"$ref": "#/components/schemas/Tag"},
                    },
                },
            },
            "Tag": {
                "type": "object",
                "properties": {"id": {"type": "integer"}, "name": {"type": "string"}},
            },
        }
    }
}

MOCK_SCHEMA_RESPONSE_WITH_OBJECT_REF = {
    "components": {
        "schemas": {
            "User": {
                "type": "object",
                "properties": {
                    "id": {"type": "integer"},
                    "name": {"type": "string"},
                    "address": {"$ref": "#/components/schemas/Address"},
                },
            },
            "Address": {
                "type": "object",
                "properties": {
                    "street": {"type": "string"},
                    "city": {"type": "string"},
                },
            },
        }
    }
}

MOCK_SCHEMA_RESPONSE_WITH_ARRAY_CIRCULAR = {
    "components": {
        "schemas": {
            "User": {
                "type": "object",
                "properties": {
                    "id": {"type": "integer"},
                    "name": {"type": "string"},
                    "friends": {
                        "type": "array",
                        "items": {"$ref": "#/components/schemas/User"},
                    },
                },
            }
        }
    }
}

MOCK_SCHEMA_RESPONSE_WITH_OBJECT_REF_CIRCULAR = {
    "components": {
        "schemas": {
            "User": {
                "type": "object",
                "properties": {
                    "id": {"type": "integer"},
                    "name": {"type": "string"},
                    "profile": {"$ref": "#/components/schemas/Profile"},
                },
            },
            "Profile": {
                "type": "object",
                "properties": {
                    "bio": {"type": "string"},
                    "user": {"$ref": "#/components/schemas/User"},
                },
            },
        }
    }
}

# Mock data for testing process_schema_fields with descriptions
MOCK_SCHEMA_RESPONSE_WITH_DESCRIPTIONS = {
    "components": {
        "schemas": {
            "FlightAirportInformation": {
                "type": "object",
                "properties": {
                    "departureAirport": {
                        "title": "Departureairport",
                        "description": "Departure airport information",
                        "$ref": "#/components/schemas/AirportInformation",
                    },
                    "arrivalAirport": {
                        "title": "Arrivalairport",
                        "description": "Arrival airport information",
                        "$ref": "#/components/schemas/AirportInformation",
                    },
                },
                "title": "FlightAirportInformation",
                "description": "Airport information for a flight, including departure and arrival airport details.",
            },
            "AirportInformation": {
                "type": "object",
                "properties": {
                    "gate": {
                        "type": "string",
                        "title": "Gate",
                        "description": "Flight gate",
                    },
                    "parking": {
                        "type": "string",
                        "title": "Parking",
                        "description": "Flight parking",
                    },
                },
                "title": "AirportInformation",
                "description": "Represents airport information for a flight.",
            },
        }
    }
}

# Mock data for testing Swagger 2.0 and query/path parameter support
MOCK_SWAGGER_2_REQUEST_BODY = {
    "parameters": [
        {
            "in": "body",
            "name": "user",
            "description": "User object",
            "schema": {"$ref": "#/components/schemas/User"},
        }
    ],
    "components": {
        "schemas": {
            "User": {
                "type": "object",
                "properties": {
                    "id": {"type": "integer"},
                    "username": {"type": "string"},
                },
            }
        }
    },
}

MOCK_QUERY_PARAMETERS = {
    "parameters": [
        {
            "in": "query",
            "name": "page",
            "type": "integer",
            "description": "Page number",
        },
        {
            "in": "query",
            "name": "limit",
            "type": "integer",
            "description": "Items per page",
        },
        {
            "in": "path",
            "name": "userId",
            "type": "string",
            "description": "User ID",
        },
    ]
}

MOCK_QUERY_PARAMETERS_OPENAPI_3 = {
    "parameters": [
        {
            "in": "query",
            "name": "filter",
            "schema": {"type": "string"},
            "description": "Filter criteria",
        },
        {
            "in": "query",
            "name": "tags",
            "schema": {
                "type": "array",
                "items": {"type": "string"},
            },
            "description": "Tag filters",
        },
    ]
}

MOCK_MIXED_PARAMETERS = {
    "parameters": [
        {
            "in": "header",
            "name": "Authorization",
            "type": "string",
        },
        {
            "in": "query",
            "name": "search",
            "type": "string",
            "description": "Search term",
        },
        {
            "in": "path",
            "name": "id",
            "type": "integer",
        },
    ]
}

# Mock data for testing response schema extraction
MOCK_RESPONSE_DIRECT_REF = {
    "responses": {
        "200": {
            "description": "successful operation",
            "content": {"application/json": {"schema": {"$ref": "#/components/schemas/User"}}},
        }
    }
}

MOCK_RESPONSE_ARRAY_REF = {
    "responses": {
        "200": {
            "description": "successful operation",
            "content": {
                "application/json": {
                    "schema": {
                        "type": "array",
                        "items": {"$ref": "#/components/schemas/Pet"},
                    }
                }
            },
        }
    }
}

MOCK_RESPONSE_NESTED_DATA_REF = {
    "responses": {
        "200": {
            "description": "successful operation",
            "content": {
                "application/json": {"schema": {"properties": {"data": {"$ref": "#/components/schemas/User"}}}}
            },
        }
    }
}

MOCK_RESPONSE_NO_SCHEMA = {"responses": {"200": {"description": "successful operation"}}}

MOCK_RESPONSE_INLINE_OBJECT_ARRAY = {
    "responses": {
        "200": {
            "description": "successful operation",
            "content": {
                "application/json": {
                    "schema": {
                        "type": "object",
                        "properties": {
                            "order_list": {
                                "type": "array",
                                "description": "List of orders",
                                "items": {
                                    "type": "object",
                                    "properties": {
                                        "order_id": {
                                            "type": "integer",
                                            "description": "Order ID",
                                        },
                                        "order_amount": {
                                            "type": "number",
                                            "format": "double",
                                            "description": "Order amount in USD",
                                        },
                                        "order_status": {
                                            "type": "string",
                                            "description": "Order status",
                                        },
                                    },
                                },
                            }
                        },
                    }
                }
            },
        }
    }
}

# Canned OpenAPI document fed to the source instead of fetching the live
# petstore URL declared in mock_rest_config, so the collection tests stay
# hermetic and deterministic (no network).
MOCK_OPENAPI_SCHEMA = {
    "tags": [
        {"name": "pet", "description": "Everything about your Pets"},
        {"name": "store", "description": "Access to Petstore orders"},
        {"name": "user", "description": "Operations about user"},
    ],
    "paths": {
        "/pet/findByStatus": {"get": {"tags": ["pet"], "operationId": "findPetsByStatus"}},
        "/store/order": {"post": {"tags": ["store"], "operationId": "placeOrder"}},
        "/user/login": {"get": {"tags": ["user"], "operationId": "loginUser"}},
    },
}

# Enough tags x paths to overflow MetadataRestSinkConfig.bulk_sink_batch_size (100)
# several times, which is what separates the reporter's full document from the
# reduced one that never reproduced the bug.
LARGE_SCHEMA_COLLECTIONS = 8
LARGE_SCHEMA_PATHS_PER_COLLECTION = 30


def build_large_openapi_schema() -> dict:
    return {
        "tags": [{"name": f"collection_{index}"} for index in range(LARGE_SCHEMA_COLLECTIONS)],
        "paths": {
            f"/collection_{collection}/resource_{path}": {
                "get": {
                    "tags": [f"collection_{collection}"],
                    "operationId": f"getCollection{collection}Resource{path}",
                }
            }
            for collection in range(LARGE_SCHEMA_COLLECTIONS)
            for path in range(LARGE_SCHEMA_PATHS_PER_COLLECTION)
        },
    }


class TestRest:
    @pytest.fixture(autouse=True)
    def _rest_source(self):
        # Return the canned schema (as a dict) from the owned connection so the
        # source never reaches out to the live petstore URL. test_connection is
        # patched because ApiServiceSource.__init__ invokes it during
        # construction. The context managers stay open across `yield`, covering
        # sources built in the test bodies too.
        with (
            patch(
                "metadata.ingestion.source.api.api_service.create_connection",
                side_effect=lambda *args, **kwargs: SimpleNamespace(
                    client=deepcopy(MOCK_OPENAPI_SCHEMA), close=lambda: None
                ),
            ),
            patch(
                "metadata.ingestion.source.api.api_service.ApiServiceSource.test_connection",
                return_value=None,
            ),
        ):
            self.config = OpenMetadataWorkflowConfig.model_validate(mock_rest_config)
            self.rest_source = RestSource.create(
                mock_rest_config["source"],
                self.config.workflowConfig.openMetadataServerConfig,
            )
            self.rest_source.context.get().__dict__["api_service"] = MOCK_API_SERVICE.fullyQualifiedName.root
            yield

    def test_get_api_collections(self):
        """test get api collections"""
        collections = list(self.rest_source.get_api_collections())
        expected_collections = MOCK_COLLECTIONS + [
            RESTCollection(
                name=EntityName(root="default"),
                display_name=None,
                description=None,
                url=None,
            )
        ]
        assert collections == expected_collections

    def test_get_api_collections_parses_schema_variants(self):
        self.rest_source.connection = object()
        schema = {
            "tags": [{}, {"name": "known"}],
            "paths": {"/new": {"get": {"tags": ["new"]}}},
        }

        with patch(
            "metadata.ingestion.source.api.rest.metadata.parse_openapi_schema",
            return_value=schema,
        ):
            collections = list(self.rest_source.get_api_collections())

        assert {collection.name.root for collection in collections} == {
            "known",
            "default",
            "new",
        }

    def test_path_parameters_are_not_ingested_as_operations(self):
        self.rest_source.json_response = {
            "tags": [{"name": "products"}],
            "paths": {
                "/parameters-first": {
                    "parameters": [{"in": "query", "name": "page"}],
                    "get": {
                        "tags": ["products"],
                        "operationId": "getParametersFirst",
                    },
                },
                "/parameters-last": {
                    "post": {
                        "tags": ["products"],
                        "operationId": "createParametersLast",
                    },
                    "parameters": [{"in": "query", "name": "page"}],
                },
            },
        }

        collections = list(self.rest_source.get_api_collections())
        records = [record for collection in collections for record in self.rest_source.yield_api_endpoint(collection)]
        endpoints = [record.right for record in records if record.right]

        assert {collection.name.root for collection in collections} == {
            "products",
            "default",
        }
        assert all(record.left is None for record in records)
        assert {
            (endpoint.name.root, endpoint.requestMethod, endpoint.apiCollection.root) for endpoint in endpoints
        } == {
            (
                "/parameters-first/get",
                ApiRequestMethod.GET,
                "openapi_rest.products",
            ),
            (
                "/parameters-last/post",
                ApiRequestMethod.POST,
                "openapi_rest.products",
            ),
        }

    def test_operations_on_one_path_use_their_own_collections(self):
        self.rest_source.json_response = {
            "tags": [{"name": "read"}, {"name": "write"}],
            "paths": {
                "/items": {
                    "get": {"tags": ["read"], "operationId": "getItems"},
                    "post": {"tags": ["write"], "operationId": "createItem"},
                    "delete": {"operationId": "deleteItem"},
                    "parameters": [{"in": "path", "name": "itemId"}],
                }
            },
        }

        collections = list(self.rest_source.get_api_collections())
        records = [record for collection in collections for record in self.rest_source.yield_api_endpoint(collection)]
        endpoints = [record.right for record in records if record.right]

        assert all(record.left is None for record in records)
        assert {(endpoint.requestMethod, endpoint.apiCollection.root) for endpoint in endpoints} == {
            (ApiRequestMethod.GET, "openapi_rest.read"),
            (ApiRequestMethod.POST, "openapi_rest.write"),
            (ApiRequestMethod.DELETE, "openapi_rest.default"),
        }
        assert {endpoint.name.root for endpoint in endpoints} == {
            "/items/get",
            "/items/post",
            "/items/delete",
        }

    def test_get_api_collections_on_unparseable_schema(self):
        """An unparseable document yields nothing instead of raising.

        Uses its own source: get_api_collections is memoized, so a source that has
        already derived its collections replays them rather than re-parsing.
        """
        source = RestSource.create(
            mock_rest_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        source.connection = object()

        with patch(
            "metadata.ingestion.source.api.rest.metadata.parse_openapi_schema",
            side_effect=RuntimeError("invalid schema"),
        ):
            assert list(source.get_api_collections()) == []

    def test_yield_api_collection(self):
        """test yield api collections"""
        # deepcopy: yield_api_collection sets collection.url in place, which would
        # otherwise mutate the shared module-level MOCK_COLLECTIONS fixture.
        collection_request = list(self.rest_source.yield_api_collection(deepcopy(MOCK_COLLECTIONS[0])))
        assert collection_request == EXPECTED_COLLECTION_REQUEST

    def test_yield_api_collection_returns_error(self):
        with patch.object(
            self.rest_source,
            "_generate_collection_url",
            side_effect=RuntimeError("invalid collection"),
        ):
            result = list(self.rest_source.yield_api_collection(deepcopy(MOCK_COLLECTIONS[0])))

        assert len(result) == 1
        assert result[0].left is not None
        assert "invalid collection" in result[0].left.error

    def test_api_collections_flush_before_api_endpoints(self):
        """Every collection, then a Barrier, then the endpoints (issue #30598)."""
        records = list(
            self.rest_source.process_nodes(
                [
                    self.rest_source.topology.api_collection,
                    self.rest_source.topology.api_endpoint,
                ]
            )
        )

        right_types = [type(record.right) for record in records if record.right]
        barrier_index = right_types.index(Barrier)
        collection_count = len([entry for entry in right_types if entry is CreateAPICollectionRequest])

        assert all(record.left is None for record in records)
        assert collection_count == len(MOCK_COLLECTIONS) + 1  # + the "default" collection
        assert right_types[:barrier_index] == [CreateAPICollectionRequest] * collection_count
        assert set(right_types[barrier_index + 1 :]) == {CreateAPIEndpointRequest}

    def test_large_document_never_sends_an_endpoint_before_its_collection(self):
        """Drive the topology through the real bulk sink and replay the PUTs.

        A document large enough to flush the sink's bulk buffer several times must
        still have every apiCollection committed before any apiEndpoint that
        references it, otherwise the server rejects the endpoint with
        ``apiCollection instance for <fqn> not found`` (issue #30598).
        """
        put_calls = []

        def capture_put(url, json=None, **kwargs):
            put_calls.append((url, json or []))
            return {
                "status": "success",
                "numberOfRowsProcessed": len(json or []),
                "numberOfRowsFailed": 0,
                "successRequest": [],
                "failedRequest": [],
            }

        with (
            patch(
                "metadata.ingestion.source.api.api_service.create_connection",
                side_effect=lambda *args, **kwargs: SimpleNamespace(
                    client=build_large_openapi_schema(), close=lambda: None
                ),
            ),
            patch.object(OpenMetadata, "validate_versions", return_value=None),
        ):
            metadata = OpenMetadata(self.config.workflowConfig.openMetadataServerConfig)
            source = RestSource.create(
                mock_rest_config["source"],
                self.config.workflowConfig.openMetadataServerConfig,
            )
            source.context.get().__dict__["api_service"] = MOCK_API_SERVICE.fullyQualifiedName.root
            sink = MetadataRestSink(MetadataRestSinkConfig(), metadata)
            with patch.object(metadata.client, "put", side_effect=capture_put):
                for record in source.process_nodes([source.topology.api_collection, source.topology.api_endpoint]):
                    if record.right is not None:
                        sink._run(record.right)
                sink.close()

        created_collections = set()
        orphan_endpoints = []
        for url, payloads in put_calls:
            if "/apiCollections/bulk" in url:
                created_collections.update(f"{payload['service']}.{payload['name']}" for payload in payloads)
            elif "/apiEndpoints/bulk" in url:
                orphan_endpoints.extend(
                    payload["name"] for payload in payloads if payload["apiCollection"] not in created_collections
                )

        put_sequence = ["C" if "/apiCollections/bulk" in url else "E" for url, _ in put_calls]
        assert orphan_endpoints == []
        # Collections are fully persisted first, then endpoints - not interleaved
        # ("C E C E ..."), which is what leaves an endpoint depending on a collection
        # that shares its bulk batch.
        assert put_sequence == ["C"] + ["E"] * (len(put_sequence) - 1)
        # More than one endpoint flush: the buffer really did drain mid-run, which is
        # the condition the reporter's large document hit and a small one never does.
        assert put_sequence.count("E") > 1

    def test_endpoint_urls_survive_the_second_producer_pass(self):
        """The endpoint node replays the collections the collection node enriched.

        ``yield_api_collection`` resolves ``collection.url`` in place; if the endpoint
        node re-derived fresh RESTCollection objects it would see ``url=None`` and
        silently fall back to the raw openAPISchemaURL for every endpointURL.
        """
        records = list(
            self.rest_source.process_nodes(
                [
                    self.rest_source.topology.api_collection,
                    self.rest_source.topology.api_endpoint,
                ]
            )
        )

        endpoint_urls = {
            record.right.name.root: str(record.right.endpointURL)
            for record in records
            if isinstance(record.right, CreateAPIEndpointRequest)
        }

        assert endpoint_urls == {
            "/pet/findByStatus/get": "https://petstore3.swagger.io/#/pet/findPetsByStatus",
            "/store/order/post": "https://petstore3.swagger.io/#/store/placeOrder",
            "/user/login/get": "https://petstore3.swagger.io/#/user/loginUser",
        }

    def test_get_api_collections_derives_once(self):
        """Both nodes produce from get_api_collections; the document is parsed once
        and a filtered collection is reported once, not per node."""
        exclude_config = deepcopy(mock_rest_config)
        exclude_config["source"]["sourceConfig"]["config"]["apiCollectionFilterPattern"] = {"excludes": ["store"]}
        source = RestSource.create(
            exclude_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )

        with patch.object(RestSource, "_derive_collections", wraps=source._derive_collections) as derive:
            first_pass = list(source.get_api_collections())
            second_pass = list(source.get_api_collections())

        assert derive.call_count == 1
        assert first_pass == second_pass
        assert [collection.name.root for collection in first_pass] == ["pet", "user", "default"]
        assert source.status.filtered == [{"store": "Collection filtered out"}]

    @pytest.mark.parametrize(
        ("bad_tag", "expected_failures"),
        [
            pytest.param({"name": "x" * 300}, 1, id="name-over-entity-name-max-length"),
            pytest.param({"name": "bad", "description": {"nested": "object"}}, 1, id="non-string-description"),
            pytest.param("bad", 0, id="tag-entry-is-a-string-not-an-object"),
        ],
    )
    def test_one_malformed_tag_does_not_drop_the_document(self, bad_tag, expected_failures):
        """A tag the connector cannot turn into a collection is reported and skipped.

        Regression for issue #30598: the whole derivation used to sit inside a single
        try/except, so the first unparseable tag stopped the generator and the service
        was left with few or no collections.
        """
        schema = deepcopy(MOCK_OPENAPI_SCHEMA)
        schema["tags"].insert(1, bad_tag)

        with patch(
            "metadata.ingestion.source.api.api_service.create_connection",
            side_effect=lambda *args, **kwargs: SimpleNamespace(client=schema, close=lambda: None),
        ):
            source = RestSource.create(
                mock_rest_config["source"],
                self.config.workflowConfig.openMetadataServerConfig,
            )
            collection_names = [collection.name.root for collection in source.get_api_collections()]

        assert {"pet", "store", "user"}.issubset(set(collection_names))
        assert len(source.status.failures) == expected_failures

    def test_all_collections(self):
        collections = list(self.rest_source.get_api_collections())
        MOCK_COLLECTIONS_COPY = deepcopy(MOCK_COLLECTIONS)  # noqa: N806
        MOCK_COLLECTIONS_COPY.append(
            RESTCollection(
                name=EntityName(root="default"),
                display_name=None,
                description=None,
                url=None,
            )
        )
        assert collections == MOCK_COLLECTIONS_COPY

    def test_generate_collection_url(self):
        """test generate collection url"""
        collection_url = self.rest_source._generate_collection_url("store")
        assert collection_url == MOCK_STORE_URL

    def test_url_helpers_use_fallbacks(self):
        connection_config = self.rest_source.config.serviceConnection.root.config
        assert self.rest_source._get_fallback_url() is None

        connection_config.docURL = AnyUrl("https://example.com/#")
        assert str(self.rest_source._generate_collection_url("store")) == "https://example.com/#/store"

        connection_config.docURL = None
        assert self.rest_source._generate_collection_url("store") is None

        collection = deepcopy(MOCK_SINGLE_COLLECTION)
        collection.url = None
        assert self.rest_source._generate_endpoint_url(collection, MOCK_SINGLE_ENDPOINT) is None

    def test_endpoint_url_preserves_schema_url_without_documentation(self):
        schema_url = AnyUrl("https://petstore3.swagger.io/api/v3/openapi.json")
        connection = self.rest_source.config.serviceConnection.root.config
        connection.docURL = None
        connection.openAPISchemaConnection = OpenAPISchemaURL(openAPISchemaURL=schema_url)
        collection = deepcopy(MOCK_SINGLE_COLLECTION)
        collection.url = self.rest_source._generate_collection_url("store")

        assert self.rest_source._generate_endpoint_url(collection, MOCK_SINGLE_ENDPOINT) == schema_url

    def test_url_helpers_recover_from_errors(self):
        with patch(
            "metadata.ingestion.source.api.rest.metadata.clean_uri",
            side_effect=RuntimeError("invalid URL"),
        ):
            assert self.rest_source._generate_collection_url("store") is None

        with patch(
            "metadata.ingestion.source.api.rest.metadata.AnyUrl",
            side_effect=RuntimeError("invalid URL"),
        ):
            assert self.rest_source._generate_endpoint_url(MOCK_SINGLE_COLLECTION, MOCK_SINGLE_ENDPOINT) is None

    def test_generate_endpoint_url(self):
        """test generate endpoint url"""
        endpoint_url = self.rest_source._generate_endpoint_url(MOCK_SINGLE_COLLECTION, MOCK_SINGLE_ENDPOINT)
        assert endpoint_url == MOCK_STORE_ORDER_URL

    def test_endpoint_helpers_handle_invalid_input(self):
        self.rest_source.json_response = {"paths": None}

        assert self.rest_source._filter_collection_endpoints(MOCK_SINGLE_COLLECTION) is None
        assert self.rest_source._prepare_endpoint_data("/store", "get", None, MOCK_SINGLE_COLLECTION) is None
        assert self.rest_source._get_api_request_method("unsupported") is None

    def test_collection_filter_pattern(self):
        """test collection filter pattern"""
        # Test with include pattern
        include_config = deepcopy(mock_rest_config)
        include_config["source"]["sourceConfig"]["config"]["apiCollectionFilterPattern"] = {"includes": ["pet.*"]}
        rest_source_include = RestSource.create(
            include_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        collections_include = list(rest_source_include.get_api_collections())
        assert len(collections_include) == 1
        assert collections_include[0].name.root == "pet"

        # Test with exclude pattern
        exclude_config = deepcopy(mock_rest_config)
        exclude_config["source"]["sourceConfig"]["config"]["apiCollectionFilterPattern"] = {"excludes": ["store.*"]}
        rest_source_exclude = RestSource.create(
            exclude_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        collections_exclude = list(rest_source_exclude.get_api_collections())
        assert len(collections_exclude) == 3
        assert all(col.name.root != "store" for col in collections_exclude)

        # Test with both include and exclude patterns
        both_config = deepcopy(mock_rest_config)
        both_config["source"]["sourceConfig"]["config"]["apiCollectionFilterPattern"] = {
            "includes": ["pet.*", "user.*"],
            "excludes": ["user.*"],
        }
        rest_source_both = RestSource.create(
            both_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        collections_both = list(rest_source_both.get_api_collections())
        assert len(collections_both) == 1
        assert collections_both[0].name.root == "pet"

        # Test with invalid pattern
        invalid_config = deepcopy(mock_rest_config)
        invalid_config["source"]["sourceConfig"]["config"]["apiCollectionFilterPattern"] = {"includes": ["invalid.*"]}
        rest_source_invalid = RestSource.create(
            invalid_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        collections_invalid = list(rest_source_invalid.get_api_collections())
        assert len(collections_invalid) == 0

    def test_process_schema_fields_simple(self):
        """Test processing simple schema fields without references"""
        self.rest_source.json_response = MOCK_SCHEMA_RESPONSE_SIMPLE

        result = self.rest_source.process_schema_fields("#/components/schemas/User")

        assert result is not None
        assert len(result) == 3
        # Check field names and types
        field_names = {field.name.root for field in result}
        assert field_names == {"id", "name", "email"}

        # Check specific field types
        id_field = next(field for field in result if field.name.root == "id")
        assert id_field.dataType == DataTypeTopic.INT
        assert id_field.children is None

    def test_process_schema_fields_with_array(self):
        """Test processing schema fields with array references"""
        self.rest_source.json_response = MOCK_SCHEMA_RESPONSE_WITH_ARRAY

        result = self.rest_source.process_schema_fields("#/components/schemas/User")

        assert result is not None
        assert len(result) == 3

        # Find the tags field (array type)
        tags_field = next(field for field in result if field.name.root == "tags")
        assert tags_field.dataType == DataTypeTopic.ARRAY
        assert tags_field.children is not None
        assert len(tags_field.children) == 2

        # Check array children fields
        child_names = {child.name.root for child in tags_field.children}
        assert child_names == {"id", "name"}

    def test_process_schema_fields_with_object_reference(self):
        """Test processing schema fields with object references"""
        self.rest_source.json_response = MOCK_SCHEMA_RESPONSE_WITH_OBJECT_REF

        result = self.rest_source.process_schema_fields("#/components/schemas/User")

        assert result is not None
        assert len(result) == 3

        # Find the address field (object reference)
        address_field = next(field for field in result if field.name.root == "address")
        assert address_field.dataType == DataTypeTopic.UNKNOWN
        assert address_field.children is not None
        assert len(address_field.children) == 2

        # Check object children fields
        child_names = {child.name.root for child in address_field.children}
        assert child_names == {"street", "city"}

    def test_process_schema_fields_circular_reference_array(self):
        """Test processing schema fields with circular references in arrays"""
        self.rest_source.json_response = MOCK_SCHEMA_RESPONSE_WITH_ARRAY_CIRCULAR

        result = self.rest_source.process_schema_fields("#/components/schemas/User")

        assert result is not None
        assert len(result) == 3

        # Find the friends field (array with circular reference)
        friends_field = next(field for field in result if field.name.root == "friends")
        assert friends_field.dataType == DataTypeTopic.ARRAY
        # Should be None due to circular reference prevention
        assert friends_field.children is None

    def test_process_schema_fields_circular_reference_object(self):
        """Test processing schema fields with circular references in objects"""
        self.rest_source.json_response = MOCK_SCHEMA_RESPONSE_WITH_OBJECT_REF_CIRCULAR

        result = self.rest_source.process_schema_fields("#/components/schemas/User")

        assert result is not None
        assert len(result) == 3

        # Find the profile field
        profile_field = next(field for field in result if field.name.root == "profile")
        assert profile_field.dataType == DataTypeTopic.UNKNOWN
        assert profile_field.children is not None
        assert len(profile_field.children) == 2

        # Check that the circular reference is prevented
        user_field_in_profile = next(child for child in profile_field.children if child.name.root == "user")
        # Should be None due to circular reference prevention
        assert user_field_in_profile.children is None

    def test_process_schema_fields_with_descriptions(self):
        """Test processing schema fields extracts descriptions from OpenAPI schemas"""
        self.rest_source.json_response = MOCK_SCHEMA_RESPONSE_WITH_DESCRIPTIONS

        result = self.rest_source.process_schema_fields("#/components/schemas/FlightAirportInformation")

        assert result is not None
        assert len(result) == 2

        # Check departure airport field has description
        departure_field = next(field for field in result if field.name.root == "departureAirport")
        assert departure_field.description is not None
        assert departure_field.description.root == "Departure airport information"
        assert departure_field.dataType == DataTypeTopic.UNKNOWN
        assert departure_field.children is not None
        assert len(departure_field.children) == 2

        # Check arrival airport field has description
        arrival_field = next(field for field in result if field.name.root == "arrivalAirport")
        assert arrival_field.description is not None
        assert arrival_field.description.root == "Arrival airport information"

        # Check nested fields in AirportInformation have descriptions
        gate_field = next(child for child in departure_field.children if child.name.root == "gate")
        assert gate_field.description is not None
        assert gate_field.description.root == "Flight gate"
        assert gate_field.dataType == DataTypeTopic.STRING

        parking_field = next(child for child in departure_field.children if child.name.root == "parking")
        assert parking_field.description is not None
        assert parking_field.description.root == "Flight parking"
        assert parking_field.dataType == DataTypeTopic.STRING

    def test_convert_parameter_to_field_swagger_2(self):
        """Test converting Swagger 2.0 parameter to FieldModel"""
        param = {
            "in": "query",
            "name": "page",
            "type": "integer",
            "description": "Page number",
        }

        result = self.rest_source._convert_parameter_to_field(param)

        assert result is not None
        assert result.name.root == "page"
        assert result.dataType == DataTypeTopic.INT
        assert result.description.root == "Page number"
        assert result.children is None

    @pytest.mark.parametrize("schema", [None, "invalid"])
    def test_convert_parameter_to_field_uses_top_level_type_with_non_object_schema(self, schema):
        param = {
            "in": "query",
            "name": "page",
            "type": "integer",
            "schema": schema,
        }

        result = self.rest_source._convert_parameter_to_field(param)

        assert result is not None
        assert result.name.root == "page"
        assert result.dataType == DataTypeTopic.INT

    def test_convert_parameter_to_field_openapi_3(self):
        """Test converting OpenAPI 3.0 parameter to FieldModel"""
        param = {
            "in": "query",
            "name": "filter",
            "schema": {"type": "string"},
            "description": "Filter criteria",
        }

        result = self.rest_source._convert_parameter_to_field(param)

        assert result is not None
        assert result.name.root == "filter"
        assert result.dataType == DataTypeTopic.STRING
        assert result.description.root == "Filter criteria"

    def test_convert_parameter_to_field_array_type(self):
        """Test converting array parameter to FieldModel with children"""
        param = {
            "in": "query",
            "name": "tags",
            "schema": {
                "type": "array",
                "items": {"type": "string"},
            },
            "description": "Tag filters",
        }

        result = self.rest_source._convert_parameter_to_field(param)

        assert result is not None
        assert result.name.root == "tags"
        assert result.dataType == DataTypeTopic.ARRAY
        assert result.children is not None
        assert len(result.children) == 1
        assert result.children[0].name.root == "item"
        assert result.children[0].dataType == DataTypeTopic.STRING

    def test_convert_parameter_to_field_no_name(self):
        """Test that parameter without name returns None"""
        param = {"in": "query", "type": "string"}

        result = self.rest_source._convert_parameter_to_field(param)

        assert result is None

    def test_convert_parameter_to_field_no_type(self):
        """Test parameter without type defaults to UNKNOWN"""
        param = {"in": "query", "name": "search"}

        result = self.rest_source._convert_parameter_to_field(param)

        assert result is not None
        assert result.dataType == DataTypeTopic.UNKNOWN

    def test_get_request_schema_swagger_2_body(self):
        """Test extracting request schema from Swagger 2.0 body parameter"""
        self.rest_source.json_response = MOCK_SWAGGER_2_REQUEST_BODY

        result = self.rest_source._get_request_schema(MOCK_SWAGGER_2_REQUEST_BODY)

        assert result is not None
        assert result.schemaFields is not None
        assert len(result.schemaFields) == 2
        field_names = {field.name.root for field in result.schemaFields}
        assert field_names == {"id", "username"}

    def test_get_request_schema_swagger_2_array_body(self):
        self.rest_source.json_response = {
            "definitions": {
                "User": {
                    "type": "object",
                    "properties": {
                        "id": {"type": "integer"},
                        "username": {"type": "string"},
                    },
                }
            }
        }
        info = {
            "parameters": [
                {
                    "in": "body",
                    "name": "users",
                    "schema": {
                        "type": "array",
                        "items": {"$ref": "#/definitions/User"},
                    },
                }
            ]
        }

        result = self.rest_source._get_request_schema(info)

        assert result is not None
        assert result.schemaFields is not None
        assert {field.name.root for field in result.schemaFields} == {
            "id",
            "username",
        }

    def test_get_request_schema_query_parameters(self):
        """Test extracting request schema from query and path parameters"""
        result = self.rest_source._get_request_schema(MOCK_QUERY_PARAMETERS)

        assert result is not None
        assert result.schemaFields is not None
        assert len(result.schemaFields) == 3

        field_names = {field.name.root for field in result.schemaFields}
        assert field_names == {"page", "limit", "userId"}

        # Check that query parameters are extracted correctly
        page_field = next(f for f in result.schemaFields if f.name.root == "page")
        assert page_field.dataType == DataTypeTopic.INT
        assert page_field.description.root == "Page number"

    def test_get_request_schema_resolves_parameter_references(self):
        parameter = {
            "in": "query",
            "name": "limit",
            "type": "integer",
        }
        self.rest_source.json_response = {"parameters": {"Limit": parameter}}
        info = {
            "parameters": [
                {"$ref": "#/parameters/Limit"},
                {"$ref": "#/parameters/Missing"},
            ]
        }

        result = self.rest_source._get_request_schema(info)

        assert result is not None
        assert result.schemaFields is not None
        assert [field.name.root for field in result.schemaFields] == ["limit"]

    def test_resolve_parameter_ref_variants(self):
        parameter = {"in": "query", "name": "limit", "type": "integer"}

        self.rest_source.json_response = {"parameters": {"Limit": parameter}}
        assert self.rest_source._resolve_parameter_ref("#/parameters/Limit") == parameter

        self.rest_source.json_response = {"components": {"parameters": {"Limit": parameter}}}
        assert self.rest_source._resolve_parameter_ref("#/parameters/Limit") == parameter

        self.rest_source.json_response = {}
        assert self.rest_source._resolve_parameter_ref("#/parameters/Limit") is None
        assert self.rest_source._resolve_parameter_ref("invalid") is None
        assert self.rest_source._resolve_parameter_ref(1) is None

    def test_get_request_schema_openapi_3_query_parameters(self):
        """Test extracting request schema from OpenAPI 3.0 query parameters"""
        result = self.rest_source._get_request_schema(MOCK_QUERY_PARAMETERS_OPENAPI_3)

        assert result is not None
        assert result.schemaFields is not None
        assert len(result.schemaFields) == 2

        # Check array parameter with schema
        tags_field = next(f for f in result.schemaFields if f.name.root == "tags")
        assert tags_field.dataType == DataTypeTopic.ARRAY
        assert tags_field.children is not None
        assert len(tags_field.children) == 1

    def test_get_request_schema_mixed_parameters(self):
        """Test that only query and path parameters are extracted, not headers"""
        result = self.rest_source._get_request_schema(MOCK_MIXED_PARAMETERS)

        assert result is not None
        assert result.schemaFields is not None
        assert len(result.schemaFields) == 2  # Only query and path, not header

        field_names = {field.name.root for field in result.schemaFields}
        assert field_names == {"search", "id"}
        assert "Authorization" not in field_names

    def test_get_request_schema_no_parameters(self):
        """Test that endpoints without request schema return None"""
        result = self.rest_source._get_request_schema({})

        assert result is None

    def test_get_request_schema_openapi_3_requestbody(self):
        """Test that OpenAPI 3.0 requestBody still works (backward compatibility)"""
        mock_openapi_3 = {
            "requestBody": {"content": {"application/json": {"schema": {"$ref": "#/components/schemas/User"}}}}
        }
        self.rest_source.json_response = MOCK_SCHEMA_RESPONSE_SIMPLE

        result = self.rest_source._get_request_schema(mock_openapi_3)

        assert result is not None
        assert result.schemaFields is not None
        assert len(result.schemaFields) == 3

    def test_get_request_schema_array_root(self):
        self.rest_source.json_response = MOCK_SCHEMA_RESPONSE_SIMPLE
        info = {
            "requestBody": {
                "content": {
                    "application/json": {
                        "schema": {
                            "type": "array",
                            "items": {"$ref": "#/components/schemas/User"},
                        }
                    }
                }
            }
        }

        result = self.rest_source._get_request_schema(info)

        assert result is not None
        assert result.schemaFields is not None
        assert {field.name.root for field in result.schemaFields} == {
            "id",
            "name",
            "email",
        }

    def test_get_response_schema_direct_ref(self):
        """Test extracting response schema with direct $ref"""
        self.rest_source.json_response = MOCK_SCHEMA_RESPONSE_SIMPLE

        result = self.rest_source._get_response_schema(MOCK_RESPONSE_DIRECT_REF)

        assert result is not None
        assert result.schemaFields is not None
        assert len(result.schemaFields) == 3
        field_names = {field.name.root for field in result.schemaFields}
        assert field_names == {"id", "name", "email"}

    def test_get_response_schema_array_ref(self):
        """Test extracting response schema from array response (like GET endpoints)"""
        # Use existing User schema but modify the mock to reference it
        self.rest_source.json_response = MOCK_SCHEMA_RESPONSE_SIMPLE

        # Create a modified version of array response that references User
        mock_array_response = {
            "responses": {
                "200": {
                    "description": "successful operation",
                    "content": {
                        "application/json": {
                            "schema": {
                                "type": "array",
                                "items": {"$ref": "#/components/schemas/User"},
                            }
                        }
                    },
                }
            }
        }

        result = self.rest_source._get_response_schema(mock_array_response)

        assert result is not None
        assert result.schemaFields is not None
        assert len(result.schemaFields) == 3
        field_names = {field.name.root for field in result.schemaFields}
        assert field_names == {"id", "name", "email"}

    def test_get_response_schema_referenced_array_root(self):
        self.rest_source.json_response = deepcopy(MOCK_SCHEMA_RESPONSE_SIMPLE)
        self.rest_source.json_response["components"]["schemas"]["Users"] = {
            "type": "array",
            "items": {"$ref": "#/components/schemas/User"},
        }
        info = {
            "responses": {"200": {"content": {"application/json": {"schema": {"$ref": "#/components/schemas/Users"}}}}}
        }

        result = self.rest_source._get_response_schema(info)

        assert result is not None
        assert result.schemaFields is not None
        assert {field.name.root for field in result.schemaFields} == {
            "id",
            "name",
            "email",
        }

    def test_get_response_schema_nested_data_ref(self):
        """Test extracting response schema from nested properties.data structure"""
        self.rest_source.json_response = MOCK_SCHEMA_RESPONSE_SIMPLE

        result = self.rest_source._get_response_schema(MOCK_RESPONSE_NESTED_DATA_REF)

        assert result is not None
        assert result.schemaFields is not None
        assert len(result.schemaFields) == 3

    def test_get_response_schema_no_schema(self):
        """Test that endpoints without response schema return None"""
        result = self.rest_source._get_response_schema(MOCK_RESPONSE_NO_SCHEMA)

        assert result is None

    def test_get_response_schema_no_responses(self):
        """Test that endpoints without responses section return None"""
        result = self.rest_source._get_response_schema({})

        assert result is None

    def test_parse_openapi_type_integer(self):
        """Test _parse_openapi_type converts integer to INT"""
        result = self.rest_source._parse_openapi_type("integer")
        assert result == DataTypeTopic.INT

    def test_parse_openapi_type_string(self):
        """Test _parse_openapi_type handles standard types"""
        result = self.rest_source._parse_openapi_type("string")
        assert result == DataTypeTopic.STRING

    def test_parse_openapi_type_unknown(self):
        """Test _parse_openapi_type returns UNKNOWN for invalid types"""
        result = self.rest_source._parse_openapi_type("invalid_type")
        assert result == DataTypeTopic.UNKNOWN

    def test_parse_openapi_type_none(self):
        """Test _parse_openapi_type returns UNKNOWN for None"""
        result = self.rest_source._parse_openapi_type(None)
        assert result == DataTypeTopic.UNKNOWN

    def test_parse_openapi_type_case_insensitive(self):
        """Test _parse_openapi_type is case insensitive"""
        result = self.rest_source._parse_openapi_type("BOOLEAN")
        assert result == DataTypeTopic.BOOLEAN

    @pytest.mark.parametrize("openapi_type", [[], ""])
    def test_parse_openapi_type_empty_values(self, openapi_type):
        assert self.rest_source._parse_openapi_type(openapi_type) == DataTypeTopic.UNKNOWN

    def test_process_schema_fields_with_nullable_type(self):
        self.rest_source.json_response = {
            "components": {
                "schemas": {
                    "User": {
                        "type": "object",
                        "properties": {
                            "name": {"type": ["string", "null"]},
                        },
                    }
                }
            }
        }

        result = self.rest_source.process_schema_fields("#/components/schemas/User")

        assert result is not None
        assert len(result) == 1
        assert result[0].dataType == DataTypeTopic.STRING
        assert self.rest_source.status.warnings == []

    def test_process_schema_fields_reports_single_parsing_warning(self):
        info = {
            "requestBody": {
                "content": {
                    "application/json": {
                        "schema": {"$ref": ["invalid"]},
                    }
                }
            }
        }

        self.rest_source._activate_handler()
        try:
            result = self.rest_source._get_request_schema(info)
        finally:
            self.rest_source._deactivate_handler()

        assert result is not None
        assert result.schemaFields is None
        assert len(self.rest_source.status.warnings) == 1
        assert "Error while processing schema fields" in next(iter(self.rest_source.status.warnings[0].values()))

    def test_extract_schema_from_response_openapi3(self):
        """Test _extract_schema_from_response extracts OpenAPI 3.0 schema"""
        response = {"content": {"application/json": {"schema": {"$ref": "#/components/schemas/User"}}}}
        result = self.rest_source._extract_schema_from_response(response)
        assert result == {"$ref": "#/components/schemas/User"}

    def test_extract_schema_from_response_swagger2(self):
        """Test _extract_schema_from_response extracts Swagger 2.0 schema"""
        response = {"schema": {"$ref": "#/definitions/Pet"}}
        result = self.rest_source._extract_schema_from_response(response)
        assert result == {"$ref": "#/definitions/Pet"}

    def test_extract_schema_from_response_empty(self):
        """Test _extract_schema_from_response returns empty dict for no schema"""
        response = {"description": "Success"}
        result = self.rest_source._extract_schema_from_response(response)
        assert result == {}

    def test_process_inline_schema_simple(self):
        """Test _process_inline_schema processes inline properties"""
        properties = {
            "name": {"type": "string", "description": "User name"},
            "age": {"type": "integer", "description": "User age"},
        }
        result = self.rest_source._process_inline_schema(properties)

        assert result is not None
        assert len(result.schemaFields) == 2
        assert result.schemaFields[0].name.root == "name"
        assert result.schemaFields[0].dataType == DataTypeTopic.STRING
        assert result.schemaFields[1].name.root == "age"
        assert result.schemaFields[1].dataType == DataTypeTopic.INT

    def test_process_inline_schema_with_array(self):
        """Test _process_inline_schema handles array types"""
        properties = {"tags": {"type": "array", "items": {"type": "string"}}}
        result = self.rest_source._process_inline_schema(properties)

        assert result is not None
        assert len(result.schemaFields) == 1
        assert result.schemaFields[0].dataType == DataTypeTopic.ARRAY
        assert result.schemaFields[0].children[0].dataType == DataTypeTopic.STRING

    def test_process_inline_schema_no_type(self):
        """Test _process_inline_schema defaults to UNKNOWN for missing type"""
        properties = {"field": {"description": "A field without type"}}
        result = self.rest_source._process_inline_schema(properties)

        assert result is not None
        assert len(result.schemaFields) == 1
        assert result.schemaFields[0].dataType == DataTypeTopic.UNKNOWN

    def test_process_inline_schema_expands_untyped_object_properties(self):
        properties = {
            "metadata": {
                "description": "Nested metadata",
                "properties": {
                    "identifier": {
                        "type": "integer",
                        "description": "Metadata identifier",
                    }
                },
            }
        }

        result = self.rest_source._process_inline_schema(properties)

        assert result is not None
        assert result.schemaFields is not None
        metadata_field = result.schemaFields[0]
        assert metadata_field.dataType == DataTypeTopic.UNKNOWN
        assert metadata_field.dataTypeDisplay == "OBJECT"
        assert metadata_field.description == Markdown(root="Nested metadata")
        assert metadata_field.children is not None
        assert len(metadata_field.children) == 1
        assert metadata_field.children[0].name.root == "identifier"
        assert metadata_field.children[0].dataType == DataTypeTopic.INT
        assert metadata_field.children[0].description == Markdown(root="Metadata identifier")

    def test_schema_helpers_handle_invalid_input(self):
        assert self.rest_source._process_array_items({}, []) is None
        assert self.rest_source._process_inline_schema({"field": None}) is None
        assert self.rest_source._convert_parameter_to_field({"name": "field", "schema": None}) is None
        assert self.rest_source._get_response_schema(None) is None

        self.rest_source.json_response = {}
        schema_ref = "#/components/schemas/Missing"
        assert self.rest_source._resolve_schema_ref(schema_ref) is None
        assert self.rest_source.process_schema_fields(schema_ref) is None

    def test_get_response_schema_inline_properties(self):
        """Test _get_response_schema handles inline schemas without $ref"""
        self.rest_source.json_response = {}
        info = {
            "responses": {
                "200": {
                    "content": {
                        "application/json": {
                            "schema": {
                                "type": "object",
                                "properties": {
                                    "status": {"type": "string"},
                                    "count": {"type": "integer"},
                                },
                            }
                        }
                    }
                }
            }
        }
        result = self.rest_source._get_response_schema(info)

        assert result is not None
        assert len(result.schemaFields) == 2

    def test_get_response_schema_inline_object_array_properties(self):
        self.rest_source.json_response = {}

        result = self.rest_source._get_response_schema(MOCK_RESPONSE_INLINE_OBJECT_ARRAY)

        assert result is not None
        assert result.schemaFields is not None
        assert len(result.schemaFields) == 1

        order_list = result.schemaFields[0]
        assert order_list.name.root == "order_list"
        assert order_list.dataType == DataTypeTopic.ARRAY
        assert order_list.description == Markdown(root="List of orders")
        assert order_list.children is not None
        assert [child.name.root for child in order_list.children] == [
            "order_id",
            "order_amount",
            "order_status",
        ]
        assert [child.dataType for child in order_list.children] == [
            DataTypeTopic.INT,
            DataTypeTopic.DOUBLE,
            DataTypeTopic.STRING,
        ]
        assert [child.description.root for child in order_list.children] == [
            "Order ID",
            "Order amount in USD",
            "Order status",
        ]

    def test_get_response_schema_referenced_inline_object_array_properties(self):
        schema = deepcopy(
            MOCK_RESPONSE_INLINE_OBJECT_ARRAY["responses"]["200"]["content"]["application/json"]["schema"]
        )
        self.rest_source.json_response = {"components": {"schemas": {"Orders": schema}}}
        info = {
            "responses": {"200": {"content": {"application/json": {"schema": {"$ref": "#/components/schemas/Orders"}}}}}
        }

        result = self.rest_source._get_response_schema(info)

        assert result is not None
        assert result.schemaFields is not None
        order_list = result.schemaFields[0]
        assert order_list.dataType == DataTypeTopic.ARRAY
        assert order_list.description == Markdown(root="List of orders")
        assert order_list.children is not None
        assert [child.name.root for child in order_list.children] == [
            "order_id",
            "order_amount",
            "order_status",
        ]
        assert [child.dataType for child in order_list.children] == [
            DataTypeTopic.INT,
            DataTypeTopic.DOUBLE,
            DataTypeTopic.STRING,
        ]
        assert [child.description.root for child in order_list.children] == [
            "Order ID",
            "Order amount in USD",
            "Order status",
        ]

    def test_process_inline_schema_number_formats(self):
        properties = {
            "float_amount": {"type": "number", "format": "float"},
            "double_amount": {"type": "number", "format": "double"},
        }

        result = self.rest_source._process_inline_schema(properties)

        assert result is not None
        assert result.schemaFields is not None
        assert [field.dataType for field in result.schemaFields] == [
            DataTypeTopic.FLOAT,
            DataTypeTopic.DOUBLE,
        ]

    def test_get_response_schema_201_fallback(self):
        """Test _get_response_schema falls back to 201 when 200 not found"""
        self.rest_source.json_response = {
            "components": {"schemas": {"User": {"properties": {"id": {"type": "string"}}}}}
        }
        info = {
            "responses": {"201": {"content": {"application/json": {"schema": {"$ref": "#/components/schemas/User"}}}}}
        }
        result = self.rest_source._get_response_schema(info)

        assert result is not None
        assert len(result.schemaFields) == 1

    @pytest.mark.parametrize(
        "media_type",
        ["*/*", "application/json;charset=UTF-8", "application/hal+json", "text/plain"],
    )
    def test_request_and_response_schema_non_json_media_types(self, media_type):
        """springdoc emits `*/*` by default; other servers use +json or charset params"""
        self.rest_source.json_response = {
            "components": {"schemas": {"User": {"properties": {"id": {"type": "string"}}}}}
        }
        content = {media_type: {"schema": {"$ref": "#/components/schemas/User"}}}
        info = {"requestBody": {"content": content}, "responses": {"200": {"content": content}}}

        for result in (
            self.rest_source._get_request_schema(info),
            self.rest_source._get_response_schema(info),
        ):
            assert result is not None
            assert [field.name.root for field in result.schemaFields] == ["id"]

    def test_response_schema_prefers_json_over_other_media_types(self):
        self.rest_source.json_response = {
            "components": {
                "schemas": {
                    "Xml": {"properties": {"xml_field": {"type": "string"}}},
                    "Json": {"properties": {"json_field": {"type": "string"}}},
                }
            }
        }
        info = {
            "responses": {
                "200": {
                    "content": {
                        "application/xml": {"schema": {"$ref": "#/components/schemas/Xml"}},
                        "application/vnd.api+json": {"schema": {"$ref": "#/components/schemas/Json"}},
                    }
                }
            }
        }

        result = self.rest_source._get_response_schema(info)

        assert [field.name.root for field in result.schemaFields] == ["json_field"]

    def test_convert_parameter_array_no_item_type(self):
        """Test _convert_parameter_to_field handles array without item type"""
        param = {
            "in": "query",
            "name": "ids",
            "type": "array",
            "items": {"type": "string"},  # Items with type
        }
        result = self.rest_source._convert_parameter_to_field(param)

        assert result is not None
        assert result.dataType == DataTypeTopic.ARRAY
        assert len(result.children) == 1
        assert result.children[0].dataType == DataTypeTopic.STRING

    def test_convert_parameter_array_missing_item_type(self):
        """Test _convert_parameter_to_field handles array with items but no type specified"""
        param = {
            "in": "query",
            "name": "ids",
            "type": "array",
            "items": {},  # Empty items object - treated as falsy in or expression
        }
        result = self.rest_source._convert_parameter_to_field(param)

        assert result is not None
        assert result.dataType == DataTypeTopic.ARRAY
        # When items dict is empty, it's treated as falsy, so children is None
        assert result.children is None

    def test_convert_parameter_array_no_items(self):
        """Test _convert_parameter_to_field handles array without items"""
        param = {
            "in": "query",
            "name": "ids",
            "type": "array",
            # No items key at all
        }
        result = self.rest_source._convert_parameter_to_field(param)

        assert result is not None
        assert result.dataType == DataTypeTopic.ARRAY
        # When no items key exists, children is None
        assert result.children is None

    def test_endpoint_filter_pattern(self):
        """test endpoint filter pattern"""
        # Setup mock JSON response with paths
        mock_json_with_paths = {
            "paths": {
                "/store/order": {
                    "post": {
                        "tags": ["store"],
                        "summary": "Place an order",
                        "operationId": "placeOrder",
                    }
                },
                "/store/inventory": {
                    "get": {
                        "tags": ["store"],
                        "summary": "Get inventory",
                        "operationId": "getInventory",
                    }
                },
                "/store/order/{orderId}": {
                    "get": {
                        "tags": ["store"],
                        "summary": "Get order by ID",
                        "operationId": "getOrderById",
                    }
                },
            },
            "tags": [{"name": "store", "description": "Access to Petstore orders"}],
        }

        # Test with include pattern - only endpoints matching the pattern
        include_config = deepcopy(mock_rest_config)
        include_config["source"]["sourceConfig"]["config"]["apiEndpointFilterPattern"] = {"includes": [".*order.*"]}
        rest_source_include = RestSource.create(
            include_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        rest_source_include.json_response = mock_json_with_paths
        rest_source_include.context.get().__dict__["api_service"] = MOCK_API_SERVICE.fullyQualifiedName.root

        endpoints_include = list(rest_source_include.yield_api_endpoint(MOCK_SINGLE_COLLECTION))
        # Should include /store/order and /store/order/{orderId} but not /store/inventory
        assert len(endpoints_include) == 2
        endpoint_names = [e.right.displayName for e in endpoints_include if e.right]
        assert "/store/order" in endpoint_names
        assert "/store/order/{orderId}" in endpoint_names
        assert "/store/inventory" not in endpoint_names

        # Test with exclude pattern
        exclude_config = deepcopy(mock_rest_config)
        exclude_config["source"]["sourceConfig"]["config"]["apiEndpointFilterPattern"] = {"excludes": [".*inventory.*"]}
        rest_source_exclude = RestSource.create(
            exclude_config["source"],
            self.config.workflowConfig.openMetadataServerConfig,
        )
        rest_source_exclude.json_response = mock_json_with_paths
        rest_source_exclude.context.get().__dict__["api_service"] = MOCK_API_SERVICE.fullyQualifiedName.root

        endpoints_exclude = list(rest_source_exclude.yield_api_endpoint(MOCK_SINGLE_COLLECTION))
        # Should exclude /store/inventory
        assert len(endpoints_exclude) == 2
        endpoint_names_exclude = [e.right.displayName for e in endpoints_exclude if e.right]
        assert "/store/inventory" not in endpoint_names_exclude

    def test_filter_collection_endpoints(self):
        """Test _filter_collection_endpoints filters endpoints correctly for default and tagged collections"""
        self.rest_source.json_response = {
            "paths": {
                "/pet/findByStatus": {
                    "get": {
                        "tags": ["pet"],
                        "summary": "Find pets by status",
                        "operationId": "findPetsByStatus",
                    }
                },
                "/store/order": {
                    "post": {
                        "tags": ["store"],
                        "summary": "Place an order",
                        "operationId": "placeOrder",
                    }
                },
                "/health": {"get": {"summary": "Health check", "operationId": "healthCheck"}},
                "/untagged/endpoint": {"get": {"summary": "Untagged endpoint", "operationId": "untagged"}},
            }
        }

        pet_collection = RESTCollection(name=EntityName(root="pet"))
        result = self.rest_source._filter_collection_endpoints(pet_collection)
        assert result is not None
        assert len(result) == 1
        assert "/pet/findByStatus" in result

        store_collection = RESTCollection(name=EntityName(root="store"))
        result = self.rest_source._filter_collection_endpoints(store_collection)
        assert result is not None
        assert len(result) == 1
        assert "/store/order" in result

        default_collection = RESTCollection(name=EntityName(root="default"))
        result = self.rest_source._filter_collection_endpoints(default_collection)
        assert result is not None
        assert len(result) == 2
        assert "/health" in result
        assert "/untagged/endpoint" in result


MOCK_OPENAPI_JSON = {
    "openapi": "3.0.0",
    "info": {"title": "Test API", "version": "1.0.0"},
    "paths": {
        "/test": {
            "get": {
                "tags": ["test"],
                "summary": "Test endpoint",
                "operationId": "testGet",
            }
        }
    },
    "tags": [{"name": "test", "description": "Test collection"}],
}

MOCK_OPENAPI_YAML = """openapi: "3.0.0"
info:
  title: Test API
  version: "1.0.0"
paths:
  /test:
    get:
      tags:
        - test
      summary: Test endpoint
      operationId: testGet
tags:
  - name: test
    description: Test collection
"""

MOCK_S3_REST_CONFIG = {
    "source": {
        "type": "rest",
        "serviceName": "openapi_rest_s3",
        "serviceConnection": {
            "config": {
                "type": "Rest",
                "openAPISchemaConnection": {
                    "openAPISchemaS3URL": "https://my-bucket.s3.us-east-1.amazonaws.com/schemas/openapi.json",
                    "awsCredentials": {
                        "awsRegion": "us-east-1",
                        "awsAccessKeyId": "test-key",
                        "awsSecretAccessKey": "test-secret",
                    },
                },
            }
        },
        "sourceConfig": {
            "config": {
                "type": "ApiMetadata",
            }
        },
    },
    "sink": {
        "type": "metadata-rest",
        "config": {},
    },
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {
                "jwtToken": "eyJraWQiOiJHYjM4OWEtOWY3Ni1nZGpzLWE5MmotMDI0MmJrOTQzNTYiLCJ0eXAiOiJKV1QiLCJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJhZG1pbiIsImlzQm90IjpmYWxzZSwiaXNzIjoib3Blbi1tZXRhZGF0YS5vcmciLCJpYXQiOjE2NjM5Mzg0NjIsImVtYWlsIjoiYWRtaW5Ab3Blbm1ldGFkYXRhLm9yZyJ9.tS8um_5DKu7HgzGBzS1VTA5uUjKWOCU0B_j08WXBiEC0mr0zNREkqVfwFDD-d24HlNEbrqioLsBuFRiwIWKc1m_ZlVQbG7P36RUxhuv2vbSp80FKyNM-Tj93FDzq91jsyNmsQhyNv_fNr3TXfzzSPjHt8Go0FMMP66weoKMgW2PbXlhVKwEuXUHyakLLzewm9UMeQaEiRzhiTMU3UkLXcKbYEJJvfNFcLwSl9W8JCO_l0Yj3ud-qt_nQYEZwqW6u5nfdQllN133iikV4fM5QZsMCnm8Rq1mvLR0y9bmJiD7fwM1tmJ791TUWqmKaTnP49U493VanKpUAfzIiOiIbhg"
            },
        }
    },
}


class TestParseS3URL:
    def test_virtual_hosted_style(self):
        bucket, key = _parse_s3_url("https://my-bucket.s3.us-east-1.amazonaws.com/path/to/schema.json")
        assert bucket == "my-bucket"
        assert key == "path/to/schema.json"

    def test_virtual_hosted_style_no_region(self):
        bucket, key = _parse_s3_url("https://my-bucket.s3.amazonaws.com/openapi.yaml")
        assert bucket == "my-bucket"
        assert key == "openapi.yaml"

    def test_path_style(self):
        bucket, key = _parse_s3_url("https://s3.us-east-1.amazonaws.com/my-bucket/path/to/schema.json")
        assert bucket == "my-bucket"
        assert key == "path/to/schema.json"

    def test_path_style_no_region(self):
        bucket, key = _parse_s3_url("https://s3.amazonaws.com/my-bucket/openapi.json")
        assert bucket == "my-bucket"
        assert key == "openapi.json"

    def test_invalid_url_raises(self):
        with pytest.raises(OpenAPIParseError, match="Unable to parse S3 URL"):
            _parse_s3_url("https://example.com/not-an-s3-url")

    def test_virtual_hosted_empty_path_raises(self):
        with pytest.raises(OpenAPIParseError, match="missing the object key"):
            _parse_s3_url("https://my-bucket.s3.amazonaws.com/")

    def test_virtual_hosted_no_path_raises(self):
        with pytest.raises(OpenAPIParseError, match="missing the object key"):
            _parse_s3_url("https://my-bucket.s3.us-east-1.amazonaws.com")

    def test_path_style_missing_key_raises(self):
        with pytest.raises(OpenAPIParseError, match="missing the object key"):
            _parse_s3_url("https://s3.amazonaws.com/my-bucket")

    def test_deeply_nested_key(self):
        bucket, key = _parse_s3_url("https://data-bucket.s3.eu-central-1.amazonaws.com/a/b/c/d/openapi.yaml")
        assert bucket == "data-bucket"
        assert key == "a/b/c/d/openapi.yaml"


class TestParseOpenAPISchemaFromS3:
    @patch("metadata.clients.aws_client.AWSClient")
    def test_json_file(self, mock_aws_client_cls):
        mock_s3 = MagicMock()
        mock_s3.get_object.return_value = {"Body": BytesIO(json.dumps(MOCK_OPENAPI_JSON).encode("utf-8"))}
        mock_aws_client_cls.return_value.get_s3_client.return_value = mock_s3

        creds = AWSCredentials(awsRegion="us-east-1")
        result = parse_openapi_schema_from_s3("https://bucket.s3.us-east-1.amazonaws.com/schema.json", creds)

        assert result["openapi"] == "3.0.0"
        assert "/test" in result["paths"]
        mock_s3.get_object.assert_called_once_with(Bucket="bucket", Key="schema.json")

    @patch("metadata.clients.aws_client.AWSClient")
    def test_yaml_file(self, mock_aws_client_cls):
        mock_s3 = MagicMock()
        mock_s3.get_object.return_value = {"Body": BytesIO(MOCK_OPENAPI_YAML.encode("utf-8"))}
        mock_aws_client_cls.return_value.get_s3_client.return_value = mock_s3

        creds = AWSCredentials(awsRegion="us-east-1")
        result = parse_openapi_schema_from_s3("https://bucket.s3.us-east-1.amazonaws.com/schema.yaml", creds)

        assert result["openapi"] == "3.0.0"
        assert "/test" in result["paths"]

    @patch("metadata.clients.aws_client.AWSClient")
    def test_unknown_extension_parses_json(self, mock_aws_client_cls):
        mock_s3 = MagicMock()
        mock_s3.get_object.return_value = {"Body": BytesIO(json.dumps(MOCK_OPENAPI_JSON).encode("utf-8"))}
        mock_aws_client_cls.return_value.get_s3_client.return_value = mock_s3

        creds = AWSCredentials(awsRegion="us-east-1")
        result = parse_openapi_schema_from_s3("https://bucket.s3.us-east-1.amazonaws.com/schema.txt", creds)

        assert result["openapi"] == "3.0.0"

    @patch("metadata.clients.aws_client.AWSClient")
    def test_unknown_extension_parses_yaml(self, mock_aws_client_cls):
        mock_s3 = MagicMock()
        mock_s3.get_object.return_value = {"Body": BytesIO(MOCK_OPENAPI_YAML.encode("utf-8"))}
        mock_aws_client_cls.return_value.get_s3_client.return_value = mock_s3

        creds = AWSCredentials(awsRegion="us-east-1")
        result = parse_openapi_schema_from_s3("https://bucket.s3.us-east-1.amazonaws.com/schema.txt", creds)

        assert result["openapi"] == "3.0.0"

    @patch("metadata.clients.aws_client.AWSClient")
    def test_s3_download_failure(self, mock_aws_client_cls):
        mock_s3 = MagicMock()
        mock_s3.get_object.side_effect = Exception("Access Denied")
        mock_aws_client_cls.return_value.get_s3_client.return_value = mock_s3

        creds = AWSCredentials(awsRegion="us-east-1")
        with pytest.raises(OpenAPIParseError, match="Failed to download S3 object"):
            parse_openapi_schema_from_s3("https://bucket.s3.us-east-1.amazonaws.com/schema.json", creds)

    @patch("metadata.clients.aws_client.AWSClient")
    def test_invalid_json_content(self, mock_aws_client_cls):
        mock_s3 = MagicMock()
        mock_s3.get_object.return_value = {"Body": BytesIO(b"not valid json or yaml: [[[")}
        mock_aws_client_cls.return_value.get_s3_client.return_value = mock_s3

        creds = AWSCredentials(awsRegion="us-east-1")
        with pytest.raises(OpenAPIParseError, match="Failed to parse S3 JSON file"):
            parse_openapi_schema_from_s3("https://bucket.s3.us-east-1.amazonaws.com/schema.json", creds)

    @patch("metadata.clients.aws_client.AWSClient")
    def test_json_array_includes_s3_url_in_error(self, mock_aws_client_cls):
        """A .json S3 object containing an array reports s3://bucket/key in the error."""
        mock_s3 = MagicMock()
        mock_s3.get_object.return_value = {"Body": BytesIO(b"[1, 2, 3]")}
        mock_aws_client_cls.return_value.get_s3_client.return_value = mock_s3

        creds = AWSCredentials(awsRegion="us-east-1")
        with pytest.raises(OpenAPIParseError, match=r"s3://bucket/schema\.json"):
            parse_openapi_schema_from_s3("https://bucket.s3.us-east-1.amazonaws.com/schema.json", creds)

    @patch("metadata.clients.aws_client.AWSClient")
    def test_yaml_scalar_includes_s3_url_in_error(self, mock_aws_client_cls):
        """A .yaml S3 object with a bare scalar reports s3://bucket/key in the error."""
        mock_s3 = MagicMock()
        mock_s3.get_object.return_value = {"Body": BytesIO(b"just a string")}
        mock_aws_client_cls.return_value.get_s3_client.return_value = mock_s3

        creds = AWSCredentials(awsRegion="us-east-1")
        with pytest.raises(OpenAPIParseError, match=r"s3://bucket/schema\.yaml"):
            parse_openapi_schema_from_s3("https://bucket.s3.us-east-1.amazonaws.com/schema.yaml", creds)

    @patch("metadata.clients.aws_client.AWSClient")
    def test_unknown_extension_includes_s3_url_in_error(self, mock_aws_client_cls):
        """An unknown-extension S3 object that fails both JSON and YAML reports s3://bucket/key."""
        mock_s3 = MagicMock()
        mock_s3.get_object.return_value = {"Body": BytesIO(b"[1, 2, 3]")}
        mock_aws_client_cls.return_value.get_s3_client.return_value = mock_s3

        creds = AWSCredentials(awsRegion="us-east-1")
        with pytest.raises(OpenAPIParseError, match=r"s3://bucket/schema\.txt"):
            parse_openapi_schema_from_s3("https://bucket.s3.us-east-1.amazonaws.com/schema.txt", creds)


class TestGetConnectionS3:
    @patch("metadata.ingestion.source.api.rest.connection.parse_openapi_schema_from_s3")
    def test_get_connection_with_s3(self, mock_parse_s3):
        from metadata.generated.schema.entity.services.connections.api.restConnection import (
            RestConnection,
        )
        from metadata.ingestion.source.api.rest.connection import (
            RestConnection as RestConnectionHandler,
        )

        mock_parse_s3.return_value = MOCK_OPENAPI_JSON

        connection = RestConnection(
            openAPISchemaConnection=OpenAPISchemaS3(
                openAPISchemaS3URL="https://bucket.s3.us-east-1.amazonaws.com/schema.json",
                awsCredentials=AWSCredentials(awsRegion="us-east-1"),
            )
        )

        result = RestConnectionHandler(connection)._get_client()

        assert isinstance(result, dict)
        assert result["openapi"] == "3.0.0"
        mock_parse_s3.assert_called_once()

    @patch("metadata.ingestion.source.api.rest.connection.parse_openapi_schema_from_s3")
    @patch("metadata.ingestion.source.api.api_service.ApiServiceSource.test_connection")
    def test_s3_config_parsing(self, mock_test_conn, mock_parse_s3):
        mock_test_conn.return_value = False
        mock_parse_s3.return_value = MOCK_OPENAPI_JSON

        config = OpenMetadataWorkflowConfig.model_validate(MOCK_S3_REST_CONFIG)
        connection = config.source.serviceConnection.root.config

        assert isinstance(connection.openAPISchemaConnection, OpenAPISchemaS3)
        assert (
            str(connection.openAPISchemaConnection.openAPISchemaS3URL)
            == "https://my-bucket.s3.us-east-1.amazonaws.com/schemas/openapi.json"
        )
        assert connection.openAPISchemaConnection.awsCredentials.awsRegion == "us-east-1"


def test_owned_connection_closed_when_test_connection_fails():
    with patch("metadata.ingestion.source.api.api_service.create_connection") as mock_create_connection:
        owned_connection = mock_create_connection.return_value
        with (
            patch(
                "metadata.ingestion.source.api.api_service.run_test_connection",
                side_effect=RuntimeError("cannot connect"),
            ),
            pytest.raises(RuntimeError),
        ):
            RestSource.create(mock_rest_config["source"], MagicMock())

        owned_connection.close.assert_called_once()
