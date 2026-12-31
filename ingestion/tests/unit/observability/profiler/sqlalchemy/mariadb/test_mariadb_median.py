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

from sqlalchemy import column, select
from sqlalchemy.dialects import mysql
from sqlalchemy.util import LRUCache

from metadata.profiler.source.database.mariadb.functions.median import MariaDBMedianFn


def test_cached_select_uses_current_percentile_and_dimension():
    dialect = mysql.dialect()
    cache = LRUCache(10)

    for percentile, dimension in [(0.25, "region"), (0.75, "region"), (0.75, "category")]:
        fn = MariaDBMedianFn(column("value"), "test_data", percentile, dimension)
        statement = select(fn.label("quartile"))
        compiled, _, _ = statement._compile_w_cache(dialect, compiled_cache=cache, column_keys=[])

        assert f"PERCENTILE_CONT({percentile})" in str(compiled)
        assert f"PARTITION BY `{dimension}`" in str(compiled)
