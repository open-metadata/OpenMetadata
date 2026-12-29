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
Dispatch logic to map an Converter base based on dialect
"""

from collections import defaultdict

from metadata.generated.schema.entity.services.databaseService import (
    DatabaseServiceType,
)
from metadata.profiler.orm.converter.azuresql.converter import AzureSqlMapTypes
from metadata.profiler.orm.converter.bigquery.converter import BigqueryMapTypes
from metadata.profiler.orm.converter.common import CommonMapTypes
from metadata.profiler.orm.converter.databricks.converter import DatabricksMapTypes
from metadata.profiler.orm.converter.hive.converter import HiveMapTypes
from metadata.profiler.orm.converter.mariadb.converter import MariaDBMapTypes
from metadata.profiler.orm.converter.mssql.converter import MssqlMapTypes
from metadata.profiler.orm.converter.mysql.converter import MySQLMapTypes
from metadata.profiler.orm.converter.redshift.converter import RedshiftMapTypes
from metadata.profiler.orm.converter.snowflake.converter import SnowflakeMapTypes
from metadata.profiler.orm.converter.trino import TrinoMapTypes

converter_registry = defaultdict(lambda: CommonMapTypes)
converter_registry[DatabaseServiceType.BigQuery] = BigqueryMapTypes
converter_registry[DatabaseServiceType.Snowflake] = SnowflakeMapTypes
converter_registry[DatabaseServiceType.Redshift] = RedshiftMapTypes
converter_registry[DatabaseServiceType.Mssql] = MssqlMapTypes
converter_registry[DatabaseServiceType.AzureSQL] = AzureSqlMapTypes
converter_registry[DatabaseServiceType.MariaDB] = MariaDBMapTypes
converter_registry[DatabaseServiceType.Mysql] = MySQLMapTypes
converter_registry[DatabaseServiceType.Trino] = TrinoMapTypes
converter_registry[DatabaseServiceType.Databricks] = DatabricksMapTypes
converter_registry[DatabaseServiceType.UnityCatalog] = DatabricksMapTypes
converter_registry[DatabaseServiceType.Hive] = HiveMapTypes
# ClickZetta exposes standard SQL scalar types through its SQLAlchemy
# dialect.  Keep the common OpenMetadata mapping explicit so this support is
# visible to reviewers instead of relying on defaultdict fallback behaviour.
converter_registry[DatabaseServiceType.Clickzetta] = CommonMapTypes
