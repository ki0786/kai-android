package com.kai.assistant.daymaster

import com.kai.assistant.books.BooksAction
import com.kai.assistant.books.BooksEngine
import com.kai.assistant.books.BooksSnapshot
import com.kai.assistant.books.ComplaintPriority
import com.kai.assistant.books.OrderStatus
import com.kai.assistant.books.ShopStage
import com.kai.assistant.books.Tender
import com.kai.assistant.books.gstBillText
import com.kai.assistant.books.owedToOwner
import com.kai.assistant.books.wageWeekShareText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class Phase1ParityTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = ZonedDateTime.of(2026, 11, 29, 17, 0, 0, 0, zone)
    private val nowMs = now.toInstant().toEpochMilli()
    private val engine = BooksEngine(zone) { "id-${System.nanoTime()}" }

    @Test
    fun floorLeadKeepsPhoneNotesAndDelivery() {
        val action = BusinessDesk.order(
            customer = "Rahul",
            item = "Sofa",
            amount = "45000",
            advance = "10000",
            phone = "9876543210",
            notes = "Corner unit",
            deliverEpochMs = BusinessDesk.parseDelivery("2026-12-05", nowMs, zone),
        )
        assertNotNull(action)
        action as BooksAction.Order
        assertEquals("9876543210", action.phone)
        assertEquals("Corner unit", action.notes)
        assertNotNull(action.deliverEpochMs)
        assertEquals("9876543210", BusinessDesk.phoneDigits("98 7654-3210"))
        assertTrue(BusinessDesk.whatsAppLeadNote("Rahul", "Sofa", "Corner unit").contains("Sofa"))
    }

    @Test
    fun ordersCanBeFilteredEditedAndDeleted() {
        var snap = engine.apply(
            BooksSnapshot(),
            BusinessDesk.order("Rahul", "Sofa", "45000", "10000", phone = "999")!!,
            nowMs,
        ).snapshot
        snap = engine.apply(
            snap,
            BusinessDesk.order("Priya", "Bed", "20000", "0")!!,
            nowMs + 1,
        ).snapshot
        val ordered = snap.orders.filter(BusinessDesk.orderFilter(OrderStatus.ORDERED))
        assertEquals(2, ordered.size)
        val sofa = snap.orders.first { it.customer == "Rahul" }
        snap = engine.apply(
            snap,
            BusinessDesk.updateOrder(
                id = sofa.id,
                customer = "Rahul",
                item = "Sofa",
                amount = "46000",
                advance = "10000",
                phone = "999",
                notes = "Navy",
            )!!,
            nowMs + 2,
        ).snapshot
        assertEquals(46_000, snap.orders.first { it.id == sofa.id }.amount)
        assertEquals("Navy", snap.orders.first { it.id == sofa.id }.notes)
        snap = engine.apply(snap, BooksAction.DeleteOrder(sofa.id), nowMs + 3).snapshot
        assertEquals(1, snap.orders.size)
        assertEquals("Priya", snap.orders.single().customer)
    }

    @Test
    fun creditSaleStaysDueUntilMarkedPaid() {
        val due = engine.apply(
            BooksSnapshot(),
            BusinessDesk.counterSale("Mattress", "12000", Tender.CREDIT, customer = "Rahul")!!,
            nowMs,
        )
        assertFalse(due.snapshot.sales.single().paid)
        assertTrue(due.snapshot.money.isEmpty())
        assertEquals(12_000, owedToOwner(due.snapshot))
        val paid = engine.apply(
            due.snapshot,
            BooksAction.MarkCounterSalePaid(due.snapshot.sales.single().id),
            nowMs + 1,
        )
        assertTrue(paid.snapshot.sales.single().paid)
        assertEquals(12_000, paid.snapshot.money.single().amount)
        assertEquals(0, owedToOwner(paid.snapshot))
        val removed = engine.apply(
            paid.snapshot,
            BooksAction.DeleteCounterSale(paid.snapshot.sales.single().id),
            nowMs + 2,
        )
        assertTrue(removed.snapshot.sales.isEmpty())
    }

    @Test
    fun afterSalesCanResolveEditAndDelete() {
        var snap = engine.apply(
            BooksSnapshot(),
            BusinessDesk.complaint(
                customer = "Rahul",
                issue = "sofa leg is loose",
                phone = "999",
                address = "MG Road",
                priority = ComplaintPriority.HIGH,
            )!!,
            nowMs,
        ).snapshot
        val row = snap.complaints.single()
        assertEquals(ComplaintPriority.HIGH, row.priority)
        assertEquals("999", row.phone)
        assertFalse(row.resolved)
        snap = engine.apply(
            snap,
            BooksAction.UpdateComplaint(
                id = row.id,
                customer = "Rahul",
                issue = "sofa leg fixed partially",
                phone = "999",
                address = "MG Road",
                priority = ComplaintPriority.MEDIUM,
            ),
            nowMs + 1,
        ).snapshot
        assertEquals(ComplaintPriority.MEDIUM, snap.complaints.single().priority)
        snap = engine.apply(snap, BooksAction.ResolveComplaint(row.id), nowMs + 2).snapshot
        assertTrue(snap.complaints.single().resolved)
        snap = engine.apply(snap, BooksAction.DeleteComplaint(row.id), nowMs + 3).snapshot
        assertTrue(snap.complaints.isEmpty())
    }

    @Test
    fun tasksCanBeCompletedAndRemoved() {
        var snap = engine.apply(
            BooksSnapshot(),
            BusinessDesk.task("call the carpenter", "work", 17, nowMs, zone)!!,
            nowMs,
        ).snapshot
        val homeOpen = BusinessSection.home(snap, nowMs, zone).tasksToday
        assertEquals(1, homeOpen)
        snap = engine.apply(snap, BooksAction.CompleteTask(snap.tasks.single().id), nowMs + 1).snapshot
        assertTrue(snap.tasks.single().done)
        assertEquals(0, BusinessSection.home(snap, nowMs, zone).tasksToday)
        snap = engine.apply(snap, BooksAction.DeleteTask(snap.tasks.single().id), nowMs + 2).snapshot
        assertTrue(snap.tasks.isEmpty())
    }

    @Test
    fun gstBillTextCanBeSharedWithoutSaving() {
        val ordered = engine.apply(
            BooksSnapshot(),
            BusinessDesk.order("Rahul", "Sofa", "45000", "10000")!!,
            nowMs,
        ).snapshot
        val text = gstBillText(ordered, "Rahul", "Sofa")
        assertNotNull(text)
        assertTrue(text!!.contains("CGST"))
        assertTrue(text.contains("SGST"))
        assertTrue(text.contains("HSN"))
        assertNull(gstBillText(BooksSnapshot(), "Rahul", "Sofa"))
    }

    @Test
    fun jobNotesSurviveAStageAdvance() {
        var snap = engine.apply(
            BooksSnapshot(),
            BusinessDesk.production("Sofa", ShopStage.DESIGN, "Cut teak first")!!,
            nowMs,
        ).snapshot
        assertEquals("Cut teak first", snap.production.single().notes)
        snap = engine.apply(
            snap,
            BusinessDesk.production("Sofa", ShopStage.CUTTING)!!,
            nowMs + 1,
        ).snapshot
        assertEquals(ShopStage.CUTTING, snap.production.single().stage)
        assertEquals("Cut teak first", snap.production.single().notes)
    }

    @Test
    fun stockAdjustmentKeepsMinAndSupplier() {
        var snap = engine.apply(
            BooksSnapshot(),
            BusinessDesk.stock("Teak", "10", "pcs", "Ravi", "4")!!,
            nowMs,
        ).snapshot
        snap = engine.apply(snap, BusinessDesk.adjustStock(snap, "Teak", -1.0)!!, nowMs + 1).snapshot
        assertEquals(9.0, snap.materials.single().qty, 0.001)
        assertEquals(4.0, snap.materials.single().reorderLevel, 0.001)
        assertEquals("Ravi", snap.materials.single().supplier)
    }

    @Test
    fun wageShareListsThisWeeksEarnings() {
        val snap = engine.apply(
            BooksSnapshot(),
            BusinessDesk.pieceWork("Rahul", "Polish", "3", "200")!!,
            nowMs,
        ).snapshot
        val share = wageWeekShareText(snap, nowMs, zone)
        assertTrue(share.contains("Rahul"))
        assertTrue(share.contains("₹600") || share.contains("600"))
        assertEquals(BusinessPage.MoneyDue, BusinessSection.open(BusinessPlace(), BusinessPage.MoneyDue).page)
        assertEquals(BusinessPage.Tasks, BusinessSection.open(BusinessPlace(), BusinessPage.Tasks).page)
    }
}
