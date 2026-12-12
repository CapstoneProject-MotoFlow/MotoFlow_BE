package fu.hl.g64.motorflow.sales.service;

import fu.hl.g64.motorflow.common.dto.PageResponse;
import fu.hl.g64.motorflow.sales.dto.ConfirmSalesOrderRequest;
import fu.hl.g64.motorflow.sales.dto.ExpectedReadyDateRequest;
import fu.hl.g64.motorflow.sales.dto.ReleaseWaitingOrderRequest;
import fu.hl.g64.motorflow.sales.dto.PickingRequest;
import fu.hl.g64.motorflow.sales.dto.SalesOrderDetail;
import fu.hl.g64.motorflow.sales.dto.SalesOrderPreview;
import fu.hl.g64.motorflow.sales.dto.SalesOrderRequest;
import fu.hl.g64.motorflow.sales.dto.SalesOrderSearch;
import fu.hl.g64.motorflow.sales.dto.SalesOrderSummary;
import fu.hl.g64.motorflow.sales.dto.SalesOrderUpdateRequest;
import fu.hl.g64.motorflow.sales.dto.SalesOrderVersion;
import fu.hl.g64.motorflow.security.AuthenticatedUser;

import java.util.List;

/**
 * FE-07 Sales Order Management up to confirmation: UC-52 list, UC-53 create, UC-54 detail, UC-55 update, UC-57 record
 * picked quantities, UC-58 confirm. The seller is the Branch Manager of the order's store or Owner (MSG05 otherwise);
 * the picker is whoever the Branch Manager gave the picking task to (UC-86, BR-32). Nothing here changes stock or
 * receivables (BR-33, BR-38): payment, credit, completion and cancellation come with UC-56, UC-60 and UC-61.
 *
 * <p>Every change of customer, parts, quantities, price type, discount or delivered quantities saves a new version
 * of the order, priced again from the retail price in effect, whose price and credit decision must be confirmed
 * again (BR-36, BR-18). Versions live in audit_log (see {@code SalesOrderHistory}).
 */
public interface SalesOrderService {

    /** UC-52: newest first. Staff see the orders they are picking, without totals. */
    PageResponse<SalesOrderSummary> list(AuthenticatedUser user, SalesOrderSearch search, int page, int size);

    /** UC-54. MSG156 if there is no such order, MSG05 outside the user's scope. */
    SalesOrderDetail get(AuthenticatedUser user, long id);

    /** Every version of the order as it was saved, oldest first (UC-55 step 8). Sellers only. */
    List<SalesOrderVersion> versions(AuthenticatedUser seller, long id);

    /** UC-53 step 5: prices, totals, threshold and stock of the order being filled in; nothing is saved. */
    /** {@code orderId}: the order being edited, whose own hold stays sellable for it; null for a new order. */
    SalesOrderPreview preview(AuthenticatedUser seller, SalesOrderRequest request, Long orderId);

    /**
     * UC-53: saves version 1, waiting for picking. MSG157 Owner without a store, MSG46 store not active, MSG74 unknown
     * customer, MSG158 a part on two lines, MSG57 unknown part, MSG159 discontinued part (BR-07), MSG160 no retail
     * price, MSG161 a discount on a retail order, MSG162 or MSG163 the discount threshold (BR-16). Missing stock does
     * not stop the order (step 5).
     */
    SalesOrderDetail create(AuthenticatedUser seller, SalesOrderRequest request);

    /**
     * UC-55: saves a new version unless nothing changed. Parts or requested quantities changed after picking send
     * the order back to its picker; any change drops the confirmation and credit decision. MSG164 once completed or
     * cancelled, MSG165 if the seller did not open the current version; otherwise as {@link #create}, except that a
     * discontinued part already on the order may stay.
     */
    SalesOrderDetail update(AuthenticatedUser seller, long id, SalesOrderUpdateRequest request);

    /**
     * UC-57: the picker records the picked quantity of every line and sends it; they may correct it until the order
     * is confirmed. MSG05 unless they hold the task, MSG29 once confirmed, MSG164 once completed or cancelled, MSG165
     * for a version with other parts or quantities, MSG166 or MSG167 lines that do not match the order, MSG168 more
     * than requested.
     */
    SalesOrderDetail recordPicking(AuthenticatedUser picker, long id, PickingRequest request);

    /**
     * UC-58: sets the delivered quantities from the picked ones and confirms price and delivery for the version;
     * delivering less than requested saves a new version first. A confirmed order can be confirmed again with other
     * delivered quantities. MSG174 before picking, MSG164, MSG165, MSG166, MSG167, MSG169 more than picked, MSG170
     * nothing delivered, MSG162 or MSG163 the threshold, MSG171 not enough unexpired stock (BR-76).
     * A Branch Manager who picked the goods themself may
     * confirm; the Owner is notified (K1, PM 19/11).
     */
    SalesOrderDetail confirm(AuthenticatedUser seller, long id, ConfirmSalesOrderRequest request);

    /**
     * GVHD 20/11: releases a waiting order to picking, line by line, as far as the store can sell now. All of it:
     * the order itself goes to picking with the same number; part of it: a new order is sold now and the waiting
     * order keeps the rest. Prices in effect now (BR-18); MSG172 or MSG173 if the released goods fail BR-88. MSG307 if not a waiting order, MSG171 if nothing can be
     * sold now.
     */
    SalesOrderDetail release(AuthenticatedUser seller, long id, ReleaseWaitingOrderRequest request);

    /**
     * GVHD 24/11: sets or clears the day the store expects the goods of a waiting order, today or later (MSG349);
     * MSG352 if the order does not wait for stock. Each change is kept in audit_log.
     */
    SalesOrderDetail changeExpectedReadyDate(AuthenticatedUser seller, long id, ExpectedReadyDateRequest request);

    /**
     * PM 13/11: the caller's own drafts, newest first ({@code q} as in {@link #list}; {@code storeId} filters for
     * Owner only). A draft is not a sales order until submitted: no other list shows it.
     */
    PageResponse<SalesOrderSummary> drafts(AuthenticatedUser seller, Long storeId, String q, int page, int size);

    /**
     * Saves a draft: the checks of UC-53 (store, customer, discount format, parts with a retail price in effect)
     * except the discount threshold (BR-16), which only the submission checks.
     */
    SalesOrderDetail createDraft(AuthenticatedUser seller, SalesOrderRequest request);

    /** The caller's own draft; MSG156 for anyone else's draft or for an id that is not a draft. */
    SalesOrderDetail draft(AuthenticatedUser seller, long id);

    /** Replaces the whole content of the caller's own draft, checked as in {@link #createDraft}. */
    SalesOrderDetail updateDraft(AuthenticatedUser seller, long id, SalesOrderRequest request);

    /**
     * "Tạo đơn": saves the content sent and turns the draft into a sales order waiting for picking, checked exactly
     * as {@link #create} and created now, with the same id. On a refusal the draft keeps its previous content.
     */
    SalesOrderDetail submitDraft(AuthenticatedUser seller, long id, SalesOrderRequest request);

    /** Deletes the caller's own draft and its lines for good. */
    void deleteDraft(AuthenticatedUser seller, long id);
}
