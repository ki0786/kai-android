package com.kai.assistant.ui.daymaster

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Handyman
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.PointOfSale
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kai.assistant.books.BooksAction
import com.kai.assistant.books.BooksReminders
import com.kai.assistant.books.BooksSnapshot
import com.kai.assistant.books.BooksStore
import com.kai.assistant.books.OrderStatus
import com.kai.assistant.books.ShopStage
import com.kai.assistant.books.Tender
import com.kai.assistant.books.TradeRole
import com.kai.assistant.books.clockLabel
import com.kai.assistant.books.formatQty
import com.kai.assistant.books.formatRupees
import com.kai.assistant.books.orderBalance
import com.kai.assistant.daymaster.BusinessDesk
import com.kai.assistant.daymaster.BusinessPage
import com.kai.assistant.daymaster.BusinessPlace
import com.kai.assistant.daymaster.BusinessSection
import com.kai.assistant.daymaster.BusinessTab
import com.kai.assistant.daymaster.Workplace
import java.time.ZoneId

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BusinessScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { BooksStore.get(context) }
    val snapshot by store.books.collectAsStateWithLifecycle()
    var place by remember { mutableStateOf(BusinessPlace()) }
    var message by remember { mutableStateOf("") }
    var gstCustomer by remember { mutableStateOf("") }
    var gstItem by remember { mutableStateOf("") }
    val zone = remember { ZoneId.systemDefault() }
    val now = System.currentTimeMillis()

    fun save(action: BooksAction?) {
        if (action == null) {
            message = "Nothing was saved."
            return
        }
        val outcome = store.apply(action)
        BooksReminders.sync(context, outcome)
        message = outcome.spoken
    }

    fun saveAll(actions: List<BooksAction>) {
        if (actions.isEmpty()) {
            message = "Nothing was saved."
            return
        }
        var spoken = ""
        actions.forEach { action ->
            val outcome = store.apply(action)
            BooksReminders.sync(context, outcome)
            spoken = outcome.spoken
        }
        message = spoken
    }

    Scaffold(
        containerColor = DayMasterColors.Navy,
        topBar = {
            TopAppBar(
                title = { Text("Day Master") },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = DayMasterColors.Navy,
                    titleContentColor = DayMasterColors.Ink,
                    navigationIconContentColor = DayMasterColors.Ink,
                ),
                navigationIcon = {
                    IconButton(onClick = {
                        when {
                            place.moreOpen -> place = place.copy(moreOpen = false)
                            place.page == BusinessPage.NoteOrder -> {
                                val back = if (place.workplace == Workplace.Showroom) BusinessPage.Orders else BusinessPage.Home
                                place = BusinessSection.open(place, back)
                            }
                            else -> onBack()
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar(containerColor = DayMasterColors.NavyDeep) {
                BusinessSection.tabs(place.workplace).forEach { tab ->
                    val selected = if (place.moreOpen) {
                        tab == BusinessTab.More
                    } else {
                        BusinessSection.tabFor(place.workplace, place.page) == tab
                    }
                    NavigationBarItem(
                        selected = selected,
                        onClick = {
                            val page = BusinessSection.page(tab)
                            place = if (page == null) {
                                BusinessSection.openMore(place)
                            } else {
                                BusinessSection.open(place, page)
                            }
                        },
                        icon = { Icon(tab.icon(), contentDescription = tab.label) },
                        label = { Text(tab.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = DayMasterColors.NavyDeep,
                            selectedTextColor = DayMasterColors.Accent,
                            unselectedIconColor = DayMasterColors.Muted,
                            unselectedTextColor = DayMasterColors.Muted,
                            indicatorColor = DayMasterColors.Accent,
                        ),
                    )
                }
            }
        },
    ) { padding ->
        CompositionLocalProvider(LocalContentColor provides DayMasterColors.Ink) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DayMasterCard {
                Text("Workplace", color = DayMasterColors.Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DayMasterChip(
                        selected = place.workplace == Workplace.Showroom,
                        label = "Showroom",
                        onClick = { place = BusinessSection.switchWorkplace(place, Workplace.Showroom) },
                    )
                    DayMasterChip(
                        selected = place.workplace == Workplace.Factory,
                        label = "Factory",
                        onClick = { place = BusinessSection.switchWorkplace(place, Workplace.Factory) },
                    )
                }
            }
            if (message.isNotBlank()) {
                Text(message, style = MaterialTheme.typography.bodyMedium)
            }
            if (place.moreOpen) {
                Text("More", style = MaterialTheme.typography.titleLarge)
                BusinessSection.more(place.workplace).forEach { page ->
                    DayMasterCard {
                        TextButton(
                            onClick = { place = BusinessSection.open(place, page) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(page.title, color = DayMasterColors.Ink) }
                    }
                }
            } else {
                Text(place.page.title, style = MaterialTheme.typography.titleLarge)
                when (place.page) {
                    BusinessPage.Home -> HomePage(place.workplace, snapshot, now, zone) { page ->
                        place = BusinessSection.open(place, page)
                    }
                    BusinessPage.Floor -> FloorPage(snapshot, now, zone, ::save, ::saveAll)
                    BusinessPage.Orders -> OrdersPage(snapshot, ::save, onNote = {
                        place = BusinessSection.open(place, BusinessPage.NoteOrder)
                    }) { customer, item ->
                        gstCustomer = customer
                        gstItem = item
                        place = BusinessSection.open(place, BusinessPage.Gst)
                    }
                    BusinessPage.NoteOrder -> NoteOrderPage(::save)
                    BusinessPage.Counter -> CounterPage(snapshot, ::save)
                    BusinessPage.Quotes -> QuotesPage(snapshot, ::save)
                    BusinessPage.Complaints -> ComplaintsPage(snapshot, ::save)
                    BusinessPage.Tasks -> TasksPage(snapshot, now, zone, ::save)
                    BusinessPage.Contacts -> ContactsPage(snapshot, ::save)
                    BusinessPage.Make -> MakePage(snapshot, ::save)
                    BusinessPage.Materials -> MaterialsPage(snapshot, ::save)
                    BusinessPage.Staff -> StaffPage(snapshot, now, zone, ::save)
                    BusinessPage.Gst -> GstPage(gstCustomer, gstItem, onCustomer = { gstCustomer = it }, onItem = { gstItem = it }, save = ::save)
                    BusinessPage.Catalogue -> CataloguePage(snapshot, ::save)
                    BusinessPage.PieceRate -> PieceRatePage(snapshot, ::save)
                    BusinessPage.WageSummary -> WageSummaryPage(snapshot, now, zone)
                    BusinessPage.RawStock -> RawStockPage(snapshot, ::save)
                    BusinessPage.MoneyDue -> MoneyDuePage(snapshot, now, zone, ::save)
                    BusinessPage.ShopSettings -> ShopSettingsPage(snapshot, ::save)
                }
            }
        }
        }
    }
}

private fun BusinessTab.icon(): ImageVector = when (this) {
    BusinessTab.Home -> Icons.Outlined.Home
    BusinessTab.Floor -> Icons.Outlined.Groups
    BusinessTab.Orders -> Icons.AutoMirrored.Outlined.ReceiptLong
    BusinessTab.Counter -> Icons.Outlined.PointOfSale
    BusinessTab.Make -> Icons.Outlined.Handyman
    BusinessTab.Materials -> Icons.Outlined.Inventory2
    BusinessTab.Staff -> Icons.Outlined.People
    BusinessTab.More -> Icons.Outlined.MoreHoriz
}

@Composable
private fun HomePage(
    workplace: Workplace,
    snapshot: BooksSnapshot,
    now: Long,
    zone: ZoneId,
    open: (BusinessPage) -> Unit,
) {
    val home = BusinessSection.home(snapshot, now, zone)
    DayMasterCard {
        Text("Walk-ins today", color = DayMasterColors.Muted)
        Text("${home.walkInsToday}", style = MaterialTheme.typography.titleLarge)
        Text("Open orders", color = DayMasterColors.Muted)
        Text("${home.openOrders}", style = MaterialTheme.typography.titleLarge)
        Text("Still to collect", color = DayMasterColors.Muted)
        Text(formatRupees(home.toCollect), style = MaterialTheme.typography.titleLarge)
        Text("Tasks today", color = DayMasterColors.Muted)
        Text("${home.tasksToday}", style = MaterialTheme.typography.titleLarge)
    }
    Text("Open", style = MaterialTheme.typography.titleMedium)
    BusinessSection.shortcuts(workplace).forEach { page ->
        TextButton(onClick = { open(page) }) { Text(page.title) }
    }
    val pending = snapshot.orders.filter {
        it.status == OrderStatus.ORDERED || it.status == OrderStatus.IN_PRODUCTION
    }
    if (pending.isNotEmpty()) {
        Text("Pending orders", style = MaterialTheme.typography.titleMedium)
        pending.take(5).forEach { order ->
            Text("${order.customer} · ${order.item} · ${formatRupees(orderBalance(order.amount, order.advance))} left")
        }
    }
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val tasks = snapshot.tasks.filter {
        java.time.Instant.ofEpochMilli(it.atEpochMs).atZone(zone).toLocalDate() == today
    }
    if (tasks.isNotEmpty()) {
        Text("Today", style = MaterialTheme.typography.titleMedium)
        tasks.forEach { task ->
            Text("${clockLabel(task.atEpochMs, zone)} · ${task.title} · ${task.kind}")
        }
    }
}

@Composable
private fun FloorPage(
    snapshot: BooksSnapshot,
    now: Long,
    zone: ZoneId,
    save: (BooksAction?) -> Unit,
    saveAll: (List<BooksAction>) -> Unit,
) {
    val count = BusinessSection.home(snapshot, now, zone).walkInsToday
    Text("Today's walk-in groups: $count", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { save(BusinessDesk.walkIns(1)) }) { Text("Add one") }
        OutlinedButton(onClick = { save(BusinessDesk.walkIns(-1)) }, enabled = count > 0) { Text("Undo") }
    }
    var customer by remember { mutableStateOf("") }
    var item by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var advance by remember { mutableStateOf("") }
    NameField(customer, { customer = it }, "Customer")
    NameField(item, { item = it }, "What they liked")
    NameField(amount, { amount = it }, "Price")
    NameField(advance, { advance = it }, "Advance")
    Button(onClick = {
        save(BusinessDesk.order(customer, item, amount, advance))
    }) { Text("Save as order") }
    Button(onClick = {
        saveAll(BusinessDesk.bookForFactory(customer, item, amount, advance))
    }) { Text("Book and send to factory") }
}

@Composable
private fun OrdersPage(
    snapshot: BooksSnapshot,
    save: (BooksAction?) -> Unit,
    onNote: () -> Unit,
    openGst: (String, String) -> Unit,
) {
    var customer by remember { mutableStateOf("") }
    var item by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var advance by remember { mutableStateOf("") }
    var payCustomer by remember { mutableStateOf("") }
    var payAmount by remember { mutableStateOf("") }
    Button(onClick = onNote, modifier = Modifier.fillMaxWidth()) { Text("Note down order") }
    NameField(customer, { customer = it }, "Customer")
    NameField(item, { item = it }, "Item")
    NameField(amount, { amount = it }, "Price")
    NameField(advance, { advance = it }, "Advance")
    Button(onClick = { save(BusinessDesk.order(customer, item, amount, advance)) }) { Text("Save order") }
    Text("Record a payment", style = MaterialTheme.typography.titleMedium)
    NameField(payCustomer, { payCustomer = it }, "Customer")
    NameField(payAmount, { payAmount = it }, "Amount")
    Button(onClick = { save(BusinessDesk.payment(payCustomer, payAmount)) }) { Text("Save payment") }
    if (snapshot.orders.isEmpty()) {
        Text("No orders yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    snapshot.orders.asReversed().forEach { order ->
        Text("${order.customer} · ${order.item}", style = MaterialTheme.typography.titleMedium)
        Text(
            "${formatRupees(order.amount)} · advance ${formatRupees(order.advance)} · " +
                "balance ${formatRupees(orderBalance(order.amount, order.advance))} · ${order.status.label}",
        )
        Row {
            if (order.status != OrderStatus.PAID && order.status != OrderStatus.CANCELLED && order.status != OrderStatus.QUOTE) {
                val next = nextOrderStatus(order.status)
                if (next != null) {
                    TextButton(onClick = { save(BooksAction.SetOrderStatus(order.id, next)) }) { Text(next.label) }
                }
                TextButton(onClick = { save(BooksAction.SetOrderStatus(order.id, OrderStatus.PAID)) }) { Text("Mark paid") }
                TextButton(onClick = { save(BooksAction.SetOrderStatus(order.id, OrderStatus.CANCELLED)) }) { Text("Cancel") }
                TextButton(onClick = { openGst(order.customer, order.item) }) { Text("GST bill") }
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun CounterPage(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    var item by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var tender by remember { mutableStateOf(Tender.CASH) }
    NameField(item, { item = it }, "Item")
    NameField(amount, { amount = it }, "Amount")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Tender.entries.forEach { choice ->
            FilterChip(selected = tender == choice, onClick = { tender = choice }, label = { Text(choice.label) })
        }
    }
    Button(onClick = { save(BusinessDesk.counterSale(item, amount, tender)) }) { Text("Save sale") }
    Text("A counter sale is paid in full and is not an order.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    snapshot.sales.asReversed().take(12).forEach { sale ->
        Text("${sale.item} · ${formatRupees(sale.amount)} · ${sale.tender.label}")
    }
}

@Composable
private fun QuotesPage(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    var customer by remember { mutableStateOf("") }
    var item by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    NameField(customer, { customer = it }, "Customer")
    NameField(item, { item = it }, "Item")
    NameField(amount, { amount = it }, "Price")
    Button(onClick = { save(BusinessDesk.quote(customer, item, amount)) }) { Text("Save quote") }
    Text("A quote is not an order until you accept it.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    snapshot.orders.filter { it.status == OrderStatus.QUOTE }.asReversed().forEach { quote ->
        Text("${quote.customer} · ${quote.item} · ${formatRupees(quote.amount)}", style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = { save(BusinessDesk.acceptQuote(quote.customer, quote.item)) }) { Text("Accept") }
        HorizontalDivider()
    }
}

@Composable
private fun ComplaintsPage(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    var customer by remember { mutableStateOf("") }
    var issue by remember { mutableStateOf("") }
    NameField(customer, { customer = it }, "Customer")
    NameField(issue, { issue = it }, "Issue")
    Button(onClick = { save(BusinessDesk.complaint(customer, issue)) }) { Text("Save complaint") }
    snapshot.complaints.asReversed().take(12).forEach { row ->
        Text("${row.customer}: ${row.issue}")
    }
}

@Composable
private fun TasksPage(
    snapshot: BooksSnapshot,
    now: Long,
    zone: ZoneId,
    save: (BooksAction?) -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var hour by remember { mutableStateOf("17") }
    var kind by remember { mutableStateOf("work") }
    NameField(title, { title = it }, "Title")
    NameField(hour, { hour = it }, "Hour today, 0 to 23")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("work", "exercise", "break", "meeting", "personal").forEach { choice ->
            FilterChip(selected = kind == choice, onClick = { kind = choice }, label = { Text(choice) })
        }
    }
    Button(onClick = {
        save(BusinessDesk.task(title, kind, hour.toIntOrNull() ?: -1, now, zone))
    }) { Text("Save task") }
    snapshot.tasks.asReversed().take(12).forEach { task ->
        Text("${clockLabel(task.atEpochMs, zone)} · ${task.title} · ${task.kind}")
    }
}

@Composable
private fun ContactsPage(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    var role by remember { mutableStateOf(TradeRole.SUPPLIER) }
    var name by remember { mutableStateOf("") }
    var product by remember { mutableStateOf("") }
    var price by remember { mutableStateOf("") }
    var unit by remember { mutableStateOf("sheet") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TradeRole.entries.forEach { choice ->
            FilterChip(selected = role == choice, onClick = { role = choice }, label = { Text(choice.label) })
        }
    }
    NameField(name, { name = it }, "Name")
    NameField(product, { product = it }, "Product")
    NameField(price, { price = it }, "Price")
    NameField(unit, { unit = it }, "Unit")
    Button(onClick = { save(BusinessDesk.contact(role, name, product, price, unit)) }) { Text("Save contact") }
    snapshot.contacts.asReversed().take(12).forEach { contact ->
        val each = if (contact.unit.isBlank()) "" else " a ${contact.unit}"
        Text("${contact.role.label} ${contact.name} · ${contact.product} · ${formatRupees(contact.price)}$each")
    }
}

@Composable
private fun MakePage(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    var item by remember { mutableStateOf("") }
    var stage by remember { mutableStateOf(ShopStage.DESIGN) }
    NameField(item, { item = it }, "Job")
    ShopStage.entries.forEach { choice ->
        FilterChip(selected = stage == choice, onClick = { stage = choice }, label = { Text(choice.label) })
    }
    Button(onClick = { save(BusinessDesk.production(item, stage)) }) { Text("Save stage") }
    if (snapshot.production.isEmpty()) {
        Text("No jobs yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    snapshot.production.asReversed().forEach { job ->
        Text("${job.item} · ${job.stage.label}", style = MaterialTheme.typography.titleMedium)
        val next = BusinessDesk.nextStage(job.stage)
        if (next != null) {
            TextButton(onClick = { save(BusinessDesk.production(job.item, next)) }) { Text(next.label) }
        }
        HorizontalDivider()
    }
}

@Composable
private fun MaterialsPage(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    var item by remember { mutableStateOf("") }
    var qty by remember { mutableStateOf("") }
    var unit by remember { mutableStateOf("sheets") }
    var supplier by remember { mutableStateOf("") }
    var reorder by remember { mutableStateOf("0") }
    var request by remember { mutableStateOf("") }
    Text("Stock", style = MaterialTheme.typography.titleMedium)
    NameField(item, { item = it }, "Material")
    NameField(qty, { qty = it }, "Quantity")
    NameField(unit, { unit = it }, "Unit")
    NameField(supplier, { supplier = it }, "Supplier")
    NameField(reorder, { reorder = it }, "Reorder at")
    Button(onClick = { save(BusinessDesk.stock(item, qty, unit, supplier, reorder)) }) { Text("Save stock") }
    snapshot.materials.forEach { row ->
        Text("${row.item} · ${formatQty(row.qty)} ${row.unit} · ${row.supplier}")
    }
    Text("Ask for materials", style = MaterialTheme.typography.titleMedium)
    NameField(request, { request = it }, "What is needed")
    Text("No price is stored.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    Button(onClick = { save(BusinessDesk.materialRequest(request)) }) { Text("Save request") }
    snapshot.purchaseOrders.asReversed().take(8).forEach { order ->
        Text("${order.lines} · ${order.supplier}")
    }
}

@Composable
private fun StaffPage(
    snapshot: BooksSnapshot,
    now: Long,
    zone: ZoneId,
    save: (BooksAction?) -> Unit,
) {
    var worker by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    NameField(worker, { worker = it }, "Worker")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { save(BusinessDesk.attendance(worker, true)) }) { Text("Present") }
        OutlinedButton(onClick = { save(BusinessDesk.attendance(worker, false)) }) { Text("Absent") }
    }
    NameField(amount, { amount = it }, "Amount")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { save(BusinessDesk.salary(worker, amount)) }) { Text("Pay salary") }
        OutlinedButton(onClick = { save(BusinessDesk.advance(worker, amount)) }) { Text("Record advance") }
    }
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        .atStartOfDay(zone).toInstant().toEpochMilli()
    val marks = snapshot.attendance.filter { it.dayEpochMs == today }
    if (marks.isNotEmpty()) {
        Text("Today", style = MaterialTheme.typography.titleMedium)
        marks.forEach { mark ->
            Text("${mark.worker} · ${if (mark.present) "present" else "absent"}")
        }
    }
    snapshot.wages.asReversed().take(12).forEach { wage ->
        val kind = if (wage.kind == com.kai.assistant.books.WageKind.SALARY) "salary" else "advance"
        Text("${wage.worker} · $kind · ${formatRupees(wage.amount)}")
    }
}

@Composable
private fun GstPage(
    customer: String,
    item: String,
    onCustomer: (String) -> Unit,
    onItem: (String) -> Unit,
    save: (BooksAction?) -> Unit,
) {
    NameField(customer, onCustomer, "Customer")
    NameField(item, onItem, "Item")
    Button(onClick = { save(BusinessDesk.gst(customer, item)) }) { Text("Read GST bill") }
    Text(
        "The price is treated as 18% GST inclusive, split into CGST and SGST. Nothing is filed and no tax site is opened.",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun NameField(value: String, onChange: (String) -> Unit, label: String) {
    DayMasterField(value, onChange, label)
}

private fun nextOrderStatus(status: OrderStatus): OrderStatus? = when (status) {
    OrderStatus.ORDERED -> OrderStatus.IN_PRODUCTION
    OrderStatus.IN_PRODUCTION -> OrderStatus.DELIVERED
    OrderStatus.DELIVERED -> OrderStatus.PAID
    else -> null
}
