package com.kai.assistant.ui.daymaster

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.kai.assistant.books.BooksAction
import com.kai.assistant.books.BooksSnapshot
import com.kai.assistant.books.DueParty
import com.kai.assistant.books.formatDueDate
import com.kai.assistant.books.formatQty
import com.kai.assistant.books.formatRupees
import com.kai.assistant.books.pieceRateWeek
import com.kai.assistant.daymaster.BusinessDesk
import com.kai.assistant.daymaster.DayMasterLinks
import java.time.ZoneId

@Composable
fun CataloguePage(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    var name by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("") }
    var price by remember { mutableStateOf("") }
    var cost by remember { mutableStateOf("") }
    var size by remember { mutableStateOf("") }
    DayMasterCard {
        DayMasterField(name, { name = it }, "Name")
        DayMasterField(category, { category = it }, "Category")
        DayMasterField(price, { price = it }, "Price")
        DayMasterField(cost, { cost = it }, "Cost")
        DayMasterField(size, { size = it }, "Size")
        SaveButton("Save piece") {
            save(BusinessDesk.catalogue(name, category, price, cost, size))
        }
    }
    snapshot.catalogue.asReversed().forEach { piece ->
        DayMasterCard {
            Text(piece.name, color = DayMasterColors.Ink)
            Text(
                "${piece.category.ifBlank { "Uncategorised" }} · ${formatRupees(piece.price)} · cost ${formatRupees(piece.cost)}" +
                    (if (piece.size.isBlank()) "" else " · ${piece.size}"),
                color = DayMasterColors.Muted,
            )
        }
    }
}

@Composable
fun PieceRatePage(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    var worker by remember { mutableStateOf("") }
    var item by remember { mutableStateOf("") }
    var count by remember { mutableStateOf("") }
    var rate by remember { mutableStateOf("") }
    DayMasterCard {
        DayMasterField(worker, { worker = it }, "Worker")
        DayMasterField(item, { item = it }, "Item")
        DayMasterField(count, { count = it }, "Count")
        DayMasterField(rate, { rate = it }, "Rate")
        SaveButton("Save pieces") {
            save(BusinessDesk.pieceWork(worker, item, count, rate))
        }
        Text("Saving a log does not send money.", color = DayMasterColors.Muted)
    }
    snapshot.pieces.asReversed().take(12).forEach { log ->
        val pay = log.count.toLong() * log.rate
        Text("${log.worker} · ${log.item} · ${log.count} × ${formatRupees(log.rate)} · ${formatRupees(pay)}", color = DayMasterColors.Ink)
    }
}

@Composable
fun WageSummaryPage(snapshot: BooksSnapshot, now: Long, zone: ZoneId) {
    val context = LocalContext.current
    val week = pieceRateWeek(snapshot.pieces, now, zone)
    val share = BusinessDesk.wageShare(snapshot, now, zone)
    DayMasterCard {
        Text("This week", color = DayMasterColors.Muted)
        if (week.isEmpty()) {
            Text("No piece-rate logs this week.", color = DayMasterColors.Ink)
        } else {
            week.forEach { row ->
                Text("${row.worker} · ${row.pieces} pieces · ${formatRupees(row.pay)}", color = DayMasterColors.Ink)
            }
            Text("Top: ${week.first().worker}", color = DayMasterColors.Gold)
            TextButton(onClick = { DayMasterLinks.shareText(context, "Wage summary", share) }) {
                Text("WhatsApp summary", color = DayMasterColors.Accent)
            }
        }
        Text("This only reads the logs. Nothing is saved and no money is sent.", color = DayMasterColors.Muted)
    }
}

@Composable
fun RawStockPage(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    var item by remember { mutableStateOf("") }
    var qty by remember { mutableStateOf("") }
    var min by remember { mutableStateOf("") }
    DayMasterCard {
        DayMasterField(item, { item = it }, "Material")
        DayMasterField(qty, { qty = it }, "Quantity")
        DayMasterField(min, { min = it }, "Min stock")
        SaveButton("Save stock") {
            save(BusinessDesk.stock(item, qty, "pcs", "", min))
        }
    }
    if (snapshot.materials.isEmpty()) {
        Text("No raw stock yet.", color = DayMasterColors.Muted)
    }
    snapshot.materials.forEach { row ->
        DayMasterCard {
            Text("${row.item} · ${formatQty(row.qty)} · min ${formatQty(row.reorderLevel)}", color = DayMasterColors.Ink)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { save(BusinessDesk.adjustStock(snapshot, row.item, -1.0)) }) {
                    Text("-1", color = DayMasterColors.Accent)
                }
                TextButton(onClick = { save(BusinessDesk.adjustStock(snapshot, row.item, 1.0)) }) {
                    Text("+1", color = DayMasterColors.Accent)
                }
            }
        }
    }
}

@Composable
fun MoneyDuePage(snapshot: BooksSnapshot, now: Long, zone: ZoneId, save: (BooksAction?) -> Unit) {
    var party by remember { mutableStateOf("") }
    var who by remember { mutableStateOf(DueParty.SUPPLIER) }
    var amount by remember { mutableStateOf("") }
    var due by remember { mutableStateOf("") }
    DayMasterCard {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DueParty.entries.forEach { choice ->
                DayMasterChip(selected = who == choice, label = choice.label, onClick = { who = choice })
            }
        }
        DayMasterField(party, { party = it }, "Supplier or employee")
        DayMasterField(amount, { amount = it }, "Amount")
        DayMasterField(due, { due = it }, "Due date")
        SaveButton("Save amount due") {
            save(BusinessDesk.moneyDue(party, who, amount, due, now, zone))
        }
        Text("A day number uses this month. A full date is year-month-day.", color = DayMasterColors.Muted)
    }
    snapshot.dues.asReversed().forEach { row ->
        val whenDue = row.dueEpochMs?.let { formatDueDate(it, zone) } ?: "no date"
        DayMasterCard {
            Text("${row.who.label} ${row.party}", color = DayMasterColors.Ink)
            Text("${formatRupees(row.amount)} · $whenDue · ${if (row.paid) "paid" else "open"}", color = DayMasterColors.Muted)
            if (!row.paid) {
                TextButton(onClick = { save(BooksAction.MarkMoneyDuePaid(row.id)) }) {
                    Text("Mark paid", color = DayMasterColors.Accent)
                }
            }
        }
    }
}

@Composable
fun ShopSettingsPage(snapshot: BooksSnapshot, save: (BooksAction?) -> Unit) {
    var name by remember(snapshot.shop) { mutableStateOf(snapshot.shop.shopName) }
    var phone by remember(snapshot.shop) { mutableStateOf(snapshot.shop.phone) }
    var gstin by remember(snapshot.shop) { mutableStateOf(snapshot.shop.gstin) }
    var address by remember(snapshot.shop) { mutableStateOf(snapshot.shop.address) }
    DayMasterCard {
        DayMasterField(name, { name = it }, "Shop name")
        DayMasterField(phone, { phone = it }, "Phone")
        DayMasterField(gstin, { gstin = it }, "GSTIN")
        DayMasterField(address, { address = it }, "Address")
        SaveButton("Save settings") {
            save(BusinessDesk.shopSettings(name, phone, gstin, address))
        }
        Text("Saved on this phone. A GST bill can show this GSTIN. Nothing is filed.", color = DayMasterColors.Muted)
    }
}

@Composable
private fun SaveButton(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(
            containerColor = DayMasterColors.Accent,
            contentColor = DayMasterColors.NavyDeep,
        ),
    ) { Text(label) }
}
