CREATE OR REPLACE VIEW replenishment_task AS
SELECT
    pli.id AS id,
    CONCAT('RT-', CRC32(pli.id)) AS identifier,

    o.id AS order_id,
    o.order_number AS order_number,
    o.status AS order_status,
    o.order_type_id AS order_type_id,
    o.origin_id AS facility_id,
    o.date_created AS date_requested,
    o.created_by_id AS requested_by_id,

    oi.id AS order_item_id,
    oi.product_id AS product_id,
    oi.destination_bin_location_id AS destination_location_id,

    pli.bin_location_id AS location_id,
    pli.outbound_container_id AS replenishment_container_id,
    pli.staging_location_id AS staging_location_id,
    pli.inventory_item_id AS inventory_item_id,
    pli.quantity AS quantity_required,
    pli.quantity_picked AS quantity_picked,
    pli.assignee_id AS assignee_id,
    pli.date_assigned AS date_assigned,
    pli.date_started AS date_started,
    pli.picked_by_id AS picked_by_id,
    pli.date_picked AS date_picked,
    pli.staged_by_id AS staged_by_id,
    pli.date_staged AS date_staged,
    pli.reason_code AS reason_code,
    CASE `pli`.status
        WHEN 'PENDING' THEN 'PENDING'
        WHEN 'PICKING' THEN 'PICKING'
        WHEN 'PICKED' THEN 'PICKED'
        WHEN 'STAGED' THEN 'STAGED'
        ELSE 'PENDING'
    END AS status,

    pli.date_created AS date_created,
    pli.last_updated AS last_updated
FROM picklist_item pli
         JOIN picklist pl ON pl.id = pli.picklist_id
         JOIN `order` o ON o.id = pl.order_id
         JOIN order_type ot ON ot.id = o.order_type_id
         JOIN order_item oi ON oi.id = pli.order_item_id
-- Replenishment lines move stock into a destination bin; transfer order lines without one are plain stock transfers.
-- Ordinary stock transfers into bins have destination bins too and are kept here: the replenishment number prefix that
-- tells them apart is configured (openboxes.stockTransfer.binReplenishment.prefix), so ReplenishmentTaskService
-- filters on it. Read the tasks through that service, not through this view directly.
WHERE ot.code = 'TRANSFER_ORDER'
  AND o.status NOT IN ('COMPLETED', 'CANCELED', 'REJECTED')
  AND oi.destination_bin_location_id IS NOT NULL
  AND (oi.order_item_status_code IS NULL OR oi.order_item_status_code <> 'CANCELED');
