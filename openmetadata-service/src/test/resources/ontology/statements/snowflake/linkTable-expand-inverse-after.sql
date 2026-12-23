SELECT t0."sku", t2."id"
FROM "shop"."products" t0
JOIN "shop"."order_items" t1 ON t1."product_sku" = t0."sku"
JOIN "shop"."orders" t2 ON t2."id" = t1."order_id"
WHERE t0."sku" = 'A-1'
  AND t2."id" IS NOT NULL
  AND t2."id" > 1
ORDER BY t2."id"
LIMIT 26
