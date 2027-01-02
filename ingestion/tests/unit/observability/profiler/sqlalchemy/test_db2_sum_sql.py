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

import pytest
from sqlalchemy import case, column, literal_column
from sqlalchemy.dialects import registry

from metadata.profiler.orm.functions.sum import SumFn
from metadata.profiler.orm.registry import Dialects


@pytest.mark.parametrize("dialect_name", [Dialects.Db2, Dialects.IbmDbSa])
def test_db2_sum_casts_only_parameter_markers(dialect_name: str):
    pytest.importorskip("ibm_db_sa")
    dialect = registry.load("db2")()
    dialect.name = dialect_name
    expression = SumFn(case((column("amount?") == literal_column("'?'"), 1), else_=0))

    compiled = expression.compile(dialect=dialect)
    assert (
        str(compiled)
        == """SUM(CAST(CASE WHEN ("amount?" = '?') THEN CAST(? AS INT) ELSE CAST(? AS INT) END AS BIGINT))"""
    )
    assert compiled.positiontup is not None
    assert [compiled.params[name] for name in compiled.positiontup] == [1, 0]

    inline = expression.compile(dialect=dialect, compile_kwargs={"literal_binds": True})
    assert str(inline) == """SUM(CAST(CASE WHEN ("amount?" = '?') THEN 1 ELSE 0 END AS BIGINT))"""
