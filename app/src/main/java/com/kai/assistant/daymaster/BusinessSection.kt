package com.kai.assistant.daymaster

import com.kai.assistant.books.BooksAction
import com.kai.assistant.books.BooksSnapshot
import com.kai.assistant.books.ComplaintPriority
import com.kai.assistant.books.DueParty
import com.kai.assistant.books.MoneyDirection
import com.kai.assistant.books.MoneyScope
import com.kai.assistant.books.OrderStatus
import com.kai.assistant.books.PayBasis
import com.kai.assistant.books.PriceLine
import com.kai.assistant.books.ShopRole
import com.kai.assistant.books.ShopStage
import com.kai.assistant.books.Tender
import com.kai.assistant.books.TradeContact
import com.kai.assistant.books.TradeRole
import com.kai.assistant.books.WageKind
import com.kai.assistant.books.gstBillText
import com.kai.assistant.books.namesMatch
import com.kai.assistant.books.owedToOwner
import com.kai.assistant.books.wageWeekShareText
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Day Master's two workplaces. The choice is for this visit; the books file is unchanged. */
enum class Workplace { Showroom, Factory }

/** A page a person can open inside Business. */
enum class BusinessPage(val title: String) {
    Home("Home"),
    Floor("Floor"),
    Orders("Orders"),
    Counter("Counter billing"),
    Quotes("Quotes"),
    Complaints("After-sales"),
    Tasks("Today's tasks"),
    Contacts("Network & Pricing"),
    Make("Make"),
    Materials("Daily Materials"),
    Staff("Workers & Payroll"),
    Gst("GST bill"),
    NoteOrder("Note down order"),
    Catalogue("Catalogue"),
    Desk("Showroom desk"),
    PieceRate("Piece-rate floor"),
    WageSummary("Wage summary"),
    RawStock("Raw stock"),
    MoneyDue("Money due"),
    ShopSettings("Shop settings"),
}

enum class BusinessTab(val label: String) {
    Home("Home"),
    Floor("Floor"),
    Orders("Orders"),
    Counter("POS"),
    Make("Make"),
    Materials("Materials"),
    Staff("Staff"),
    More("More"),
}

data class BusinessPlace(
    val workplace: Workplace = Workplace.Showroom,
    val page: BusinessPage = BusinessPage.Home,
    val moreOpen: Boolean = false,
)

data class BusinessHome(
    val walkInsToday: Int,
    val openOrders: Int,
    val toCollect: Long,
    val tasksToday: Int,
)

/**
 * Where each Day Master page lives. Showroom and Factory share Home.
 * More is a menu of working pages, not a page of its own.
 */
object BusinessSection {
    fun tabs(workplace: Workplace): List<BusinessTab> = when (workplace) {
        Workplace.Showroom -> listOf(
            BusinessTab.Home,
            BusinessTab.Floor,
            BusinessTab.Orders,
            BusinessTab.Counter,
            BusinessTab.More,
        )
        Workplace.Factory -> listOf(
            BusinessTab.Home,
            BusinessTab.Make,
            BusinessTab.Materials,
            BusinessTab.Staff,
            BusinessTab.More,
        )
    }

    fun more(workplace: Workplace): List<BusinessPage> = when (workplace) {
        Workplace.Showroom -> listOf(
            BusinessPage.Floor,
            BusinessPage.Counter,
            BusinessPage.NoteOrder,
            BusinessPage.Quotes,
            BusinessPage.Complaints,
            BusinessPage.Tasks,
            BusinessPage.Contacts,
            BusinessPage.Catalogue,
            BusinessPage.Desk,
            BusinessPage.Gst,
            BusinessPage.MoneyDue,
            BusinessPage.ShopSettings,
        )
        Workplace.Factory -> listOf(
            BusinessPage.Make,
            BusinessPage.Materials,
            BusinessPage.Staff,
            BusinessPage.Tasks,
            BusinessPage.PieceRate,
            BusinessPage.WageSummary,
            BusinessPage.RawStock,
            BusinessPage.MoneyDue,
            BusinessPage.ShopSettings,
        )
    }

    fun shortcuts(workplace: Workplace): List<BusinessPage> = when (workplace) {
        Workplace.Showroom -> listOf(
            BusinessPage.Floor,
            BusinessPage.NoteOrder,
            BusinessPage.Counter,
        )
        Workplace.Factory -> listOf(
            BusinessPage.NoteOrder,
            BusinessPage.Make,
            BusinessPage.Materials,
            BusinessPage.Staff,
        )
    }

    fun page(tab: BusinessTab): BusinessPage? = when (tab) {
        BusinessTab.Home -> BusinessPage.Home
        BusinessTab.Floor -> BusinessPage.Floor
        BusinessTab.Orders -> BusinessPage.Orders
        BusinessTab.Counter -> BusinessPage.Counter
        BusinessTab.Make -> BusinessPage.Make
        BusinessTab.Materials -> BusinessPage.Materials
        BusinessTab.Staff -> BusinessPage.Staff
        BusinessTab.More -> null
    }

    fun reachable(workplace: Workplace, page: BusinessPage): Boolean {
        if (page == BusinessPage.Home || page == BusinessPage.NoteOrder) return true
        if (tabs(workplace).any { page(it) == page }) return true
        return page in more(workplace)
    }

    fun tabFor(workplace: Workplace, page: BusinessPage): BusinessTab {
        if (page == BusinessPage.NoteOrder) {
            return if (workplace == Workplace.Showroom) BusinessTab.Orders else BusinessTab.Home
        }
        val direct = tabs(workplace).firstOrNull { page(it) == page }
        return direct ?: BusinessTab.More
    }

    fun open(place: BusinessPlace, page: BusinessPage): BusinessPlace {
        if (!reachable(place.workplace, page)) return place
        return place.copy(page = page, moreOpen = false)
    }

    fun openMore(place: BusinessPlace): BusinessPlace = place.copy(moreOpen = true)

    fun switchWorkplace(place: BusinessPlace, workplace: Workplace): BusinessPlace {
        if (place.workplace == workplace) return place.copy(moreOpen = false)
        val page = if (reachable(workplace, place.page)) place.page else BusinessPage.Home
        return BusinessPlace(workplace, page, moreOpen = false)
    }

    fun home(snapshot: BooksSnapshot, nowMs: Long, zone: ZoneId): BusinessHome {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val walkIns = snapshot.walkIns.firstOrNull {
            Instant.ofEpochMilli(it.dayEpochMs).atZone(zone).toLocalDate() == today
        }?.count ?: 0
        val openOrders = snapshot.orders.count {
            it.status == OrderStatus.ORDERED || it.status == OrderStatus.IN_PRODUCTION
        }
        val tasks = snapshot.tasks.count {
            !it.done && Instant.ofEpochMilli(it.atEpochMs).atZone(zone).toLocalDate() == today
        }
        return BusinessHome(
            walkInsToday = walkIns,
            openOrders = openOrders,
            toCollect = owedToOwner(snapshot),
            tasksToday = tasks,
        )
    }
}

/** Labels the three Day Master screens draw. Tests read these so the words cannot drift. */
object DayMasterScreens {
    object Materials {
        const val title = "Daily Materials"
        const val subtitle = "Morning material run"
        const val add = "+ Add"
        const val share = "Share worker link"
        const val autoOrder = "Auto-order"
        const val heading = "TODAY'S REQUIRED MATERIALS"
        const val empty = "No requests yet. Share the worker link or tap Add."
        const val shareNote = "The worker link stays on this phone. I did not send it."
    }

    object Staff {
        const val title = "Workers & Payroll"
        const val add = "+ Add"
        const val unmarked = "unmarked"
        const val save = "Save worker"
        const val name = "Worker name"
        const val phone = "Phone"
        const val role = "Role"
        const val rate = "Rate"
        val roles = listOf("All") + ShopRole.entries.map { it.label }
        val pay = PayBasis.entries.map { it.label }
        fun active(count: Int) = "$count active staff"
    }

    object Network {
        const val title = "Network & Pricing"
        const val subtitle = "Buyers, suppliers & live price comparison"
        val tabs = listOf("Buyers", "Suppliers", "Compare")
        const val call = "Call"
        const val whatsApp = "WhatsApp"
        const val edit = "Edit"
        const val delete = "Delete"
        const val shop = "Shop name"
        const val person = "Person"
        const val phone = "Phone"
        const val product = "Product"
        const val price = "Price"
        const val save = "Save contact"
    }
}

data class ComparedPrice(
    val product: String,
    val offers: List<Pair<String, Long>>,
)

/** Turns a Business form into the same books action a voice phrase would save. */
object BusinessDesk {
    fun walkIns(groups: Int): BooksAction? =
        if (groups == 0) null else BooksAction.WalkIns(groups)

    fun order(
        customer: String,
        item: String,
        amount: String,
        advance: String,
        phone: String = "",
        notes: String = "",
        deliverEpochMs: Long? = null,
    ): BooksAction? =
        noteOrder(
            customer = customer,
            phone = phone,
            item = item,
            notes = notes,
            qty = "1",
            unit = "pcs",
            priority = "Medium",
            amount = amount,
            advance = advance,
            sketch = "",
            photos = emptyList(),
            deliverEpochMs = deliverEpochMs,
        )

    /** The Day Master “Note down order” form. The sketch stays in the books file on this phone. */
    fun noteOrder(
        customer: String,
        phone: String,
        item: String,
        notes: String,
        qty: String,
        unit: String,
        priority: String,
        amount: String,
        advance: String,
        sketch: String,
        photos: List<String>,
        deliverEpochMs: Long? = null,
    ): BooksAction? {
        val price = rupees(amount) ?: return null
        if (item.isBlank() || price <= 0) return null
        val count = qty.trim().toIntOrNull() ?: return null
        if (count < 1) return null
        val paid = if (advance.isBlank()) 0L else rupees(advance) ?: return null
        if (paid > price) return null
        val rank = priority.trim().ifBlank { "Medium" }
        if (rank !in setOf("Low", "Medium", "High")) return null
        return BooksAction.Order(
            customer = customer.trim(),
            item = item.trim(),
            amount = price,
            advance = paid,
            deliverEpochMs = deliverEpochMs,
            qty = count,
            unit = unit.trim().ifBlank { "pcs" },
            priority = rank,
            phone = phone.trim(),
            notes = notes.trim(),
            sketch = sketch.trim(),
            photos = photos.map { it.trim() }.filter { it.isNotEmpty() },
        )
    }

    fun bookForFactory(
        customer: String,
        item: String,
        amount: String,
        advance: String,
        phone: String = "",
        notes: String = "",
        deliverEpochMs: Long? = null,
    ): List<BooksAction> {
        val saved = order(customer, item, amount, advance, phone, notes, deliverEpochMs) ?: return emptyList()
        return listOf(saved, BooksAction.Production(item.trim(), ShopStage.DESIGN))
    }

    fun updateOrder(
        id: String,
        customer: String,
        item: String,
        amount: String,
        advance: String,
        phone: String = "",
        notes: String = "",
        deliverEpochMs: Long? = null,
        priority: String = "Medium",
    ): BooksAction? {
        val price = rupees(amount) ?: return null
        if (id.isBlank() || item.isBlank() || price <= 0) return null
        val paid = if (advance.isBlank()) 0L else rupees(advance) ?: return null
        if (paid > price) return null
        return BooksAction.UpdateOrder(
            id = id,
            customer = customer.trim(),
            item = item.trim(),
            amount = price,
            advance = paid,
            phone = phone.trim(),
            notes = notes.trim(),
            deliverEpochMs = deliverEpochMs,
            priority = priority.trim().ifBlank { "Medium" },
        )
    }

    fun parseDelivery(text: String, nowMs: Long, zone: ZoneId): Long? = dueDate(text, nowMs, zone)

    fun phoneDigits(phone: String): String = phone.filter { it.isDigit() }

    fun whatsAppLeadNote(customer: String, item: String, notes: String): String {
        val liked = item.trim().ifBlank { "your visit" }
        val extra = notes.trim()
        return buildString {
            append("Hi ${customer.trim().ifBlank { "there" }}, thanks for looking at $liked.")
            if (extra.isNotEmpty()) append(" $extra")
        }
    }

    fun wageShare(snapshot: BooksSnapshot, nowMs: Long, zone: ZoneId): String =
        wageWeekShareText(snapshot, nowMs, zone)

    fun gstText(snapshot: BooksSnapshot, customer: String, item: String): String? =
        gstBillText(snapshot, customer, item)

    fun adjustStock(snapshot: BooksSnapshot, item: String, delta: Double): BooksAction? {
        val stock = snapshot.materials.firstOrNull { namesMatch(it.item, item) } ?: return null
        val next = (stock.qty + delta).coerceAtLeast(0.0)
        return BooksAction.Material(stock.item, next, stock.unit, stock.supplier, stock.reorderLevel)
    }

    fun orderFilter(status: OrderStatus?): (com.kai.assistant.books.FurnitureOrder) -> Boolean = { order ->
        when (status) {
            null -> order.status != OrderStatus.CANCELLED
            OrderStatus.ORDERED -> order.status == OrderStatus.ORDERED || order.status == OrderStatus.QUOTE
            else -> order.status == status
        }
    }

    fun payment(customer: String, amount: String): BooksAction? {
        val rupees = rupees(amount) ?: return null
        if (customer.isBlank() || rupees <= 0) return null
        return BooksAction.Money(
            direction = MoneyDirection.IN,
            scope = MoneyScope.BUSINESS,
            amount = rupees,
            party = customer.trim(),
            note = "Payment from ${customer.trim()}",
        )
    }

    fun counterSale(
        item: String,
        amount: String,
        tender: Tender,
        customer: String = "",
        paid: Boolean = tender != Tender.CREDIT,
    ): BooksAction? {
        val rupees = rupees(amount) ?: return null
        if (item.isBlank() || rupees <= 0) return null
        return BooksAction.CounterSale(item.trim(), rupees, tender, paid, customer.trim())
    }

    fun quote(customer: String, item: String, amount: String): BooksAction? {
        val rupees = rupees(amount) ?: return null
        if (customer.isBlank() || item.isBlank() || rupees <= 0) return null
        return BooksAction.Quote(customer.trim(), item.trim(), rupees)
    }

    fun acceptQuote(customer: String, item: String): BooksAction? {
        if (customer.isBlank() || item.isBlank()) return null
        return BooksAction.AcceptQuote(customer.trim(), item.trim())
    }

    fun complaint(
        customer: String,
        issue: String,
        phone: String = "",
        address: String = "",
        priority: ComplaintPriority = ComplaintPriority.MEDIUM,
    ): BooksAction? {
        if (customer.isBlank() || issue.isBlank()) return null
        return BooksAction.Complaint(customer.trim(), issue.trim(), phone.trim(), address.trim(), priority)
    }

    fun task(title: String, kind: String, hour: Int, nowMs: Long, zone: ZoneId): BooksAction? {
        if (title.isBlank() || hour !in 0..23) return null
        val at = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            .atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
        return BooksAction.ShopTask(title.trim(), at, kind.ifBlank { "work" })
    }

    fun contact(role: TradeRole, name: String, product: String, price: String, unit: String): BooksAction? {
        val rupees = rupees(price) ?: return null
        if (name.isBlank() || product.isBlank() || rupees <= 0) return null
        return BooksAction.TradeContact(role, name.trim(), product.trim(), rupees, unit.trim())
    }

    fun network(
        role: TradeRole,
        shop: String,
        person: String,
        phone: String,
        lines: List<PriceLine>,
        id: String = "",
    ): BooksAction? {
        val priced = lines.filter { it.product.isNotBlank() && it.price > 0 }
        val personName = person.trim()
        if (personName.isBlank() || priced.isEmpty()) return null
        val first = priced.first()
        return BooksAction.TradeContact(
            role = role,
            name = personName,
            product = first.product,
            price = first.price,
            unit = first.unit,
            shop = shop.trim(),
            phone = phone.trim(),
            id = id,
            lines = priced,
        )
    }

    fun worker(name: String, phone: String, role: ShopRole, pay: PayBasis, rate: String): BooksAction? {
        val rupees = rupees(rate) ?: return null
        if (name.isBlank() || rupees <= 0) return null
        return BooksAction.SaveWorker(name.trim(), phone.trim(), role, pay, rupees)
    }

    fun autoOrder(): BooksAction = BooksAction.AutoOrder

    /** Role and the pieces they make. The stored rate stays off this line. */
    fun makes(snapshot: BooksSnapshot, name: String, role: ShopRole): String {
        val items = snapshot.pieces
            .filter { namesMatch(it.worker, name) }
            .map { it.item.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
        return (listOf(role.label) + items).distinct().joinToString(", ")
    }

    fun initial(name: String): String =
        name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"

    fun attendanceWord(snapshot: BooksSnapshot, worker: String, nowMs: Long, zone: ZoneId): String {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val mark = snapshot.attendance.firstOrNull { saved ->
            namesMatch(saved.worker, worker) &&
                Instant.ofEpochMilli(saved.dayEpochMs).atZone(zone).toLocalDate() == today
        }
        return when {
            mark == null -> DayMasterScreens.Staff.unmarked
            mark.present -> "present"
            else -> "absent"
        }
    }

    fun todayRequests(snapshot: BooksSnapshot, nowMs: Long, zone: ZoneId) =
        snapshot.purchaseOrders.filter {
            Instant.ofEpochMilli(it.atEpochMs).atZone(zone).toLocalDate() ==
                Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        }

    fun compare(contacts: List<TradeContact>): List<ComparedPrice> {
        val rows = contacts.filter { it.role == TradeRole.SUPPLIER }.flatMap { contact ->
            val lines = contact.lines.ifEmpty {
                listOf(PriceLine(contact.product, contact.price, contact.unit))
            }
            lines.filter { it.product.isNotBlank() && it.price > 0 }.map { line -> line to contact.name }
        }
        return rows.groupBy { namesMatchKey(it.first.product) }.map { (_, group) ->
            ComparedPrice(
                product = group.first().first.product,
                offers = group.map { it.second to it.first.price }.sortedBy { it.second },
            )
        }.sortedBy { it.product.lowercase() }
    }

    private fun namesMatchKey(product: String) = product.trim().lowercase()

    fun stock(item: String, qty: String, unit: String, supplier: String, reorder: String): BooksAction? {
        if (item.isBlank()) return null
        val quantity = qty.trim().toDoubleOrNull() ?: return null
        if (quantity < 0) return null
        val level = if (reorder.isBlank()) 0.0 else reorder.trim().toDoubleOrNull() ?: return null
        if (level < 0) return null
        return BooksAction.Material(item.trim(), quantity, unit.trim(), supplier.trim(), level)
    }

    fun materialRequest(lines: String): BooksAction? {
        if (lines.isBlank()) return null
        return BooksAction.PurchaseOrder(supplier = "", requestedBy = "Shop", lines = lines.trim())
    }

    fun production(item: String, stage: ShopStage, notes: String = ""): BooksAction? {
        if (item.isBlank()) return null
        return BooksAction.Production(item.trim(), stage, notes.trim())
    }

    fun attendance(worker: String, present: Boolean): BooksAction? {
        if (worker.isBlank()) return null
        return BooksAction.Attendance(worker.trim(), present)
    }

    fun salary(worker: String, amount: String): BooksAction? = wage(worker, amount, WageKind.SALARY)

    fun advance(worker: String, amount: String): BooksAction? = wage(worker, amount, WageKind.ADVANCE)

    fun catalogue(
        name: String,
        category: String,
        price: String,
        cost: String,
        size: String,
        qty: String = "",
        onFloor: Boolean = false,
        warrantyMonths: String = "",
    ): BooksAction? {
        val selling = rupees(price) ?: return null
        if (name.isBlank() || selling <= 0) return null
        val made = if (cost.isBlank()) 0L else rupees(cost) ?: return null
        val stock = if (qty.isBlank()) 0 else qty.trim().toIntOrNull() ?: return null
        val warranty = if (warrantyMonths.isBlank()) 0 else warrantyMonths.trim().toIntOrNull() ?: return null
        if (stock < 0 || warranty < 0) return null
        return BooksAction.Catalogue(
            name.trim(),
            category.trim(),
            selling,
            made,
            size.trim(),
            qty = stock,
            onFloor = onFloor,
            warrantyMonths = warranty,
        )
    }

    fun pieceWork(worker: String, item: String, count: String, rate: String): BooksAction? {
        val pieces = count.trim().toIntOrNull() ?: return null
        val each = rupees(rate) ?: return null
        if (worker.isBlank() || item.isBlank() || pieces < 1 || each <= 0) return null
        return BooksAction.PieceWork(worker.trim(), item.trim(), pieces, each)
    }

    fun moneyDue(party: String, who: DueParty, amount: String, due: String, nowMs: Long, zone: ZoneId): BooksAction? {
        val rupees = rupees(amount) ?: return null
        if (party.isBlank() || rupees <= 0) return null
        val whenDue = dueDate(due, nowMs, zone) ?: return null
        return BooksAction.MoneyOwed(party.trim(), who, rupees, whenDue)
    }

    fun shopSettings(name: String, phone: String, gstin: String, address: String): BooksAction? {
        if (name.isBlank()) return null
        return BooksAction.ShopProfile(name.trim(), phone.trim(), gstin.trim(), address.trim())
    }

    fun gst(customer: String, item: String): BooksAction? {
        if (customer.isBlank() || item.isBlank()) return null
        return BooksAction.GstBill(customer.trim(), item.trim())
    }

    fun nextStage(stage: ShopStage): ShopStage? =
        ShopStage.entries.getOrNull(stage.ordinal + 1)

    private fun wage(worker: String, amount: String, kind: WageKind): BooksAction? {
        val rupees = rupees(amount) ?: return null
        if (worker.isBlank() || rupees <= 0) return null
        return BooksAction.StaffWage(worker.trim(), rupees, kind)
    }

    private fun rupees(text: String): Long? =
        text.filter { it.isDigit() }.toLongOrNull()

    private fun dueDate(text: String, nowMs: Long, zone: ZoneId): Long? {
        val trimmed = text.trim()
        val iso = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})""").matchEntire(trimmed)
        val date = if (iso != null) {
            runCatching {
                LocalDate.of(iso.groupValues[1].toInt(), iso.groupValues[2].toInt(), iso.groupValues[3].toInt())
            }.getOrNull()
        } else {
            val day = trimmed.toIntOrNull() ?: return null
            if (day !in 1..31) return null
            val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            today.withDayOfMonth(day.coerceAtMost(today.lengthOfMonth()))
        } ?: return null
        return date.atStartOfDay(zone).toInstant().toEpochMilli()
    }
}
