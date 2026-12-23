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
"""Loading the Redshift connector must not change how the PostgreSQL dialect reflects.

Each case runs in a fresh interpreter because the result depends on import order,
which a shared test process has already fixed.
"""

import subprocess
import sys
from textwrap import dedent

import pytest

POSTGRES = "import metadata.ingestion.source.database.postgres.metadata"
REDSHIFT = "import metadata.ingestion.source.database.redshift.metadata"

CHECKS = dedent(
    """
    from sqlalchemy.dialects.postgresql.base import PGDialect
    from sqlalchemy.sql import sqltypes
    from sqlalchemy_redshift.dialect import GEOMETRY as REDSHIFT_GEOMETRY, RedshiftDialect_psycopg2

    from metadata.ingestion.source.database.common_pg_mappings import GEOMETRY
    from metadata.ingestion.source.database.postgres.utils import get_column_info
    from metadata.ingestion.source.database.redshift.utils import GEOGRAPHY

    assert PGDialect.ischema_names["geometry"] is GEOMETRY
    assert PGDialect._get_column_info is get_column_info
    redshift_types = RedshiftDialect_psycopg2().ischema_names
    assert redshift_types["geometry"] is REDSHIFT_GEOMETRY
    assert redshift_types["geography"] is GEOGRAPHY
    assert redshift_types["string"] is sqltypes.VARCHAR
    """
)


@pytest.mark.parametrize(
    "imports", [(POSTGRES, REDSHIFT), (REDSHIFT, POSTGRES)], ids=["postgres-first", "redshift-first"]
)
def test_redshift_leaves_the_postgres_dialect_alone(imports):
    script = "\n".join(["import warnings", "warnings.simplefilter('ignore')", *imports, CHECKS])

    result = subprocess.run([sys.executable, "-c", script], capture_output=True, text=True, check=False)

    assert result.returncode == 0, result.stderr[-2000:]
