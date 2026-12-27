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
Jsonschema parser tests
"""

from unittest import TestCase

from metadata.generated.schema.entity.data.table import Column
from metadata.parsers.json_schema_parser import parse_json_schema


class JsonSchemaParserTests(TestCase):
    """
    Check methods from json_schema_parser.py
    """

    sample_json_schema = """{
        "$id": "https://example.com/person.schema.json",
        "$schema": "https://json-schema.org/draft/2020-12/schema",
        "title": "Person",
        "type": "object",
        "properties": {
            "firstName": {
            "type": "string",
            "title": "First Name",
            "description": "The person's first name."
            },
            "lastName": {
            "type": "string",
            "title": "Last Name",
            "description": "The person's last name."
            },
            "age": {
            "description": "Age in years which must be equal to or greater than zero.",
            "type": "integer",
            "title": "Person Age",
            "minimum": 0
            }
        }
    }"""

    sample_postgres_json_schema = """{
        "title": "review_details",
        "type": "object",
        "properties":
        {
            "staff": {
                "title": "staff",
                "type": "array",
                "properties": {}
            },
            "services": {
                "title": "services",
                "type": "object",
                "properties": {
                    "lunch": {
                        "title": "lunch",
                        "type": "string",
                        "properties": {}
                    },
                    "check_in": {
                        "title": "check_in",
                        "type": "string",
                        "properties": {}
                    },
                    "check_out": {
                        "title": "check_out",
                        "type": "string",
                        "properties": {}
                    },
                    "additional_services": {
                        "title": "additional_services",
                        "type": "array",
                        "properties": {}
                    }
                }
            },
            "overall_experience": {
                "title": "overall_experience",
                "type": "string"
            }
        }
    }"""

    sample_array_json_schema = """
    {
        "$schema": "http://json-schema.org/draft-07/schema#",
        "type": "object",
        "properties": {
            "firstName": {
                "type": "string"
            },
            "lastName": {
                "type": "string"
            },
            "age": {
                "type": "integer"
            },
            "address": {
                "type": "object",
                "properties": {
                    "streetAddress": {
                        "type": "string"
                    },
                    "city": {
                        "type": "string"
                    },
                    "state": {
                        "type": "string"
                    },
                    "postalCode": {
                        "type": "string"
                    }
                },
                "required": [
                    "streetAddress",
                    "city",
                    "state",
                    "postalCode"
                ]
            },
            "phoneNumbers": {
                "type": "array",
                "items": {
                    "type": "object",
                    "properties": {
                        "type": {
                            "type": "string"
                        },
                        "number": {
                            "type": "string"
                        }
                    },
                    "required": [
                        "type",
                        "number"
                    ]
                }
            },
            "hobbies": {
                "type": "array",
                "items": {
                    "type": "string"
                }
            }
        },
        "required": [
            "firstName",
            "lastName",
            "age",
            "address",
            "phoneNumbers"
        ]
    }
    """

    parsed_schema = parse_json_schema(sample_json_schema)
    parsed_postgres_schema = parse_json_schema(sample_postgres_json_schema, Column)
    parsed_array_schema = parse_json_schema(sample_array_json_schema)

    def test_schema_name(self):
        self.assertEqual(self.parsed_schema[0].name.root, "Person")

    def test_schema_type(self):
        self.assertEqual(self.parsed_schema[0].dataType.name, "RECORD")

    def test_field_names(self):
        field_names = {str(field.name.root) for field in self.parsed_schema[0].children}
        self.assertEqual(field_names, {"firstName", "lastName", "age"})

        # validate display names
        field_display_names = {str(field.displayName) for field in self.parsed_schema[0].children}
        self.assertEqual(field_display_names, {"First Name", "Last Name", "Person Age"})

    def test_field_types(self):
        field_types = {str(field.dataType.name) for field in self.parsed_schema[0].children}
        self.assertEqual(field_types, {"INT", "STRING"})

    def test_field_descriptions(self):
        field_descriptions = {str(field.description.root) for field in self.parsed_schema[0].children}
        self.assertEqual(
            field_descriptions,
            {
                "The person's first name.",
                "The person's last name.",
                "Age in years which must be equal to or greater than zero.",
            },
        )

    def test_parse_postgres_json_fields(self):
        self.assertEqual(self.parsed_postgres_schema[0].name.root, "review_details")
        self.assertEqual(self.parsed_postgres_schema[0].children[0].name.root, "staff")
        self.assertEqual(self.parsed_postgres_schema[0].children[1].name.root, "services")
        self.assertEqual(self.parsed_postgres_schema[0].children[1].children[0].name.root, "lunch")
        self.assertEqual(self.parsed_postgres_schema[0].children[1].dataType.name, "RECORD")
        self.assertEqual(len(self.parsed_postgres_schema[0].children), 3)
        self.assertEqual(len(self.parsed_postgres_schema[0].children[1].children), 4)

    def test_parse_array_json_fields(self):
        self.assertEqual(self.parsed_array_schema[0].name.root, "default")
        self.assertEqual(len(self.parsed_array_schema[0].children), 6)

        # Validate the complex array datatype
        self.assertEqual(self.parsed_array_schema[0].children[4].name.root, "phoneNumbers")
        self.assertEqual(self.parsed_array_schema[0].children[4].dataType.name, "ARRAY")
        self.assertEqual(self.parsed_array_schema[0].children[4].dataTypeDisplay, "ARRAY<RECORD>")
        self.assertEqual(len(self.parsed_array_schema[0].children[4].children), 2)
        self.assertEqual(self.parsed_array_schema[0].children[4].children[0].name.root, "type")
        self.assertEqual(self.parsed_array_schema[0].children[4].children[0].dataType.name, "STRING")
        self.assertEqual(self.parsed_array_schema[0].children[4].children[1].name.root, "number")
        self.assertEqual(self.parsed_array_schema[0].children[4].children[1].dataType.name, "STRING")

        # Validate the primitive array datatype
        self.assertEqual(self.parsed_array_schema[0].children[5].name.root, "hobbies")
        self.assertEqual(self.parsed_array_schema[0].children[5].dataType.name, "ARRAY")
        self.assertEqual(self.parsed_array_schema[0].children[5].dataTypeDisplay, "ARRAY<STRING>")
        self.assertIsNone(self.parsed_array_schema[0].children[5].children)

    def test_fields_with_optional_keys_and_nullable_types_are_kept(self):
        schema = """{
            "title": "t",
            "type": "object",
            "properties": {
                "a": {"type": "object"},
                "b": {"type": "array"},
                "c": {"type": "string"},
                "d": {"type": ["string", "null"]},
                "e": {"type": "array", "items": {"type": "object"}}
            }
        }"""
        parsed = parse_json_schema(schema)
        children = parsed[0].children
        self.assertEqual([field.name.root for field in children], ["a", "b", "c", "d", "e"])
        self.assertEqual(children[0].dataType.name, "RECORD")
        self.assertEqual(children[1].dataType.name, "ARRAY")
        self.assertEqual(children[1].dataTypeDisplay, "ARRAY<UNKNOWN>")
        self.assertEqual(children[3].dataType.name, "STRING")
        self.assertEqual(children[4].dataTypeDisplay, "ARRAY<RECORD>")

    def test_nullable_and_unknown_type_variants_are_kept(self):
        schema = """{
            "title": "t",
            "type": ["object", "null"],
            "properties": {
                "only_null": {"type": ["null"]},
                "unknown_type": {"type": "date"},
                "nullable_record": {
                    "type": ["null", "object"],
                    "properties": {"inner": {"type": "string"}}
                },
                "nullable_items": {
                    "type": "array",
                    "items": {"type": ["object", "null"], "properties": {"x": {"type": "integer"}}}
                }
            }
        }"""
        parsed = parse_json_schema(schema)
        self.assertEqual(parsed[0].dataType.name, "RECORD")
        children = parsed[0].children
        self.assertEqual(
            [field.name.root for field in children],
            ["only_null", "unknown_type", "nullable_record", "nullable_items"],
        )
        self.assertEqual(children[0].dataType.name, "NULL")
        self.assertEqual(children[1].dataType.name, "UNKNOWN")
        self.assertEqual(children[2].dataType.name, "RECORD")
        self.assertEqual(children[2].children[0].name.root, "inner")
        self.assertEqual(children[3].dataTypeDisplay, "ARRAY<RECORD>")
        self.assertEqual(children[3].children[0].name.root, "x")

    def test_boolean_and_tuple_schemas_are_kept(self):
        schema = """{
            "title": "t",
            "properties": {
                "anything": true,
                "tuple_items": {"type": "array", "items": [{"type": "string"}]},
                "boolean_items": {"type": "array", "items": true},
                "nested": {"properties": {"inner": {"type": "string"}}}
            }
        }"""
        parsed = parse_json_schema(schema, Column)
        self.assertEqual(parsed[0].dataType.name, "RECORD")
        children = parsed[0].children
        self.assertEqual(
            [field.name.root for field in children],
            ["anything", "tuple_items", "boolean_items", "nested"],
        )
        self.assertEqual(children[0].dataType.name, "UNKNOWN")
        self.assertEqual(children[1].dataTypeDisplay, "ARRAY<UNKNOWN>")
        self.assertEqual(children[2].dataTypeDisplay, "ARRAY<UNKNOWN>")
        self.assertEqual(children[3].dataType.name, "RECORD")
        self.assertEqual(children[3].children[0].name.root, "inner")

    def test_top_level_non_dict_schemas_are_kept(self):
        for schema_text in ("true", "false", '[{"type": "string"}]'):
            parsed = parse_json_schema(schema_text)
            self.assertEqual(len(parsed), 1)
            self.assertEqual(parsed[0].name.root, "default")
            self.assertEqual(parsed[0].dataType.name, "UNKNOWN")

        parsed_column = parse_json_schema("true", Column)
        self.assertEqual(parsed_column[0].name.root, "default")
        self.assertEqual(parsed_column[0].dataType.name, "UNKNOWN")
