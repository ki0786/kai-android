package com.kai.assistant.daymaster

import com.kai.assistant.books.BooksAction
import com.kai.assistant.books.BooksEngine
import com.kai.assistant.books.BooksSnapshot
import com.kai.assistant.books.CataloguePiece
import com.kai.assistant.books.DEAD_STOCK_MARKDOWN_PCT
import com.kai.assistant.books.DeskMath
import com.kai.assistant.books.DriveStatus
import com.kai.assistant.books.FurnitureOrder
import com.kai.assistant.books.LeadStage
import com.kai.assistant.books.LocationKind
import com.kai.assistant.books.MarketplaceLabels
import com.kai.assistant.books.OrderStatus
import com.kai.assistant.books.OutboxKind
import com.kai.assistant.books.booksSnapshotFromJson
import com.kai.assistant.books.isCustom
import com.kai.assistant.books.isDeadStock
import com.kai.assistant.books.needsPurchase
import com.kai.assistant.books.toJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class Phase2DeskTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = ZonedDateTime.of(2026, 11, 29, 17, 0, 0, 0, zone)
    private val nowMs = now.toInstant().toEpochMilli()
    private val engine = BooksEngine(zone) { "id-${System.nanoTime()}" }

    @Test
    fun d2DeliverySlotDriverAndOutboxPersist() {
        var snap = engine.apply(
            BooksSnapshot(),
            BooksAction.Order("Rahul", "Sofa", 45_000, 5_000, phone = "999"),
            nowMs,
        ).snapshot
        val orderId = snap.orders.single().id
        snap = engine.apply(
            snap,
            BooksAction.SetOrderDelivery(orderId, nowMs + 86_400_000L, "AM"),
            nowMs + 1,
        ).snapshot
        assertEquals("AM", snap.orders.single().deliverSlot)
        snap = engine.apply(snap, BooksAction.SetDriveStatus(orderId, DriveStatus.OUT), nowMs + 2).snapshot
        assertEquals(DriveStatus.OUT, snap.orders.single().driveStatus)
        snap = engine.apply(
            snap,
            BooksAction.LogOutbox(OutboxKind.VENDOR, "Wood Mart", "888", "Need plywood"),
            nowMs + 3,
        ).snapshot
        assertEquals(1, snap.outbox.size)
        assertEquals(OutboxKind.VENDOR, snap.outbox.single().kind)
        assertTrue(snap.activity.any { it.section == "outbox" })

        val roundTrip = booksSnapshotFromJson(snap.toJson().toString())
        assertEquals("AM", roundTrip.orders.single().deliverSlot)
        assertEquals(DriveStatus.OUT, roundTrip.orders.single().driveStatus)
        assertEquals(1, roundTrip.outbox.size)
    }

    @Test
    fun d3FinishedGoodsDeadStockAndPurchasingHints() {
        val old = nowMs - (DEAD_STOCK_DAYS_MS)
        var snap = BooksSnapshot(
            catalogue = listOf(
                CataloguePiece("c1", "Chair", "Seating", 10_000, 4_000, "2x2", qty = 1, atEpochMs = old),
                CataloguePiece("c2", "Table", "Dining", 20_000, 8_000, "4x3", qty = 5, atEpochMs = nowMs),
            ),
        )
        assertTrue(snap.catalogue[0].needsPurchase())
        assertTrue(snap.catalogue[0].isDeadStock(nowMs))
        assertFalse(snap.catalogue[1].isDeadStock(nowMs))
        snap = engine.apply(snap, BooksAction.AdjustCatalogueQty("c1", 2), nowMs).snapshot
        assertEquals(3, snap.catalogue.first { it.id == "c1" }.qty)
        snap = engine.apply(snap, BooksAction.MarkdownCatalogue("c1", DEAD_STOCK_MARKDOWN_PCT), nowMs + 1).snapshot
        assertEquals(8_500, snap.catalogue.first { it.id == "c1" }.price)
        snap = engine.apply(snap, BooksAction.SetCatalogueOnFloor("c2", true), nowMs + 2).snapshot
        assertTrue(snap.catalogue.first { it.id == "c2" }.onFloor)
    }

    @Test
    fun d1LeadsVisitsLocationsAndDeskSettings() {
        var snap = engine.apply(
            BooksSnapshot(),
            BooksAction.SaveLead("Priya", "777", liked = "Bed", budget = 30_000),
            nowMs,
        ).snapshot
        val leadId = snap.leads.single().id
        snap = engine.apply(snap, BooksAction.SetLeadStage(leadId, LeadStage.FOLLOW_UP), nowMs + 1).snapshot
        assertEquals(LeadStage.FOLLOW_UP, snap.leads.single().stage)
        snap = engine.apply(
            snap,
            BooksAction.SaveVisit("Priya", "777", nowMs + 86_400_000L, "Measure room"),
            nowMs + 2,
        ).snapshot
        val visitId = snap.visits.single().id
        snap = engine.apply(snap, BooksAction.CompleteVisit(visitId), nowMs + 3).snapshot
        assertTrue(snap.visits.single().done)
        snap = engine.apply(
            snap,
            BooksAction.SaveLocation("Main showroom", LocationKind.SHOWROOM, "MG Road"),
            nowMs + 4,
        ).snapshot
        assertEquals(1, snap.locations.size)
        snap = engine.apply(
            snap,
            BooksAction.DeskProfile("Sagar Desk", "29AAAAA0000A1Z5", "Karnataka", 12, 8),
            nowMs + 5,
        ).snapshot
        assertEquals("Sagar Desk", snap.desk.shopName)
        assertEquals(12, snap.desk.discountLimitPct)
        val brief = DeskMath.morningBrief(snap, nowMs, zone)
        assertEquals(1, brief.leadsToday)
        assertTrue(DeskMath.customers360(snap).any { it.name == "Priya" })
    }

    @Test
    fun d4ProfitAndD5Marketing() {
        val snapBase = BooksSnapshot(
            orders = listOf(
                FurnitureOrder("o1", "Asha", "Sofa", 50_000, 10_000, OrderStatus.ORDERED, nowMs, notes = "custom sofa"),
            ),
            catalogue = listOf(CataloguePiece("c1", "Sofa", "Seating", 50_000, 20_000, "", qty = 2, atEpochMs = nowMs)),
        )
        assertTrue(snapBase.orders.single().isCustom())
        val profit = DeskMath.profit(snapBase)
        assertEquals(50_000, profit.billed)
        assertEquals(10_000, profit.collected)
        assertEquals(20_000, profit.catalogueCost)

        var snap = engine.apply(
            snapBase,
            BooksAction.SaveReview("Asha", "Great sofa", posted = false),
            nowMs,
        ).snapshot
        val reviewId = snap.reviews.single().id
        snap = engine.apply(snap, BooksAction.MarkReviewPosted(reviewId), nowMs + 1).snapshot
        assertTrue(snap.reviews.single().posted)
        snap = engine.apply(snap, BooksAction.SaveCampaign("Diwali", "10% off sofas"), nowMs + 2).snapshot
        assertEquals(1, snap.campaigns.size)
        snap = engine.apply(snap, BooksAction.SaveDealer("City Homes", "666", "Mysuru"), nowMs + 3).snapshot
        assertEquals("Mysuru", snap.dealers.single().city)
        assertEquals(4, MarketplaceLabels.rows.size)
        assertTrue(DeskMath.designerCopy(snap).contains("Sofa"))
    }

    @Test
    fun deskPageIsOnShowroomMore() {
        assertTrue(BusinessSection.more(Workplace.Showroom).contains(BusinessPage.Desk))
        assertEquals("Showroom desk", BusinessPage.Desk.title)
        assertTrue(BusinessSection.reachable(Workplace.Showroom, BusinessPage.Desk))
        assertFalse(BusinessSection.reachable(Workplace.Factory, BusinessPage.Desk))
    }

    companion object {
        private const val DEAD_STOCK_DAYS_MS = 120L * 86_400_000L
    }
}
