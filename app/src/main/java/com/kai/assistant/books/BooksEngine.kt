package com.kai.assistant.books

import com.kai.assistant.business.payableNotice
import java.time.ZoneId

/** A notification Kaif should see immediately. Posting it does not send money. */
data class OwnerNotice(
    val title: String,
    val body: String,
)

data class BooksOutcome(
    val snapshot: BooksSnapshot,
    val spoken: String,
    /** Stock that should get a local reminder. Empty when nothing is at the reorder level. */
    val reorderReminders: List<ReorderReminder> = emptyList(),
    /** Item names whose reorder reminder should be cleared because stock recovered. */
    val clearReorderFor: List<String> = emptyList(),
    /** Set when a supplier total should raise a money-due notification. */
    val ownerNotice: OwnerNotice? = null,
)

/**
 * Applies one books entry and speaks the result.
 * Nothing here sends money, places a supplier order, or messages anyone.
 */
class BooksEngine(
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val ids: () -> String = { java.util.UUID.randomUUID().toString() },
) {
    fun apply(snapshot: BooksSnapshot, action: BooksAction, nowMs: Long): BooksOutcome = when (action) {
        is BooksAction.Money -> recordMoney(snapshot, action, nowMs)
        is BooksAction.Order -> recordOrder(snapshot, action, nowMs)
        is BooksAction.Labour -> recordLabour(snapshot, action, nowMs)
        is BooksAction.Material -> recordMaterial(snapshot, action)
        is BooksAction.VendorDue -> recordVendor(snapshot, action)
        is BooksAction.Receivable -> recordReceivable(snapshot, action)
        is BooksAction.OwnerDebt -> recordDebt(snapshot, action)
        is BooksAction.Bill -> recordBill(snapshot, action)
        is BooksAction.MarkBillPaid -> markBillPaid(snapshot, action, nowMs)
        is BooksAction.MarkVendorPaid -> markVendorPaid(snapshot, action, nowMs)
        is BooksAction.SettleReceivable -> settleReceivable(snapshot, action, nowMs)
        is BooksAction.SetOrderStatus -> setOrderStatus(snapshot, action, nowMs)
        is BooksAction.UpdateOrder -> updateOrder(snapshot, action)
        is BooksAction.DeleteOrder -> deleteOrder(snapshot, action)
        is BooksAction.SetOrderDelivery -> setOrderDelivery(snapshot, action)
        is BooksAction.SetDriveStatus -> setDriveStatus(snapshot, action)
        is BooksAction.Summary -> BooksOutcome(snapshot, speakBooks(snapshot, nowMs, zone, action.focus))
        is BooksAction.PurchaseOrder -> recordPurchaseOrder(snapshot, action, nowMs)
        is BooksAction.SupplierBill -> recordSupplierBill(snapshot, action, nowMs)
        is BooksAction.WalkIns -> recordWalkIns(snapshot, action, nowMs)
        is BooksAction.CounterSale -> recordCounterSale(snapshot, action, nowMs)
        is BooksAction.MarkCounterSalePaid -> markCounterSalePaid(snapshot, action, nowMs)
        is BooksAction.DeleteCounterSale -> deleteCounterSale(snapshot, action)
        is BooksAction.Complaint -> recordComplaint(snapshot, action, nowMs)
        is BooksAction.UpdateComplaint -> updateComplaint(snapshot, action)
        is BooksAction.ResolveComplaint -> resolveComplaint(snapshot, action)
        is BooksAction.DeleteComplaint -> deleteComplaint(snapshot, action)
        is BooksAction.ShopTask -> recordShopTask(snapshot, action)
        is BooksAction.CompleteTask -> completeTask(snapshot, action)
        is BooksAction.DeleteTask -> deleteTask(snapshot, action)
        is BooksAction.TradeContact -> recordTradeContact(snapshot, action)
        is BooksAction.DeleteContact -> deleteContact(snapshot, action)
        is BooksAction.SaveWorker -> recordWorker(snapshot, action)
        is BooksAction.AutoOrder -> autoOrder(snapshot)
        is BooksAction.Production -> recordProduction(snapshot, action, nowMs)
        is BooksAction.Attendance -> recordAttendance(snapshot, action, nowMs)
        is BooksAction.StaffWage -> recordStaffWage(snapshot, action, nowMs)
        is BooksAction.Quote -> recordQuote(snapshot, action, nowMs)
        is BooksAction.AcceptQuote -> acceptQuote(snapshot, action, nowMs)
        is BooksAction.GstBill -> speakGstBill(snapshot, action)
        is BooksAction.Catalogue -> recordCatalogue(snapshot, action, nowMs)
        is BooksAction.UpdateCatalogue -> updateCatalogue(snapshot, action)
        is BooksAction.AdjustCatalogueQty -> adjustCatalogueQty(snapshot, action)
        is BooksAction.SetCatalogueOnFloor -> setCatalogueOnFloor(snapshot, action)
        is BooksAction.MarkdownCatalogue -> markdownCatalogue(snapshot, action)
        is BooksAction.LogOutbox -> logOutbox(snapshot, action, nowMs)
        is BooksAction.SaveLead -> saveLead(snapshot, action, nowMs)
        is BooksAction.SetLeadStage -> setLeadStage(snapshot, action)
        is BooksAction.DeleteLead -> deleteLead(snapshot, action)
        is BooksAction.SaveVisit -> saveVisit(snapshot, action)
        is BooksAction.CompleteVisit -> completeVisit(snapshot, action)
        is BooksAction.DeleteVisit -> deleteVisit(snapshot, action)
        is BooksAction.SaveLocation -> saveLocation(snapshot, action)
        is BooksAction.DeleteLocation -> deleteLocation(snapshot, action)
        is BooksAction.LogActivity -> logActivity(snapshot, action, nowMs)
        is BooksAction.DeskProfile -> recordDesk(snapshot, action)
        is BooksAction.SaveReview -> saveReview(snapshot, action, nowMs)
        is BooksAction.MarkReviewPosted -> markReviewPosted(snapshot, action)
        is BooksAction.DeleteReview -> deleteReview(snapshot, action)
        is BooksAction.SaveCampaign -> saveCampaign(snapshot, action, nowMs)
        is BooksAction.DeleteCampaign -> deleteCampaign(snapshot, action)
        is BooksAction.SaveDealer -> saveDealer(snapshot, action)
        is BooksAction.DeleteDealer -> deleteDealer(snapshot, action)
        is BooksAction.PieceWork -> recordPiece(snapshot, action, nowMs)
        is BooksAction.MoneyOwed -> recordMoneyDue(snapshot, action, nowMs)
        is BooksAction.MarkMoneyDuePaid -> markMoneyDuePaid(snapshot, action)
        is BooksAction.ShopProfile -> recordShop(snapshot, action)
    }

    private fun recordMoney(snapshot: BooksSnapshot, action: BooksAction.Money, nowMs: Long): BooksOutcome {
        if (action.amount <= 0) return BooksOutcome(snapshot, "I need an amount greater than zero.")
        val party = titleParty(action.party).ifBlank { if (action.direction == MoneyDirection.IN) "Cash in" else "Cash out" }
        val note = action.note.ifBlank { party }
        val entry = MoneyEntry(
            id = ids(),
            direction = action.direction,
            scope = action.scope,
            amount = action.amount,
            party = party,
            note = note,
            atEpochMs = nowMs,
        )
        var next = snapshot.copy(money = snapshot.money + entry)
        val isAdvance = note.contains("advance", ignoreCase = true)
        val settlement = when {
            isAdvance -> Settlement(next, "")
            action.direction == MoneyDirection.OUT -> settleOutgoing(next, party, action.amount)
            else -> settleIncoming(next, party, action.amount)
        }
        next = settlement.snapshot
        val scopeWord = if (action.scope == MoneyScope.PERSONAL) "personal" else "business"
        val verb = if (action.direction == MoneyDirection.IN) "Money in" else "Paid"
        val spoken = buildString {
            append("Saved on this phone. ")
            if (note.contains("advance", ignoreCase = true) && action.direction == MoneyDirection.OUT) {
                append("Advance ${formatRupees(action.amount)} to $party. ")
            } else if (action.direction == MoneyDirection.IN) {
                append("$verb ${formatRupees(action.amount)} from $party. ")
            } else {
                append("$verb ${formatRupees(action.amount)} to $party. ")
            }
            append("That's a $scopeWord entry. ")
            if (settlement.note.isNotBlank()) append(settlement.note).append(' ')
            append("I did not send any money.")
        }
        return BooksOutcome(next, spoken)
    }

    private fun recordOrder(snapshot: BooksSnapshot, action: BooksAction.Order, nowMs: Long): BooksOutcome {
        if (action.amount <= 0) return BooksOutcome(snapshot, "I need the sale amount.")
        if (action.advance < 0 || action.advance > action.amount) {
            return BooksOutcome(snapshot, "The advance can't be more than the price. Nothing was saved.")
        }
        val item = titleParty(action.item).ifBlank { return BooksOutcome(snapshot, "I need the item.") }
        if (action.qty < 1) return BooksOutcome(snapshot, "I need a quantity of at least 1. Nothing was saved.")
        val customer = titleParty(action.customer).ifBlank { "Walk-in" }
        val order = FurnitureOrder(
            id = ids(),
            customer = customer,
            item = item,
            amount = action.amount,
            advance = action.advance,
            status = OrderStatus.ORDERED,
            atEpochMs = nowMs,
            deliverEpochMs = action.deliverEpochMs,
            qty = action.qty,
            unit = action.unit.ifBlank { "pcs" },
            priority = action.priority.ifBlank { "Medium" },
            phone = action.phone.trim(),
            notes = action.notes.trim(),
            sketch = action.sketch.trim(),
            photos = action.photos.map { it.trim() }.filter { it.isNotEmpty() },
        )
        var money = snapshot.money
        if (action.advance > 0) {
            money = money + MoneyEntry(
                id = ids(),
                direction = MoneyDirection.IN,
                scope = MoneyScope.BUSINESS,
                amount = action.advance,
                party = customer,
                note = "Advance for $item",
                atEpochMs = nowMs,
            )
        }
        val balance = orderBalance(action.amount, action.advance)
        val delivery = action.deliverEpochMs?.let { " Deliver ${formatDueDate(it, zone)}." }.orEmpty()
        val spoken = "Saved on this phone. $item sold to $customer for ${formatRupees(action.amount)}, " +
            "advance ${formatRupees(action.advance)}, balance ${formatRupees(balance)}.$delivery " +
            (if (action.advance > 0) "The advance is money in. " else "") +
            "I did not message anyone."
        return BooksOutcome(snapshot.copy(orders = snapshot.orders + order, money = money), spoken)
    }

    private fun recordLabour(snapshot: BooksSnapshot, action: BooksAction.Labour, nowMs: Long): BooksOutcome {
        if (action.amount <= 0) return BooksOutcome(snapshot, "I need the labour amount.")
        val worker = titleParty(action.worker).ifBlank { return BooksOutcome(snapshot, "I need the worker's name.") }
        val entry = LabourEntry(
            id = ids(),
            worker = worker,
            dayEpochMs = action.dayEpochMs,
            amount = action.amount,
            paid = action.paid,
        )
        var money = snapshot.money
        if (action.paid) {
            money = money + MoneyEntry(
                id = ids(),
                direction = MoneyDirection.OUT,
                scope = MoneyScope.BUSINESS,
                amount = action.amount,
                party = worker,
                note = "Labour $worker",
                atEpochMs = nowMs,
            )
        }
        val state = if (action.paid) "paid" else "due"
        val spoken = "Saved on this phone. $worker, labour ${formatRupees(action.amount)} $state. " +
            "I did not message $worker."
        return BooksOutcome(snapshot.copy(labour = snapshot.labour + entry, money = money), spoken)
    }

    private fun recordMaterial(snapshot: BooksSnapshot, action: BooksAction.Material): BooksOutcome {
        if (action.item.isBlank()) return BooksOutcome(snapshot, "I need the material.")
        if (action.qty < 0 || action.reorderLevel < 0) {
            return BooksOutcome(snapshot, "Quantity can't be negative. Nothing was saved.")
        }
        val item = titleParty(action.item)
        val existing = snapshot.materials.firstOrNull { namesMatch(it.item, item) }
        val stock = MaterialStock(
            id = existing?.id ?: ids(),
            item = item,
            qty = action.qty,
            unit = action.unit.ifBlank { existing?.unit ?: "pcs" },
            supplier = titleParty(action.supplier).ifBlank { existing?.supplier.orEmpty() },
            reorderLevel = action.reorderLevel,
        )
        val materials = if (existing == null) {
            snapshot.materials + stock
        } else {
            snapshot.materials.map { if (it.id == existing.id) stock else it }
        }
        val reminder = reorderReminder(stock)
        val spoken = buildString {
            append("Saved on this phone. $item, ${formatQty(stock.qty)}")
            if (stock.unit.isNotBlank()) append(" ${stock.unit}")
            append(", reorder at ${formatQty(stock.reorderLevel)}")
            if (stock.supplier.isNotBlank()) append(", supplier ${stock.supplier}")
            append(". ")
            if (reminder != null) {
                append("Stock is at or below the reorder level. This is a reminder only. I will not contact the supplier.")
            } else {
                append("Stock is above the reorder level.")
            }
        }
        return BooksOutcome(
            snapshot = snapshot.copy(materials = materials),
            spoken = spoken,
            reorderReminders = listOfNotNull(reminder),
            clearReorderFor = if (reminder == null) listOf(item) else emptyList(),
        )
    }

    private fun recordVendor(snapshot: BooksSnapshot, action: BooksAction.VendorDue): BooksOutcome {
        // Same list as Business Money due — do not keep a second vendor-dues model for new rows.
        return recordMoneyDue(
            snapshot,
            BooksAction.MoneyOwed(
                party = action.vendor,
                who = DueParty.SUPPLIER,
                amount = action.amount,
                dueEpochMs = action.dueEpochMs,
            ),
            nowMs = 0L,
        )
    }

    private fun recordReceivable(snapshot: BooksSnapshot, action: BooksAction.Receivable): BooksOutcome {
        if (action.amount <= 0) return BooksOutcome(snapshot, "I need the amount they owe.")
        val customer = titleParty(action.customer).ifBlank { return BooksOutcome(snapshot, "I need who owes you.") }
        val row = Receivable(ids(), customer, action.amount, settled = false)
        val spoken = "Saved on this phone. $customer owes you ${formatRupees(action.amount)}. I did not message $customer."
        return BooksOutcome(snapshot.copy(receivables = snapshot.receivables + row), spoken)
    }

    private fun recordDebt(snapshot: BooksSnapshot, action: BooksAction.OwnerDebt): BooksOutcome {
        if (action.amount <= 0) return BooksOutcome(snapshot, "I need the debt amount.")
        val lender = titleParty(action.lender).ifBlank { return BooksOutcome(snapshot, "I need who you owe.") }
        val debt = OwnerDebt(ids(), lender, action.amount, action.dueEpochMs)
        val whenDue = action.dueEpochMs?.let { " due on ${formatDueDate(it, zone)}" }.orEmpty()
        val spoken = "Saved on this phone. Your debt to $lender is ${formatRupees(action.amount)}$whenDue. " +
            "I will not pay it."
        return BooksOutcome(snapshot.copy(debts = snapshot.debts + debt), spoken)
    }

    private fun recordBill(snapshot: BooksSnapshot, action: BooksAction.Bill): BooksOutcome {
        if (action.amount <= 0) return BooksOutcome(snapshot, "I need the bill amount.")
        val label = titleParty(action.label).ifBlank { action.kind.label }
        val bill = Bill(ids(), action.kind, label, action.amount, action.dueEpochMs, paid = false)
        val whenDue = action.dueEpochMs?.let { ", due on ${formatDueDate(it, zone)}" }.orEmpty()
        val spoken = "Saved on this phone. $label bill ${formatRupees(action.amount)}$whenDue. I will not pay it."
        return BooksOutcome(snapshot.copy(bills = snapshot.bills + bill), spoken)
    }

    private fun markBillPaid(snapshot: BooksSnapshot, action: BooksAction.MarkBillPaid, nowMs: Long): BooksOutcome {
        val index = snapshot.bills.indexOfLast { bill ->
            !bill.paid && (action.id == bill.id || (action.kind != null && bill.kind == action.kind))
        }
        if (index < 0) {
            val name = action.kind?.label ?: "that"
            return BooksOutcome(snapshot, "I don't have an unpaid $name bill on this phone.")
        }
        val bill = snapshot.bills[index].copy(paid = true)
        val bills = snapshot.bills.mapIndexed { i, row -> if (i == index) bill else row }
        val money = snapshot.money + MoneyEntry(
            id = ids(),
            direction = MoneyDirection.OUT,
            scope = MoneyScope.BUSINESS,
            amount = bill.amount,
            party = bill.label,
            note = "${bill.label} bill",
            atEpochMs = nowMs,
        )
        val spoken = "Saved on this phone. ${bill.label} bill ${formatRupees(bill.amount)} marked paid. " +
            "I did not pay it myself."
        return BooksOutcome(snapshot.copy(bills = bills, money = money), spoken)
    }

    private fun markVendorPaid(snapshot: BooksSnapshot, action: BooksAction.MarkVendorPaid, nowMs: Long): BooksOutcome {
        val due = snapshot.vendorDues.firstOrNull { it.id == action.id && !it.paid && it.amount > 0 }
            ?: return BooksOutcome(snapshot, "That supplier bill is already clear.")
        val dues = snapshot.vendorDues.map { if (it.id == due.id) it.copy(amount = 0, paid = true) else it }
        val money = snapshot.money + MoneyEntry(
            id = ids(),
            direction = MoneyDirection.OUT,
            scope = MoneyScope.BUSINESS,
            amount = due.amount,
            party = due.vendor,
            note = "Vendor payment ${due.vendor}",
            atEpochMs = nowMs,
        )
        val spoken = "Saved on this phone. ${due.vendor}'s ${formatRupees(due.amount)} marked paid. " +
            "I did not send the money."
        return BooksOutcome(snapshot.copy(vendorDues = dues, money = money), spoken)
    }

    private fun settleReceivable(snapshot: BooksSnapshot, action: BooksAction.SettleReceivable, nowMs: Long): BooksOutcome {
        val row = snapshot.receivables.firstOrNull { it.id == action.id && !it.settled && it.amount > 0 }
            ?: return BooksOutcome(snapshot, "That pending amount is already clear.")
        val rows = snapshot.receivables.map { if (it.id == row.id) it.copy(amount = 0, settled = true) else it }
        val money = snapshot.money + MoneyEntry(
            id = ids(),
            direction = MoneyDirection.IN,
            scope = MoneyScope.BUSINESS,
            amount = row.amount,
            party = row.customer,
            note = "Collected from ${row.customer}",
            atEpochMs = nowMs,
        )
        val spoken = "Saved on this phone. Collected ${formatRupees(row.amount)} from ${row.customer}."
        return BooksOutcome(snapshot.copy(receivables = rows, money = money), spoken)
    }

    private fun setOrderStatus(snapshot: BooksSnapshot, action: BooksAction.SetOrderStatus, nowMs: Long): BooksOutcome {
        val order = snapshot.orders.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that order.")
        if (order.status == action.status) return BooksOutcome(snapshot, "${order.item} is already ${order.status.label}.")
        var updated = order.copy(status = action.status)
        var money = snapshot.money
        if (action.status == OrderStatus.PAID) {
            val balance = orderBalance(order.amount, order.advance)
            if (balance > 0) {
                money = money + MoneyEntry(
                    id = ids(),
                    direction = MoneyDirection.IN,
                    scope = MoneyScope.BUSINESS,
                    amount = balance,
                    party = order.customer,
                    note = "Balance for ${order.item}",
                    atEpochMs = nowMs,
                )
                updated = updated.copy(advance = order.amount)
            }
        }
        val orders = snapshot.orders.map { if (it.id == order.id) updated else it }
        val spoken = if (action.status == OrderStatus.PAID) {
            "Saved on this phone. ${order.item} for ${order.customer} is paid. I did not message them."
        } else {
            "Saved on this phone. ${order.item} is now ${action.status.label}."
        }
        return BooksOutcome(snapshot.copy(orders = orders, money = money), spoken)
    }

    private fun updateOrder(snapshot: BooksSnapshot, action: BooksAction.UpdateOrder): BooksOutcome {
        val order = snapshot.orders.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that order.")
        if (action.amount <= 0) return BooksOutcome(snapshot, "I need the sale amount.")
        if (action.advance < 0 || action.advance > action.amount) {
            return BooksOutcome(snapshot, "The advance can't be more than the price. Nothing was saved.")
        }
        val item = titleParty(action.item).ifBlank { return BooksOutcome(snapshot, "I need the item.") }
        val customer = titleParty(action.customer).ifBlank { order.customer }
        val rank = action.priority.trim().ifBlank { order.priority }
        if (rank !in setOf("Low", "Medium", "High")) {
            return BooksOutcome(snapshot, "Priority must be Low, Medium, or High. Nothing was saved.")
        }
        val updated = order.copy(
            customer = customer,
            item = item,
            amount = action.amount,
            advance = action.advance,
            phone = action.phone.trim(),
            notes = action.notes.trim(),
            deliverEpochMs = action.deliverEpochMs,
            priority = rank,
        )
        val orders = snapshot.orders.map { if (it.id == order.id) updated else it }
        return BooksOutcome(
            snapshot.copy(orders = orders),
            "Saved on this phone. Updated $customer's $item. I did not message anyone.",
        )
    }

    private fun deleteOrder(snapshot: BooksSnapshot, action: BooksAction.DeleteOrder): BooksOutcome {
        val order = snapshot.orders.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that order.")
        return BooksOutcome(
            snapshot.copy(orders = snapshot.orders.filterNot { it.id == order.id }),
            "Saved on this phone. Removed ${order.customer}'s ${order.item}. I did not message anyone.",
        )
    }

    private fun setOrderDelivery(snapshot: BooksSnapshot, action: BooksAction.SetOrderDelivery): BooksOutcome {
        val order = snapshot.orders.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that order.")
        val slot = action.slot.trim().uppercase()
        val orders = snapshot.orders.map {
            if (it.id == order.id) {
                it.copy(deliverEpochMs = action.deliverEpochMs, deliverSlot = slot)
            } else {
                it
            }
        }
        val whenDue = action.deliverEpochMs?.let { "Deliver ${formatDueDate(it, zone)}." }.orEmpty()
        val slotWord = if (slot.isBlank()) "" else " Slot $slot."
        return BooksOutcome(
            snapshot.copy(orders = orders),
            "Saved on this phone. ${order.customer}'s ${order.item}. $whenDue$slotWord I did not message anyone.",
        )
    }

    private fun setDriveStatus(snapshot: BooksSnapshot, action: BooksAction.SetDriveStatus): BooksOutcome {
        val order = snapshot.orders.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that order.")
        val orders = snapshot.orders.map {
            if (it.id == order.id) it.copy(driveStatus = action.status) else it
        }
        val word = action.status?.label ?: "cleared"
        return BooksOutcome(
            snapshot.copy(orders = orders),
            "Saved on this phone. ${order.customer}'s ${order.item} drive is $word. I did not message anyone.",
        )
    }

    private fun recordPurchaseOrder(snapshot: BooksSnapshot, action: BooksAction.PurchaseOrder, nowMs: Long): BooksOutcome {
        val lines = action.lines.trim()
        if (lines.isEmpty()) return BooksOutcome(snapshot, "I need the materials. Nothing was saved.")
        val named = titleParty(action.supplier)
        val fromStock = if (named.isBlank()) supplierFromStock(snapshot, lines) else ""
        val supplier = named.ifBlank { fromStock }.ifBlank { "Not assigned" }
        val order = PurchaseOrderRecord(
            id = ids(),
            supplier = supplier,
            requestedBy = titleParty(action.requestedBy).ifBlank { "Labour" },
            lines = lines,
            atEpochMs = nowMs,
        )
        val spoken = when {
            named.isNotBlank() -> "Saved on this phone. Order for $supplier: $lines. No price was added."
            fromStock.isNotBlank() ->
                "Saved on this phone. The list is for $supplier: $lines. No price was added. I did not message anyone."
            else -> {
                val who = titleParty(action.requestedBy).ifBlank { "Labour" }
                "Saved on this phone. $who asked for $lines. No supplier is saved for that, so nobody was messaged."
            }
        }
        return BooksOutcome(snapshot.copy(purchaseOrders = snapshot.purchaseOrders + order), spoken)
    }

    private fun supplierFromStock(snapshot: BooksSnapshot, lines: String): String {
        val hit = snapshot.materials.firstOrNull { stock ->
            stock.supplier.isNotBlank() && namesMatch(stock.item, lines)
        }
        if (!hit?.supplier.isNullOrBlank()) return titleParty(hit!!.supplier)
        val contact = snapshot.contacts.firstOrNull { saved ->
            saved.role == TradeRole.SUPPLIER && saved.name.isNotBlank() && namesMatch(saved.product, lines)
        }
        return titleParty(contact?.name.orEmpty())
    }

    private fun recordSupplierBill(snapshot: BooksSnapshot, action: BooksAction.SupplierBill, nowMs: Long): BooksOutcome {
        if (action.billAmount <= 0) return BooksOutcome(snapshot, "I need the bill amount. Nothing was saved.")
        val supplier = titleParty(action.supplier).ifBlank {
            return BooksOutcome(snapshot, "I need the supplier. Nothing was saved.")
        }
        val advance = recordedAdvanceRupees(snapshot, supplier)
        val applied = minOf(advance, action.billAmount)
        val payable = payableRupees(action.billAmount, applied)
        val bill = SupplierBillRecord(
            id = ids(),
            supplier = supplier,
            billAmount = action.billAmount,
            advance = applied,
            payable = payable,
            atEpochMs = nowMs,
        )
        val dues = if (payable > 0) {
            snapshot.dues + MoneyDue(
                id = ids(),
                party = supplier,
                who = DueParty.SUPPLIER,
                amount = payable,
                dueEpochMs = null,
                paid = false,
            )
        } else {
            snapshot.dues
        }
        val advanceLine = if (applied > 0) {
            "Advance already recorded ${formatRupees(applied)}. "
        } else {
            "No advance is recorded for $supplier. "
        }
        val spoken = "Saved on this phone. Bill from $supplier is ${formatRupees(action.billAmount)}. " +
            advanceLine +
            "Pay ${formatRupees(payable)}. I did not pay, and I did not send UPI or a payment."
        return BooksOutcome(
            snapshot.copy(supplierBills = snapshot.supplierBills + bill, dues = dues),
            spoken,
        )
    }

    private fun recordAttendance(
        snapshot: BooksSnapshot,
        action: BooksAction.Attendance,
        nowMs: Long,
    ): BooksOutcome {
        val worker = titleParty(action.worker).ifBlank {
            return BooksOutcome(snapshot, "I need who. Nothing was saved.")
        }
        val day = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            .atStartOfDay(zone).toInstant().toEpochMilli()
        val existing = snapshot.attendance.firstOrNull { it.dayEpochMs == day && namesMatch(it.worker, worker) }
        val row = AttendanceMark(existing?.id ?: ids(), worker, day, action.present)
        val rows = if (existing == null) {
            snapshot.attendance + row
        } else {
            snapshot.attendance.map { if (it.id == row.id) row else it }
        }
        val state = if (action.present) "present" else "absent"
        return BooksOutcome(snapshot.copy(attendance = rows), "Saved on this phone. $worker is $state today.")
    }

    private fun recordStaffWage(
        snapshot: BooksSnapshot,
        action: BooksAction.StaffWage,
        nowMs: Long,
    ): BooksOutcome {
        if (action.amount <= 0) return BooksOutcome(snapshot, "I need the amount. Nothing was saved.")
        val worker = titleParty(action.worker).ifBlank {
            return BooksOutcome(snapshot, "I need who. Nothing was saved.")
        }
        val advance = action.kind == WageKind.ADVANCE
        val note = if (advance) "Advance to $worker" else "Salary $worker"
        val money = snapshot.money + MoneyEntry(
            id = ids(),
            direction = MoneyDirection.OUT,
            scope = MoneyScope.BUSINESS,
            amount = action.amount,
            party = worker,
            note = note,
            atEpochMs = nowMs,
        )
        val wage = WageEntry(ids(), worker, action.amount, action.kind, nowMs)
        val spoken = if (advance) {
            "Saved on this phone. $worker took an advance of ${formatRupees(action.amount)}. I did not send any money."
        } else {
            "Saved on this phone. Salary ${formatRupees(action.amount)} for $worker. I did not send any money."
        }
        return BooksOutcome(snapshot.copy(money = money, wages = snapshot.wages + wage), spoken)
    }

    private fun recordQuote(snapshot: BooksSnapshot, action: BooksAction.Quote, nowMs: Long): BooksOutcome {
        if (action.amount <= 0) return BooksOutcome(snapshot, "I need the quote amount. Nothing was saved.")
        val customer = titleParty(action.customer).ifBlank {
            return BooksOutcome(snapshot, "I need who the quote is for. Nothing was saved.")
        }
        val item = titleParty(action.item).ifBlank {
            return BooksOutcome(snapshot, "I need the item. Nothing was saved.")
        }
        val existing = snapshot.orders.firstOrNull {
            it.status == OrderStatus.QUOTE && namesMatch(it.customer, customer) && namesMatch(it.item, item)
        }
        val order = FurnitureOrder(
            id = existing?.id ?: ids(),
            customer = customer,
            item = item,
            amount = action.amount,
            advance = existing?.advance ?: 0,
            status = OrderStatus.QUOTE,
            atEpochMs = existing?.atEpochMs ?: nowMs,
            deliverEpochMs = existing?.deliverEpochMs,
        )
        val orders = if (existing == null) {
            snapshot.orders + order
        } else {
            snapshot.orders.map { if (it.id == order.id) order else it }
        }
        val spoken = "Saved on this phone. Quote for $customer, $item ${formatRupees(action.amount)}. " +
            "It is not an order yet. I did not message anyone."
        return BooksOutcome(snapshot.copy(orders = orders), spoken)
    }

    private fun acceptQuote(snapshot: BooksSnapshot, action: BooksAction.AcceptQuote, nowMs: Long): BooksOutcome {
        val customer = titleParty(action.customer)
        val item = titleParty(action.item)
        if (customer.isBlank() || item.isBlank()) {
            return BooksOutcome(snapshot, "I need the customer and the item. Nothing was saved.")
        }
        val quote = snapshot.orders.lastOrNull {
            it.status == OrderStatus.QUOTE && namesMatch(it.customer, customer) && namesMatch(it.item, item)
        }
        if (quote == null) {
            val already = snapshot.orders.any {
                it.status != OrderStatus.QUOTE &&
                    it.status != OrderStatus.CANCELLED &&
                    namesMatch(it.customer, customer) &&
                    namesMatch(it.item, item)
            }
            val spoken = if (already) {
                "$customer's $item is already an order."
            } else {
                "I don't have a $item quote for $customer. Nothing was saved."
            }
            return BooksOutcome(snapshot, spoken)
        }
        var money = snapshot.money
        if (quote.advance > 0) {
            money = money + MoneyEntry(
                id = ids(),
                direction = MoneyDirection.IN,
                scope = MoneyScope.BUSINESS,
                amount = quote.advance,
                party = quote.customer,
                note = "Advance for ${quote.item}",
                atEpochMs = nowMs,
            )
        }
        val orders = snapshot.orders.map {
            if (it.id == quote.id) it.copy(status = OrderStatus.ORDERED) else it
        }
        val spoken = "Saved on this phone. ${quote.customer}'s ${quote.item} quote is now an order for " +
            "${formatRupees(quote.amount)}. I did not message anyone."
        return BooksOutcome(snapshot.copy(orders = orders, money = money), spoken)
    }

    private fun speakGstBill(snapshot: BooksSnapshot, action: BooksAction.GstBill): BooksOutcome {
        val customer = titleParty(action.customer)
        val item = titleParty(action.item)
        if (customer.isBlank() || item.isBlank()) {
            return BooksOutcome(snapshot, "I need the customer and the item. Nothing was saved.")
        }
        val text = gstBillText(snapshot, customer, item)
        if (text != null) return BooksOutcome(snapshot, text)
        val quote = snapshot.orders.lastOrNull {
            it.status == OrderStatus.QUOTE && namesMatch(it.customer, customer) && namesMatch(it.item, item)
        }
        val spoken = if (quote != null) {
            "${quote.customer}'s ${quote.item} is still a quote for ${formatRupees(quote.amount)}. " +
                "Accept it before a GST bill. I did not file a return."
        } else {
            "I don't have an order for $customer's $item. Nothing was saved. I did not file a return."
        }
        return BooksOutcome(snapshot, spoken)
    }

    private fun recordCatalogue(snapshot: BooksSnapshot, action: BooksAction.Catalogue, nowMs: Long): BooksOutcome {
        val name = titleParty(action.name).ifBlank {
            return BooksOutcome(snapshot, "I need the piece name. Nothing was saved.")
        }
        if (action.price <= 0) return BooksOutcome(snapshot, "I need the price. Nothing was saved.")
        if (action.cost < 0) return BooksOutcome(snapshot, "Cost can't be negative. Nothing was saved.")
        val existing = snapshot.catalogue.firstOrNull { namesMatch(it.name, name) }
        val piece = CataloguePiece(
            id = existing?.id ?: ids(),
            name = name,
            category = titleParty(action.category),
            price = action.price,
            cost = action.cost,
            size = action.size.trim(),
            qty = when {
                existing == null -> action.qty.coerceAtLeast(0)
                action.qty > 0 -> action.qty
                else -> existing.qty
            },
            onFloor = if (existing == null) action.onFloor else action.onFloor || existing.onFloor,
            atEpochMs = existing?.atEpochMs?.takeIf { it > 0L } ?: nowMs,
            warrantyMonths = when {
                existing == null -> action.warrantyMonths.coerceAtLeast(0)
                action.warrantyMonths > 0 -> action.warrantyMonths
                else -> existing.warrantyMonths
            },
        )
        val rows = if (existing == null) {
            snapshot.catalogue + piece
        } else {
            snapshot.catalogue.map { if (it.id == piece.id) piece else it }
        }
        return BooksOutcome(
            snapshot.copy(catalogue = rows),
            "Saved on this phone. $name, ${piece.category.ifBlank { "uncategorised" }}, " +
                "${formatRupees(piece.price)}, cost ${formatRupees(piece.cost)}" +
                (if (piece.size.isBlank()) "." else ", ${piece.size}."),
        )
    }

    private fun updateCatalogue(snapshot: BooksSnapshot, action: BooksAction.UpdateCatalogue): BooksOutcome {
        val existing = snapshot.catalogue.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that piece.")
        val name = titleParty(action.name).ifBlank {
            return BooksOutcome(snapshot, "I need the piece name. Nothing was saved.")
        }
        if (action.price <= 0) return BooksOutcome(snapshot, "I need the price. Nothing was saved.")
        if (action.cost < 0) return BooksOutcome(snapshot, "Cost can't be negative. Nothing was saved.")
        val piece = existing.copy(
            name = name,
            category = titleParty(action.category),
            price = action.price,
            cost = action.cost,
            size = action.size.trim(),
            qty = action.qty.coerceAtLeast(0),
            onFloor = action.onFloor,
            warrantyMonths = action.warrantyMonths.coerceAtLeast(0),
        )
        return BooksOutcome(
            snapshot.copy(catalogue = snapshot.catalogue.map { if (it.id == piece.id) piece else it }),
            "Saved on this phone. Updated $name.",
        )
    }

    private fun adjustCatalogueQty(snapshot: BooksSnapshot, action: BooksAction.AdjustCatalogueQty): BooksOutcome {
        val piece = snapshot.catalogue.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that piece.")
        val qty = (piece.qty + action.delta).coerceAtLeast(0)
        return BooksOutcome(
            snapshot.copy(
                catalogue = snapshot.catalogue.map { if (it.id == piece.id) it.copy(qty = qty) else it },
            ),
            "Saved on this phone. ${piece.name} qty is $qty.",
        )
    }

    private fun setCatalogueOnFloor(snapshot: BooksSnapshot, action: BooksAction.SetCatalogueOnFloor): BooksOutcome {
        val piece = snapshot.catalogue.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that piece.")
        return BooksOutcome(
            snapshot.copy(
                catalogue = snapshot.catalogue.map {
                    if (it.id == piece.id) it.copy(onFloor = action.onFloor) else it
                },
            ),
            "Saved on this phone. ${piece.name} is ${if (action.onFloor) "on the floor" else "off the floor"}.",
        )
    }

    private fun markdownCatalogue(snapshot: BooksSnapshot, action: BooksAction.MarkdownCatalogue): BooksOutcome {
        val piece = snapshot.catalogue.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that piece.")
        val pct = action.pct.coerceIn(1, 90)
        val price = (piece.price * (100 - pct) / 100).coerceAtLeast(0)
        return BooksOutcome(
            snapshot.copy(
                catalogue = snapshot.catalogue.map { if (it.id == piece.id) it.copy(price = price) else it },
            ),
            "Saved on this phone. ${piece.name} marked down ${pct}% to ${formatRupees(price)}.",
        )
    }

    private fun recordPiece(snapshot: BooksSnapshot, action: BooksAction.PieceWork, nowMs: Long): BooksOutcome {
        val worker = titleParty(action.worker).ifBlank {
            return BooksOutcome(snapshot, "I need the worker. Nothing was saved.")
        }
        val item = titleParty(action.item).ifBlank {
            return BooksOutcome(snapshot, "I need the item. Nothing was saved.")
        }
        if (action.count < 1 || action.rate <= 0) {
            return BooksOutcome(snapshot, "I need a count and a rate. Nothing was saved.")
        }
        val row = PieceLog(ids(), worker, item, action.count, action.rate, nowMs)
        val pay = action.count.toLong() * action.rate
        return BooksOutcome(
            snapshot.copy(pieces = snapshot.pieces + row),
            "Saved on this phone. $worker, $item, ${action.count} at ${formatRupees(action.rate)}, " +
                "total ${formatRupees(pay)}. I did not send any money.",
        )
    }

    private fun recordMoneyDue(
        snapshot: BooksSnapshot,
        action: BooksAction.MoneyOwed,
        nowMs: Long,
    ): BooksOutcome {
        val party = titleParty(action.party).ifBlank {
            return BooksOutcome(snapshot, "I need who is owed. Nothing was saved.")
        }
        if (action.amount <= 0) return BooksOutcome(snapshot, "I need the amount. Nothing was saved.")
        val linked = if (action.linkOpenRequest && action.order.isBlank()) {
            snapshot.purchaseOrders.lastOrNull { namesMatch(it.supplier, party) }?.lines.orEmpty()
        } else {
            action.order.trim()
        }
        // Supplier totals linked to a material request subtract a recorded advance once,
        // store only the payable amount, and write a bill so the advance is not reused.
        val applyAdvance = action.linkOpenRequest && action.who == DueParty.SUPPLIER
        val available = if (applyAdvance) recordedAdvanceRupees(snapshot, party) else 0L
        val applied = if (applyAdvance) minOf(available, action.amount) else 0L
        val payable = if (applyAdvance) payableRupees(action.amount, applied) else action.amount
        val row = MoneyDue(ids(), party, action.who, payable, action.dueEpochMs, paid = false, linked)
        val bills = if (applyAdvance) {
            snapshot.supplierBills + SupplierBillRecord(
                id = ids(),
                supplier = party,
                billAmount = action.amount,
                advance = applied,
                payable = payable,
                atEpochMs = nowMs,
            )
        } else {
            snapshot.supplierBills
        }
        val dues = if (payable > 0) snapshot.dues + row else snapshot.dues
        val whenDue = action.dueEpochMs?.let { " due ${formatDueDate(it, zone)}" }.orEmpty()
        val orderLine = if (row.order.isBlank()) "" else " For ${row.order}."
        val notice = if (applyAdvance) {
            OwnerNotice(
                title = "Money due: $party",
                body = payableNotice(party, action.amount, applied, payable, row.order),
            )
        } else {
            null
        }
        val spoken = if (applyAdvance) {
            val advanceLine = if (applied > 0) {
                "Advance already recorded ${formatRupees(applied)}. "
            } else {
                "No advance is recorded for $party. "
            }
            "Saved on this phone. Bill from $party is ${formatRupees(action.amount)}. " +
                advanceLine +
                "Pay ${formatRupees(payable)}.$orderLine I did not send any money."
        } else {
            "Saved on this phone. ${action.who.label} $party, ${formatRupees(payable)}$whenDue.$orderLine " +
                "I did not send any money."
        }
        return BooksOutcome(
            snapshot.copy(dues = dues, supplierBills = bills),
            spoken,
            ownerNotice = notice,
        )
    }

    private fun markMoneyDuePaid(snapshot: BooksSnapshot, action: BooksAction.MarkMoneyDuePaid): BooksOutcome {
        val row = snapshot.dues.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I could not find that amount. Nothing was saved.")
        if (row.paid) return BooksOutcome(snapshot, "${row.party} is already marked paid.")
        val dues = snapshot.dues.map { if (it.id == row.id) it.copy(paid = true) else it }
        return BooksOutcome(
            snapshot.copy(dues = dues),
            "Saved on this phone. ${row.party} is marked paid. I did not send any money.",
        )
    }

    private fun recordShop(snapshot: BooksSnapshot, action: BooksAction.ShopProfile): BooksOutcome {
        val name = action.shopName.trim()
        if (name.isBlank()) return BooksOutcome(snapshot, "I need the shop name. Nothing was saved.")
        val shop = ShopSettings(
            shopName = name,
            phone = action.phone.trim(),
            gstin = action.gstin.trim().uppercase(),
            address = action.address.trim(),
        )
        return BooksOutcome(
            snapshot.copy(shop = shop),
            "Saved on this phone. ${shop.shopName}. I did not file a return.",
        )
    }

    private fun logOutbox(snapshot: BooksSnapshot, action: BooksAction.LogOutbox, nowMs: Long): BooksOutcome {
        val body = action.body.trim()
        if (body.isBlank()) return BooksOutcome(snapshot, "I need the message. Nothing was saved.")
        val row = OutboxMessage(
            id = ids(),
            kind = action.kind,
            toName = titleParty(action.toName),
            toPhone = action.toPhone.trim(),
            body = body,
            atEpochMs = nowMs,
            orderId = action.orderId.trim(),
            leadId = action.leadId.trim(),
        )
        val note = "Outbox: ${row.kind.label} to ${row.toName.ifBlank { row.toPhone.ifBlank { "contact" } }}"
        return BooksOutcome(
            appendActivity(snapshot.copy(outbox = snapshot.outbox + row), note, "outbox", nowMs),
            "Saved on this phone. Logged ${row.kind.label} message. I did not send it again.",
        )
    }

    private fun saveLead(snapshot: BooksSnapshot, action: BooksAction.SaveLead, nowMs: Long): BooksOutcome {
        val customer = titleParty(action.customer).ifBlank {
            return BooksOutcome(snapshot, "I need the customer. Nothing was saved.")
        }
        val existing = action.id.trim().takeIf { it.isNotBlank() }
            ?.let { id -> snapshot.leads.firstOrNull { it.id == id } }
        val row = DeskLead(
            id = existing?.id ?: ids(),
            customer = customer,
            phone = action.phone.trim(),
            liked = action.liked.trim(),
            budget = action.budget.coerceAtLeast(0),
            room = action.room.trim(),
            source = action.source.trim(),
            notes = action.notes.trim(),
            stage = existing?.stage ?: LeadStage.NEW,
            atEpochMs = existing?.atEpochMs ?: nowMs,
        )
        val leads = if (existing == null) snapshot.leads + row else snapshot.leads.map {
            if (it.id == row.id) row else it
        }
        return BooksOutcome(
            appendActivity(snapshot.copy(leads = leads), "Lead: $customer", "leads", nowMs),
            "Saved on this phone. Lead for $customer.",
        )
    }

    private fun setLeadStage(snapshot: BooksSnapshot, action: BooksAction.SetLeadStage): BooksOutcome {
        val lead = snapshot.leads.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that lead.")
        return BooksOutcome(
            snapshot.copy(
                leads = snapshot.leads.map {
                    if (it.id == lead.id) it.copy(stage = action.stage) else it
                },
            ),
            "Saved on this phone. ${lead.customer} is ${action.stage.label}.",
        )
    }

    private fun deleteLead(snapshot: BooksSnapshot, action: BooksAction.DeleteLead): BooksOutcome {
        val lead = snapshot.leads.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that lead.")
        return BooksOutcome(
            snapshot.copy(leads = snapshot.leads.filterNot { it.id == lead.id }),
            "Saved on this phone. Removed lead for ${lead.customer}.",
        )
    }

    private fun saveVisit(snapshot: BooksSnapshot, action: BooksAction.SaveVisit): BooksOutcome {
        val customer = titleParty(action.customer).ifBlank {
            return BooksOutcome(snapshot, "I need the customer. Nothing was saved.")
        }
        if (action.atEpochMs <= 0L) return BooksOutcome(snapshot, "I need the visit time. Nothing was saved.")
        val existing = action.id.trim().takeIf { it.isNotBlank() }
            ?.let { id -> snapshot.visits.firstOrNull { it.id == id } }
        val row = DeskVisit(
            id = existing?.id ?: ids(),
            customer = customer,
            phone = action.phone.trim(),
            atEpochMs = action.atEpochMs,
            note = action.note.trim(),
            done = existing?.done ?: false,
        )
        val visits = if (existing == null) snapshot.visits + row else snapshot.visits.map {
            if (it.id == row.id) row else it
        }
        return BooksOutcome(
            snapshot.copy(visits = visits),
            "Saved on this phone. Visit for $customer.",
        )
    }

    private fun completeVisit(snapshot: BooksSnapshot, action: BooksAction.CompleteVisit): BooksOutcome {
        val visit = snapshot.visits.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that visit.")
        return BooksOutcome(
            snapshot.copy(
                visits = snapshot.visits.map {
                    if (it.id == visit.id) it.copy(done = true) else it
                },
            ),
            "Saved on this phone. ${visit.customer}'s visit is done.",
        )
    }

    private fun deleteVisit(snapshot: BooksSnapshot, action: BooksAction.DeleteVisit): BooksOutcome {
        val visit = snapshot.visits.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that visit.")
        return BooksOutcome(
            snapshot.copy(visits = snapshot.visits.filterNot { it.id == visit.id }),
            "Saved on this phone. Removed visit for ${visit.customer}.",
        )
    }

    private fun saveLocation(snapshot: BooksSnapshot, action: BooksAction.SaveLocation): BooksOutcome {
        val name = titleParty(action.name).ifBlank {
            return BooksOutcome(snapshot, "I need the location name. Nothing was saved.")
        }
        val existing = action.id.trim().takeIf { it.isNotBlank() }
            ?.let { id -> snapshot.locations.firstOrNull { it.id == id } }
        val row = DeskLocation(
            id = existing?.id ?: ids(),
            name = name,
            kind = action.kind,
            address = action.address.trim(),
        )
        val locations = if (existing == null) snapshot.locations + row else snapshot.locations.map {
            if (it.id == row.id) row else it
        }
        return BooksOutcome(
            snapshot.copy(locations = locations),
            "Saved on this phone. ${row.kind.label}: $name.",
        )
    }

    private fun deleteLocation(snapshot: BooksSnapshot, action: BooksAction.DeleteLocation): BooksOutcome {
        val location = snapshot.locations.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that location.")
        return BooksOutcome(
            snapshot.copy(locations = snapshot.locations.filterNot { it.id == location.id }),
            "Saved on this phone. Removed ${location.name}.",
        )
    }

    private fun logActivity(snapshot: BooksSnapshot, action: BooksAction.LogActivity, nowMs: Long): BooksOutcome {
        val text = action.text.trim()
        if (text.isBlank()) return BooksOutcome(snapshot, "I need the note. Nothing was saved.")
        return BooksOutcome(
            appendActivity(snapshot, text, action.section.trim(), nowMs),
            "Saved on this phone. Logged on the desk.",
        )
    }

    private fun recordDesk(snapshot: BooksSnapshot, action: BooksAction.DeskProfile): BooksOutcome {
        val desk = DeskSettings(
            shopName = action.shopName.trim(),
            gstin = action.gstin.trim().uppercase(),
            state = action.state.trim(),
            discountLimitPct = action.discountLimitPct.coerceIn(0, 100),
            captureTarget = action.captureTarget.coerceAtLeast(0),
        )
        return BooksOutcome(
            snapshot.copy(desk = desk),
            "Saved on this phone. Showroom desk settings. I did not file a return.",
        )
    }

    private fun saveReview(snapshot: BooksSnapshot, action: BooksAction.SaveReview, nowMs: Long): BooksOutcome {
        val text = action.text.trim()
        if (text.isBlank()) return BooksOutcome(snapshot, "I need the review text. Nothing was saved.")
        val existing = action.id.trim().takeIf { it.isNotBlank() }
            ?.let { id -> snapshot.reviews.firstOrNull { it.id == id } }
        val row = DeskReview(
            id = existing?.id ?: ids(),
            customer = titleParty(action.customer),
            text = text,
            atEpochMs = existing?.atEpochMs ?: nowMs,
            posted = action.posted || (existing?.posted == true),
        )
        val reviews = if (existing == null) snapshot.reviews + row else snapshot.reviews.map {
            if (it.id == row.id) row else it
        }
        return BooksOutcome(
            snapshot.copy(reviews = reviews),
            "Saved on this phone. Review draft for ${row.customer.ifBlank { "customer" }}.",
        )
    }

    private fun markReviewPosted(snapshot: BooksSnapshot, action: BooksAction.MarkReviewPosted): BooksOutcome {
        val review = snapshot.reviews.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that review.")
        return BooksOutcome(
            snapshot.copy(
                reviews = snapshot.reviews.map {
                    if (it.id == review.id) it.copy(posted = true) else it
                },
            ),
            "Saved on this phone. Marked review as posted. I did not publish it.",
        )
    }

    private fun deleteReview(snapshot: BooksSnapshot, action: BooksAction.DeleteReview): BooksOutcome {
        val review = snapshot.reviews.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that review.")
        return BooksOutcome(
            snapshot.copy(reviews = snapshot.reviews.filterNot { it.id == review.id }),
            "Saved on this phone. Removed review.",
        )
    }

    private fun saveCampaign(snapshot: BooksSnapshot, action: BooksAction.SaveCampaign, nowMs: Long): BooksOutcome {
        val title = action.title.trim().ifBlank {
            return BooksOutcome(snapshot, "I need the campaign title. Nothing was saved.")
        }
        val existing = action.id.trim().takeIf { it.isNotBlank() }
            ?.let { id -> snapshot.campaigns.firstOrNull { it.id == id } }
        val row = DeskCampaign(
            id = existing?.id ?: ids(),
            title = title,
            offer = action.offer.trim(),
            atEpochMs = existing?.atEpochMs ?: nowMs,
        )
        val campaigns = if (existing == null) snapshot.campaigns + row else snapshot.campaigns.map {
            if (it.id == row.id) row else it
        }
        return BooksOutcome(
            snapshot.copy(campaigns = campaigns),
            "Saved on this phone. Campaign $title.",
        )
    }

    private fun deleteCampaign(snapshot: BooksSnapshot, action: BooksAction.DeleteCampaign): BooksOutcome {
        val campaign = snapshot.campaigns.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that campaign.")
        return BooksOutcome(
            snapshot.copy(campaigns = snapshot.campaigns.filterNot { it.id == campaign.id }),
            "Saved on this phone. Removed ${campaign.title}.",
        )
    }

    private fun saveDealer(snapshot: BooksSnapshot, action: BooksAction.SaveDealer): BooksOutcome {
        val name = titleParty(action.name).ifBlank {
            return BooksOutcome(snapshot, "I need the dealer name. Nothing was saved.")
        }
        val existing = action.id.trim().takeIf { it.isNotBlank() }
            ?.let { id -> snapshot.dealers.firstOrNull { it.id == id } }
        val row = DeskDealer(
            id = existing?.id ?: ids(),
            name = name,
            phone = action.phone.trim(),
            city = action.city.trim(),
        )
        val dealers = if (existing == null) snapshot.dealers + row else snapshot.dealers.map {
            if (it.id == row.id) row else it
        }
        return BooksOutcome(
            snapshot.copy(dealers = dealers),
            "Saved on this phone. Dealer $name.",
        )
    }

    private fun deleteDealer(snapshot: BooksSnapshot, action: BooksAction.DeleteDealer): BooksOutcome {
        val dealer = snapshot.dealers.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I couldn't find that dealer.")
        return BooksOutcome(
            snapshot.copy(dealers = snapshot.dealers.filterNot { it.id == dealer.id }),
            "Saved on this phone. Removed ${dealer.name}.",
        )
    }

    private fun appendActivity(
        snapshot: BooksSnapshot,
        text: String,
        section: String,
        nowMs: Long,
    ): BooksSnapshot {
        val row = DeskActivity(ids(), text, nowMs, section)
        return snapshot.copy(activity = (snapshot.activity + row).takeLast(200))
    }

    private fun recordWalkIns(snapshot: BooksSnapshot, action: BooksAction.WalkIns, nowMs: Long): BooksOutcome {
        if (action.count == 0) return BooksOutcome(snapshot, "I need how many walk-ins. Nothing was saved.")
        val day = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            .atStartOfDay(zone).toInstant().toEpochMilli()
        val existing = snapshot.walkIns.firstOrNull { it.dayEpochMs == day }
        val count = ((existing?.count ?: 0) + action.count).coerceAtLeast(0)
        val row = WalkInDay(existing?.id ?: ids(), day, count)
        val rows = if (existing == null) {
            snapshot.walkIns + row
        } else {
            snapshot.walkIns.map { if (it.id == row.id) row else it }
        }
        return BooksOutcome(
            snapshot.copy(walkIns = rows),
            "Saved on this phone. Today's walk-ins are $count.",
        )
    }

    private fun recordCounterSale(
        snapshot: BooksSnapshot,
        action: BooksAction.CounterSale,
        nowMs: Long,
    ): BooksOutcome {
        if (action.amount <= 0) return BooksOutcome(snapshot, "I need the sale amount. Nothing was saved.")
        val item = titleParty(action.item).ifBlank { return BooksOutcome(snapshot, "I need the item. Nothing was saved.") }
        val paid = if (action.tender == Tender.CREDIT) action.paid else true
        val customer = titleParty(action.customer)
        val sale = CounterSale(ids(), item, action.amount, action.tender, nowMs, paid, customer)
        val money = if (paid) {
            snapshot.money + MoneyEntry(
                id = ids(),
                direction = MoneyDirection.IN,
                scope = MoneyScope.BUSINESS,
                amount = action.amount,
                party = customer.ifBlank { "Counter" },
                note = "Counter sale $item, ${action.tender.label}",
                atEpochMs = nowMs,
            )
        } else {
            snapshot.money
        }
        val state = if (paid) action.tender.label else "due, unpaid"
        val spoken = "Saved on this phone. $item sold for ${formatRupees(action.amount)}, " +
            "$state, at the counter. I did not message anyone."
        return BooksOutcome(snapshot.copy(sales = snapshot.sales + sale, money = money), spoken)
    }

    private fun markCounterSalePaid(snapshot: BooksSnapshot, action: BooksAction.MarkCounterSalePaid, nowMs: Long): BooksOutcome {
        val sale = snapshot.sales.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I could not find that sale. Nothing was saved.")
        if (sale.paid) return BooksOutcome(snapshot, "${sale.item} is already marked paid.")
        val sales = snapshot.sales.map { if (it.id == sale.id) it.copy(paid = true) else it }
        val money = snapshot.money + MoneyEntry(
            id = ids(),
            direction = MoneyDirection.IN,
            scope = MoneyScope.BUSINESS,
            amount = sale.amount,
            party = sale.customer.ifBlank { "Counter" },
            note = "Counter sale ${sale.item} marked paid",
            atEpochMs = nowMs,
        )
        return BooksOutcome(
            snapshot.copy(sales = sales, money = money),
            "Saved on this phone. ${sale.item} is marked paid. I did not send any money.",
        )
    }

    private fun deleteCounterSale(snapshot: BooksSnapshot, action: BooksAction.DeleteCounterSale): BooksOutcome {
        val sale = snapshot.sales.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I could not find that sale. Nothing was saved.")
        return BooksOutcome(
            snapshot.copy(sales = snapshot.sales.filterNot { it.id == sale.id }),
            "Saved on this phone. Removed the ${sale.item} counter sale. I did not message anyone.",
        )
    }

    private fun recordComplaint(
        snapshot: BooksSnapshot,
        action: BooksAction.Complaint,
        nowMs: Long,
    ): BooksOutcome {
        val customer = titleParty(action.customer).ifBlank {
            return BooksOutcome(snapshot, "I need who complained. Nothing was saved.")
        }
        val issue = action.issue.trim().replace(Regex("""\s+"""), " ")
        if (issue.length < 3) return BooksOutcome(snapshot, "I need the complaint. Nothing was saved.")
        val row = ComplaintRecord(
            id = ids(),
            customer = customer,
            issue = sentenceCase(issue),
            atEpochMs = nowMs,
            phone = action.phone.trim(),
            address = action.address.trim(),
            priority = action.priority,
            resolved = false,
        )
        val spoken = "Saved on this phone. Complaint from $customer: ${row.issue}. I did not message anyone."
        return BooksOutcome(snapshot.copy(complaints = snapshot.complaints + row), spoken)
    }

    private fun updateComplaint(snapshot: BooksSnapshot, action: BooksAction.UpdateComplaint): BooksOutcome {
        val row = snapshot.complaints.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I could not find that complaint. Nothing was saved.")
        val customer = titleParty(action.customer).ifBlank {
            return BooksOutcome(snapshot, "I need who complained. Nothing was saved.")
        }
        val issue = action.issue.trim().replace(Regex("""\s+"""), " ")
        if (issue.length < 3) return BooksOutcome(snapshot, "I need the complaint. Nothing was saved.")
        val updated = row.copy(
            customer = customer,
            issue = sentenceCase(issue),
            phone = action.phone.trim(),
            address = action.address.trim(),
            priority = action.priority,
        )
        val complaints = snapshot.complaints.map { if (it.id == row.id) updated else it }
        return BooksOutcome(
            snapshot.copy(complaints = complaints),
            "Saved on this phone. Updated complaint from $customer. I did not message anyone.",
        )
    }

    private fun resolveComplaint(snapshot: BooksSnapshot, action: BooksAction.ResolveComplaint): BooksOutcome {
        val row = snapshot.complaints.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I could not find that complaint. Nothing was saved.")
        if (row.resolved) return BooksOutcome(snapshot, "${row.customer}'s complaint is already resolved.")
        val complaints = snapshot.complaints.map { if (it.id == row.id) it.copy(resolved = true) else it }
        return BooksOutcome(
            snapshot.copy(complaints = complaints),
            "Saved on this phone. ${row.customer}'s complaint is resolved. I did not message anyone.",
        )
    }

    private fun deleteComplaint(snapshot: BooksSnapshot, action: BooksAction.DeleteComplaint): BooksOutcome {
        val row = snapshot.complaints.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I could not find that complaint. Nothing was saved.")
        return BooksOutcome(
            snapshot.copy(complaints = snapshot.complaints.filterNot { it.id == row.id }),
            "Saved on this phone. Removed ${row.customer}'s complaint. I did not message anyone.",
        )
    }

    private fun recordShopTask(snapshot: BooksSnapshot, action: BooksAction.ShopTask): BooksOutcome {
        val title = sentenceCase(action.title).ifBlank {
            return BooksOutcome(snapshot, "I need what to remember. Nothing was saved.")
        }
        val row = ShopTask(ids(), title, action.atEpochMs, action.kind.ifBlank { "work" }, done = false)
        val whenLabel = clockLabel(action.atEpochMs, zone)
        val spoken = "Saved on this phone. Task at $whenLabel: $title."
        return BooksOutcome(snapshot.copy(tasks = snapshot.tasks + row), spoken)
    }

    private fun completeTask(snapshot: BooksSnapshot, action: BooksAction.CompleteTask): BooksOutcome {
        val row = snapshot.tasks.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I could not find that task. Nothing was saved.")
        if (row.done) return BooksOutcome(snapshot, "${row.title} is already done.")
        val tasks = snapshot.tasks.map { if (it.id == row.id) it.copy(done = true) else it }
        return BooksOutcome(snapshot.copy(tasks = tasks), "Saved on this phone. ${row.title} is done.")
    }

    private fun deleteTask(snapshot: BooksSnapshot, action: BooksAction.DeleteTask): BooksOutcome {
        val row = snapshot.tasks.firstOrNull { it.id == action.id }
            ?: return BooksOutcome(snapshot, "I could not find that task. Nothing was saved.")
        return BooksOutcome(
            snapshot.copy(tasks = snapshot.tasks.filterNot { it.id == row.id }),
            "Saved on this phone. Removed ${row.title}.",
        )
    }

    private fun recordTradeContact(snapshot: BooksSnapshot, action: BooksAction.TradeContact): BooksOutcome {
        if (action.price <= 0) return BooksOutcome(snapshot, "I need the price. Nothing was saved.")
        val name = titleParty(action.name).ifBlank {
            return BooksOutcome(snapshot, "I need the name. Nothing was saved.")
        }
        val product = titleParty(action.product).ifBlank {
            return BooksOutcome(snapshot, "I need the product. Nothing was saved.")
        }
        val unit = action.unit.trim()
        val existing = snapshot.contacts.firstOrNull { saved ->
            if (action.id.isNotBlank()) saved.id == action.id
            else saved.role == action.role && namesMatch(saved.name, name) && namesMatch(saved.product, product)
        }
        val editing = action.id.isNotBlank()
        val line = PriceLine(product, action.price, unit.ifBlank { existing?.unit.orEmpty() })
        val lines = when {
            editing && action.lines.isNotEmpty() -> action.lines
            else -> {
                val kept = (existing?.lines.orEmpty()).filter { !namesMatch(it.product, product) }
                kept + line
            }
        }
        val first = lines.first()
        val row = TradeContact(
            id = existing?.id ?: ids(),
            role = action.role,
            name = name,
            product = first.product,
            price = first.price,
            unit = first.unit,
            shop = if (editing) action.shop.trim() else action.shop.trim().ifBlank { existing?.shop.orEmpty() },
            phone = if (editing) action.phone.trim() else action.phone.trim().ifBlank { existing?.phone.orEmpty() },
            lines = lines,
        )
        val contacts = if (existing == null) {
            snapshot.contacts + row
        } else {
            snapshot.contacts.map { if (it.id == row.id) row else it }
        }
        val each = if (row.unit.isBlank()) "" else " a ${row.unit}"
        val spoken = "Saved on this phone. ${action.role.label} $name, $product at ${formatRupees(action.price)}$each. " +
            "I did not message them."
        return BooksOutcome(snapshot.copy(contacts = contacts), spoken)
    }

    private fun deleteContact(snapshot: BooksSnapshot, action: BooksAction.DeleteContact): BooksOutcome {
        val next = snapshot.contacts.filter { it.id != action.id }
        if (next.size == snapshot.contacts.size) {
            return BooksOutcome(snapshot, "I could not find that contact. Nothing was saved.")
        }
        return BooksOutcome(
            snapshot.copy(contacts = next),
            "Saved on this phone. That contact is removed. I did not message them.",
        )
    }

    private fun recordWorker(snapshot: BooksSnapshot, action: BooksAction.SaveWorker): BooksOutcome {
        val name = titleParty(action.name).ifBlank {
            return BooksOutcome(snapshot, "I need the worker's name. Nothing was saved.")
        }
        if (action.rate <= 0) return BooksOutcome(snapshot, "I need the rate. Nothing was saved.")
        val existing = snapshot.workers.firstOrNull { namesMatch(it.name, name) }
        val row = ShopWorker(
            id = existing?.id ?: ids(),
            name = name,
            phone = action.phone.trim(),
            role = action.role,
            pay = action.pay,
            rate = action.rate,
        )
        val workers = if (existing == null) {
            snapshot.workers + row
        } else {
            snapshot.workers.map { if (it.id == row.id) row else it }
        }
        return BooksOutcome(
            snapshot.copy(workers = workers),
            "Saved on this phone. $name, ${row.role.label}. I did not send any money.",
        )
    }

    private fun autoOrder(snapshot: BooksSnapshot): BooksOutcome {
        if (snapshot.purchaseOrders.isEmpty()) {
            return BooksOutcome(snapshot, "No requests yet. Share the worker link or tap Add.")
        }
        var named = 0
        val orders = snapshot.purchaseOrders.map { order ->
            if (order.supplier.isNotBlank() && order.supplier != "Not assigned") return@map order
            val supplier = supplierFromStock(snapshot, order.lines)
            if (supplier.isBlank()) order else {
                named += 1
                order.copy(supplier = supplier)
            }
        }
        val spoken = when {
            named > 0 ->
                "Saved on this phone. Auto-order used $named saved supplier${if (named == 1) "" else "s"}. " +
                    "I did not message anyone and I did not send money."
            orders.any { it.supplier.isBlank() || it.supplier == "Not assigned" } ->
                "No supplier is saved for that, so nobody was messaged."
            else -> "Those requests already name a saved supplier. I did not message anyone."
        }
        return BooksOutcome(snapshot.copy(purchaseOrders = orders), spoken)
    }

    private fun recordProduction(
        snapshot: BooksSnapshot,
        action: BooksAction.Production,
        nowMs: Long,
    ): BooksOutcome {
        val item = titleParty(action.item).ifBlank {
            return BooksOutcome(snapshot, "I need which job. Nothing was saved.")
        }
        val existing = snapshot.production.firstOrNull { namesMatch(it.item, item) }
        val notes = action.notes.trim().ifBlank { existing?.notes.orEmpty() }
        val row = ProductionJob(existing?.id ?: ids(), item, action.stage, nowMs, notes)
        val jobs = if (existing == null) {
            snapshot.production + row
        } else {
            snapshot.production.map { if (it.id == row.id) row else it }
        }
        val orders = snapshot.orders.map { order ->
            if (namesMatch(order.item, item) &&
                order.status != OrderStatus.CANCELLED &&
                order.status != OrderStatus.PAID &&
                order.status != OrderStatus.DELIVERED
            ) {
                order.copy(status = OrderStatus.IN_PRODUCTION)
            } else {
                order
            }
        }
        val spoken = "Saved on this phone. $item is in ${action.stage.label}. I did not message anyone."
        return BooksOutcome(snapshot.copy(production = jobs, orders = orders), spoken)
    }

    private data class Settlement(val snapshot: BooksSnapshot, val note: String)

    private fun settleOutgoing(snapshot: BooksSnapshot, party: String, payment: Long): Settlement {
        val moneyDueIndex = snapshot.dues.indexOfFirst {
            !it.paid && it.amount > 0 && namesMatch(it.party, party)
        }
        if (moneyDueIndex >= 0) {
            val due = snapshot.dues[moneyDueIndex]
            val left = (due.amount - payment).coerceAtLeast(0)
            val updated = due.copy(amount = left, paid = left == 0L)
            val dues = snapshot.dues.mapIndexed { index, row -> if (index == moneyDueIndex) updated else row }
            val note = if (left == 0L) {
                "${due.party}'s due is cleared."
            } else {
                "${due.party} still has ${formatRupees(left)} due."
            } + if (payment > due.amount) " The extra is only an expense." else ""
            return Settlement(snapshot.copy(dues = dues), note)
        }
        val vendorIndex = snapshot.vendorDues.indexOfFirst {
            !it.paid && it.amount > 0 && namesMatch(it.vendor, party)
        }
        if (vendorIndex >= 0) {
            val due = snapshot.vendorDues[vendorIndex]
            val left = (due.amount - payment).coerceAtLeast(0)
            val updated = due.copy(amount = left, paid = left == 0L)
            val dues = snapshot.vendorDues.mapIndexed { index, row -> if (index == vendorIndex) updated else row }
            val note = if (left == 0L) {
                "${due.vendor}'s due is cleared."
            } else {
                "${due.vendor} still has ${formatRupees(left)} due."
            } + if (payment > due.amount) " The extra is only an expense." else ""
            return Settlement(snapshot.copy(vendorDues = dues), note)
        }
        val billIndex = snapshot.bills.indexOfFirst {
            !it.paid && it.amount > 0 && (namesMatch(it.label, party) || namesMatch(it.kind.label, party))
        }
        if (billIndex >= 0) {
            val bill = snapshot.bills[billIndex]
            val left = (bill.amount - payment).coerceAtLeast(0)
            val updated = bill.copy(amount = left, paid = left == 0L)
            val bills = snapshot.bills.mapIndexed { index, row -> if (index == billIndex) updated else row }
            val note = if (left == 0L) {
                "${bill.label} is marked paid."
            } else {
                "${bill.label} still has ${formatRupees(left)} unpaid."
            }
            return Settlement(snapshot.copy(bills = bills), note)
        }
        val debtIndex = snapshot.debts.indexOfFirst { it.balance > 0 && namesMatch(it.lender, party) }
        if (debtIndex >= 0) {
            val debt = snapshot.debts[debtIndex]
            val left = (debt.balance - payment).coerceAtLeast(0)
            val debts = snapshot.debts.mapIndexed { index, row ->
                if (index == debtIndex) row.copy(balance = left) else row
            }
            val note = if (left == 0L) "Your debt to ${debt.lender} is cleared." else "You still owe ${debt.lender} ${formatRupees(left)}."
            return Settlement(snapshot.copy(debts = debts), note)
        }
        return Settlement(snapshot, "")
    }

    private fun settleIncoming(snapshot: BooksSnapshot, party: String, payment: Long): Settlement {
        val receivableIndex = snapshot.receivables.indexOfFirst {
            !it.settled && it.amount > 0 && namesMatch(it.customer, party)
        }
        if (receivableIndex >= 0) {
            val row = snapshot.receivables[receivableIndex]
            val left = (row.amount - payment).coerceAtLeast(0)
            val updated = row.copy(amount = left, settled = left == 0L)
            val rows = snapshot.receivables.mapIndexed { index, item -> if (index == receivableIndex) updated else item }
            val note = if (left == 0L) "${row.customer}'s pending is cleared." else "${row.customer} still owes ${formatRupees(left)}."
            return Settlement(snapshot.copy(receivables = rows), note)
        }
        val orderIndex = snapshot.orders.indexOfFirst {
            it.status != OrderStatus.CANCELLED &&
                it.status != OrderStatus.PAID &&
                it.status != OrderStatus.QUOTE &&
                orderBalance(it.amount, it.advance) > 0 &&
                namesMatch(it.customer, party)
        }
        if (orderIndex >= 0) {
            val order = snapshot.orders[orderIndex]
            val room = orderBalance(order.amount, order.advance)
            val applied = minOf(payment, room)
            val updated = order.copy(advance = order.advance + applied)
            val orders = snapshot.orders.mapIndexed { index, item -> if (index == orderIndex) updated else item }
            val left = room - applied
            val note = if (left == 0L) {
                "${order.customer}'s balance on ${order.item} is cleared."
            } else {
                "${order.customer} still has ${formatRupees(left)} balance on ${order.item}."
            }
            return Settlement(snapshot.copy(orders = orders), note)
        }
        return Settlement(snapshot, "")
    }
}
