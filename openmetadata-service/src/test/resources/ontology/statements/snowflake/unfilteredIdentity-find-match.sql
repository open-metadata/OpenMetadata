SELECT t0."id", t0."name", t0."email"
FROM "shop"."customers" t0
WHERE t0."id" IS NOT NULL
  AND LOWER(t0."name") LIKE '%hopper%' ESCAPE '!'
LIMIT 25
