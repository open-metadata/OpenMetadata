SELECT t0."tenant_id", t0."customer_id", t0."name", t1."tier"
FROM "shop"."crm_customers" t0
LEFT JOIN "shop"."crm_customer_profile" t1 ON t1."tenant" = t0."tenant_id" AND t1."customer" = t0."customer_id"
WHERE t0."tenant_id" = 'eu'
  AND t0."customer_id" = 42
LIMIT 101
