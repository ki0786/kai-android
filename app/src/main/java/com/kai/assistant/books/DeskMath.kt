package com.kai.assistant.books

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

const val DEAD_STOCK_DAYS = 120
const val DEAD_STOCK_MARKDOWN_PCT = 15

fun CataloguePiece.isDeadStock(nowMs: Long): Boolean =
    atEpochMs > 0L && nowMs - atEpochMs >= DEAD_STOCK_DAYS * 86_400_000L

fun CataloguePiece.needsPurchase(): Boolean = qty <= 1

fun FurnitureOrder.isCustom(): Boolean =
    item.contains("custom", ignoreCase = true) ||
        notes.contains("custom", ignoreCase = true)

/** Marketplace row labels — not persisted. */
object MarketplaceLabels {
    val rows = listOf(
        "Amazon" to "Not connected",
        "Flipkart" to "Not connected",
        "Pepperfry" to "Share catalogue by hand",
        "WhatsApp catalogue" to "Open Catalogue",
    )
}

data class DeskMorningBrief(
    val walkInsToday: Int,
    val leadsToday: Int,
    val capturePct: Int,
    val openOrders: Int,
    val moneyDueOpen: Long,
)

data class DeskCustomer360(
    val name: String,
    val phone: String,
    val spend: Long,
    val leadStage: String,
)

data class DeskProfitSnapshot(
    val billed: Long,
    val collected: Long,
    val catalogueCost: Long,
)

data class DeskYourNumbers(
    val capturePct: Int,
    val wonLeads: Int,
)

object DeskMath {
    fun morningBrief(snapshot: BooksSnapshot, nowMs: Long, zone: ZoneId): DeskMorningBrief {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val walkIns = snapshot.walkIns.firstOrNull {
            Instant.ofEpochMilli(it.dayEpochMs).atZone(zone).toLocalDate() == today
        }?.count ?: 0
        val leadsToday = snapshot.leads.count {
            Instant.ofEpochMilli(it.atEpochMs).atZone(zone).toLocalDate() == today
        }
        val capturePct = if (walkIns <= 0) 0 else ((leadsToday * 100) / walkIns).coerceIn(0, 100)
        val openOrders = snapshot.orders.count {
            it.status != OrderStatus.DELIVERED && it.status != OrderStatus.PAID
        }
        val moneyDue = snapshot.dues.filterNot { it.paid }.sumOf { it.amount } +
            snapshot.receivables.filterNot { it.settled }.sumOf { it.amount }
        return DeskMorningBrief(walkIns, leadsToday, capturePct, openOrders, moneyDue)
    }

    fun customers360(snapshot: BooksSnapshot): List<DeskCustomer360> {
        data class Acc(var phone: String, var spend: Long, var stage: String)
        val map = linkedMapOf<String, Acc>()
        snapshot.orders.forEach { order ->
            val key = order.customer.trim().ifBlank { return@forEach }
            val row = map.getOrPut(key.lowercase()) { Acc(order.phone, 0L, "") }
            if (row.phone.isBlank()) row.phone = order.phone
            row.spend += order.amount
        }
        snapshot.sales.forEach { sale ->
            val key = sale.customer.trim().ifBlank { return@forEach }
            val row = map.getOrPut(key.lowercase()) { Acc("", 0L, "") }
            row.spend += sale.amount
        }
        snapshot.leads.forEach { lead ->
            val key = lead.customer.trim().ifBlank { return@forEach }
            val row = map.getOrPut(key.lowercase()) { Acc(lead.phone, 0L, lead.stage.label) }
            if (row.phone.isBlank()) row.phone = lead.phone
            if (row.stage.isBlank()) row.stage = lead.stage.label
        }
        return map.map { (key, acc) ->
            DeskCustomer360(
                name = snapshot.orders.firstOrNull { it.customer.equals(key, true) }?.customer
                    ?: snapshot.leads.firstOrNull { it.customer.equals(key, true) }?.customer
                    ?: key.replaceFirstChar { it.uppercase() },
                phone = acc.phone,
                spend = acc.spend,
                leadStage = acc.stage,
            )
        }.sortedByDescending { it.spend }
    }

    fun warrantyRows(snapshot: BooksSnapshot): List<Pair<ComplaintRecord, Int>> =
        snapshot.complaints.filterNot { it.resolved }.map { complaint ->
            val months = snapshot.catalogue.firstOrNull {
                namesMatch(it.name, complaint.issue) || complaint.issue.contains(it.name, ignoreCase = true)
            }?.warrantyMonths ?: 0
            complaint to months
        }

    fun profit(snapshot: BooksSnapshot): DeskProfitSnapshot {
        val billed = snapshot.orders.sumOf { it.amount } + snapshot.sales.sumOf { it.amount }
        val collected = snapshot.orders.sumOf { it.advance } +
            snapshot.sales.filter { it.paid }.sumOf { it.amount } +
            snapshot.money.filter { it.direction == MoneyDirection.IN }.sumOf { it.amount }
        val cost = snapshot.orders.sumOf { order ->
            snapshot.catalogue.firstOrNull { namesMatch(it.name, order.item) }?.cost ?: 0L
        }
        return DeskProfitSnapshot(billed, collected, cost)
    }

    fun yourNumbers(snapshot: BooksSnapshot, nowMs: Long, zone: ZoneId): DeskYourNumbers {
        val brief = morningBrief(snapshot, nowMs, zone)
        val won = snapshot.leads.count { it.stage == LeadStage.WON }
        return DeskYourNumbers(brief.capturePct, won)
    }

    fun designerCopy(snapshot: BooksSnapshot): String = buildString {
        appendLine("Catalogue")
        if (snapshot.catalogue.isEmpty()) {
            appendLine("No pieces saved.")
            return@buildString
        }
        snapshot.catalogue.forEach { piece ->
            append(piece.name)
            if (piece.category.isNotBlank()) append(" · ${piece.category}")
            append(" · ${formatRupees(piece.price)}")
            if (piece.size.isNotBlank()) append(" · ${piece.size}")
            appendLine()
        }
    }

    fun campaignTargets(snapshot: BooksSnapshot): List<DeskLead> =
        snapshot.leads.filter {
            it.stage == LeadStage.DORMANT || it.stage == LeadStage.QUOTED || it.stage == LeadStage.WON
        }

    fun parseVisitDay(text: String, nowMs: Long, zone: ZoneId): Long? {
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
