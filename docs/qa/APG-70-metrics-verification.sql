-- ============================================================================
-- APG-70 — Script SQL de verificación cruzada de métricas (RF-05 / MET-01..03)
-- Compara los contadores devueltos por GET /api/promociones/{discountId}/metrics
-- contra el estado real en PostgreSQL (tablas discounts, restaurants y coupon).
-- ============================================================================

-- 1. Verificación de exactitud por promoción (vistas, guardados históricos incl. USED, y canjes efectivos)
SELECT
    d.discount_id                                                        AS promotion_id,
    d.discount_name                                                      AS promotion_name,
    d.discount_restaurant_id                                             AS restaurant_id,
    r.restaurant_owner_id                                                AS expected_owner_id,
    d.discount_status::text                                              AS promotion_status,
    d.discount_view_amount                                               AS view_count,
    COUNT(c.coupon_id)                                                   AS total_claimed,
    COUNT(c.coupon_id) FILTER (WHERE c.coupon_status = 'UNUSED')         AS currently_unused,
    COUNT(c.coupon_id) FILTER (WHERE c.coupon_status = 'USED')           AS total_redeemed
FROM discounts d
JOIN restaurants r ON r.restaurant_id = d.discount_restaurant_id
LEFT JOIN coupon c ON c.discount_id = d.discount_id
WHERE d.discount_id = :discount_id
GROUP BY d.discount_id, d.discount_name, d.discount_restaurant_id,
         r.restaurant_owner_id, d.discount_status, d.discount_view_amount;

-- 2. Verificación explícita de que los cupones USED permanecen en el historial de guardados
--    (total_claimed >= total_redeemed y nunca desaparecen tras el canje)
SELECT
    discount_id,
    COUNT(*)                                                             AS total_rows_claimed,
    COUNT(*) FILTER (WHERE coupon_status = 'USED')                       AS used_rows,
    COUNT(*) FILTER (WHERE coupon_status = 'UNUSED')                     AS unused_rows
FROM coupon
WHERE discount_id = :discount_id
GROUP BY discount_id;

-- 3. Auditoría de integridad de canjes (ningún cupón UNUSED debe tener redemption_timestamp)
SELECT
    coupon_id,
    discount_id,
    coupon_status::text,
    coupon_claim_timestamp,
    coupon_redemption_timestamp
FROM coupon
WHERE discount_id = :discount_id
  AND (
      (coupon_status = 'UNUSED' AND coupon_redemption_timestamp IS NOT NULL)
      OR (coupon_status = 'USED' AND coupon_redemption_timestamp IS NULL)
  );

-- 4. Aislamiento de propiedad: verificar dueño vs personal vinculado (solo owner_id puede consultar métricas)
SELECT
    r.restaurant_id,
    r.restaurant_owner_id,
    rs.user_id AS staff_user_id_must_receive_403
FROM restaurants r
LEFT JOIN restaurant_staff rs ON rs.restaurant_id = r.restaurant_id
WHERE r.restaurant_id = (SELECT discount_restaurant_id FROM discounts WHERE discount_id = :discount_id);
