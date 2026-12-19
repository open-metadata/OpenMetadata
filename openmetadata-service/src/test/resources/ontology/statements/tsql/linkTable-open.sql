SELECT TOP 101 t0.[id], t0.[channel], t1.[quantity]
FROM [shop].[orders] t0
LEFT JOIN [shop].[order_items] t1 ON t1.[order_id] = t0.[id]
WHERE t0.[id] = 1
