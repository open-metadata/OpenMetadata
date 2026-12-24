SELECT TOP 25 t0.[id], t0.[name]
FROM [shop].[parties] t0
WHERE t0.[id] IS NOT NULL
  AND t0.[kind] = N'person'
  AND LOWER(t0.[name]) LIKE N'%ada%' ESCAPE '!'
