#  Copyright 2025 OpenMetadata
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
Odoo constants
"""

from metadata.generated.schema.entity.data.table import DataType

ODOO_SCHEMA_NAME = "odoo"
ID_FIELD = "id"

# Odoo reports the docstring of its `Model` base class as the `info` of every model without a docstring
# of its own, so it describes nothing about the model it is attached to.
ODOO_BASE_MODEL_DOCSTRING = "Main super-class for regular database-persisted Odoo models."

MANY_TO_ONE = "many2one"
MANY_TO_MANY = "many2many"
ONE_TO_MANY = "one2many"
TO_MANY_TYPES = {MANY_TO_MANY, ONE_TO_MANY}

# https://www.odoo.com/documentation/17.0/developer/reference/backend/orm.html#fields
ODOO_TYPE_MAP: dict[str, DataType] = {
    "char": DataType.STRING,
    "text": DataType.TEXT,
    "html": DataType.TEXT,
    "selection": DataType.STRING,
    "reference": DataType.STRING,
    "integer": DataType.INT,
    "many2one": DataType.INT,
    "many2one_reference": DataType.INT,
    "float": DataType.DOUBLE,
    "monetary": DataType.DECIMAL,
    "boolean": DataType.BOOLEAN,
    "date": DataType.DATE,
    "datetime": DataType.DATETIME,
    "binary": DataType.BLOB,
    "image": DataType.BLOB,
    "json": DataType.JSON,
    "properties": DataType.JSON,
    "properties_definition": DataType.JSON,
    "one2many": DataType.ARRAY,
    "many2many": DataType.ARRAY,
}
