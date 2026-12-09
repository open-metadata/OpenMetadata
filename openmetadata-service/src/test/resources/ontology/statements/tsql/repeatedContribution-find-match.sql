SELECT TOP 25 t0.[id], t0.[name]
FROM [shop].[customers] t0
WHERE t0.[id] IS NOT NULL
  AND LOWER(t0.[name]) LIKE N'%grace%' ESCAPE '!'
