select
    id as order_id,
    user_id as customer_id,
    order_date,
    status,
    amount
from {{ source('raw', 'raw_orders') }}
