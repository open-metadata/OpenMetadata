SELECT t0."tenant_id", t0."customer_id", t0."name"
FROM "shop"."crm_customers" t0
WHERE t0."tenant_id" IS NOT NULL
  AND t0."customer_id" IS NOT NULL
  AND LOWER(t0."name") LIKE '%north%' ESCAPE '!'
LIMIT 25
