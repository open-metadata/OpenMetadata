-- Data stewards may edit the property values of glossary terms. Append the rule to the seeded policy.
UPDATE policy_entity
SET json = JSON_ARRAY_APPEND(
    json,
    '$.rules',
    JSON_OBJECT(
        'name', 'DataStewardPolicy-EditPropertyValuesRule',
        'description', 'Allow stewards to set the values of properties a glossary term already has. Defining properties stays with CreateProperty, EditProperty and DeleteProperty.',
        'resources', JSON_ARRAY('glossaryTerm'),
        'operations', JSON_ARRAY('EditPropertyValues'),
        'effect', 'allow'
    )
)
WHERE JSON_UNQUOTE(JSON_EXTRACT(json, '$.name')) = 'DataStewardPolicy'
  AND NOT JSON_CONTAINS(json, JSON_OBJECT('name', 'DataStewardPolicy-EditPropertyValuesRule'), '$.rules');
