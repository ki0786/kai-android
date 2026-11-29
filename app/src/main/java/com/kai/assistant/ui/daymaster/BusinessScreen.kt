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
import androidx.compose.runtime.LaunchedEffect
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
import com.kai.assistant.books.ComplaintPriority
import com.kai.assistant.books.FurnitureOrder
import com.kai.assistant.books.OrderStatus
import com.kai.assistant.books.ShopStage
import com.kai.assistant.books.Tender
import com.kai.assistant.books.clockLabel
import com.kai.assistant.books.formatDueDate
import com.kai.assistant.books.formatRupees
import com.kai.assistant.books.gstBillText
import com.kai.assistant.books.orderBalance
import com.kai.assistant.daymaster.BusinessDesk
import com.kai.assistant.daymaster.BusinessPage
import com.kai.assistant.daymaster.BusinessPlace
import com.kai.assistant.daymaster.BusinessSection
import com.kai.assistant.daymaster.BusinessTab
import com.kai.assistant.daymaster.DayMasterLinks
import com.kai.assistant.daymaster.Workplace
import java.time.ZoneId

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BusinessScreen(onBack: () -> Unit, openMoneyDue: Boolean = false) {
    val context = LocalContext.current
    val store = remember { BooksStore.get(context) }
    val snapshot by store.books.collectAsStateWithLifecycle()
    var place by remember {
        mutableStateOf(
            if (openMoneyDue) {
                BusinessSection.open(BusinessPlace(), BusinessPage.MoneyDue)
            } else {
                BusinessPlace()
            },
        )
    }
    var message by remember { mutableStateOf("") }
    var gstCustomer by remember { mutableStateOf("") }
    var gstItem by remember { mutableStateOf("") }
    val zone = remember { ZoneId.systemDefault() }
    val now = System.currentTimeMillis()

    LaunchedEffect(openMoneyDue) {
        if (openMoneyDue) {
            place = BusinessSection.open(place, BusinessPage.MoneyDue)
        }
    }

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
                    BusinessPage.Orders -> OrdersPage(
                        snapshot = snapshot,
                        now = now,
                        zone = zone,
                        save = ::save,
                        onNote = { place = BusinessSection.open(place, BusinessPage.NoteOrder) },
                        openGst = { customer, item ->
                            gstCustomer = customer
                            gstItem = item
                            place = BusinessSection.open(place, BusinessPage.Gst)
                        },
                    )
                    BusinessPage.NoteOrder -> NoteOrderPage(::save, now, zone)
                    BusinessPage.Counter -> CounterPage(snapshot, ::save)
                    BusinessPage.Quotes -> QuotesPage(snapshot, ::save)
                    BusinessPage.Complaints -> ComplaintsPage(snapshot, ::save)
                    BusinessPage.Tasks -> TasksPage(snapshot, now, zone, ::save)
                    BusinessPage.Contacts -> NetworkPricingPage(snapshot, ::save)
                    BusinessPage.Make -> MakePage(snapshot, ::save)
                    BusinessPage.Materials -> DailyMaterialsPage(snapshot, now, zone, ::save) { note ->
                        message = note
                    }
                    BusinessPage.Staff -> WorkersPayrollPage(snapshot, now, zone, ::save)
                    BusinessPage.Gst -> GstPage(
                        customer = gstCustomer,
                        item = gstItem,
                        onCustomer = { gstCustomer = it },
                        onItem = { gstItem = it },
                        snapshot = snapshot,
                        save = ::save,
                    )
                    BusinessPage.Catalogue -> CataloguePage(snapshot, ::save)
                    BusinessPage.Desk -> DeskPage(
                        snapshot = snapshot,
                        now = now,
                        zone = zone,
                        save = ::save,
                        openPage = { page -> place = BusinessSection.open(place, page) },
                    )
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
        TextButton(onClick = { open(BusinessPage.Floor) }) {
            Column {
                Text("Walk-ins today", color = DayMasterColors.Muted)
                Text("${home.walkInsToday}", style = MaterialTheme.typography.titleLarge, color = DayMasterColors.Ink)
            }
        }
        TextButton(onClick = { open(BusinessPage.Orders) }) {
            Column {
                Text("Open orders", color = DayMasterColors.Muted)
                Text("${home.openOrders}", style = MaterialTheme.typography.titleLarge, color = DayMasterColors.Ink)
            }
        }
        TextButton(onClick = { open(BusinessPage.MoneyDue) }) {
            Column {
                Text("Still to collect", color = DayMasterColors.Muted)
                Text(formatRupees(home.toCollect), style = MaterialTheme.typography.titleLarge, color = DayMasterColors.Ink)
            }
        }
        TextButton(onClick = { open(BusinessPage.Tasks) }) {
            Column {
                Text("Tasks today", color = DayMasterColors.Muted)
                Text("${home.tasksToday}", style = MaterialTheme.typography.titleLarge, color = DayMasterColors.Ink)
            }
        }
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
            TextButton(onClick = { open(BusinessPage.Orders) }) {
                Text(
                    "${order.customer} · ${order.item} · ${formatRupees(orderBalance(order.amount, order.advance))} left",
                    color = DayMasterColors.Ink,
                )
            }
        }
    }
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val tasks = snapshot.tasks.filter {
        !it.done && java.time.Instant.ofEpochMilli(it.atEpochMs).atZone(zone).toLocalDate() == today
    }
    if (tasks.isNotEmpty()) {
        Text("Today", style = MaterialTheme.typography.titleMedium)
        tasks.forEach { task ->
            TextButton(onClick = { open(BusinessPage.Tasks) }) {
                Text(
                    "${clockLabel(task.atEpochMs, zone)} · ${task.title} · ${task.kind}",
                    color = DayMasterColors.Ink,
                )
            }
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
    val context = LocalContext.current
    val count = BusinessSection.home(snapshot, now, zone).walkInsToday
    Text("Today's walk-in groups: $count", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { save(BusinessDesk.walkIns(1)) }) { Text("Add one") }
        OutlinedButton(onClick = { save(BusinessDesk.walkIns(-1)) }, enabled = count > 0) { Text("Undo") }
    }
    var customer by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var item by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var advance by remember { mutableStateOf("") }
    var deliver by remember { mutableStateOf("") }
    NameField(customer, { customer = it }, "Customer")
    NameField(phone, { phone = it }, "Phone")
    NameField(item, { item = it }, "What they liked")
    NameField(notes, { notes = it }, "Notes")
    NameField(amount, { amount = it }, "Price")
    NameField(advance, { advance = it }, "Advance")
    NameField(deliver, { deliver = it }, "Delivery date")
    val whenDue = BusinessDesk.parseDelivery(deliver, now, zone)
    Button(onClick = {
        save(BusinessDesk.order(customer, item, amount, advance, phone, notes, whenDue))
    }) { Text("Save as order") }
    Button(onClick = {
        saveAll(BusinessDesk.bookForFactory(customer, item, amount, advance, phone, notes, whenDue))
    }) { Text("Book and send to factory") }
    if (BusinessDesk.phoneDigits(phone).isNotEmpty()) {
        TextButton(onClick = {
            DayMasterLinks.whatsApp(
                context,
                phone,
                BusinessDesk.whatsAppLeadNote(customer, item, notes),
            )
        }) { Text("WhatsApp") }
    }
}

@Composable
private fun OrdersPage(
    snapshot: BooksSnapshot,
    now: Long,
    zone: ZoneId,
    save: (BooksAction?) -> Unit,
    onNote: () -> Unit,
    openGst: (String, String) -> Unit,
) {
    val context = LocalContext.current
    var filter by remember { mutableStateOf<OrderStatus?>(OrderStatus.ORDERED) }
    var customer by remember { mutableStateOf("") }
    var item by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var advance by remember { mutableStateOf("") }
    var deliver by remember { mutableStateOf("") }
    var payCustomer by remember { mutableStateOf("") }
    var payAmount by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<FurnitureOrder?>(null) }
    Button(onClick = onNote, modifier = Modifier.fillMaxWidth()) { Text("Note down order") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            OrderStatus.ORDERED to "New",
            OrderStatus.IN_PRODUCTION to "In progress",
            OrderStatus.DELIVERED to "Delivered",
            OrderStatus.PAID to "Paid",
        ).forEach { (status, label) ->
            FilterChip(
                selected = filter == status,
                onClick = { filter = status },
                label = { Text(label) },
            )
        }
        FilterChip(selected = filter == null, onClick = { filter = null }, label = { Text("All") })
    }
    NameField(customer, { customer = it }, "Customer")
    NameField(item, { item = it }, "Item")
    NameField(amount, { amount = it }, "Price")
    NameField(advance, { advance = it }, "Advance")
    NameField(deliver, { deliver = it }, "Delivery date")
    Button(onClick = {
        save(
            BusinessDesk.order(
                customer,
                item,
                amount,
                advance,
                deliverEpochMs = BusinessDesk.parseDelivery(deliver, now, zone),
            ),
        )
    }) { Text("Save order") }
    Text("Record a payment", style = MaterialTheme.typography.titleMedium)
    NameField(payCustomer, { payCustomer = it }, "Customer")
    NameField(payAmount, { payAmount = it }, "Amount")
    Button(onClick = { save(BusinessDesk.payment(payCustomer, payAmount)) }) { Text("Save payment") }
    editing?.let { order ->
        var editCustomer by remember(order.id) { mutableStateOf(order.customer) }
        var editItem by remember(order.id) { mutableStateOf(order.item) }
        var editAmount by remember(order.id) { mutableStateOf(order.amount.toString()) }
        var editAdvance by remember(order.id) { mutableStateOf(order.advance.toString()) }
        var editPhone by remember(order.id) { mutableStateOf(order.phone) }
        var editNotes by remember(order.id) { mutableStateOf(order.notes) }
        var editDeliver by remember(order.id) {
            mutableStateOf(order.deliverEpochMs?.let { formatDueDate(it, zone) }.orEmpty())
        }
        DayMasterCard {
            Text("Edit order", color = DayMasterColors.Gold)
            NameField(editCustomer, { editCustomer = it }, "Customer")
            NameField(editPhone, { editPhone = it }, "Phone")
            NameField(editItem, { editItem = it }, "Item")
            NameField(editNotes, { editNotes = it }, "Notes")
            NameField(editAmount, { editAmount = it }, "Price")
            NameField(editAdvance, { editAdvance = it }, "Advance")
            NameField(editDeliver, { editDeliver = it }, "Delivery date")
            Button(onClick = {
                save(
                    BusinessDesk.updateOrder(
                        id = order.id,
                        customer = editCustomer,
                        item = editItem,
                        amount = editAmount,
                        advance = editAdvance,
                        phone = editPhone,
                        notes = editNotes,
                        deliverEpochMs = BusinessDesk.parseDelivery(editDeliver, now, zone),
                        priority = order.priority,
                    ),
                )
                editing = null
            }) { Text("Save edits") }
            TextButton(onClick = { editing = null }) { Text("Cancel edit") }
        }
    }
    val shown = snapshot.orders.filter(BusinessDesk.orderFilter(filter)).asReversed()
    if (shown.isEmpty()) {
        Text("No orders yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    shown.forEach { order ->
        Text("${order.customer} · ${order.item}", style = MaterialTheme.typography.titleMedium)
        val delivery = order.deliverEpochMs?.let { " · deliver ${formatDueDate(it, zone)}" }.orEmpty()
        val phoneLine = if (order.phone.isBlank()) "" else " · ${order.phone}"
        Text(
            "${formatRupees(order.amount)} · advance ${formatRupees(order.advance)} · " +
                "balance ${formatRupees(orderBalance(order.amount, order.advance))} · ${order.status.label}$delivery$phoneLine",
        )
        if (order.notes.isNotBlank()) {
            Text(order.notes, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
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
            TextButton(onClick = { editing = order }) { Text("Edit") }
            TextButton(onClick = { save(BooksAction.DeleteOrder(order.id)) }) { Text("Delete") }
            if (BusinessDesk.phoneDigits(order.phone).isNotEmpty()) {
                TextButton(onClick = { DayMasterLinks.dial(context, order.phone) }) { Text("Call") }
                TextButton(onClick = {
                    DayMasterLinks.whatsApp(
                        context,
                        order.phone,
                        "Hi ${order.customer}, about your ${order.item}.",
                    )
                }) { Text("WhatsApp") }
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun CounterPage(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    var item by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var customer by remember { mutableStateOf("") }
    var tender by remember { mutableStateOf(Tender.CASH) }
    NameField(item, { item = it }, "Item")
    NameField(amount, { amount = it }, "Amount")
    if (tender == Tender.CREDIT) {
        NameField(customer, { customer = it }, "Customer")
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Tender.entries.forEach { choice ->
            FilterChip(selected = tender == choice, onClick = { tender = choice }, label = { Text(choice.label) })
        }
    }
    Button(onClick = {
        save(
            BusinessDesk.counterSale(
                item = item,
                amount = amount,
                tender = tender,
                customer = customer,
                paid = tender != Tender.CREDIT,
            ),
        )
    }) {
        Text(if (tender == Tender.CREDIT) "Save as due" else "Save sale")
    }
    Text(
        if (tender == Tender.CREDIT) {
            "Credit sales stay unpaid until you mark them paid. No money is sent."
        } else {
            "A counter sale is paid in full and is not an order."
        },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    snapshot.sales.asReversed().take(12).forEach { sale ->
        val state = if (sale.paid) sale.tender.label else "due"
        val who = if (sale.customer.isBlank()) "" else " · ${sale.customer}"
        Text("${sale.item} · ${formatRupees(sale.amount)} · $state$who")
        Row {
            if (!sale.paid) {
                TextButton(onClick = { save(BooksAction.MarkCounterSalePaid(sale.id)) }) { Text("Mark paid") }
            }
            TextButton(onClick = { save(BooksAction.DeleteCounterSale(sale.id)) }) { Text("Delete") }
        }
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
    var phone by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var issue by remember { mutableStateOf("") }
    var priority by remember { mutableStateOf(ComplaintPriority.MEDIUM) }
    var editingId by remember { mutableStateOf<String?>(null) }
    NameField(customer, { customer = it }, "Customer")
    NameField(phone, { phone = it }, "Phone")
    NameField(address, { address = it }, "Address")
    NameField(issue, { issue = it }, "Issue")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ComplaintPriority.entries.forEach { choice ->
            FilterChip(
                selected = priority == choice,
                onClick = { priority = choice },
                label = { Text(choice.label) },
            )
        }
    }
    Button(onClick = {
        val id = editingId
        if (id == null) {
            save(BusinessDesk.complaint(customer, issue, phone, address, priority))
        } else {
            save(
                BooksAction.UpdateComplaint(
                    id = id,
                    customer = customer.trim(),
                    issue = issue.trim(),
                    phone = phone.trim(),
                    address = address.trim(),
                    priority = priority,
                ),
            )
            editingId = null
        }
        customer = ""
        phone = ""
        address = ""
        issue = ""
        priority = ComplaintPriority.MEDIUM
    }) { Text(if (editingId == null) "Save complaint" else "Save edits") }
    snapshot.complaints.asReversed().take(12).forEach { row ->
        val state = if (row.resolved) "resolved" else "open"
        Text("${row.customer}: ${row.issue} · ${row.priority.label} · $state")
        if (row.phone.isNotBlank() || row.address.isNotBlank()) {
            Text(
                listOf(row.phone, row.address).filter { it.isNotBlank() }.joinToString(" · "),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row {
            if (!row.resolved) {
                TextButton(onClick = { save(BooksAction.ResolveComplaint(row.id)) }) { Text("Resolve") }
            }
            TextButton(onClick = {
                editingId = row.id
                customer = row.customer
                phone = row.phone
                address = row.address
                issue = row.issue
                priority = row.priority
            }) { Text("Edit") }
            TextButton(onClick = { save(BooksAction.DeleteComplaint(row.id)) }) { Text("Delete") }
        }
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
        val mark = if (task.done) "done" else "open"
        Text("${clockLabel(task.atEpochMs, zone)} · ${task.title} · ${task.kind} · $mark")
        Row {
            if (!task.done) {
                TextButton(onClick = { save(BooksAction.CompleteTask(task.id)) }) { Text("Complete") }
            }
            TextButton(onClick = { save(BooksAction.DeleteTask(task.id)) }) { Text("Remove") }
        }
    }
}

@Composable
private fun MakePage(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    var item by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var stage by remember { mutableStateOf(ShopStage.DESIGN) }
    NameField(item, { item = it }, "Job")
    NameField(notes, { notes = it }, "Notes")
    ShopStage.entries.forEach { choice ->
        FilterChip(selected = stage == choice, onClick = { stage = choice }, label = { Text(choice.label) })
    }
    Button(onClick = { save(BusinessDesk.production(item, stage, notes)) }) { Text("Save stage") }
    if (snapshot.production.isEmpty()) {
        Text("No jobs yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    snapshot.production.asReversed().forEach { job ->
        var jobNotes by remember(job.id) { mutableStateOf(job.notes) }
        Text("${job.item} · ${job.stage.label}", style = MaterialTheme.typography.titleMedium)
        if (job.notes.isNotBlank()) {
            Text(job.notes, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        NameField(jobNotes, { jobNotes = it }, "Notes")
        Row {
            TextButton(onClick = { save(BusinessDesk.production(job.item, job.stage, jobNotes)) }) {
                Text("Save notes")
            }
            val next = BusinessDesk.nextStage(job.stage)
            if (next != null) {
                TextButton(onClick = { save(BusinessDesk.production(job.item, next, jobNotes)) }) {
                    Text(next.label)
                }
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun GstPage(
    customer: String,
    item: String,
    onCustomer: (String) -> Unit,
    onItem: (String) -> Unit,
    snapshot: BooksSnapshot,
    save: (BooksAction?) -> Unit,
) {
    val context = LocalContext.current
    NameField(customer, onCustomer, "Customer")
    NameField(item, onItem, "Item")
    Button(onClick = { save(BusinessDesk.gst(customer, item)) }) { Text("Read GST bill") }
    val bill = gstBillText(snapshot, customer, item)
    if (bill != null) {
        Text(bill, color = DayMasterColors.Ink)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { DayMasterLinks.shareText(context, "GST bill", bill) }) { Text("Share") }
            TextButton(onClick = { DayMasterLinks.printOrShare(context, "GST bill", bill) }) { Text("Print") }
        }
    }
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
