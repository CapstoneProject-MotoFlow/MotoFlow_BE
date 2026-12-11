-- MotoFlow: three months of trading history on top of the demo data (sales, supplier receipts, transfers).
-- Not a Flyway migration. Run it by hand AFTER seed_demo_data.sql, on the same database:
--
--   psql -h localhost -U root -d motoflow -v ON_ERROR_STOP=1 -f scripts/seed/seed_demo_data.sql
--   psql -h localhost -U root -d motoflow -v ON_ERROR_STOP=1 -f scripts/seed/seed_history_3_months.sql
--
-- What it adds, from (today - 3 months) up to now, for the 3 demo stores:
--   * sales: ORDERS_PER_STORE_PER_DAY orders a day in every store (completed and paid, a few cancelled);
--   * supplier receipts: RECEIPTS_PER_30_DAYS confirmed receipts every 30 days (most into the central store);
--   * transfers: TRANSFERS_PER_30_DAYS closed transfers every 30 days from the central store to a branch.
-- To make room for the history, the demo's opening count (and everything dated with it: products, prices,
-- customers, accounts) moves back to the day before the history starts, and the months in between become CLOSED
-- inventory periods. The history only sells from its own lots, so the demo's own stock story stays as it was.
-- Lots, lot_balance, stock_balance, period_stock_balance and the moving average cost are rebuilt from the
-- movements at the end; scripts/seed/check_stock_consistency.sql must return no rows afterwards.
-- Runs in one transaction; re-running is a no-op. Random choices use a fixed seed, so a rerun on a fresh
-- database on the same day gives the same data.

BEGIN;

DO $$ BEGIN PERFORM setseed(0.2026); END $$;

-- Same helper as seed_demo_data.sql: one stock_movement row, cost from the lot, period from the time.
CREATE FUNCTION pg_temp.mv(p_store bigint, p_lot bigint, p_status text, p_qty int, p_type text, p_by bigint,
                           p_at timestamp, p_so bigint, p_gr bigint, p_to bigint, p_reason text)
    RETURNS void LANGUAGE plpgsql AS
$$
DECLARE
    n int;
BEGIN
    INSERT INTO stock_movement (store_id, product_id, stock_status, quantity_change, movement_type, sales_order_id,
                                goods_receipt_note_id, transfer_order_id, reason, performed_by, occurred_at,
                                lot_id, inventory_period_id, unit_cost, value)
    SELECT p_store, l.product_id, p_status, p_qty, p_type, p_so, p_gr, p_to, p_reason, p_by, p_at,
           l.id, ip.id, l.purchase_unit_price, p_qty::bigint * l.purchase_unit_price
    FROM lot l JOIN inventory_period ip ON ip.period_month = date_trunc('month', p_at)::date
    WHERE l.id = p_lot;
    GET DIAGNOSTICS n = ROW_COUNT;
    IF n <> 1 THEN
        RAISE EXCEPTION 'stock movement not written for lot % at %', p_lot, p_at;
    END IF;
END
$$;

CREATE FUNCTION pg_temp.uid(p_username text) RETURNS bigint LANGUAGE sql AS
$$ SELECT id FROM user_account WHERE username = p_username $$;

-- A random whole number in [lo, hi].
CREATE FUNCTION pg_temp.rnd(lo int, hi int) RETURNS int LANGUAGE sql AS
$$ SELECT lo + floor(random() * (hi - lo + 1))::int $$;

DO $seed$
DECLARE
    -- ===== Volume: change these to make more or less data =====
    ORDERS_PER_STORE_PER_DAY CONSTANT int := 15;
    RECEIPTS_PER_30_DAYS     CONSTANT int := 10;   -- at most 10 (see receipt_plan below)
    TRANSFERS_PER_30_DAYS    CONSTANT int := 5;    -- at most 5 (see transfer_plan below)
    CANCEL_EVERY_N_ORDERS    CONSTANT int := 40;   -- about 1 order in 40 is cancelled before picking

    h_start   date := (current_date - interval '3 months')::date;   -- first day of the history
    new_open  date := h_start - 1;                                   -- the opening count moves to this day
    old_open  timestamp;
    shift     interval;
    cur_month date := date_trunc('month', localtimestamp)::date;
    m         date;
    prev_id   bigint;
    period_id bigint;
    s_central bigint; s_cg bigint; s_hd bigint;
    u_owner bigint;
    d         date;
    day_no    int;
    k         int;
    i         int;
    n_lines   int;
    st        record;
    pr        record;
    lb        record;
    t_at      timestamp;
    po_id bigint; gr_id bigint; gl_id bigint; v_lot bigint; to_id bigint; so_id bigint;
    v_qty int; v_take int; v_total bigint; v_price bigint; v_cost bigint; v_line int;
    v_sup bigint; v_store bigint; v_dest bigint; v_seller bigint; v_bm bigint; v_staff bigint;
    v_customer bigint; v_wholesale boolean;
    n_orders int := 0; n_receipts int := 0; n_transfers int := 0; n_cancelled int := 0;
    -- 10 receipt slots per 30 days: (day offset, store key, supplier key).
    -- Day 0 stocks the central store from 3 suppliers before 08:00, and the first two transfers stock the branches.
    receipt_plan CONSTANT text[] := ARRAY['0:C:1','0:C:2','0:C:4','3:C:3','6:HD:1','10:CG:2','14:C:1',
                                          '18:HD:4','21:C:2','25:CG:1'];
    -- 5 transfer slots per 30 days: (day offset, destination).
    transfer_plan CONSTANT text[] := ARRAY['0:CG','0:HD','8:HD','15:CG','23:HD'];
    slot text[];
BEGIN
    IF NOT EXISTS (SELECT 1 FROM store WHERE store_name = 'Kho tổng Nga Minh') THEN
        RAISE EXCEPTION 'Run scripts/seed/seed_demo_data.sql first.';
    END IF;
    IF EXISTS (SELECT 1 FROM purchase_order WHERE note LIKE '[Lịch sử 3 tháng]%') THEN
        RAISE NOTICE 'History already present, nothing to do.';
        RETURN;
    END IF;

    s_central := (SELECT id FROM store WHERE store_name = 'Kho tổng Nga Minh');
    s_cg := (SELECT id FROM store WHERE store_name = 'Nga Minh Cầu Giấy');
    s_hd := (SELECT id FROM store WHERE store_name = 'Nga Minh Hà Đông');
    u_owner := pg_temp.uid('owner');

    -- ===== 1. Move the demo opening (and what is dated with it) back before the history =====
    SELECT min(occurred_at) INTO old_open FROM stock_movement WHERE movement_type = 'OPENING_BALANCE';
    shift := make_interval(days => old_open::date - new_open);

    -- Inventory periods: one CLOSED period per month from the new opening month up to the demo's closed month.
    prev_id := NULL;
    m := date_trunc('month', new_open)::date;
    WHILE m < cur_month LOOP
        SELECT id INTO period_id FROM inventory_period WHERE period_month = m;
        IF period_id IS NULL THEN
            INSERT INTO inventory_period (period_month, from_date, to_date, status, closed_by, closed_at)
            VALUES (m, m, (m + interval '1 month')::date - 1, 'CLOSED', u_owner,
                    (m + interval '1 month')::timestamp + interval '1 day 9 hours')
            RETURNING id INTO period_id;
        END IF;
        UPDATE inventory_period SET previous_period_id = prev_id WHERE id = period_id;
        prev_id := period_id;
        m := (m + interval '1 month')::date;
    END LOOP;
    UPDATE inventory_period SET previous_period_id = prev_id WHERE period_month = cur_month;

    UPDATE stock_movement sm SET occurred_at = sm.occurred_at - shift,
           inventory_period_id = (SELECT id FROM inventory_period
                                  WHERE period_month = date_trunc('month', sm.occurred_at - shift)::date)
    WHERE movement_type = 'OPENING_BALANCE';
    UPDATE stock_count SET count_date = count_date - shift, counting_started_at = counting_started_at - shift,
                           confirmed_at = confirmed_at - shift, approved_at = approved_at - shift,
                           created_at = created_at - shift
    WHERE count_type = 'OPENING';
    UPDATE lot SET received_date = received_date - shift, manufacture_date = manufacture_date - shift,
                   expiry_date = expiry_date - shift
    WHERE source_type = 'OPENING';
    UPDATE product SET created_at = created_at - shift, updated_at = updated_at - shift;
    UPDATE pricing_policy SET effective_from = effective_from - shift, set_at = set_at - shift
    WHERE status = 'ACTIVE' AND set_at <= old_open;
    UPDATE customer SET created_at = created_at - shift, updated_at = updated_at - shift
    WHERE created_at <= old_open;
    UPDATE supplier SET created_at = least(created_at, new_open - interval '3 days'),
                        updated_at = least(updated_at, new_open - interval '3 days');
    UPDATE user_account SET created_at = least(created_at, new_open - interval '2 days')
    WHERE username IN ('admin2','owner','bm.kho','bm.cg','bm.hd','nv.kho1','nv.kho2','nv.cg1','nv.cg2','nv.hd1','nv.hd2');
    UPDATE audit_log SET occurred_at = occurred_at - shift
    WHERE entity_type IN ('USER_ACCOUNT', 'CUSTOMER') AND occurred_at <= old_open + interval '11 days'
      AND action IN ('ACCOUNT_CREATED', 'PERMISSION_GRANTED', 'CREDIT_GRANTED', 'CREDIT_REVOKED');
    UPDATE receivable SET recognized_at = recognized_at - shift, due_date = due_date - shift
    WHERE origin_type = 'OPENING_BALANCE';

    -- ===== 2. Who works where, and which supplier sells what =====
    CREATE TEMP TABLE h_store ON COMMIT DROP AS
    SELECT * FROM (VALUES (s_central, 'C', pg_temp.uid('bm.kho'), pg_temp.uid('nv.kho1'), pg_temp.uid('nv.kho2')),
                          (s_cg, 'CG', pg_temp.uid('bm.cg'), pg_temp.uid('nv.cg1'), pg_temp.uid('nv.cg2')),
                          (s_hd, 'HD', pg_temp.uid('bm.hd'), pg_temp.uid('nv.hd1'), pg_temp.uid('nv.hd2')))
        AS t(store_id, k, bm, staff1, staff2);

    CREATE TEMP TABLE h_product ON COMMIT DROP AS
    SELECT p.id AS product_id, p.sku, coalesce(p.initial_unit_cost, 50000)::bigint AS cost,
           (SELECT unit_price FROM pricing_policy pp WHERE pp.policy_type = 'RETAIL_PRICE' AND pp.status = 'ACTIVE'
                AND pp.product_id = p.id)::bigint AS retail,
           CASE WHEN c.category_name = 'Dầu nhớt' OR pc.category_name = 'Dầu nhớt' THEN 2
                WHEN coalesce(pc.category_name, c.category_name) = 'Lốp - săm' THEN 3
                WHEN coalesce(pc.category_name, c.category_name) = 'Hệ thống điện' THEN 4
                ELSE 1 END AS sup_key,
           CASE WHEN coalesce(pc.category_name, c.category_name) = 'Dầu nhớt' THEN 36
                WHEN c.category_name = 'Ắc quy' THEN 24 END AS expiry_months
    FROM product p JOIN part_category c ON c.id = p.category_id
    LEFT JOIN part_category pc ON pc.id = c.parent_id
    WHERE p.status = 'ACTIVE';

    CREATE TEMP TABLE h_supplier ON COMMIT DROP AS
    SELECT * FROM (VALUES
        (1, (SELECT id FROM supplier WHERE supplier_name = 'Công ty TNHH Phụ tùng Minh Phát'), 'MP', 'Nguyễn Hữu Phát'),
        (2, (SELECT id FROM supplier WHERE supplier_name = 'Công ty CP Dầu nhớt Sao Việt'), 'SV', 'Trần Thị Sao'),
        (3, (SELECT id FROM supplier WHERE supplier_name = 'Công ty TNHH Lốp xe Thành Công'), 'TC', 'Lê Văn Thành'),
        (4, (SELECT id FROM supplier WHERE supplier_name = 'Công ty TNHH Điện Hưng Thịnh'), 'HT', 'Phạm Quang Hưng'))
        AS t(sup_key, supplier_id, code, deliverer);

    -- Stock the history may sell: only lots it received itself, per store, FIFO by arrival.
    CREATE TEMP TABLE h_stock (store_id bigint, lot_id bigint, product_id bigint, qty int, arrived timestamp)
        ON COMMIT DROP;

    -- ===== 3. Day by day: receipts and transfers early in the morning, sales from 08:00 =====
    d := h_start;
    WHILE d <= current_date LOOP
        day_no := d - h_start;

        -- Supplier receipts
        FOR k IN 1 .. least(RECEIPTS_PER_30_DAYS, array_length(receipt_plan, 1)) LOOP
            slot := string_to_array(receipt_plan[k], ':');
            CONTINUE WHEN day_no % 30 <> slot[1]::int;
            t_at := d + time '06:30' + make_interval(mins => 10 * k);
            CONTINUE WHEN t_at > localtimestamp - interval '2 hours';
            SELECT * INTO st FROM h_store WHERE h_store.k = slot[2];
            SELECT * INTO pr FROM h_supplier WHERE sup_key = slot[3]::int;
            n_receipts := n_receipts + 1;
            INSERT INTO purchase_order (supplier_id, store_id, expected_arrival, note, status, created_by, created_at, updated_at)
            VALUES (pr.supplier_id, st.store_id, d, '[Lịch sử 3 tháng] Nhập hàng định kỳ', 'FULLY_RECEIVED', u_owner,
                    t_at - interval '3 days', t_at + interval '1 hour')
            RETURNING id INTO po_id;
            INSERT INTO purchase_order_line (purchase_order_id, product_id, ordered_qty, purchase_price)
            SELECT po_id, hp.product_id,
                   CASE WHEN st.k = 'C' THEN pg_temp.rnd(80, 110) ELSE pg_temp.rnd(50, 70) END,
                   round((hp.cost * (0.97 + random() * 0.08))::numeric, -3)::bigint
            FROM h_product hp WHERE hp.sup_key = pr.sup_key;
            INSERT INTO goods_receipt_note (receipt_type, purchase_order_id, delivery_document_no, delivery_document_date,
                                            deliverer_name, arrived_at, status, recorded_by, submitted_at, confirmed_by,
                                            confirmed_at)
            VALUES ('SUPPLIER_DELIVERY', po_id, 'PGH-' || pr.code || '-' || to_char(d, 'YYMMDD') || '-' || k, d,
                    pr.deliverer, t_at, 'CONFIRMED', st.staff1, t_at + interval '40 minutes', st.bm,
                    t_at + interval '1 hour')
            RETURNING id INTO gr_id;
            FOR lb IN SELECT pol.product_id, pol.ordered_qty, pol.purchase_price, hp.expiry_months
                      FROM purchase_order_line pol JOIN h_product hp ON hp.product_id = pol.product_id
                      WHERE pol.purchase_order_id = po_id LOOP
                INSERT INTO goods_receipt_note_line (goods_receipt_note_id, product_id, document_qty, delivered_qty,
                                                     passed_qty, unit_price, manufacturer_lot_no, manufacture_date,
                                                     expiry_date)
                VALUES (gr_id, lb.product_id, lb.ordered_qty, lb.ordered_qty, lb.ordered_qty, lb.purchase_price,
                        CASE WHEN lb.expiry_months IS NOT NULL THEN pr.code || to_char(d, 'YYMMDD') END,
                        CASE WHEN lb.expiry_months IS NOT NULL THEN d - 60 END,
                        CASE WHEN lb.expiry_months IS NOT NULL THEN (d + make_interval(months => lb.expiry_months))::date END)
                RETURNING id INTO gl_id;
                INSERT INTO lot (product_id, source_type, goods_receipt_note_line_id, supplier_id, store_id, received_date,
                                 purchase_unit_price, manufacturer_lot_no, manufacture_date, expiry_date)
                SELECT l.product_id, 'RECEIPT', l.id, pr.supplier_id, st.store_id, d, l.unit_price,
                       l.manufacturer_lot_no, l.manufacture_date, l.expiry_date
                FROM goods_receipt_note_line l WHERE l.id = gl_id
                RETURNING id INTO v_lot;
                PERFORM pg_temp.mv(st.store_id, v_lot, 'AVAILABLE', lb.ordered_qty, 'RECEIPT_CONFIRMED', st.bm,
                                   t_at + interval '1 hour', NULL, gr_id, NULL, NULL);
                INSERT INTO h_stock VALUES (st.store_id, v_lot, lb.product_id, lb.ordered_qty, t_at + interval '1 hour');
            END LOOP;
            INSERT INTO warehouse_task (task_type, goods_receipt_note_id, store_id, assigned_to, assigned_by, assigned_at,
                                        status, result_submitted_at)
            VALUES ('INSPECTION', gr_id, st.store_id, st.staff1, st.bm, t_at, 'DONE', t_at + interval '40 minutes');
        END LOOP;

        -- Transfers from the central store to a branch (same city: dispatched 07:20, received by 08:10)
        FOR k IN 1 .. least(TRANSFERS_PER_30_DAYS, array_length(transfer_plan, 1)) LOOP
            slot := string_to_array(transfer_plan[k], ':');
            CONTINUE WHEN day_no % 30 <> slot[1]::int;
            v_dest := CASE slot[2] WHEN 'CG' THEN s_cg ELSE s_hd END;
            SELECT * INTO st FROM h_store WHERE store_id = s_central;
            t_at := d + time '07:20' + make_interval(mins => k);
            CONTINUE WHEN t_at > localtimestamp - interval '2 hours';
            n_transfers := n_transfers + 1;
            INSERT INTO transfer_order (source_store_id, dest_store_id, status, created_by, created_at, dispatched_by,
                                        dispatched_at, closed_by, closed_at)
            VALUES (s_central, v_dest, 'CLOSED', st.bm, t_at - interval '1 hour', st.bm, t_at, st.bm,
                    t_at + interval '1 hour')
            RETURNING id INTO to_id;
            -- Half of what the central store holds of each part above 40 kept for its own sales, up to 50.
            INSERT INTO transfer_order_line (transfer_order_id, product_id, planned_qty, prepared_qty, dispatched_qty)
            SELECT to_id, product_id, q, q, q
            FROM (SELECT product_id, least(50, greatest(0, sum(qty) - 40) / 2)::int AS q FROM h_stock
                  WHERE store_id = s_central GROUP BY product_id) x
            WHERE q > 0;
            INSERT INTO goods_receipt_note (receipt_type, transfer_order_id, arrived_at, status, recorded_by, submitted_at,
                                            confirmed_by, confirmed_at)
            SELECT 'TRANSFER_IN', to_id, t_at + interval '30 minutes', 'CONFIRMED', ds.staff1,
                   t_at + interval '40 minutes', ds.bm, t_at + interval '50 minutes'
            FROM h_store ds WHERE ds.store_id = v_dest
            RETURNING id INTO gr_id;
            INSERT INTO goods_receipt_note_line (goods_receipt_note_id, product_id, document_qty, delivered_qty, passed_qty)
            SELECT gr_id, product_id, dispatched_qty, dispatched_qty, dispatched_qty
            FROM transfer_order_line WHERE transfer_order_id = to_id;
            FOR pr IN SELECT product_id, dispatched_qty FROM transfer_order_line WHERE transfer_order_id = to_id LOOP
                v_qty := pr.dispatched_qty;
                FOR lb IN SELECT * FROM h_stock WHERE store_id = s_central AND product_id = pr.product_id AND qty > 0
                          ORDER BY arrived, lot_id LOOP
                    EXIT WHEN v_qty = 0;
                    v_take := least(v_qty, lb.qty);
                    PERFORM pg_temp.mv(s_central, lb.lot_id, 'AVAILABLE', -v_take, 'TRANSFER_DISPATCH', st.bm, t_at,
                                       NULL, NULL, to_id, NULL);
                    PERFORM pg_temp.mv(v_dest, lb.lot_id, 'IN_TRANSIT', v_take, 'TRANSFER_DISPATCH', st.bm, t_at,
                                       NULL, NULL, to_id, NULL);
                    PERFORM pg_temp.mv(v_dest, lb.lot_id, 'IN_TRANSIT', -v_take, 'TRANSFER_RECEIPT',
                                       (SELECT bm FROM h_store WHERE store_id = v_dest),
                                       t_at + interval '50 minutes', NULL, gr_id, NULL, NULL);
                    PERFORM pg_temp.mv(v_dest, lb.lot_id, 'AVAILABLE', v_take, 'TRANSFER_RECEIPT',
                                       (SELECT bm FROM h_store WHERE store_id = v_dest),
                                       t_at + interval '50 minutes', NULL, gr_id, NULL, NULL);
                    UPDATE h_stock hs SET qty = hs.qty - v_take WHERE hs.store_id = s_central AND hs.lot_id = lb.lot_id;
                    INSERT INTO h_stock VALUES (v_dest, lb.lot_id, lb.product_id, v_take, t_at + interval '50 minutes');
                    v_qty := v_qty - v_take;
                END LOOP;
            END LOOP;
            INSERT INTO warehouse_task (task_type, transfer_order_id, store_id, assigned_to, assigned_by, assigned_at,
                                        status, result_submitted_at)
            VALUES ('DISPATCH_PREPARATION', to_id, s_central, st.staff2, st.bm, t_at - interval '50 minutes', 'DONE',
                    t_at - interval '20 minutes');
        END LOOP;

        -- Sales: ORDERS_PER_STORE_PER_DAY in every store, between 08:00 and 19:30
        FOR st IN SELECT * FROM h_store LOOP
            FOR i IN 1 .. ORDERS_PER_STORE_PER_DAY LOOP
                t_at := d + time '08:00' + make_interval(mins => (i - 1) * 690 / ORDERS_PER_STORE_PER_DAY
                                                                 + pg_temp.rnd(0, 40));
                CONTINUE WHEN t_at > localtimestamp - interval '90 minutes';
                CONTINUE WHEN NOT EXISTS (SELECT 1 FROM h_stock WHERE store_id = st.store_id AND qty > 0
                                                                     AND arrived <= t_at);
                v_seller := CASE WHEN i % 2 = 0 THEN st.staff1 ELSE st.staff2 END;
                v_wholesale := random() < 0.25;
                v_customer := NULL;
                IF v_wholesale THEN
                    SELECT id INTO v_customer FROM customer
                    WHERE tax_code IS NOT NULL OR credit_status = 'ELIGIBLE' ORDER BY random() LIMIT 1;
                END IF;
                n_orders := n_orders + 1;

                IF n_orders % CANCEL_EVERY_N_ORDERS = 0 THEN
                    n_cancelled := n_cancelled + 1;
                    INSERT INTO sales_order (store_id, status, price_type, customer_id, customer_name_snapshot,
                                             customer_phone_snapshot, created_by, created_at, cancelled_by, cancelled_at,
                                             cancellation_reason, updated_at)
                    SELECT st.store_id, 'CANCELLED', CASE WHEN v_wholesale THEN 'WHOLESALE' ELSE 'RETAIL' END,
                           v_customer, coalesce(c.customer_name, 'Khách lẻ'), c.phone, v_seller, t_at, v_seller,
                           t_at + interval '10 minutes', 'Khách đổi ý không mua', t_at + interval '10 minutes'
                    FROM (SELECT 1) one LEFT JOIN customer c ON c.id = v_customer
                    RETURNING id INTO so_id;
                    INSERT INTO sales_order_line (sales_order_id, line_no, product_id, requested_qty, reference_price,
                                                  actual_unit_price)
                    SELECT so_id, 1, hp.product_id, 1, hp.retail, hp.retail
                    FROM h_product hp WHERE hp.retail IS NOT NULL ORDER BY random() LIMIT 1;
                    CONTINUE;
                END IF;

                INSERT INTO sales_order (store_id, status, completion_type, price_type, customer_id, customer_name_snapshot,
                                         customer_phone_snapshot, customer_address_snapshot, created_by, created_at,
                                         confirmed_by, confirmed_at, completed_by, completed_at, updated_at)
                SELECT st.store_id, 'COMPLETED', 'PAID', CASE WHEN v_wholesale THEN 'WHOLESALE' ELSE 'RETAIL' END,
                       v_customer, coalesce(c.customer_name, 'Khách lẻ'), c.phone, c.address, v_seller, t_at,
                       st.bm, t_at + interval '8 minutes', v_seller, t_at + interval '15 minutes',
                       t_at + interval '15 minutes'
                FROM (SELECT 1) one LEFT JOIN customer c ON c.id = v_customer
                RETURNING id INTO so_id;

                v_total := 0;
                v_line := 0;
                n_lines := pg_temp.rnd(1, 3);
                FOR pr IN SELECT hs.product_id, hp.retail, sum(hs.qty)::int AS on_hand
                          FROM h_stock hs JOIN h_product hp ON hp.product_id = hs.product_id
                          WHERE hs.store_id = st.store_id AND hs.qty > 0 AND hs.arrived <= t_at
                            AND hp.retail IS NOT NULL
                          GROUP BY hs.product_id, hp.retail ORDER BY random() LIMIT n_lines LOOP
                    v_qty := least(pr.on_hand, CASE WHEN v_wholesale THEN pg_temp.rnd(2, 6) ELSE pg_temp.rnd(1, 2) END);
                    v_line := v_line + 1;
                    INSERT INTO sales_order_line (sales_order_id, line_no, product_id, requested_qty, picked_qty,
                                                  delivered_qty, reference_price, actual_unit_price)
                    VALUES (so_id, v_line, pr.product_id, v_qty, v_qty, v_qty, pr.retail, pr.retail);
                    v_total := v_total + v_qty::bigint * pr.retail;
                    FOR lb IN SELECT * FROM h_stock WHERE store_id = st.store_id AND product_id = pr.product_id
                                                    AND qty > 0 AND arrived <= t_at ORDER BY arrived, lot_id LOOP
                        EXIT WHEN v_qty = 0;
                        v_take := least(v_qty, lb.qty);
                        PERFORM pg_temp.mv(st.store_id, lb.lot_id, 'AVAILABLE', -v_take, 'SALE_ISSUE', v_seller,
                                           t_at + interval '15 minutes', so_id, NULL, NULL, NULL);
                        UPDATE h_stock hs SET qty = hs.qty - v_take WHERE hs.store_id = st.store_id AND hs.lot_id = lb.lot_id;
                        v_qty := v_qty - v_take;
                    END LOOP;
                END LOOP;

                IF v_wholesale THEN
                    INSERT INTO payment (payment_type, sales_order_id, amount, payment_method, transaction_reference,
                                         status, recorded_by, recorded_at, verified_by, verified_at)
                    VALUES ('ORDER_PAYMENT', so_id, v_total, 'BANK_TRANSFER',
                            'FT' || to_char(d, 'YYMMDD') || lpad(so_id::text, 6, '0'), 'VERIFIED', v_seller,
                            t_at + interval '14 minutes', st.bm, t_at + interval '40 minutes');
                ELSE
                    INSERT INTO payment (payment_type, sales_order_id, amount, tendered_amount, payment_method, status,
                                         recorded_by, recorded_at, verified_by, verified_at)
                    VALUES ('ORDER_PAYMENT', so_id, v_total, (ceil(v_total / 50000.0) * 50000)::bigint, 'CASH',
                            'VERIFIED', v_seller, t_at + interval '14 minutes', st.bm, t_at + interval '30 minutes');
                END IF;
            END LOOP;
        END LOOP;

        d := d + 1;
    END LOOP;

    -- VAT fixed at completion, as seed_demo_data.sql does for its own orders (1% of the line total).
    UPDATE sales_order o
       SET vat_rate = 1.00,
           vat_amount = round(coalesce((SELECT sum(CAST(coalesce(l.delivered_qty, 0) AS BIGINT) * l.actual_unit_price)
                                          FROM sales_order_line l WHERE l.sales_order_id = o.id), 0) * 1.00 / 100)
     WHERE o.status = 'COMPLETED' AND o.vat_rate IS NULL;

    -- ===== 4. Rebuild everything derived from the movements =====
    DELETE FROM lot_balance;
    INSERT INTO lot_balance (lot_id, store_id, stock_status, quantity, updated_at)
    SELECT lot_id, store_id, stock_status, sum(quantity_change), max(occurred_at)
    FROM stock_movement GROUP BY lot_id, store_id, stock_status HAVING sum(quantity_change) <> 0;
    UPDATE lot SET status = CASE WHEN EXISTS (SELECT 1 FROM lot_balance b WHERE b.lot_id = lot.id)
                                 THEN 'IN_STOCK' ELSE 'DEPLETED' END
    WHERE status <> 'EXPIRED';

    INSERT INTO stock_balance (store_id, product_id, low_stock_threshold, updated_at)
    SELECT DISTINCT m.store_id, m.product_id, CASE WHEN m.store_id = s_central THEN 10 ELSE 5 END, localtimestamp
    FROM stock_movement m
    WHERE NOT EXISTS (SELECT 1 FROM stock_balance b WHERE b.store_id = m.store_id AND b.product_id = m.product_id);
    UPDATE stock_balance b SET
        available_qty = coalesce(x.available, 0), damaged_qty = coalesce(x.damaged, 0),
        awaiting_supplier_return_qty = coalesce(x.awaiting_return, 0), in_transit_qty = coalesce(x.in_transit, 0),
        awaiting_inspection_qty = coalesce(x.awaiting_inspection, 0), wrong_item_qty = coalesce(x.wrong_item, 0),
        updated_at = coalesce(x.last_at, b.updated_at)
    FROM (SELECT store_id, product_id,
                 sum(quantity_change) FILTER (WHERE stock_status = 'AVAILABLE') AS available,
                 sum(quantity_change) FILTER (WHERE stock_status = 'DAMAGED') AS damaged,
                 sum(quantity_change) FILTER (WHERE stock_status = 'AWAITING_SUPPLIER_RETURN') AS awaiting_return,
                 sum(quantity_change) FILTER (WHERE stock_status = 'IN_TRANSIT') AS in_transit,
                 sum(quantity_change) FILTER (WHERE stock_status = 'AWAITING_INSPECTION') AS awaiting_inspection,
                 sum(quantity_change) FILTER (WHERE stock_status = 'WRONG_ITEM') AS wrong_item,
                 max(occurred_at) AS last_at
          FROM stock_movement GROUP BY store_id, product_id) x
    WHERE x.store_id = b.store_id AND x.product_id = b.product_id;

    UPDATE product p SET moving_avg_cost = x.avg_cost
    FROM (SELECT product_id, round(sum(value)::numeric / sum(quantity_change), 4) AS avg_cost
          FROM stock_movement WHERE movement_type IN ('OPENING_BALANCE', 'RECEIPT_CONFIRMED')
          GROUP BY product_id) x
    WHERE x.product_id = p.id;

    -- Closed periods: opening = the previous period's closing, in/out = that month's movements.
    DELETE FROM period_stock_balance;
    FOR pr IN SELECT id, previous_period_id FROM inventory_period WHERE status = 'CLOSED' ORDER BY period_month LOOP
        INSERT INTO period_stock_balance (inventory_period_id, store_id, product_id, opening_qty, opening_value, in_qty,
                                          in_value, out_qty, out_value, closing_qty, closing_value, period_avg_unit_cost)
        SELECT pr.id, k2.store_id, k2.product_id,
               coalesce(o.closing_qty, 0), coalesce(o.closing_value, 0),
               coalesce(mv.in_qty, 0), coalesce(mv.in_value, 0), coalesce(mv.out_qty, 0), coalesce(mv.out_value, 0),
               coalesce(o.closing_qty, 0) + coalesce(mv.in_qty, 0) - coalesce(mv.out_qty, 0),
               coalesce(o.closing_value, 0) + coalesce(mv.in_value, 0) - coalesce(mv.out_value, 0),
               round((coalesce(o.closing_value, 0) + coalesce(mv.in_value, 0))::numeric
                     / nullif(coalesce(o.closing_qty, 0) + coalesce(mv.in_qty, 0), 0), 4)
        FROM (SELECT store_id, product_id FROM period_stock_balance WHERE inventory_period_id = pr.previous_period_id
              UNION
              SELECT store_id, product_id FROM stock_movement WHERE inventory_period_id = pr.id) k2
        LEFT JOIN period_stock_balance o ON o.inventory_period_id = pr.previous_period_id
             AND o.store_id = k2.store_id AND o.product_id = k2.product_id
        LEFT JOIN (SELECT store_id, product_id,
                          sum(quantity_change) FILTER (WHERE quantity_change > 0) AS in_qty,
                          sum(value) FILTER (WHERE quantity_change > 0) AS in_value,
                          -sum(quantity_change) FILTER (WHERE quantity_change < 0) AS out_qty,
                          -sum(value) FILTER (WHERE quantity_change < 0) AS out_value
                   FROM stock_movement WHERE inventory_period_id = pr.id GROUP BY store_id, product_id) mv
             ON mv.store_id = k2.store_id AND mv.product_id = k2.product_id;
    END LOOP;

    -- The demo's cycle count at Hà Đông (oil shelf) also counts the oil lots the history left there.
    INSERT INTO stock_count_line (stock_count_id, product_id, lot_id, expiry_date, book_qty)
    SELECT sc.id, l.product_id, b.lot_id, l.expiry_date, b.quantity
    FROM stock_count sc
    JOIN lot_balance b ON b.store_id = sc.store_id AND b.stock_status = 'AVAILABLE'
    JOIN lot l ON l.id = b.lot_id JOIN product p ON p.id = l.product_id JOIN part_category c ON c.id = p.category_id
    WHERE sc.status = 'COUNTING' AND sc.store_id = s_hd AND c.category_name = 'Dầu nhớt'
      AND NOT EXISTS (SELECT 1 FROM stock_count_line x WHERE x.stock_count_id = sc.id AND x.lot_id = b.lot_id);

    RAISE NOTICE 'History loaded from %: % sales orders (% cancelled), % supplier receipts, % transfers.',
        h_start, n_orders, n_cancelled, n_receipts, n_transfers;
END
$seed$;

COMMIT;
