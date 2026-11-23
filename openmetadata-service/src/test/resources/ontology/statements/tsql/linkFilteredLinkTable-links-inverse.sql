SELECT COUNT(*) AS links
FROM (
  SELECT DISTINCT t0.[sku] AS k0, t2.[id] AS r0
  FROM [shop].[products] t0
  JOIN [shop].[order_items] t1 ON t1.[product_sku] = t0.[sku]
  JOIN [shop].[orders] t2 ON t2.[id] = t1.[order_id]
  WHERE t0.[sku] IS NOT NULL
    AND t2.[id] IS NOT NULL
    AND t2.[channel] = N'web'
) k
