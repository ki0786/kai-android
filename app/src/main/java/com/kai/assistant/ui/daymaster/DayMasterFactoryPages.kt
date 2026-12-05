package com.kai.assistant.ui.daymaster

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kai.assistant.books.BooksAction
import com.kai.assistant.books.BooksSnapshot
import com.kai.assistant.books.PayBasis
import com.kai.assistant.books.PriceLine
import com.kai.assistant.books.ShopRole
import com.kai.assistant.books.TradeContact
import com.kai.assistant.books.TradeRole
import com.kai.assistant.books.formatRupees
import com.kai.assistant.daymaster.BusinessDesk
import com.kai.assistant.daymaster.DayMasterScreens
import java.time.ZoneId

@Composable
fun DailyMaterialsPage(
    snapshot: BooksSnapshot,
    now: Long,
    zone: ZoneId,
    save: (BooksAction?) -> Unit,
    onNote: (String) -> Unit,
) {
    var adding by remember { mutableStateOf(false) }
    var item by remember { mutableStateOf("") }
    var qty by remember { mutableStateOf("") }
    Text(DayMasterScreens.Materials.subtitle, color = DayMasterColors.Muted)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DayMasterButton(DayMasterScreens.Materials.add, DayMasterColors.Teal, onClick = { adding = !adding })
        OutlinedButton(onClick = { onNote(DayMasterScreens.Materials.shareNote) }) {
            Text(DayMasterScreens.Materials.share)
        }
        DayMasterButton(
            DayMasterScreens.Materials.autoOrder,
            DayMasterColors.Purple,
            onClick = { save(BusinessDesk.autoOrder()) },
            ink = DayMasterColors.Ink,
        )
    }
    if (adding) {
        DayMasterCard {
            DayMasterField(item, { item = it }, "Material")
            DayMasterField(qty, { qty = it }, "Quantity")
            DayMasterButton(DayMasterScreens.Materials.add, DayMasterColors.Teal, onClick = {
                val lines = listOf(qty.trim(), item.trim()).filter { it.isNotEmpty() }.joinToString(" ")
                save(BusinessDesk.materialRequest(lines))
                if (lines.isNotBlank()) {
                    item = ""
                    qty = ""
                    adding = false
                }
            })
        }
    }
    Text(DayMasterScreens.Materials.heading, color = DayMasterColors.Muted, fontWeight = FontWeight.SemiBold)
    val today = BusinessDesk.todayRequests(snapshot, now, zone)
    if (today.isEmpty()) {
        DayMasterCard {
            Text(DayMasterScreens.Materials.empty, color = DayMasterColors.Ink)
        }
    }
    today.asReversed().forEach { order ->
        DayMasterCard {
            Text(order.lines, fontWeight = FontWeight.SemiBold)
            Text(order.supplier, color = DayMasterColors.Muted)
        }
    }
}

@Composable
fun WorkersPayrollPage(
    snapshot: BooksSnapshot,
    now: Long,
    zone: ZoneId,
    save: (BooksAction?) -> Unit,
) {
    var adding by remember { mutableStateOf(false) }
    var roleFilter by remember { mutableStateOf("All") }
    Text(DayMasterScreens.Staff.active(snapshot.workers.size), color = DayMasterColors.Muted)
    DayMasterButton(DayMasterScreens.Staff.add, DayMasterColors.Teal, onClick = { adding = !adding })
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DayMasterScreens.Staff.roles.forEach { role ->
            DayMasterChip(selected = roleFilter == role, label = role, onClick = { roleFilter = role })
        }
    }
    if (adding) {
        WorkerForm(onSave = { action ->
            save(action)
            if (action != null) adding = false
        })
    }
    val shown = snapshot.workers.filter { worker ->
        roleFilter == "All" || worker.role.label == roleFilter
    }
    shown.forEach { worker ->
        var wageAmount by remember(worker.id) { mutableStateOf("") }
        DayMasterCard {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(DayMasterColors.Teal),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(BusinessDesk.initial(worker.name), color = DayMasterColors.NavyDeep, fontWeight = FontWeight.Bold)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(worker.name, fontWeight = FontWeight.SemiBold)
                    Text(BusinessDesk.makes(snapshot, worker.name, worker.role), color = DayMasterColors.Muted)
                }
                Text(BusinessDesk.attendanceWord(snapshot, worker.name, now, zone), color = DayMasterColors.Gold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { save(BusinessDesk.attendance(worker.name, present = true)) }) {
                    Text("Present")
                }
                TextButton(onClick = { save(BusinessDesk.attendance(worker.name, present = false)) }) {
                    Text("Absent")
                }
            }
            DayMasterField(wageAmount, { wageAmount = it }, "Salary or advance")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    save(BusinessDesk.salary(worker.name, wageAmount))
                    wageAmount = ""
                }) { Text("Salary") }
                TextButton(onClick = {
                    save(BusinessDesk.advance(worker.name, wageAmount))
                    wageAmount = ""
                }) { Text("Advance") }
            }
        }
    }
}

@Composable
private fun WorkerForm(onSave: (BooksAction?) -> Unit) {
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var role by remember { mutableStateOf(ShopRole.POLISH) }
    var roleOpen by remember { mutableStateOf(false) }
    var pay by remember { mutableStateOf(PayBasis.MONTHLY) }
    var rate by remember { mutableStateOf("") }
    DayMasterCard {
        DayMasterField(name, { name = it }, DayMasterScreens.Staff.name)
        DayMasterField(phone, { phone = it }, DayMasterScreens.Staff.phone)
        Text(DayMasterScreens.Staff.role, color = DayMasterColors.Muted)
        Box {
            OutlinedButton(onClick = { roleOpen = true }) { Text(role.label) }
            DropdownMenu(expanded = roleOpen, onDismissRequest = { roleOpen = false }) {
                ShopRole.entries.forEach { choice ->
                    DropdownMenuItem(
                        text = { Text(choice.label) },
                        onClick = {
                            role = choice
                            roleOpen = false
                        },
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PayBasis.entries.forEach { choice ->
                DayMasterChip(selected = pay == choice, label = choice.label, onClick = { pay = choice })
            }
        }
        DayMasterField(rate, { rate = it }, DayMasterScreens.Staff.rate)
        DayMasterButton(DayMasterScreens.Staff.save, DayMasterColors.Teal, onClick = {
            onSave(BusinessDesk.worker(name, phone, role, pay, rate))
        })
    }
}

@Composable
fun NetworkPricingPage(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    val context = LocalContext.current
    var tab by remember { mutableStateOf(DayMasterScreens.Network.tabs.first()) }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<TradeContact?>(null) }
    Text(DayMasterScreens.Network.subtitle, color = DayMasterColors.Muted)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DayMasterScreens.Network.tabs.forEach { choice ->
            DayMasterChip(selected = tab == choice, label = choice, onClick = { tab = choice })
        }
    }
    if (tab != "Compare") {
        DayMasterButton(DayMasterScreens.Materials.add, DayMasterColors.Teal, onClick = {
            editing = null
            adding = !adding
        })
    }
    if (adding || editing != null) {
        NetworkForm(
            existing = editing,
            role = if (tab == "Buyers") TradeRole.BUYER else TradeRole.SUPPLIER,
            onSave = { action ->
                save(action)
                if (action != null) {
                    adding = false
                    editing = null
                }
            },
        )
    }
    when (tab) {
        "Compare" -> {
            val compared = BusinessDesk.compare(snapshot.contacts)
            if (compared.isEmpty()) {
                DayMasterCard { Text("No prices saved on this phone.", color = DayMasterColors.Muted) }
            }
            compared.forEach { row ->
                DayMasterCard {
                    Text(row.product, fontWeight = FontWeight.SemiBold)
                    row.offers.forEach { (person, price) ->
                        Text("$person · ${formatRupees(price)}")
                    }
                }
            }
        }
        else -> {
            val role = if (tab == "Buyers") TradeRole.BUYER else TradeRole.SUPPLIER
            snapshot.contacts.filter { it.role == role }.forEach { contact ->
                val lines = contact.lines.ifEmpty { listOf(PriceLine(contact.product, contact.price, contact.unit)) }
                DayMasterCard {
                    Text(contact.shop.ifBlank { contact.name }, fontWeight = FontWeight.SemiBold)
                    Text(contact.name, color = DayMasterColors.Ink)
                    Text(contact.phone.ifBlank { "No phone saved" }, color = DayMasterColors.Muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            val digits = contact.phone.filter { it.isDigit() }
                            if (digits.isBlank()) return@TextButton
                            context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$digits")))
                        }) {
                            Text(DayMasterScreens.Network.call)
                        }
                        TextButton(onClick = {
                            val digits = contact.phone.filter { it.isDigit() }
                            if (digits.isBlank()) return@TextButton
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }) {
                            Text(DayMasterScreens.Network.whatsApp)
                        }
                    }
                    lines.forEach { line ->
                        val each = if (line.unit.isBlank()) "" else " / ${line.unit}"
                        Text("${line.product} · ${formatRupees(line.price)}$each")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            editing = contact
                            adding = false
                        }) { Text(DayMasterScreens.Network.edit) }
                        TextButton(onClick = { save(BooksAction.DeleteContact(contact.id)) }) {
                            Text(DayMasterScreens.Network.delete)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NetworkForm(existing: TradeContact?, role: TradeRole, onSave: (BooksAction?) -> Unit) {
    var shop by remember(existing?.id) { mutableStateOf(existing?.shop.orEmpty()) }
    var person by remember(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var phone by remember(existing?.id) { mutableStateOf(existing?.phone.orEmpty()) }
    var product by remember(existing?.id) { mutableStateOf(existing?.product.orEmpty()) }
    var price by remember(existing?.id) { mutableStateOf(if (existing == null) "" else existing.price.toString()) }
    var unit by remember(existing?.id) { mutableStateOf(existing?.unit.orEmpty()) }
    DayMasterCard {
        DayMasterField(shop, { shop = it }, DayMasterScreens.Network.shop)
        DayMasterField(person, { person = it }, DayMasterScreens.Network.person)
        DayMasterField(phone, { phone = it }, DayMasterScreens.Network.phone)
        DayMasterField(product, { product = it }, DayMasterScreens.Network.product)
        DayMasterField(price, { price = it }, DayMasterScreens.Network.price)
        DayMasterField(unit, { unit = it }, "Unit")
        DayMasterButton(DayMasterScreens.Network.save, DayMasterColors.Teal, onClick = {
            val rupees = price.filter { it.isDigit() }.toLongOrNull() ?: 0L
            onSave(
                BusinessDesk.network(
                    role = existing?.role ?: role,
                    shop = shop,
                    person = person,
                    phone = phone,
                    lines = listOf(PriceLine(product.trim(), rupees, unit.trim())),
                    id = existing?.id.orEmpty(),
                ),
            )
        })
    }
}
