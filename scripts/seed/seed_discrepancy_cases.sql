-- Hồ sơ sai lệch mẫu, chạy thêm trên database đã có seed demo.
-- Chạy lại không thêm lần nữa (nhận diện phiếu PGH-SEED-LECH-01).
--
--   psql -h localhost -U root -d motoflow -v ON_ERROR_STOP=1 -f scripts/seed/seed_discrepancy_cases.sql
--
-- Nhập nhà cung cấp (kho tổng): thiếu, giao sai, hỏng, cả ba, chờ Owner, đã chốt từng hướng,
-- hàng thừa chờ duyệt / đã nhận / trả lại, và một hồ sơ đã xử lý xong.
-- Điều chuyển nội bộ: thiếu chờ quyết, hỏng, giao sai chờ kho gửi, thừa chờ Owner,
-- thiếu sẽ giao muộn, thiếu không giao bù, giao sai kho gửi đã xác nhận.

BEGIN;

CREATE TEMP TABLE seed_doc (
    doc text PRIMARY KEY,
    po_id bigint,
    grn_id bigint
) ON COMMIT DROP;

CREATE FUNCTION pg_temp.mv(p_store bigint, p_lot bigint, p_status text, p_qty int, p_type text, p_by bigint,
                           p_at timestamp, p_gr bigint, p_to bigint, p_reason text)
    RETURNS void LANGUAGE plpgsql AS
$$
DECLARE
    v_rows int;
BEGIN
    INSERT INTO stock_movement (store_id, product_id, stock_status, quantity_change, movement_type,
                                goods_receipt_note_id, transfer_order_id, reason, performed_by, occurred_at,
                                lot_id, inventory_period_id, unit_cost, value)
    SELECT p_store, l.product_id, p_status, p_qty, p_type, p_gr, p_to, p_reason, p_by, p_at,
           l.id, ip.id, l.purchase_unit_price, p_qty::bigint * l.purchase_unit_price
    FROM lot l
    JOIN inventory_period ip ON ip.period_month = date_trunc('month', p_at)::date
    WHERE l.id = p_lot;
    GET DIAGNOSTICS v_rows = ROW_COUNT;
    IF v_rows <> 1 THEN
        RAISE EXCEPTION 'Không ghi được tồn cho lô % (thiếu kỳ kho của tháng này hoặc lô không tồn tại)', p_lot;
    END IF;
END
$$;

-- Một dòng phiếu nhập NCC. Lần đầu của một chứng từ thì tạo đơn và phiếu.
CREATE PROCEDURE pg_temp.sup_line(
    p_doc text, p_po_doc text, p_note text, p_po_status text,
    p_sku text, p_ordered int, p_document int, p_delivered int, p_passed int, p_wrong int, p_damaged int,
    p_excess int, p_excess_decision text, p_price bigint,
    p_short int, p_wrong_ret int, p_dmg_ret int, p_rejected int, p_limit int, p_repl int,
    p_decision text, p_type text, p_prop_w int, p_prop_d int, p_prop_r int, p_decider text)
LANGUAGE plpgsql AS
$$
DECLARE
    v_po bigint;
    v_grn bigint;
    v_line bigint;
    v_lot bigint;
    v_supplier bigint;
    v_store bigint;
    v_product bigint;
    v_owner bigint;
    v_bm bigint;
    v_staff bigint;
    v_at timestamp := localtimestamp - interval '4 days';
    v_avail int;
    v_decider bigint;
BEGIN
    IF p_delivered <> p_passed + p_wrong + p_damaged THEN
        RAISE EXCEPTION '% % delivered không khớp', p_doc, p_sku;
    END IF;
    SELECT id INTO v_supplier FROM supplier ORDER BY id LIMIT 1;
    SELECT id INTO v_store FROM store WHERE is_central;
    SELECT id INTO v_product FROM product WHERE sku = p_sku;
    SELECT id INTO v_owner FROM user_account WHERE username = 'owner';
    SELECT id INTO v_bm FROM user_account WHERE username = 'bm.kho';
    SELECT id INTO v_staff FROM user_account WHERE username = 'nv.kho1';
    IF v_product IS NULL OR v_supplier IS NULL THEN
        RAISE EXCEPTION 'Thiếu phụ tùng % hoặc nhà cung cấp', p_sku;
    END IF;

    SELECT po_id INTO v_po FROM seed_doc WHERE doc = coalesce(p_po_doc, p_doc);
    IF v_po IS NULL THEN
        INSERT INTO purchase_order (supplier_id, store_id, expected_arrival, note, status, created_by, created_at, updated_at)
        VALUES (v_supplier, v_store, v_at::date, p_note, p_po_status, v_owner, v_at, v_at)
        RETURNING id INTO v_po;
        INSERT INTO seed_doc (doc, po_id) VALUES (coalesce(p_po_doc, p_doc), v_po);
    ELSE
        UPDATE purchase_order SET status = p_po_status, updated_at = v_at WHERE id = v_po;
    END IF;
    INSERT INTO purchase_order_line (purchase_order_id, product_id, ordered_qty, purchase_price)
    VALUES (v_po, v_product, p_ordered, p_price)
    ON CONFLICT (purchase_order_id, product_id) DO NOTHING;

    SELECT grn_id INTO v_grn FROM seed_doc WHERE doc = p_doc;
    IF v_grn IS NULL THEN
        INSERT INTO goods_receipt_note (receipt_type, purchase_order_id, delivery_document_no, arrived_at, status,
                                         recorded_by, submitted_at, confirmed_by, confirmed_at, inspection_note)
        VALUES ('SUPPLIER_DELIVERY', v_po, p_doc, v_at, 'CONFIRMED', v_staff, v_at + interval '1 hour',
                v_bm, v_at + interval '3 hours', p_note)
        RETURNING id INTO v_grn;
        INSERT INTO seed_doc (doc, po_id, grn_id) VALUES (p_doc, v_po, v_grn)
        ON CONFLICT (doc) DO UPDATE SET grn_id = EXCLUDED.grn_id, po_id = EXCLUDED.po_id;
        INSERT INTO warehouse_task (task_type, goods_receipt_note_id, store_id, assigned_to, assigned_by, assigned_at,
                                     status, result_submitted_at)
        VALUES ('INSPECTION', v_grn, v_store, v_staff, v_bm, v_at, 'DONE', v_at + interval '1 hour');
    END IF;

    INSERT INTO goods_receipt_note_line (goods_receipt_note_id, product_id, document_qty, delivered_qty, passed_qty,
                                          wrong_item_qty, damaged_qty, excess_qty, excess_decision, unit_price)
    VALUES (v_grn, v_product, p_document, p_delivered, p_passed, p_wrong, p_damaged, p_excess, p_excess_decision, p_price)
    RETURNING id INTO v_line;

    INSERT INTO lot (product_id, source_type, goods_receipt_note_line_id, supplier_id, store_id, received_date,
                     purchase_unit_price)
    VALUES (v_product, 'RECEIPT', v_line, v_supplier, v_store, v_at::date, p_price)
    RETURNING id INTO v_lot;

    v_avail := p_passed - p_excess;
    IF v_avail > 0 THEN
        PERFORM pg_temp.mv(v_store, v_lot, 'AVAILABLE', v_avail, 'RECEIPT_CONFIRMED', v_bm, v_at + interval '3 hours', v_grn, NULL, NULL);
    END IF;
    IF p_wrong > 0 THEN
        PERFORM pg_temp.mv(v_store, v_lot, 'WRONG_ITEM', p_wrong, 'RECEIPT_CONFIRMED', v_bm, v_at + interval '3 hours', v_grn, NULL, NULL);
    END IF;
    IF p_damaged > 0 THEN
        PERFORM pg_temp.mv(v_store, v_lot, 'DAMAGED', p_damaged, 'RECEIPT_CONFIRMED', v_bm, v_at + interval '3 hours', v_grn, NULL, NULL);
    END IF;
    IF p_excess_decision = 'ACCEPTED' AND p_excess > 0 THEN
        PERFORM pg_temp.mv(v_store, v_lot, 'AVAILABLE', p_excess, 'EXCESS_ACCEPTED', v_owner, v_at + interval '4 hours', v_grn, NULL, 'Nhận hàng thừa vào kho');
        UPDATE goods_receipt_note
        SET excess_decided_by = v_owner, excess_decided_at = v_at + interval '4 hours'
        WHERE id = v_grn;
    ELSIF p_excess_decision = 'REJECTED' AND p_excess > 0 THEN
        PERFORM pg_temp.mv(v_store, v_lot, 'AWAITING_SUPPLIER_RETURN', p_excess, 'EXCESS_REJECTED', v_owner, v_at + interval '4 hours', v_grn, NULL, 'Trả hàng thừa cho nhà cung cấp');
        UPDATE goods_receipt_note
        SET excess_decided_by = v_owner, excess_decided_at = v_at + interval '4 hours'
        WHERE id = v_grn;
    END IF;

    IF p_short + p_wrong + p_damaged + p_rejected > 0 THEN
        v_decider := CASE
            WHEN p_decision = 'DECIDED' AND p_decider = 'owner' THEN v_owner
            WHEN p_decision = 'DECIDED' AND p_decider = 'bm.kho' THEN v_bm
            ELSE NULL END;
        INSERT INTO discrepancy_case (source_type, goods_receipt_note_id, product_id, short_qty, wrong_item_qty, damaged_qty,
                                       rejected_excess_qty, return_required_qty, wrong_return_required_qty,
                                       damaged_return_required_qty, replacement_required_qty, replacement_limit_qty,
                                       status, opened_at, decision_type, decision_status, proposed_wrong_return_qty,
                                       proposed_damaged_return_qty, proposed_replacement_qty, decided_by, decided_at)
        VALUES ('SUPPLIER', v_grn, v_product, p_short, p_wrong, p_damaged, p_rejected,
                p_rejected + p_wrong_ret + p_dmg_ret, p_wrong_ret, p_dmg_ret, p_repl, p_limit,
                'OPEN', v_at + interval '3 hours', p_type, p_decision, p_prop_w, p_prop_d, p_prop_r,
                v_decider, CASE WHEN v_decider IS NULL THEN NULL ELSE v_at + interval '5 hours' END);
    END IF;
END
$$;

CREATE PROCEDURE pg_temp.transfer_line(
    p_key text, p_dest_user text, p_sku text, p_dispatched int, p_passed int, p_wrong int, p_damaged int, p_excess int,
    p_excess_decision text, p_event text, p_event_qty int, p_event_status text, p_real_sku text)
LANGUAGE plpgsql AS
$$
DECLARE
    v_order bigint;
    v_grn bigint;
    v_line bigint;
    v_case bigint;
    v_source bigint;
    v_dest bigint;
    v_product bigint;
    v_real bigint;
    v_lot bigint;
    v_real_lot bigint;
    v_owner bigint;
    v_source_bm bigint;
    v_dest_bm bigint;
    v_dest_staff bigint;
    v_at timestamp := localtimestamp - interval '2 days';
    v_arrived int;
BEGIN
    SELECT id INTO v_source FROM store WHERE is_central;
    SELECT id INTO v_dest FROM store WHERE store_name = CASE p_dest_user WHEN 'bm.cg' THEN 'Nga Minh Cầu Giấy' ELSE 'Nga Minh Hà Đông' END;
    SELECT id INTO v_product FROM product WHERE sku = p_sku;
    SELECT id INTO v_owner FROM user_account WHERE username = 'owner';
    SELECT id INTO v_source_bm FROM user_account WHERE username = 'bm.kho';
    SELECT id INTO v_dest_bm FROM user_account WHERE username = p_dest_user;
    SELECT id INTO v_dest_staff FROM user_account WHERE username = CASE p_dest_user WHEN 'bm.cg' THEN 'nv.cg1' ELSE 'nv.hd1' END;
    IF v_product IS NULL OR v_dest IS NULL OR v_dest_bm IS NULL OR v_dest_staff IS NULL THEN
        RAISE EXCEPTION 'Thiếu phụ tùng %, cửa hàng hoặc tài khoản nhận hàng', p_sku;
    END IF;
    -- Lô còn đủ số gửi, kể cả phiếu nhập vừa ghi trong cùng giao dịch. Không đụng lô đã cạn.
    SELECT m.lot_id INTO v_lot
    FROM (
        SELECT lot_id, sum(quantity_change) AS qty
        FROM stock_movement
        WHERE store_id = v_source AND product_id = v_product AND stock_status = 'AVAILABLE'
        GROUP BY lot_id
        HAVING sum(quantity_change) >= p_dispatched
    ) m
    ORDER BY m.qty DESC
    LIMIT 1;
    IF v_lot IS NULL THEN
        RAISE EXCEPTION '% kho tổng không có lô nào còn đủ % để gửi', p_sku, p_dispatched;
    END IF;

    SELECT po_id INTO v_order FROM seed_doc WHERE doc = p_key;
    IF v_order IS NULL THEN
        INSERT INTO transfer_order (source_store_id, dest_store_id, status, created_by, created_at, dispatched_by, dispatched_at)
        VALUES (v_source, v_dest, 'RECONCILING', v_source_bm, v_at - interval '1 day', v_source_bm, v_at - interval '12 hours')
        RETURNING id INTO v_order;
        INSERT INTO goods_receipt_note (receipt_type, transfer_order_id, arrived_at, status, recorded_by, submitted_at,
                                         confirmed_by, confirmed_at, inspection_note)
        VALUES ('TRANSFER_IN', v_order, v_at, 'CONFIRMED', v_dest_staff, v_at + interval '1 hour',
                v_dest_bm, v_at + interval '3 hours', 'Phiếu mẫu: nhận điều chuyển bị chênh lệch')
        RETURNING id INTO v_grn;
        INSERT INTO seed_doc (doc, po_id, grn_id) VALUES (p_key, v_order, v_grn);
        INSERT INTO warehouse_task (task_type, transfer_order_id, store_id, assigned_to, assigned_by, assigned_at, status, result_submitted_at)
        VALUES ('DISPATCH_PREPARATION', v_order, v_source, (SELECT id FROM user_account WHERE username = 'nv.kho2'),
                v_source_bm, v_at - interval '1 day', 'DONE', v_at - interval '18 hours');
        INSERT INTO warehouse_task (task_type, goods_receipt_note_id, store_id, assigned_to, assigned_by, assigned_at, status, result_submitted_at)
        VALUES ('INSPECTION', v_grn, v_dest, v_dest_staff, v_dest_bm, v_at, 'DONE', v_at + interval '1 hour');
    ELSE
        SELECT grn_id INTO v_grn FROM seed_doc WHERE doc = p_key;
    END IF;

    INSERT INTO transfer_order_line (transfer_order_id, product_id, planned_qty, prepared_qty, dispatched_qty)
    VALUES (v_order, v_product, p_dispatched, p_dispatched, p_dispatched);
    INSERT INTO goods_receipt_note_line (goods_receipt_note_id, product_id, document_qty, delivered_qty, passed_qty,
                                          wrong_item_qty, damaged_qty, excess_qty, excess_decision, unit_price)
    VALUES (v_grn, v_product, p_dispatched, p_passed + p_wrong + p_damaged, p_passed, p_wrong, p_damaged, p_excess,
            p_excess_decision, (SELECT purchase_unit_price FROM lot WHERE id = v_lot))
    RETURNING id INTO v_line;

    PERFORM pg_temp.mv(v_source, v_lot, 'AVAILABLE', -p_dispatched, 'TRANSFER_DISPATCH', v_source_bm, v_at - interval '12 hours', NULL, v_order, NULL);
    PERFORM pg_temp.mv(v_dest, v_lot, 'IN_TRANSIT', p_dispatched, 'TRANSFER_DISPATCH', v_source_bm, v_at - interval '12 hours', NULL, v_order, NULL);
    v_arrived := p_passed + p_damaged - p_excess;
    IF p_passed - p_excess > 0 THEN
        PERFORM pg_temp.mv(v_dest, v_lot, 'IN_TRANSIT', -(p_passed - p_excess), 'TRANSFER_RECEIPT', v_dest_bm, v_at + interval '3 hours', v_grn, NULL, NULL);
        PERFORM pg_temp.mv(v_dest, v_lot, 'AVAILABLE', p_passed - p_excess, 'TRANSFER_RECEIPT', v_dest_bm, v_at + interval '3 hours', v_grn, NULL, NULL);
    END IF;
    IF p_damaged > 0 THEN
        PERFORM pg_temp.mv(v_dest, v_lot, 'IN_TRANSIT', -p_damaged, 'ADJUSTMENT', v_dest_bm, v_at + interval '3 hours', v_grn, NULL, 'Hỏng khi nhận điều chuyển');
    END IF;

    INSERT INTO discrepancy_case (source_type, transfer_order_id, product_id, short_qty, wrong_item_qty, damaged_qty,
                                   replacement_limit_qty, replacement_required_qty, status, opened_at, decision_status)
    VALUES ('TRANSFER', v_order, v_product, p_dispatched - v_arrived, p_wrong, p_damaged, 0, 0, 'OPEN',
            v_at + interval '3 hours', 'UNDECIDED')
    RETURNING id INTO v_case;

    IF p_event IS NOT NULL THEN
        IF p_real_sku IS NOT NULL THEN
            SELECT id INTO v_real FROM product WHERE sku = p_real_sku;
        END IF;
        INSERT INTO discrepancy_resolution_event (discrepancy_case_id, resolution_type, quantity, reason, recorded_by,
                                                   occurred_at, received_product_id, status, confirmed_by, confirmed_at)
        VALUES (v_case, p_event, p_event_qty,
                CASE p_event
                    WHEN 'LATE_DELIVERY_RECEIVED' THEN 'Phần thiếu sẽ tới ở chuyến sau'
                    WHEN 'NO_REPLACEMENT' THEN 'Cửa hàng không cần giao bù'
                    WHEN 'RECEIVED_AS_OTHER_PRODUCT' THEN 'Hàng giao nhầm mã'
                    ELSE NULL END,
                v_dest_bm, v_at + interval '4 hours', v_real, p_event_status,
                CASE WHEN p_event_status = 'CONFIRMED' THEN v_source_bm END,
                CASE WHEN p_event_status = 'CONFIRMED' THEN v_at + interval '6 hours' END);
        IF p_event = 'RECEIVED_AS_OTHER_PRODUCT' AND p_event_status = 'CONFIRMED' THEN
            SELECT m.lot_id INTO v_real_lot
            FROM (
                SELECT lot_id, sum(quantity_change) AS qty
                FROM stock_movement
                WHERE store_id = v_source AND product_id = v_real AND stock_status = 'AVAILABLE'
                GROUP BY lot_id
                HAVING sum(quantity_change) >= p_event_qty
            ) m
            ORDER BY m.qty DESC
            LIMIT 1;
            IF v_real_lot IS NULL THEN
                RAISE EXCEPTION '% kho tổng không có lô nào còn đủ % để ghi nhận giao đúng mã', p_real_sku, p_event_qty;
            END IF;
            PERFORM pg_temp.mv(v_source, v_real_lot, 'AVAILABLE', -p_event_qty, 'TRANSFER_WRONG_ITEM', v_source_bm, v_at + interval '6 hours', NULL, v_order, 'Giao đúng mã đã xác nhận');
            PERFORM pg_temp.mv(v_dest, v_real_lot, 'AVAILABLE', p_event_qty, 'TRANSFER_WRONG_ITEM', v_source_bm, v_at + interval '6 hours', NULL, v_order, 'Giao đúng mã đã xác nhận');
        END IF;
    END IF;
END
$$;

DO $seed$
BEGIN
    IF EXISTS (SELECT 1 FROM goods_receipt_note WHERE delivery_document_no = 'PGH-SEED-LECH-01') THEN
        RAISE NOTICE 'Dữ liệu sai lệch mẫu đã có, không thêm nữa.';
        RETURN;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM store WHERE store_name = 'Kho tổng Nga Minh') THEN
        RAISE EXCEPTION 'Chưa có dữ liệu demo. Chạy seed_demo_data.sql trước.';
    END IF;
    IF (SELECT count(*) FROM user_account
        WHERE username IN ('owner', 'bm.kho', 'bm.cg', 'bm.hd', 'nv.kho1', 'nv.kho2', 'nv.cg1', 'nv.hd1')) < 8 THEN
        RAISE EXCEPTION 'Thiếu tài khoản demo (owner, bm.kho, bm.cg, bm.hd, nv.kho1, nv.kho2, nv.cg1, nv.hd1).';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM inventory_period
                   WHERE period_month = date_trunc('month', localtimestamp)::date AND status = 'OPEN') THEN
        RAISE EXCEPTION 'Chưa có kỳ kho tháng này đang mở.';
    END IF;

    -- Chưa chốt: thiếu, giao sai, hỏng, và một dòng có cả ba.
    CALL pg_temp.sup_line('PGH-SEED-LECH-01', NULL, 'Mẫu: chưa chốt hướng xử lý', 'RECEIVING',
        'BUG-NGK-CPR8', 10, 10, 6, 6, 0, 0, 0, 'NOT_APPLICABLE', 42000,
        4, 0, 0, 0, 4, 4, 'UNDECIDED', NULL, NULL, NULL, NULL, NULL);
    CALL pg_temp.sup_line('PGH-SEED-LECH-01', NULL, 'Mẫu: chưa chốt hướng xử lý', 'RECEIVING',
        'LGI-WAVE', 8, 8, 8, 5, 3, 0, 0, 'NOT_APPLICABLE', 38000,
        0, 0, 0, 0, 3, 0, 'UNDECIDED', NULL, NULL, NULL, NULL, NULL);
    CALL pg_temp.sup_line('PGH-SEED-LECH-01', NULL, 'Mẫu: chưa chốt hướng xử lý', 'RECEIVING',
        'LGI-VISION', 8, 8, 8, 6, 0, 2, 0, 'NOT_APPLICABLE', 55000,
        0, 0, 0, 0, 2, 0, 'UNDECIDED', NULL, NULL, NULL, NULL, NULL);
    CALL pg_temp.sup_line('PGH-SEED-LECH-01', NULL, 'Mẫu: chưa chốt hướng xử lý', 'RECEIVING',
        'PIS-WAVE-STD', 10, 10, 7, 4, 2, 1, 0, 'NOT_APPLICABLE', 210000,
        3, 0, 0, 0, 6, 3, 'UNDECIDED', NULL, NULL, NULL, NULL, NULL);

    -- Chờ Owner duyệt một đề nghị trả bớt, không giao bù hết.
    CALL pg_temp.sup_line('PGH-SEED-LECH-02', NULL, 'Mẫu: chờ Owner duyệt hướng xử lý', 'RECEIVING',
        'NHOT-MOTUL-08', 12, 12, 12, 7, 3, 2, 0, 'NOT_APPLICABLE', 95000,
        0, 0, 0, 0, 5, 0, 'AWAITING_OWNER', 'RETURN_NO_REPLACEMENT', 3, 1, 0, 'bm.kho');

    -- Đã chốt: trả và yêu cầu giao bù.
    CALL pg_temp.sup_line('PGH-SEED-LECH-03', NULL, 'Mẫu: đã chốt trả hàng, yêu cầu giao bù', 'RECEIVING',
        'CUROA-AB', 6, 6, 4, 3, 0, 1, 0, 'NOT_APPLICABLE', 210000,
        2, 0, 1, 0, 3, 3, 'DECIDED', 'RETURN_AND_REPLACE', NULL, NULL, NULL, 'bm.kho');

    -- Đã chốt: trả, không giao bù.
    CALL pg_temp.sup_line('PGH-SEED-LECH-04', NULL, 'Mẫu: đã chốt trả hàng, không giao bù', 'RECEIVING',
        'MPH-VISION', 10, 10, 10, 7, 2, 1, 0, 'NOT_APPLICABLE', 78000,
        0, 2, 1, 0, 3, 0, 'DECIDED', 'RETURN_NO_REPLACEMENT', NULL, NULL, NULL, 'owner');

    -- Đã chốt: nhận hàng lỗi, không trả, không giao bù.
    CALL pg_temp.sup_line('PGH-SEED-LECH-05', NULL, 'Mẫu: đã chốt nhận hàng lỗi, không giao bù', 'RECEIVING',
        'BD-HS1-PH', 8, 8, 8, 5, 1, 2, 0, 'NOT_APPLICABLE', 48000,
        0, 0, 0, 0, 3, 0, 'DECIDED', 'ACCEPT_NO_REPLACEMENT', NULL, NULL, NULL, 'owner');

    -- Hàng thừa còn chờ Owner.
    CALL pg_temp.sup_line('PGH-SEED-LECH-06', NULL, 'Mẫu: hàng thừa chờ Owner duyệt', 'FULLY_RECEIVED',
        'SAM-CS-17', 10, 10, 14, 14, 0, 0, 4, 'AWAITING_OWNER', 55000,
        0, 0, 0, 0, 0, 0, 'UNDECIDED', NULL, NULL, NULL, NULL, NULL);

    -- Hàng thừa bị trả lại nhà cung cấp.
    CALL pg_temp.sup_line('PGH-SEED-LECH-07', NULL, 'Mẫu: hàng thừa đã trả nhà cung cấp', 'FULLY_RECEIVED',
        'LOP-IRC-80', 8, 8, 11, 11, 0, 0, 3, 'REJECTED', 280000,
        0, 0, 0, 3, 0, 0, 'DECIDED', 'RETURN_NO_REPLACEMENT', NULL, NULL, NULL, 'owner');

    -- Hàng thừa đã nhận vào kho.
    CALL pg_temp.sup_line('PGH-SEED-LECH-08', NULL, 'Mẫu: hàng thừa đã nhận vào kho', 'FULLY_RECEIVED',
        'LOP-MICH-90', 4, 4, 6, 6, 0, 0, 2, 'ACCEPTED', 520000,
        0, 0, 0, 0, 0, 0, 'UNDECIDED', NULL, NULL, NULL, NULL, NULL);

    -- Thiếu đã được giao bù đủ và đóng hồ sơ. Phiếu sau ghi nhận chuyến giao bù.
    CALL pg_temp.sup_line('PGH-SEED-LECH-09', NULL, 'Mẫu: đã xử lý xong, giao bù đủ', 'RECEIVING',
        'NHOT-HONDA-HS', 6, 6, 4, 4, 0, 0, 0, 'NOT_APPLICABLE', 22000,
        2, 0, 0, 0, 2, 2, 'DECIDED', 'RETURN_AND_REPLACE', NULL, NULL, NULL, 'bm.kho');
    CALL pg_temp.sup_line('PGH-SEED-LECH-09B', 'PGH-SEED-LECH-09', 'Mẫu: đã xử lý xong, giao bù đủ', 'FULLY_RECEIVED',
        'NHOT-HONDA-HS', 6, 2, 2, 2, 0, 0, 0, 'NOT_APPLICABLE', 22000,
        0, 0, 0, 0, 0, 0, 'UNDECIDED', NULL, NULL, NULL, NULL, NULL);

    UPDATE discrepancy_case c
    SET status = 'CLOSED', closure_type = 'ALL_SETTLED', closed_by = (SELECT id FROM user_account WHERE username = 'owner'),
        closed_at = localtimestamp - interval '3 days'
    WHERE c.goods_receipt_note_id = (SELECT grn_id FROM seed_doc WHERE doc = 'PGH-SEED-LECH-09')
      AND c.product_id = (SELECT id FROM product WHERE sku = 'NHOT-HONDA-HS');
    INSERT INTO discrepancy_resolution_event (discrepancy_case_id, resolution_type, quantity, goods_receipt_note_id,
                                               reason, recorded_by, occurred_at, confirmed_by, confirmed_at)
    SELECT c.id, 'REPLACEMENT_RECEIVED', 2, (SELECT grn_id FROM seed_doc WHERE doc = 'PGH-SEED-LECH-09B'),
           'Nhà cung cấp giao bù đủ 2 chai nhớt', (SELECT id FROM user_account WHERE username = 'bm.kho'),
           localtimestamp - interval '3 days', (SELECT id FROM user_account WHERE username = 'bm.kho'),
           localtimestamp - interval '3 days'
    FROM discrepancy_case c
    WHERE c.goods_receipt_note_id = (SELECT grn_id FROM seed_doc WHERE doc = 'PGH-SEED-LECH-09');

    -- Điều chuyển: một phiếu gộp nhiều dòng, và các phiếu mỗi phiếu một tình huống.
    -- CDI-WAVE gửi 5, chừa 3 cho lệnh điều chuyển đang chờ xuất sẵn có.
    CALL pg_temp.transfer_line('DC-SEED-01', 'bm.cg', 'BUG-NGK-CPR9', 8, 5, 0, 0, 0, 'NOT_APPLICABLE', NULL, NULL, NULL, NULL);
    CALL pg_temp.transfer_line('DC-SEED-01', 'bm.cg', 'LGI-AB125', 6, 4, 0, 2, 0, 'NOT_APPLICABLE', NULL, NULL, NULL, NULL);
    CALL pg_temp.transfer_line('DC-SEED-01', 'bm.cg', 'NX-EXC', 5, 3, 2, 0, 0, 'NOT_APPLICABLE',
                               'RECEIVED_AS_OTHER_PRODUCT', 2, 'AWAITING_SOURCE', 'BUG-NGK-CPR8');
    CALL pg_temp.transfer_line('DC-SEED-02', 'bm.hd', 'NHOT-CASTROL-1L', 4, 6, 0, 0, 2, 'AWAITING_OWNER', NULL, NULL, NULL, NULL);
    CALL pg_temp.transfer_line('DC-SEED-02', 'bm.hd', 'CDI-WAVE', 5, 3, 0, 0, 0, 'NOT_APPLICABLE',
                               'LATE_DELIVERY_RECEIVED', 2, NULL, NULL);
    CALL pg_temp.transfer_line('DC-SEED-03', 'bm.cg', 'AQ-GS-5', 6, 4, 0, 0, 0, 'NOT_APPLICABLE',
                               'NO_REPLACEMENT', 2, NULL, NULL);
    CALL pg_temp.transfer_line('DC-SEED-04', 'bm.hd', 'LGI-VISION', 4, 2, 2, 0, 0, 'NOT_APPLICABLE',
                               'RECEIVED_AS_OTHER_PRODUCT', 2, 'CONFIRMED', 'BUG-NGK-CPR8');

    IF EXISTS (
        SELECT 1 FROM stock_movement
        GROUP BY lot_id, store_id, stock_status
        HAVING sum(quantity_change) < 0
    ) THEN
        RAISE EXCEPTION 'Tồn lô bị âm sau khi nạp mẫu, giao dịch được hủy.';
    END IF;

    DELETE FROM lot_balance;
    INSERT INTO lot_balance (lot_id, store_id, stock_status, quantity, updated_at)
    SELECT lot_id, store_id, stock_status, sum(quantity_change), max(occurred_at)
    FROM stock_movement
    GROUP BY lot_id, store_id, stock_status
    HAVING sum(quantity_change) <> 0;
    UPDATE lot SET status = 'DEPLETED'
    WHERE status = 'IN_STOCK' AND NOT EXISTS (SELECT 1 FROM lot_balance b WHERE b.lot_id = lot.id);
    UPDATE lot SET status = 'IN_STOCK'
    WHERE status = 'DEPLETED' AND EXISTS (SELECT 1 FROM lot_balance b WHERE b.lot_id = lot.id);

    UPDATE product p SET moving_avg_cost = x.avg_cost
    FROM (
        SELECT product_id, round(sum(value)::numeric / nullif(sum(quantity_change), 0), 4) AS avg_cost
        FROM stock_movement
        WHERE movement_type IN ('OPENING_BALANCE', 'RECEIPT_CONFIRMED')
        GROUP BY product_id
        HAVING sum(quantity_change) > 0
    ) x
    WHERE x.product_id = p.id;

    UPDATE stock_balance sb SET
        available_qty = x.available,
        awaiting_inspection_qty = x.awaiting,
        wrong_item_qty = x.wrong,
        damaged_qty = x.damaged,
        awaiting_supplier_return_qty = x.awaiting_return,
        in_transit_qty = x.in_transit,
        updated_at = localtimestamp
    FROM (
        SELECT s.id,
               coalesce(sum(m.quantity_change) FILTER (WHERE m.stock_status = 'AVAILABLE'), 0) AS available,
               coalesce(sum(m.quantity_change) FILTER (WHERE m.stock_status = 'AWAITING_INSPECTION'), 0) AS awaiting,
               coalesce(sum(m.quantity_change) FILTER (WHERE m.stock_status = 'WRONG_ITEM'), 0) AS wrong,
               coalesce(sum(m.quantity_change) FILTER (WHERE m.stock_status = 'DAMAGED'), 0) AS damaged,
               coalesce(sum(m.quantity_change) FILTER (WHERE m.stock_status = 'AWAITING_SUPPLIER_RETURN'), 0) AS awaiting_return,
               coalesce(sum(m.quantity_change) FILTER (WHERE m.stock_status = 'IN_TRANSIT'), 0) AS in_transit
        FROM stock_balance s
        LEFT JOIN stock_movement m ON m.store_id = s.store_id AND m.product_id = s.product_id
        GROUP BY s.id
    ) x
    WHERE sb.id = x.id;

    INSERT INTO stock_balance (store_id, product_id, available_qty, awaiting_inspection_qty, wrong_item_qty, damaged_qty,
                               awaiting_supplier_return_qty, in_transit_qty, updated_at)
    SELECT m.store_id, m.product_id,
           coalesce(sum(m.quantity_change) FILTER (WHERE m.stock_status = 'AVAILABLE'), 0),
           coalesce(sum(m.quantity_change) FILTER (WHERE m.stock_status = 'AWAITING_INSPECTION'), 0),
           coalesce(sum(m.quantity_change) FILTER (WHERE m.stock_status = 'WRONG_ITEM'), 0),
           coalesce(sum(m.quantity_change) FILTER (WHERE m.stock_status = 'DAMAGED'), 0),
           coalesce(sum(m.quantity_change) FILTER (WHERE m.stock_status = 'AWAITING_SUPPLIER_RETURN'), 0),
           coalesce(sum(m.quantity_change) FILTER (WHERE m.stock_status = 'IN_TRANSIT'), 0),
           localtimestamp
    FROM stock_movement m
    WHERE NOT EXISTS (
        SELECT 1 FROM stock_balance s WHERE s.store_id = m.store_id AND s.product_id = m.product_id)
    GROUP BY m.store_id, m.product_id;

    RAISE NOTICE 'Đã nạp sai lệch mẫu.';
END
$seed$;

COMMIT;
