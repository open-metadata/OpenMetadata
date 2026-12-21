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
"""Payloads captured from a real Purview Data Map (API version 2023-09-01), trimmed and anonymised.

The hand-written fixtures elsewhere in these tests assumed shapes real Purview does not return: term
assignments at the top level of a bulk entity, and columns in search results. These are the shapes
the service actually sends.
"""

SERVER = "mssql://sql-example.database.windows.net/sales/dbo"
CONTACT_ID = "00000000-0000-0000-0000-00000000c0de"
TABLE_GUID = "11111111-1111-4111-8111-000000000000"
EMAIL_COLUMN_GUID = "11111111-1111-4111-8111-000000000003"
ID_COLUMN_GUID = "11111111-1111-4111-8111-000000000001"
TERM_GUID = "22222222-2222-4222-8222-000000000001"
ORDERS_GUID = "33333333-3333-4333-8333-000000000000"
REVENUE_GUID = "44444444-4444-4444-8444-000000000000"

# Data Map search: columns are not indexed, so a search for every mapped type returns tables only.
SEARCH_RESULT = {
    "@search.count": 1,
    "value": [{"id": TABLE_GUID, "entityType": "azure_sql_table", "qualifiedName": f"{SERVER}/customers"}],
}

# GET /entity/bulk?minExtInfo=true&ignoreRelationships=false for a scanned table with a term assigned.
TABLE_BULK = {
    "entities": [
        {
            "guid": TABLE_GUID,
            "typeName": "azure_sql_table",
            "status": "ACTIVE",
            "attributes": {
                "name": "customers",
                "qualifiedName": f"{SERVER}/customers",
                "userDescription": "<p>One row per <b>registered customer</b>.</p>",
            },
            "contacts": {"Owner": [{"id": CONTACT_ID, "info": "contact note"}]},
            "relationshipAttributes": {
                "columns": [
                    {
                        "guid": ID_COLUMN_GUID,
                        "typeName": "azure_sql_column",
                        "entityStatus": "ACTIVE",
                        "displayText": "customer_id",
                        "relationshipType": "azure_sql_table_columns",
                        "relationshipAttributes": {"typeName": "azure_sql_table_columns"},
                    },
                    {
                        "guid": EMAIL_COLUMN_GUID,
                        "typeName": "azure_sql_column",
                        "entityStatus": "ACTIVE",
                        "displayText": "email",
                        "relationshipType": "azure_sql_table_columns",
                        "relationshipAttributes": {"typeName": "azure_sql_table_columns"},
                    },
                ],
                "meanings": [
                    {
                        "guid": TERM_GUID,
                        "typeName": "AtlasGlossaryTerm",
                        "entityStatus": "ACTIVE",
                        "displayText": "Customer",
                        "relationshipType": "AtlasGlossarySemanticAssignment",
                        "relationshipStatus": "ACTIVE",
                    }
                ],
                "sinks": [],
            },
        }
    ]
}

# GET /entity/bulk for the table's columns: only the curated one carries a description and a classification.
COLUMNS_BULK = {
    "entities": [
        {
            "guid": ID_COLUMN_GUID,
            "typeName": "azure_sql_column",
            "attributes": {"name": "customer_id", "qualifiedName": f"{SERVER}/customers#customer_id"},
            "relationshipAttributes": {"meanings": []},
        },
        {
            "guid": EMAIL_COLUMN_GUID,
            "typeName": "azure_sql_column",
            "attributes": {
                "name": "email",
                "qualifiedName": f"{SERVER}/customers#email",
                "userDescription": "<p>Primary contact email.</p>",
            },
            "classifications": [
                {"typeName": "MICROSOFT.PERSONAL.EMAIL", "attributes": {"confidence": None}, "entityStatus": "ACTIVE"}
            ],
            "relationshipAttributes": {"meanings": []},
        },
    ]
}

# GET /lineage/{guid}/next?direction=OUTPUT for a table with one hand-drawn edge. The classic
# GET /lineage/{guid} endpoint returned no relations at all for the same edge.
LINEAGE_NEXT = {
    "baseEntityGuid": ORDERS_GUID,
    "lineageDirection": "OUTPUT",
    "lineageDepth": 1,
    "lineageWidth": 100,
    "childrenCount": -1,
    "guidEntityMap": {
        REVENUE_GUID: {
            "typeName": "azure_sql_table",
            "guid": REVENUE_GUID,
            "displayText": "daily_revenue",
            "attributes": {"name": "daily_revenue", "qualifiedName": f"{SERVER}/daily_revenue"},
        }
    },
    "relations": [
        {
            "fromEntityId": ORDERS_GUID,
            "toEntityId": REVENUE_GUID,
            "relationshipId": "55555555-5555-4555-8555-000000000000",
            "columnMapping": '[{"Source": "amount", "Sink": "total_amount"}]',
        }
    ],
}
