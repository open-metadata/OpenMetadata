SELECT t0."id", t0."name"
FROM "shop"."parties" t0
WHERE t0."id" IS NOT NULL
  AND t0."kind" = 'person'
  AND LOWER(t0."name") LIKE '%ada%' ESCAPE '!'
LIMIT 25
