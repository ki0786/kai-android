package com.kai.assistant.books

/** Cash the owner recorded. Amounts are whole rupees. */
enum class MoneyDirection { IN, OUT }

enum class MoneyScope { BUSINESS, PERSONAL }

data class MoneyEntry(
    val id: String,
    val direction: MoneyDirection,
    val scope: MoneyScope,
    val amount: Long,
    val party: String,
    val note: String,
    val atEpochMs: Long,
)

enum class OrderStatus(val label: String) {
    QUOTE("Quote"),
    ORDERED("Ordered"),
    IN_PRODUCTION("In production"),
    DELIVERED("Delivered"),
    PAID("Paid"),
    CANCELLED("Cancelled"),
}

enum class DriveStatus(val label: String) {
    OUT("Out"),
    INSTALLED("Installed"),
    FAILED("Failed"),
}

data class FurnitureOrder(
    val id: String,
    val customer: String,
    val item: String,
    val amount: Long,
    val advance: Long,
    val status: OrderStatus,
    val atEpochMs: Long,
    val deliverEpochMs: Long? = null,
    val qty: Int = 1,
    val unit: String = "pcs",
    val priority: String = "Medium",
    val phone: String = "",
    val notes: String = "",
    /** Pen strokes for the order sketch. Empty when the pad was left blank. */
    val sketch: String = "",
    /** Reference photos copied onto this phone. Paths, not uploads. */
    val photos: List<String> = emptyList(),
    /** Morning / afternoon / evening delivery window. */
    val deliverSlot: String = "",
    val driveStatus: DriveStatus? = null,
)

data class LabourEntry(
    val id: String,
    val worker: String,
    val dayEpochMs: Long,
    val amount: Long,
    val paid: Boolean,
)

data class MaterialStock(
    val id: String,
    val item: String,
    val qty: Double,
    val unit: String,
    val supplier: String,
    val reorderLevel: Double,
)

data class VendorDue(
    val id: String,
    val vendor: String,
    val amount: Long,
    val dueEpochMs: Long?,
    val paid: Boolean,
)

data class Receivable(
    val id: String,
    val customer: String,
    val amount: Long,
    val settled: Boolean,
)

data class OwnerDebt(
    val id: String,
    val lender: String,
    val balance: Long,
    val dueEpochMs: Long?,
)

enum class BillKind(val label: String) {
    RENT("Rent"),
    ELECTRICITY("Electricity"),
    WATER("Water"),
    OTHER("Other"),
}

data class Bill(
    val id: String,
    val kind: BillKind,
    val label: String,
    val amount: Long,
    val dueEpochMs: Long?,
    val paid: Boolean,
)

/** A material order KAI sent to a supplier the owner already tagged. No price is stored. */
data class PurchaseOrderRecord(
    val id: String,
    val supplier: String,
    val requestedBy: String,
    val lines: String,
    val atEpochMs: Long,
)

/** Today's showroom walk-in groups. Saying a number adds to this day; it does not replace it. */
data class WalkInDay(
    val id: String,
    val dayEpochMs: Long,
    val count: Int,
)

enum class Tender(val label: String) {
    CASH("cash"),
    UPI("UPI"),
    CARD("card"),
    CREDIT("credit"),
}

/** A counter sale, separate from a showroom order. Credit sales stay unpaid until marked paid. */
data class CounterSale(
    val id: String,
    val item: String,
    val amount: Long,
    val tender: Tender,
    val atEpochMs: Long,
    val paid: Boolean = true,
    val customer: String = "",
)

enum class ComplaintPriority(val label: String) {
    LOW("Low"),
    MEDIUM("Medium"),
    HIGH("High"),
}

data class ComplaintRecord(
    val id: String,
    val customer: String,
    val issue: String,
    val atEpochMs: Long,
    val phone: String = "",
    val address: String = "",
    val priority: ComplaintPriority = ComplaintPriority.MEDIUM,
    val resolved: Boolean = false,
)

data class ShopTask(
    val id: String,
    val title: String,
    val atEpochMs: Long,
    val kind: String,
    val done: Boolean = false,
)

enum class TradeRole(val label: String) {
    SUPPLIER("Supplier"),
    BUYER("Buyer"),
}

/** One product and the price a buyer or supplier named. */
data class PriceLine(
    val product: String,
    val price: Long,
    val unit: String,
)

/** Someone who sells to the shop, or buys from it, and the prices they named. */
data class TradeContact(
    val id: String,
    val role: TradeRole,
    val name: String,
    val product: String,
    val price: Long,
    val unit: String,
    val shop: String = "",
    val phone: String = "",
    val lines: List<PriceLine> = emptyList(),
)

enum class ShopRole(val label: String) {
    CARPENTER("Carpenter"),
    POLISH("Polish"),
    UPHOLSTERY("Upholstery"),
    HELPER("Helper"),
    SUPERVISOR("Supervisor"),
    DELIVERY("Delivery"),
}

enum class PayBasis(val label: String, val per: String) {
    DAILY("Daily", "₹/day"),
    MONTHLY("Monthly", "₹/mo"),
    PIECE("Per piece", "₹/pc"),
}

/** A factory worker. Rate is what Kaif pays them. Saving one does not send money. */
data class ShopWorker(
    val id: String,
    val name: String,
    val phone: String,
    val role: ShopRole,
    val pay: PayBasis,
    val rate: Long,
)

enum class ShopStage(val label: String) {
    DESIGN("Design"),
    CUTTING("Cutting"),
    CARPENTRY("Carpentry"),
    ASSEMBLY("Assembly"),
    UPHOLSTERY("Upholstery"),
    FINISHING("Finishing"),
    QUALITY("Quality check"),
    READY("Ready"),
}

data class ProductionJob(
    val id: String,
    val item: String,
    val stage: ShopStage,
    val atEpochMs: Long,
    val notes: String = "",
)

data class AttendanceMark(
    val id: String,
    val worker: String,
    val dayEpochMs: Long,
    val present: Boolean,
)

enum class WageKind { SALARY, ADVANCE }

/** A salary payment or a worker advance. Cash leaves the shop; nobody is paid by a transfer. */
data class WageEntry(
    val id: String,
    val worker: String,
    val amount: Long,
    val kind: WageKind,
    val atEpochMs: Long,
)

/** A showroom piece. No 3D file and no room view. */
data class CataloguePiece(
    val id: String,
    val name: String,
    val category: String,
    val price: Long,
    val cost: Long,
    val size: String,
    val qty: Int = 0,
    val onFloor: Boolean = false,
    val atEpochMs: Long = 0L,
    val warrantyMonths: Int = 0,
)

enum class OutboxKind(val label: String) {
    LEAD("Lead"),
    BILL("Bill"),
    REMINDER("Reminder"),
    VENDOR("Vendor"),
    CAMPAIGN("Campaign"),
    OTHER("Other"),
}

/** A WhatsApp the desk already opened. Read-only list; append only. */
data class OutboxMessage(
    val id: String,
    val kind: OutboxKind = OutboxKind.OTHER,
    val toName: String = "",
    val toPhone: String = "",
    val body: String = "",
    val atEpochMs: Long,
    val orderId: String = "",
    val leadId: String = "",
)

enum class LeadStage(val label: String) {
    NEW("New"),
    FOLLOW_UP("Follow-up"),
    QUOTED("Quoted"),
    WON("Won"),
    DORMANT("Dormant"),
}

data class DeskLead(
    val id: String,
    val customer: String = "",
    val phone: String = "",
    val liked: String = "",
    val budget: Long = 0L,
    val room: String = "",
    val source: String = "",
    val notes: String = "",
    val stage: LeadStage = LeadStage.NEW,
    val atEpochMs: Long,
)

data class DeskVisit(
    val id: String,
    val customer: String = "",
    val phone: String = "",
    val atEpochMs: Long,
    val note: String = "",
    val done: Boolean = false,
)

enum class LocationKind(val label: String) {
    SHOWROOM("Showroom"),
    GODOWN("Godown"),
}

data class DeskLocation(
    val id: String,
    val name: String,
    val kind: LocationKind = LocationKind.SHOWROOM,
    val address: String = "",
)

data class DeskActivity(
    val id: String,
    val text: String,
    val atEpochMs: Long,
    val section: String = "",
)

/** Showroom desk knobs. Not the same record as Shop settings. */
data class DeskSettings(
    val shopName: String = "",
    val gstin: String = "",
    val state: String = "",
    val discountLimitPct: Int = 10,
    val captureTarget: Int = 0,
)

data class DeskReview(
    val id: String,
    val customer: String = "",
    val text: String = "",
    val atEpochMs: Long,
    val posted: Boolean = false,
)

data class DeskCampaign(
    val id: String,
    val title: String = "",
    val offer: String = "",
    val atEpochMs: Long,
)

data class DeskDealer(
    val id: String,
    val name: String,
    val phone: String = "",
    val city: String = "",
)

/** One piece-rate log. Marking a week paid is not done here and no money is sent. */
data class PieceLog(
    val id: String,
    val worker: String,
    val item: String,
    val count: Int,
    val rate: Long,
    val atEpochMs: Long,
)

enum class DueParty(val label: String) { SUPPLIER("Supplier"), EMPLOYEE("Employee") }

/** Money the shop still has to pay. Not an order advance and not a salary payment. */
data class MoneyDue(
    val id: String,
    val party: String,
    val who: DueParty,
    val amount: Long,
    val dueEpochMs: Long?,
    val paid: Boolean,
    /** The material order this bill is for. Empty when the due is not tied to one. */
    val order: String = "",
)

data class ShopSettings(
    val shopName: String = "",
    val phone: String = "",
    val gstin: String = "",
    val address: String = "",
)

/** A supplier's total, the advance already in the books, and what is still unpaid. */
data class SupplierBillRecord(
    val id: String,
    val supplier: String,
    val billAmount: Long,
    val advance: Long,
    val payable: Long,
    val atEpochMs: Long,
)

data class BooksSnapshot(
    val money: List<MoneyEntry> = emptyList(),
    val orders: List<FurnitureOrder> = emptyList(),
    val labour: List<LabourEntry> = emptyList(),
    val materials: List<MaterialStock> = emptyList(),
    val vendorDues: List<VendorDue> = emptyList(),
    val receivables: List<Receivable> = emptyList(),
    val debts: List<OwnerDebt> = emptyList(),
    val bills: List<Bill> = emptyList(),
    val purchaseOrders: List<PurchaseOrderRecord> = emptyList(),
    val supplierBills: List<SupplierBillRecord> = emptyList(),
    val walkIns: List<WalkInDay> = emptyList(),
    val sales: List<CounterSale> = emptyList(),
    val complaints: List<ComplaintRecord> = emptyList(),
    val tasks: List<ShopTask> = emptyList(),
    val contacts: List<TradeContact> = emptyList(),
    val production: List<ProductionJob> = emptyList(),
    val attendance: List<AttendanceMark> = emptyList(),
    val wages: List<WageEntry> = emptyList(),
    val catalogue: List<CataloguePiece> = emptyList(),
    val pieces: List<PieceLog> = emptyList(),
    val dues: List<MoneyDue> = emptyList(),
    val shop: ShopSettings = ShopSettings(),
    val workers: List<ShopWorker> = emptyList(),
    val leads: List<DeskLead> = emptyList(),
    val visits: List<DeskVisit> = emptyList(),
    val outbox: List<OutboxMessage> = emptyList(),
    val activity: List<DeskActivity> = emptyList(),
    val locations: List<DeskLocation> = emptyList(),
    val reviews: List<DeskReview> = emptyList(),
    val campaigns: List<DeskCampaign> = emptyList(),
    val dealers: List<DeskDealer> = emptyList(),
    val desk: DeskSettings = DeskSettings(),
)

enum class SummaryFocus { ALL, OWED_TO_ME, I_OWE, SALES, CASH_TODAY, CASH_WEEK, CASH_MONTH }

enum class DueState { PAID, UPCOMING, DUE_TODAY, OVERDUE }

/** A stock line at or below its reorder level. KAI only reminds; it never contacts the supplier. */
data class ReorderReminder(
    val item: String,
    val supplier: String,
    val qty: Double,
    val unit: String,
    val reorderLevel: Double,
)

sealed class BooksAction {
    data class Money(
        val direction: MoneyDirection,
        val scope: MoneyScope,
        val amount: Long,
        val party: String,
        /** When this contains "advance", the payment is a supplier advance, not a bill settlement. */
        val note: String = "",
    ) : BooksAction()

    data class Order(
        val customer: String,
        val item: String,
        val amount: Long,
        val advance: Long,
        val deliverEpochMs: Long? = null,
        val qty: Int = 1,
        val unit: String = "pcs",
        val priority: String = "Medium",
        val phone: String = "",
        val notes: String = "",
        val sketch: String = "",
        val photos: List<String> = emptyList(),
    ) : BooksAction()

    /** Adds [count] to today's walk-in total. */
    data class WalkIns(val count: Int) : BooksAction()

    data class CounterSale(
        val item: String,
        val amount: Long,
        val tender: Tender,
        val paid: Boolean = tender != Tender.CREDIT,
        val customer: String = "",
    ) : BooksAction()

    data class MarkCounterSalePaid(val id: String) : BooksAction()

    data class DeleteCounterSale(val id: String) : BooksAction()

    data class Complaint(
        val customer: String,
        val issue: String,
        val phone: String = "",
        val address: String = "",
        val priority: ComplaintPriority = ComplaintPriority.MEDIUM,
    ) : BooksAction()

    data class UpdateComplaint(
        val id: String,
        val customer: String,
        val issue: String,
        val phone: String = "",
        val address: String = "",
        val priority: ComplaintPriority = ComplaintPriority.MEDIUM,
    ) : BooksAction()

    data class ResolveComplaint(val id: String) : BooksAction()

    data class DeleteComplaint(val id: String) : BooksAction()

    data class ShopTask(
        val title: String,
        val atEpochMs: Long,
        val kind: String,
    ) : BooksAction()

    data class CompleteTask(val id: String) : BooksAction()

    data class DeleteTask(val id: String) : BooksAction()

    data class TradeContact(
        val role: TradeRole,
        val name: String,
        val product: String,
        val price: Long,
        val unit: String,
        val shop: String = "",
        val phone: String = "",
        val id: String = "",
        val lines: List<PriceLine> = emptyList(),
    ) : BooksAction()

    data class DeleteContact(val id: String) : BooksAction()

    data class SaveWorker(
        val name: String,
        val phone: String,
        val role: ShopRole,
        val pay: PayBasis,
        val rate: Long,
    ) : BooksAction()

    /** Name a saved supplier on today's unassigned material requests. Does not message anyone. */
    data object AutoOrder : BooksAction()

    data class Production(
        val item: String,
        val stage: ShopStage,
        val notes: String = "",
    ) : BooksAction()

    data class Attendance(
        val worker: String,
        val present: Boolean,
    ) : BooksAction()

    /** Salary, or a worker advance such as "Rahul took 2000 advance". */
    data class StaffWage(
        val worker: String,
        val amount: Long,
        val kind: WageKind,
    ) : BooksAction()

    data class Quote(
        val customer: String,
        val item: String,
        val amount: Long,
    ) : BooksAction()

    data class AcceptQuote(
        val customer: String,
        val item: String,
    ) : BooksAction()

    /** Read a saved order and speak the 18% inclusive GST split. Saves nothing and files nothing. */
    data class GstBill(
        val customer: String,
        val item: String,
    ) : BooksAction()

    data class Labour(
        val worker: String,
        val dayEpochMs: Long,
        val amount: Long,
        val paid: Boolean,
    ) : BooksAction()

    data class Material(
        val item: String,
        val qty: Double,
        val unit: String,
        val supplier: String,
        val reorderLevel: Double,
    ) : BooksAction()

    data class VendorDue(
        val vendor: String,
        val amount: Long,
        val dueEpochMs: Long?,
    ) : BooksAction()

    data class Receivable(
        val customer: String,
        val amount: Long,
    ) : BooksAction()

    data class OwnerDebt(
        val lender: String,
        val amount: Long,
        val dueEpochMs: Long?,
    ) : BooksAction()

    data class Bill(
        val kind: BillKind,
        val label: String,
        val amount: Long,
        val dueEpochMs: Long?,
    ) : BooksAction()

    data class MarkBillPaid(
        val kind: BillKind? = null,
        val id: String? = null,
    ) : BooksAction()

    data class MarkVendorPaid(val id: String) : BooksAction()

    data class SettleReceivable(val id: String) : BooksAction()

    data class SetOrderStatus(val id: String, val status: OrderStatus) : BooksAction()

    data class UpdateOrder(
        val id: String,
        val customer: String,
        val item: String,
        val amount: Long,
        val advance: Long,
        val phone: String = "",
        val notes: String = "",
        val deliverEpochMs: Long? = null,
        val priority: String = "Medium",
    ) : BooksAction()

    data class DeleteOrder(val id: String) : BooksAction()

    data class SetOrderDelivery(
        val id: String,
        val deliverEpochMs: Long?,
        val slot: String = "",
    ) : BooksAction()

    data class SetDriveStatus(val id: String, val status: DriveStatus?) : BooksAction()

    data class Summary(val focus: SummaryFocus) : BooksAction()

    /** Workshop order. The lines are quantities only — this action has no price. */
    data class PurchaseOrder(
        val supplier: String,
        val requestedBy: String,
        val lines: String,
    ) : BooksAction()

    /** Supplier's stated total. The payable amount is computed from advances already in the books. */
    data class SupplierBill(
        val supplier: String,
        val billAmount: Long,
    ) : BooksAction()

    data class Catalogue(
        val name: String,
        val category: String,
        val price: Long,
        val cost: Long,
        val size: String,
        val qty: Int = 0,
        val onFloor: Boolean = false,
        val warrantyMonths: Int = 0,
    ) : BooksAction()

    data class UpdateCatalogue(
        val id: String,
        val name: String,
        val category: String,
        val price: Long,
        val cost: Long,
        val size: String,
        val qty: Int = 0,
        val onFloor: Boolean = false,
        val warrantyMonths: Int = 0,
    ) : BooksAction()

    data class AdjustCatalogueQty(val id: String, val delta: Int) : BooksAction()

    data class SetCatalogueOnFloor(val id: String, val onFloor: Boolean) : BooksAction()

    data class MarkdownCatalogue(val id: String, val pct: Int = 15) : BooksAction()

    data class LogOutbox(
        val kind: OutboxKind,
        val toName: String,
        val toPhone: String,
        val body: String,
        val orderId: String = "",
        val leadId: String = "",
    ) : BooksAction()

    data class SaveLead(
        val customer: String,
        val phone: String = "",
        val liked: String = "",
        val budget: Long = 0L,
        val room: String = "",
        val source: String = "",
        val notes: String = "",
        val id: String = "",
    ) : BooksAction()

    data class SetLeadStage(val id: String, val stage: LeadStage) : BooksAction()

    data class DeleteLead(val id: String) : BooksAction()

    data class SaveVisit(
        val customer: String,
        val phone: String = "",
        val atEpochMs: Long,
        val note: String = "",
        val id: String = "",
    ) : BooksAction()

    data class CompleteVisit(val id: String) : BooksAction()

    data class DeleteVisit(val id: String) : BooksAction()

    data class SaveLocation(
        val name: String,
        val kind: LocationKind,
        val address: String = "",
        val id: String = "",
    ) : BooksAction()

    data class DeleteLocation(val id: String) : BooksAction()

    data class LogActivity(val text: String, val section: String = "") : BooksAction()

    data class DeskProfile(
        val shopName: String,
        val gstin: String,
        val state: String,
        val discountLimitPct: Int,
        val captureTarget: Int,
    ) : BooksAction()

    data class SaveReview(
        val customer: String,
        val text: String,
        val posted: Boolean = false,
        val id: String = "",
    ) : BooksAction()

    data class MarkReviewPosted(val id: String) : BooksAction()

    data class DeleteReview(val id: String) : BooksAction()

    data class SaveCampaign(
        val title: String,
        val offer: String,
        val id: String = "",
    ) : BooksAction()

    data class DeleteCampaign(val id: String) : BooksAction()

    data class SaveDealer(
        val name: String,
        val phone: String = "",
        val city: String = "",
        val id: String = "",
    ) : BooksAction()

    data class DeleteDealer(val id: String) : BooksAction()

    data class PieceWork(
        val worker: String,
        val item: String,
        val count: Int,
        val rate: Long,
    ) : BooksAction()

    data class MoneyOwed(
        val party: String,
        val who: DueParty,
        val amount: Long,
        val dueEpochMs: Long?,
        val order: String = "",
        /** Fill [order] from the latest material request for this supplier, and tell Kaif. */
        val linkOpenRequest: Boolean = false,
    ) : BooksAction()

    data class MarkMoneyDuePaid(val id: String) : BooksAction()

    data class ShopProfile(
        val shopName: String,
        val phone: String,
        val gstin: String,
        val address: String,
    ) : BooksAction()
}
