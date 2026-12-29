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
StarRocks SQLAlchemy Helper Methods
"""

from sqlalchemy import text

from metadata.ingestion.source.database.starrocks.queries import (
    STARROCKS_GET_TABLE_NAMES,
)
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()


def external_catalog(catalog: str | None) -> str | None:
    name = (catalog or "").strip()
    return name if name and name != "default_catalog" else None


def get_table_names_and_type(_, connection, schema=None, **kw):
    database = schema or connection.engine.url.database
    rows = connection.execute(
        text(STARROCKS_GET_TABLE_NAMES),
        {"schema": database},
    )
    return list(rows)
