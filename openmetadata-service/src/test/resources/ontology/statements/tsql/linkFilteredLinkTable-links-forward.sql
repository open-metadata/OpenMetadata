SELECT COUNT(*) AS links
FROM (
  SELECT DISTINCT t0.[id] AS k0, t1.[product_sku] AS r0
  FROM [shop].[orders] t0
  JOIN [shop].[order_items] t1 ON t1.[order_id] = t0.[id]
  WHERE t0.[id] IS NOT NULL
    AND t0.[channel] = N'web'
    AND t1.[product_sku] IS NOT NULL
) k
