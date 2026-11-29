package com.kai.assistant.ui.daymaster

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kai.assistant.books.BooksAction
import com.kai.assistant.books.BooksSnapshot
import com.kai.assistant.books.DEAD_STOCK_MARKDOWN_PCT
import com.kai.assistant.books.DeskMath
import com.kai.assistant.books.DriveStatus
import com.kai.assistant.books.LeadStage
import com.kai.assistant.books.LocationKind
import com.kai.assistant.books.MarketplaceLabels
import com.kai.assistant.books.OrderStatus
import com.kai.assistant.books.OutboxKind
import com.kai.assistant.books.TradeRole
import com.kai.assistant.books.formatDueDate
import com.kai.assistant.books.formatRupees
import com.kai.assistant.books.isCustom
import com.kai.assistant.books.isDeadStock
import com.kai.assistant.books.needsPurchase
import com.kai.assistant.daymaster.BusinessPage
import com.kai.assistant.daymaster.DayMasterLinks
import java.time.ZoneId

enum class DeskSection(val label: String) {
    Brief("Morning brief"),
    Capture("Walk-in capture"),
    Closing("Floor closing"),
    FollowUps("Follow-ups"),
    Appointments("Appointments"),
    Customers("Customers 360"),
    Warranty("Warranty"),
    Outbox("WhatsApp outbox"),
    Lifecycle("Order lifecycle"),
    Custom("Custom / MTO"),
    Delivery("Delivery"),
    Driver("Driver run"),
    Vendor("Vendor messaging"),
    Finished("Finished goods"),
    DeadStock("Dead-stock radar"),
    Purchasing("Purchasing hints"),
    Display("Display"),
    Tasks("Desk tasks"),
    Profit("Profit snapshot"),
    Staff("Staff incentives"),
    Locations("Locations"),
    Activity("Activity log"),
    Reviews("Reviews draft"),
    Campaign("Festival campaign"),
    Marketplace("Marketplace"),
    Designer("Designer copy"),
    Dealers("Dealer network"),
    Numbers("Your numbers"),
    Settings("Showroom settings"),
}

@Composable
fun DeskPage(
    snapshot: BooksSnapshot,
    now: Long,
    zone: ZoneId,
    save: (BooksAction?) -> Unit,
    openPage: (BusinessPage) -> Unit,
) {
    var section by remember { mutableStateOf<DeskSection?>(null) }
    val current = section
    if (current == null) {
        Text("Showroom desk", fontWeight = FontWeight.SemiBold, color = DayMasterColors.Ink)
        Text("Saved on this phone. Nothing is filed and no money is sent.", color = DayMasterColors.Muted)
        DeskSection.entries.forEach { row ->
            DayMasterCard {
                TextButton(
                    onClick = { section = row },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(row.label, color = DayMasterColors.Ink) }
            }
        }
        return
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(current.label, fontWeight = FontWeight.SemiBold, color = DayMasterColors.Ink)
        TextButton(onClick = { section = null }) {
            Text("Desk menu", color = DayMasterColors.Accent)
        }
    }
    when (current) {
        DeskSection.Brief -> DeskBriefSection(snapshot, now, zone, openPage)
        DeskSection.Capture -> DeskCaptureSection(save)
        DeskSection.Closing -> DeskClosingSection(snapshot, save)
        DeskSection.FollowUps -> DeskFollowUpsSection(snapshot, save)
        DeskSection.Appointments -> DeskAppointmentsSection(snapshot, now, zone, save)
        DeskSection.Customers -> DeskCustomersSection(snapshot)
        DeskSection.Warranty -> DeskWarrantySection(snapshot, openPage)
        DeskSection.Outbox -> DeskOutboxSection(snapshot, zone)
        DeskSection.Lifecycle -> DeskLifecycleSection(snapshot, save, openPage)
        DeskSection.Custom -> DeskCustomSection(snapshot, openPage)
        DeskSection.Delivery -> DeskDeliverySection(snapshot, now, zone, save)
        DeskSection.Driver -> DeskDriverSection(snapshot, save)
        DeskSection.Vendor -> DeskVendorSection(snapshot, save)
        DeskSection.Finished -> DeskFinishedSection(snapshot, save)
        DeskSection.DeadStock -> DeskDeadStockSection(snapshot, now, save)
        DeskSection.Purchasing -> DeskPurchasingSection(snapshot, openPage)
        DeskSection.Display -> DeskDisplaySection(snapshot, save)
        DeskSection.Tasks -> DeskTasksSection(snapshot, zone, openPage)
        DeskSection.Profit -> DeskProfitSection(snapshot)
        DeskSection.Staff -> DeskStaffSection(snapshot, openPage)
        DeskSection.Locations -> DeskLocationsSection(snapshot, save)
        DeskSection.Activity -> DeskActivitySection(snapshot, zone)
        DeskSection.Reviews -> DeskReviewsSection(snapshot, save)
        DeskSection.Campaign -> DeskCampaignSection(snapshot, save)
        DeskSection.Marketplace -> DeskMarketplaceSection(openPage)
        DeskSection.Designer -> DeskDesignerSection(snapshot)
        DeskSection.Dealers -> DeskDealersSection(snapshot, save)
        DeskSection.Numbers -> DeskNumbersSection(snapshot, now, zone)
        DeskSection.Settings -> DeskSettingsSection(snapshot, save)
    }
}

@Composable
private fun DeskBriefSection(
    snapshot: BooksSnapshot,
    now: Long,
    zone: ZoneId,
    openPage: (BusinessPage) -> Unit,
) {
    val brief = DeskMath.morningBrief(snapshot, now, zone)
    DayMasterCard {
        Text("Walk-ins today: ${brief.walkInsToday}", color = DayMasterColors.Ink)
        Text("Leads captured: ${brief.leadsToday} (${brief.capturePct}%)", color = DayMasterColors.Ink)
        Text("Open orders: ${brief.openOrders}", color = DayMasterColors.Ink)
        Text("Money still open: ${formatRupees(brief.moneyDueOpen)}", color = DayMasterColors.Ink)
        Text("Reads the books. Saves nothing.", color = DayMasterColors.Muted)
        TextButton(onClick = { openPage(BusinessPage.Floor) }) {
            Text("Open Floor", color = DayMasterColors.Accent)
        }
        TextButton(onClick = { openPage(BusinessPage.MoneyDue) }) {
            Text("Open Money due", color = DayMasterColors.Accent)
        }
    }
}

@Composable
private fun DeskCaptureSection(save: (BooksAction?) -> Unit) {
    var customer by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var liked by remember { mutableStateOf("") }
    var budget by remember { mutableStateOf("") }
    var room by remember { mutableStateOf("") }
    var source by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    DayMasterCard {
        DayMasterField(customer, { customer = it }, "Customer")
        DayMasterField(phone, { phone = it }, "Phone")
        DayMasterField(liked, { liked = it }, "Liked pieces")
        DayMasterField(budget, { budget = it }, "Budget")
        DayMasterField(room, { room = it }, "Room")
        DayMasterField(source, { source = it }, "Source")
        DayMasterField(notes, { notes = it }, "Notes")
        DayMasterButton("Save lead", DayMasterColors.Accent, onClick = {
            if (customer.isBlank()) return@DayMasterButton
            val rupees = budget.filter { it.isDigit() }.toLongOrNull() ?: 0L
            save(
                BooksAction.SaveLead(
                    customer = customer,
                    phone = phone,
                    liked = liked,
                    budget = rupees,
                    room = room,
                    source = source,
                    notes = notes,
                ),
            )
            customer = ""
            phone = ""
            liked = ""
            budget = ""
            room = ""
            source = ""
            notes = ""
        })
    }
}

@Composable
private fun DeskClosingSection(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    val context = LocalContext.current
    val open = snapshot.leads.filter { it.stage == LeadStage.NEW || it.stage == LeadStage.FOLLOW_UP }
    if (open.isEmpty()) {
        DayMasterCard { Text("No open leads to close.", color = DayMasterColors.Muted) }
    }
    open.asReversed().forEach { lead ->
        DayMasterCard {
            Text(lead.customer, color = DayMasterColors.Ink)
            Text(lead.liked.ifBlank { lead.notes.ifBlank { "No note" } }, color = DayMasterColors.Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { save(BooksAction.SetLeadStage(lead.id, LeadStage.FOLLOW_UP)) }) {
                    Text("Follow-up", color = DayMasterColors.Accent)
                }
                TextButton(onClick = { save(BooksAction.SetLeadStage(lead.id, LeadStage.DORMANT)) }) {
                    Text("Dormant", color = DayMasterColors.Accent)
                }
            }
            if (lead.phone.isNotBlank()) {
                TextButton(onClick = {
                    val body = "Hello ${lead.customer}, following up from the showroom about ${lead.liked.ifBlank { "your visit" }}."
                    DayMasterLinks.whatsApp(context, lead.phone, body)
                    save(BooksAction.LogOutbox(OutboxKind.LEAD, lead.customer, lead.phone, body, leadId = lead.id))
                }) { Text("WhatsApp script", color = DayMasterColors.Gold) }
            }
        }
    }
}

@Composable
private fun DeskFollowUpsSection(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    if (snapshot.leads.isEmpty()) {
        DayMasterCard { Text("No leads saved yet.", color = DayMasterColors.Muted) }
    }
    snapshot.leads.asReversed().forEach { lead ->
        DayMasterCard {
            Text("${lead.customer} · ${lead.stage.label}", color = DayMasterColors.Ink)
            Text(lead.phone.ifBlank { "No phone" }, color = DayMasterColors.Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                LeadStage.entries.forEach { stage ->
                    DayMasterChip(selected = lead.stage == stage, label = stage.label) {
                        save(BooksAction.SetLeadStage(lead.id, stage))
                    }
                }
            }
            TextButton(onClick = { save(BooksAction.DeleteLead(lead.id)) }) {
                Text("Delete", color = DayMasterColors.Accent)
            }
        }
    }
}

@Composable
private fun DeskAppointmentsSection(
    snapshot: BooksSnapshot,
    now: Long,
    zone: ZoneId,
    save: (BooksAction?) -> Unit,
) {
    var customer by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var day by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    DayMasterCard {
        DayMasterField(customer, { customer = it }, "Customer")
        DayMasterField(phone, { phone = it }, "Phone")
        DayMasterField(day, { day = it }, "Day (YYYY-MM-DD or day number)")
        DayMasterField(note, { note = it }, "Note")
        DayMasterButton("Save visit", DayMasterColors.Accent, onClick = {
            val at = DeskMath.parseVisitDay(day, now, zone) ?: return@DayMasterButton
            save(BooksAction.SaveVisit(customer, phone, at, note))
            customer = ""
            phone = ""
            day = ""
            note = ""
        })
    }
    snapshot.visits.asReversed().forEach { visit ->
        DayMasterCard {
            Text(visit.customer, color = DayMasterColors.Ink)
            Text(
                "${formatDueDate(visit.atEpochMs, zone)} · ${if (visit.done) "done" else "open"}",
                color = DayMasterColors.Muted,
            )
            if (!visit.done) {
                TextButton(onClick = { save(BooksAction.CompleteVisit(visit.id)) }) {
                    Text("Mark done", color = DayMasterColors.Accent)
                }
            }
            TextButton(onClick = { save(BooksAction.DeleteVisit(visit.id)) }) {
                Text("Delete", color = DayMasterColors.Accent)
            }
        }
    }
}

@Composable
private fun DeskCustomersSection(snapshot: BooksSnapshot) {
    val rows = DeskMath.customers360(snapshot)
    if (rows.isEmpty()) {
        DayMasterCard { Text("No customers yet from orders or leads.", color = DayMasterColors.Muted) }
    }
    rows.forEach { row ->
        DayMasterCard {
            Text(row.name, color = DayMasterColors.Ink)
            Text(
                "${row.phone.ifBlank { "No phone" }} · spend ${formatRupees(row.spend)}" +
                    (if (row.leadStage.isBlank()) "" else " · ${row.leadStage}"),
                color = DayMasterColors.Muted,
            )
        }
    }
}

@Composable
private fun DeskWarrantySection(snapshot: BooksSnapshot, openPage: (BusinessPage) -> Unit) {
    val rows = DeskMath.warrantyRows(snapshot)
    if (rows.isEmpty()) {
        DayMasterCard { Text("No open complaints.", color = DayMasterColors.Muted) }
    }
    rows.forEach { (complaint, months) ->
        DayMasterCard {
            Text(complaint.customer, color = DayMasterColors.Ink)
            Text(complaint.issue, color = DayMasterColors.Muted)
            Text(
                if (months > 0) "Catalogue warranty hint: $months months" else "No catalogue warranty length",
                color = DayMasterColors.Gold,
            )
        }
    }
    TextButton(onClick = { openPage(BusinessPage.Complaints) }) {
        Text("Open After-sales", color = DayMasterColors.Accent)
    }
}

@Composable
private fun DeskOutboxSection(snapshot: BooksSnapshot, zone: ZoneId) {
    if (snapshot.outbox.isEmpty()) {
        DayMasterCard { Text("No WhatsApp messages logged yet.", color = DayMasterColors.Muted) }
    }
    snapshot.outbox.asReversed().take(40).forEach { row ->
        DayMasterCard {
            Text("${row.kind.label} · ${row.toName.ifBlank { row.toPhone }}", color = DayMasterColors.Ink)
            Text(row.body, color = DayMasterColors.Muted)
            Text(formatDueDate(row.atEpochMs, zone), color = DayMasterColors.Muted)
        }
    }
    Text("Read only. Opening WhatsApp from other desk rows appends here.", color = DayMasterColors.Muted)
}

@Composable
private fun DeskLifecycleSection(
    snapshot: BooksSnapshot,
    save: (BooksAction?) -> Unit,
    openPage: (BusinessPage) -> Unit,
) {
    OrderStatus.entries.forEach { status ->
        val rows = snapshot.orders.filter { it.status == status }
        if (rows.isEmpty()) return@forEach
        Text(status.name, color = DayMasterColors.Muted, fontWeight = FontWeight.SemiBold)
        rows.forEach { order ->
            DayMasterCard {
                Text("${order.customer} · ${order.item}", color = DayMasterColors.Ink)
                Text(formatRupees(order.amount), color = DayMasterColors.Muted)
                if (order.status != OrderStatus.DELIVERED && order.status != OrderStatus.PAID &&
                    order.status != OrderStatus.CANCELLED
                ) {
                    TextButton(onClick = {
                        save(BooksAction.Production(order.item, com.kai.assistant.books.ShopStage.DESIGN, "From desk"))
                        save(BooksAction.SetOrderStatus(order.id, OrderStatus.IN_PRODUCTION))
                    }) { Text("Send to factory", color = DayMasterColors.Accent) }
                }
            }
        }
    }
    TextButton(onClick = { openPage(BusinessPage.Make) }) {
        Text("Open Make", color = DayMasterColors.Accent)
    }
}

@Composable
private fun DeskCustomSection(snapshot: BooksSnapshot, openPage: (BusinessPage) -> Unit) {
    val rows = snapshot.orders.filter { it.isCustom() }
    if (rows.isEmpty()) {
        DayMasterCard { Text("No custom / made-to-order notes yet.", color = DayMasterColors.Muted) }
    }
    rows.forEach { order ->
        DayMasterCard {
            Text("${order.customer} · ${order.item}", color = DayMasterColors.Ink)
            Text(order.notes.ifBlank { order.status.name }, color = DayMasterColors.Muted)
        }
    }
    TextButton(onClick = { openPage(BusinessPage.Make) }) {
        Text("Open Make", color = DayMasterColors.Accent)
    }
}

@Composable
private fun DeskDeliverySection(
    snapshot: BooksSnapshot,
    now: Long,
    zone: ZoneId,
    save: (BooksAction?) -> Unit,
) {
    val open = snapshot.orders.filter {
        it.status != OrderStatus.DELIVERED && it.status != OrderStatus.PAID
    }
    if (open.isEmpty()) {
        DayMasterCard { Text("No open orders for delivery.", color = DayMasterColors.Muted) }
    }
    open.forEach { order ->
        var day by remember(order.id) {
            mutableStateOf(order.deliverEpochMs?.let { formatDueDate(it, zone) }.orEmpty())
        }
        var slot by remember(order.id) { mutableStateOf(order.deliverSlot) }
        DayMasterCard {
            Text("${order.customer} · ${order.item}", color = DayMasterColors.Ink)
            DayMasterField(day, { day = it }, "Delivery day")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("AM", "PM", "EVE").forEach { label ->
                    DayMasterChip(selected = slot.equals(label, true), label = label) { slot = label }
                }
            }
            DayMasterButton("Save delivery", DayMasterColors.Accent, onClick = {
                val at = DeskMath.parseVisitDay(day, now, zone)
                save(BooksAction.SetOrderDelivery(order.id, at, slot))
            })
        }
    }
}

@Composable
private fun DeskDriverSection(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    val rows = snapshot.orders.filter {
        it.status != OrderStatus.QUOTE && it.deliverEpochMs != null
    }
    if (rows.isEmpty()) {
        DayMasterCard { Text("No deliveries scheduled yet.", color = DayMasterColors.Muted) }
    }
    rows.forEach { order ->
        DayMasterCard {
            Text("${order.customer} · ${order.item}", color = DayMasterColors.Ink)
            Text(order.driveStatus?.label ?: "Not on a run", color = DayMasterColors.Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                DriveStatus.entries.forEach { status ->
                    DayMasterChip(selected = order.driveStatus == status, label = status.label) {
                        save(BooksAction.SetDriveStatus(order.id, status))
                    }
                }
            }
        }
    }
}

@Composable
private fun DeskVendorSection(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    val context = LocalContext.current
    val suppliers = snapshot.contacts.filter { it.role == TradeRole.SUPPLIER }
    if (suppliers.isEmpty()) {
        DayMasterCard { Text("No suppliers in Network & Pricing yet.", color = DayMasterColors.Muted) }
    }
    suppliers.forEach { contact ->
        DayMasterCard {
            Text(contact.name, color = DayMasterColors.Ink)
            Text(contact.phone.ifBlank { "No phone" }, color = DayMasterColors.Muted)
            if (contact.phone.isNotBlank()) {
                TextButton(onClick = {
                    val body = "Hello ${contact.name}, checking materials from the showroom desk."
                    DayMasterLinks.whatsApp(context, contact.phone, body)
                    save(BooksAction.LogOutbox(OutboxKind.VENDOR, contact.name, contact.phone, body))
                }) { Text("WhatsApp vendor", color = DayMasterColors.Gold) }
            }
        }
    }
}

@Composable
private fun DeskFinishedSection(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    if (snapshot.catalogue.isEmpty()) {
        DayMasterCard { Text("Add pieces in Catalogue first.", color = DayMasterColors.Muted) }
    }
    snapshot.catalogue.forEach { piece ->
        DayMasterCard {
            Text("${piece.name} · qty ${piece.qty}", color = DayMasterColors.Ink)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { save(BooksAction.AdjustCatalogueQty(piece.id, -1)) }) {
                    Text("-1", color = DayMasterColors.Accent)
                }
                TextButton(onClick = { save(BooksAction.AdjustCatalogueQty(piece.id, 1)) }) {
                    Text("+1", color = DayMasterColors.Accent)
                }
            }
        }
    }
}

@Composable
private fun DeskDeadStockSection(snapshot: BooksSnapshot, now: Long, save: (BooksAction?) -> Unit) {
    val rows = snapshot.catalogue.filter { it.isDeadStock(now) }
    if (rows.isEmpty()) {
        DayMasterCard { Text("No pieces older than 120 days.", color = DayMasterColors.Muted) }
    }
    rows.forEach { piece ->
        DayMasterCard {
            Text("${piece.name} · ${formatRupees(piece.price)}", color = DayMasterColors.Ink)
            DayMasterButton("Markdown ${DEAD_STOCK_MARKDOWN_PCT}%", DayMasterColors.Gold, onClick = {
                save(BooksAction.MarkdownCatalogue(piece.id, DEAD_STOCK_MARKDOWN_PCT))
            })
        }
    }
}

@Composable
private fun DeskPurchasingSection(snapshot: BooksSnapshot, openPage: (BusinessPage) -> Unit) {
    val rows = snapshot.catalogue.filter { it.needsPurchase() }
    if (rows.isEmpty()) {
        DayMasterCard { Text("No low finished-goods hints.", color = DayMasterColors.Muted) }
    }
    rows.forEach { piece ->
        DayMasterCard {
            Text("${piece.name} · qty ${piece.qty}", color = DayMasterColors.Ink)
        }
    }
    TextButton(onClick = { openPage(BusinessPage.Materials) }) {
        Text("Open Morning materials", color = DayMasterColors.Accent)
    }
}

@Composable
private fun DeskDisplaySection(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    if (snapshot.catalogue.isEmpty()) {
        DayMasterCard { Text("No catalogue pieces yet.", color = DayMasterColors.Muted) }
    }
    snapshot.catalogue.forEach { piece ->
        DayMasterCard {
            Text(piece.name, color = DayMasterColors.Ink)
            DayMasterChip(selected = piece.onFloor, label = if (piece.onFloor) "On floor" else "Off floor") {
                save(BooksAction.SetCatalogueOnFloor(piece.id, !piece.onFloor))
            }
        }
    }
}

@Composable
private fun DeskTasksSection(snapshot: BooksSnapshot, zone: ZoneId, openPage: (BusinessPage) -> Unit) {
    val open = snapshot.tasks.filterNot { it.done }
    if (open.isEmpty()) {
        DayMasterCard { Text("No open tasks.", color = DayMasterColors.Muted) }
    }
    open.forEach { task ->
        DayMasterCard {
            Text(task.title, color = DayMasterColors.Ink)
            Text("${task.kind} · ${formatDueDate(task.atEpochMs, zone)}", color = DayMasterColors.Muted)
        }
    }
    TextButton(onClick = { openPage(BusinessPage.Tasks) }) {
        Text("Open Today's tasks", color = DayMasterColors.Accent)
    }
}

@Composable
private fun DeskProfitSection(snapshot: BooksSnapshot) {
    val profit = DeskMath.profit(snapshot)
    DayMasterCard {
        Text("Billed: ${formatRupees(profit.billed)}", color = DayMasterColors.Ink)
        Text("Collected: ${formatRupees(profit.collected)}", color = DayMasterColors.Ink)
        Text("Catalogue cost match: ${formatRupees(profit.catalogueCost)}", color = DayMasterColors.Ink)
        Text("Reads the books. Saves nothing.", color = DayMasterColors.Muted)
    }
}

@Composable
private fun DeskStaffSection(snapshot: BooksSnapshot, openPage: (BusinessPage) -> Unit) {
    DayMasterCard {
        Text("Active workers: ${snapshot.workers.size}", color = DayMasterColors.Ink)
        snapshot.workers.take(12).forEach { worker ->
            Text("${worker.name} · ${worker.role.label}", color = DayMasterColors.Muted)
        }
        Text("Incentives stay on Staff. Saves nothing here.", color = DayMasterColors.Muted)
        TextButton(onClick = { openPage(BusinessPage.Staff) }) {
            Text("Open Staff", color = DayMasterColors.Accent)
        }
    }
}

@Composable
private fun DeskLocationsSection(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(LocationKind.SHOWROOM) }
    DayMasterCard {
        DayMasterField(name, { name = it }, "Name")
        DayMasterField(address, { address = it }, "Address")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LocationKind.entries.forEach { option ->
                DayMasterChip(selected = kind == option, label = option.label) { kind = option }
            }
        }
        DayMasterButton("Save location", DayMasterColors.Accent, onClick = {
            save(BooksAction.SaveLocation(name, kind, address))
            name = ""
            address = ""
        })
    }
    snapshot.locations.forEach { location ->
        DayMasterCard {
            Text("${location.kind.label}: ${location.name}", color = DayMasterColors.Ink)
            Text(location.address.ifBlank { "No address" }, color = DayMasterColors.Muted)
            TextButton(onClick = { save(BooksAction.DeleteLocation(location.id)) }) {
                Text("Delete", color = DayMasterColors.Accent)
            }
        }
    }
}

@Composable
private fun DeskActivitySection(snapshot: BooksSnapshot, zone: ZoneId) {
    if (snapshot.activity.isEmpty()) {
        DayMasterCard { Text("No desk activity yet.", color = DayMasterColors.Muted) }
    }
    snapshot.activity.asReversed().take(40).forEach { row ->
        DayMasterCard {
            Text(row.text, color = DayMasterColors.Ink)
            Text(
                "${row.section.ifBlank { "desk" }} · ${formatDueDate(row.atEpochMs, zone)}",
                color = DayMasterColors.Muted,
            )
        }
    }
}

@Composable
private fun DeskReviewsSection(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    var customer by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    DayMasterCard {
        DayMasterField(customer, { customer = it }, "Customer")
        DayMasterField(text, { text = it }, "Review draft")
        DayMasterButton("Save draft", DayMasterColors.Accent, onClick = {
            save(BooksAction.SaveReview(customer, text))
            customer = ""
            text = ""
        })
        Text("Does not publish a site or post to Google.", color = DayMasterColors.Muted)
    }
    snapshot.reviews.asReversed().forEach { review ->
        DayMasterCard {
            Text(review.customer.ifBlank { "Customer" }, color = DayMasterColors.Ink)
            Text(review.text, color = DayMasterColors.Muted)
            Text(if (review.posted) "Marked posted" else "Draft", color = DayMasterColors.Gold)
            if (!review.posted) {
                TextButton(onClick = { save(BooksAction.MarkReviewPosted(review.id)) }) {
                    Text("Mark posted", color = DayMasterColors.Accent)
                }
            }
            TextButton(onClick = { save(BooksAction.DeleteReview(review.id)) }) {
                Text("Delete", color = DayMasterColors.Accent)
            }
        }
    }
}

@Composable
private fun DeskCampaignSection(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    val context = LocalContext.current
    var title by remember { mutableStateOf("") }
    var offer by remember { mutableStateOf("") }
    DayMasterCard {
        DayMasterField(title, { title = it }, "Title")
        DayMasterField(offer, { offer = it }, "Offer")
        DayMasterButton("Save campaign", DayMasterColors.Accent, onClick = {
            save(BooksAction.SaveCampaign(title, offer))
            title = ""
            offer = ""
        })
    }
    snapshot.campaigns.asReversed().forEach { campaign ->
        DayMasterCard {
            Text(campaign.title, color = DayMasterColors.Ink)
            Text(campaign.offer, color = DayMasterColors.Muted)
            TextButton(onClick = {
                val targets = DeskMath.campaignTargets(snapshot)
                targets.forEach { lead ->
                    if (lead.phone.isBlank()) return@forEach
                    val body = "${campaign.title}: ${campaign.offer}"
                    DayMasterLinks.whatsApp(context, lead.phone, body)
                    save(
                        BooksAction.LogOutbox(
                            OutboxKind.CAMPAIGN,
                            lead.customer,
                            lead.phone,
                            body,
                            leadId = lead.id,
                        ),
                    )
                }
            }) { Text("WhatsApp targets", color = DayMasterColors.Gold) }
            TextButton(onClick = { save(BooksAction.DeleteCampaign(campaign.id)) }) {
                Text("Delete", color = DayMasterColors.Accent)
            }
        }
    }
}

@Composable
private fun DeskMarketplaceSection(openPage: (BusinessPage) -> Unit) {
    MarketplaceLabels.rows.forEach { (name, status) ->
        DayMasterCard {
            Text(name, color = DayMasterColors.Ink)
            Text(status, color = DayMasterColors.Muted)
            if (name.startsWith("WhatsApp")) {
                TextButton(onClick = { openPage(BusinessPage.Catalogue) }) {
                    Text("Open Catalogue", color = DayMasterColors.Accent)
                }
            }
        }
    }
}

@Composable
private fun DeskDesignerSection(snapshot: BooksSnapshot) {
    val context = LocalContext.current
    val copy = DeskMath.designerCopy(snapshot)
    DayMasterCard {
        Text(copy, color = DayMasterColors.Ink)
        TextButton(onClick = { DayMasterLinks.shareText(context, "Catalogue", copy) }) {
            Text("Share catalogue text", color = DayMasterColors.Accent)
        }
    }
}

@Composable
private fun DeskDealersSection(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var city by remember { mutableStateOf("") }
    DayMasterCard {
        DayMasterField(name, { name = it }, "Dealer")
        DayMasterField(phone, { phone = it }, "Phone")
        DayMasterField(city, { city = it }, "City")
        DayMasterButton("Save dealer", DayMasterColors.Accent, onClick = {
            save(BooksAction.SaveDealer(name, phone, city))
            name = ""
            phone = ""
            city = ""
        })
    }
    snapshot.dealers.forEach { dealer ->
        DayMasterCard {
            Text(dealer.name, color = DayMasterColors.Ink)
            Text("${dealer.city.ifBlank { "No city" }} · ${dealer.phone.ifBlank { "No phone" }}", color = DayMasterColors.Muted)
            TextButton(onClick = { save(BooksAction.DeleteDealer(dealer.id)) }) {
                Text("Delete", color = DayMasterColors.Accent)
            }
        }
    }
}

@Composable
private fun DeskNumbersSection(snapshot: BooksSnapshot, now: Long, zone: ZoneId) {
    val numbers = DeskMath.yourNumbers(snapshot, now, zone)
    DayMasterCard {
        Text("Capture today: ${numbers.capturePct}%", color = DayMasterColors.Ink)
        Text("Leads marked won: ${numbers.wonLeads}", color = DayMasterColors.Ink)
        Text("Reads the books. Saves nothing.", color = DayMasterColors.Muted)
    }
}

@Composable
private fun DeskSettingsSection(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    var shopName by remember { mutableStateOf(snapshot.desk.shopName) }
    var gstin by remember { mutableStateOf(snapshot.desk.gstin) }
    var state by remember { mutableStateOf(snapshot.desk.state) }
    var discount by remember { mutableStateOf(snapshot.desk.discountLimitPct.toString()) }
    var target by remember { mutableStateOf(if (snapshot.desk.captureTarget == 0) "" else snapshot.desk.captureTarget.toString()) }
    DayMasterCard {
        DayMasterField(shopName, { shopName = it }, "Shop name")
        DayMasterField(gstin, { gstin = it }, "GSTIN")
        DayMasterField(state, { state = it }, "State")
        DayMasterField(discount, { discount = it }, "Discount limit %")
        DayMasterField(target, { target = it }, "Capture target")
        DayMasterButton("Save desk settings", DayMasterColors.Accent, onClick = {
            val pct = discount.trim().toIntOrNull() ?: return@DayMasterButton
            val goal = if (target.isBlank()) 0 else target.trim().toIntOrNull() ?: return@DayMasterButton
            save(BooksAction.DeskProfile(shopName, gstin, state, pct, goal))
        })
        Text("Not the same record as Shop settings.", color = DayMasterColors.Muted)
    }
}
