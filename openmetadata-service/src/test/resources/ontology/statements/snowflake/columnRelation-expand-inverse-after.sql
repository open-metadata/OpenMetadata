SELECT t0."id", t1."id"
FROM "shop"."customers" t0
JOIN "shop"."orders" t1 ON t1."customer_id" = t0."id"
WHERE t0."id" = 1
  AND t1."id" IS NOT NULL
  AND t1."id" > 25
ORDER BY t1."id"
LIMIT 26
