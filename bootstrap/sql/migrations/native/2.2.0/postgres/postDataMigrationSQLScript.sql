-- Data stewards may edit the property values of glossary terms. Append the rule to the seeded policy.
UPDATE policy_entity
SET json = jsonb_set(
    json::jsonb,
    '{rules}',
    (json->'rules') || jsonb_build_object(
        'name', 'DataStewardPolicy-EditPropertyValuesRule',
        'description', 'Allow stewards to set the values of properties a glossary term already has. Defining properties stays with CreateProperty, EditProperty and DeleteProperty.',
        'resources', jsonb_build_array('glossaryTerm'),
        'operations', jsonb_build_array('EditPropertyValues'),
        'effect', 'allow'
    )
)
WHERE json->>'name' = 'DataStewardPolicy'
  AND NOT (json->'rules') @> jsonb_build_array(jsonb_build_object('name', 'DataStewardPolicy-EditPropertyValuesRule'));
