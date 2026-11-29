package com.kai.assistant.daymaster

import com.kai.assistant.books.BooksAction
import com.kai.assistant.books.BooksEngine
import com.kai.assistant.books.DueParty
import com.kai.assistant.books.PayBasis
import com.kai.assistant.books.PieceLog
import com.kai.assistant.books.PriceLine
import com.kai.assistant.books.ShopRole
import com.kai.assistant.books.ShopWorker
import com.kai.assistant.books.TradeRole
import com.kai.assistant.books.BooksSnapshot
import com.kai.assistant.books.BooksStore
import com.kai.assistant.books.FurnitureOrder
import com.kai.assistant.books.OrderSketch
import com.kai.assistant.books.OrderStatus
import com.kai.assistant.books.ShopTask
import com.kai.assistant.books.WalkInDay
import com.kai.assistant.books.booksSnapshotFromJson
import com.kai.assistant.ui.navigation.KaiDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

class BusinessSectionTest {
    @Test
    fun showroomAndFactoryKeepTheirOwnPages() {
        assertEquals(KaiDestination.Business.route, "business")
        assertEquals(
            listOf(BusinessTab.Home, BusinessTab.Floor, BusinessTab.Orders, BusinessTab.Counter, BusinessTab.More),
            BusinessSection.tabs(Workplace.Showroom),
        )
        assertEquals(
            listOf(BusinessTab.Home, BusinessTab.Make, BusinessTab.Materials, BusinessTab.Staff, BusinessTab.More),
            BusinessSection.tabs(Workplace.Factory),
        )
        assertEquals("POS", BusinessTab.Counter.label)
        assertEquals("Note down order", BusinessPage.NoteOrder.title)
        assertEquals(
            listOf(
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
            ),
            BusinessSection.more(Workplace.Showroom),
        )
        assertEquals(
            listOf(BusinessPage.Floor, BusinessPage.NoteOrder, BusinessPage.Counter),
            BusinessSection.shortcuts(Workplace.Showroom),
        )
        assertEquals(
            listOf(BusinessPage.NoteOrder, BusinessPage.Make, BusinessPage.Materials, BusinessPage.Staff),
            BusinessSection.shortcuts(Workplace.Factory),
        )

        val home = BusinessPlace()
        assertEquals(Workplace.Showroom, home.workplace)
        assertEquals(BusinessPage.Home, home.page)
        val floor = BusinessSection.open(home, BusinessPage.Floor)
        assertEquals(BusinessPage.Floor, floor.page)
        assertEquals(false, floor.moreOpen)
        val factory = BusinessSection.switchWorkplace(floor, Workplace.Factory)
        assertEquals(Workplace.Factory, factory.workplace)
        assertEquals(BusinessPage.Home, factory.page)

        val noted = BusinessSection.open(home, BusinessPage.NoteOrder)
        assertEquals(BusinessPage.NoteOrder, noted.page)
        assertEquals(BusinessTab.Orders, BusinessSection.tabFor(Workplace.Showroom, noted.page))
        assertEquals(BusinessTab.Home, BusinessSection.tabFor(Workplace.Factory, BusinessPage.NoteOrder))
        val gst = BusinessSection.open(home, BusinessPage.Gst)
        assertEquals(BusinessPage.Gst, gst.page)
        assertEquals(BusinessTab.More, BusinessSection.tabFor(Workplace.Showroom, gst.page))
        assertEquals(BusinessPage.Home, BusinessSection.switchWorkplace(gst, Workplace.Factory).page)

        val tasks = BusinessSection.open(BusinessPlace(Workplace.Factory), BusinessPage.Tasks)
        assertEquals(BusinessPage.Tasks, tasks.page)
        assertEquals(BusinessTab.More, BusinessSection.tabFor(Workplace.Factory, tasks.page))
        assertEquals(BusinessPage.Home, BusinessSection.open(BusinessPlace(Workplace.Factory), BusinessPage.Floor).page)
        assertEquals(true, BusinessSection.openMore(home).moreOpen)
    }

    @Test
    fun homeCountsReadTheBooks() {
        val zone = ZoneId.of("Asia/Kolkata")
        val now = ZonedDateTime.of(2026, 11, 29, 17, 0, 0, 0, zone)
        val day = now.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        val snapshot = BooksSnapshot(
            walkIns = listOf(WalkInDay("w", day, 4)),
            orders = listOf(
                FurnitureOrder("o", "Rahul", "Sofa", 45_000, 10_000, OrderStatus.ORDERED, day),
                FurnitureOrder("q", "Priya", "Bed", 20_000, 0, OrderStatus.QUOTE, day),
            ),
            tasks = listOf(ShopTask("t", "Call the carpenter", now.toInstant().toEpochMilli(), "work")),
        )
        val home = BusinessSection.home(snapshot, now.toInstant().toEpochMilli(), zone)
        assertEquals(4, home.walkInsToday)
        assertEquals(1, home.openOrders)
        assertEquals(35_000, home.toCollect)
        assertEquals(1, home.tasksToday)
    }

    @Test
    fun savingAWalkInFromTheBusinessScreenWritesTheBooksFile() {
        val file = File.createTempFile("kai-books", ".json")
        file.deleteOnExit()
        val store = BooksStore(file, BooksEngine(ZoneId.of("Asia/Kolkata")))
        val now = ZonedDateTime.of(2026, 11, 29, 17, 0, 0, 0, ZoneId.of("Asia/Kolkata"))
            .toInstant().toEpochMilli()
        assertNull(BusinessDesk.walkIns(0))
        val added = BusinessDesk.walkIns(3)
        assertNotNull(added)
        store.apply(added!!, now)
        val loaded = booksSnapshotFromJson(file.readText())
        assertEquals(3, loaded.walkIns.single().count)
        store.apply(BusinessDesk.walkIns(-1)!!, now)
        assertEquals(2, booksSnapshotFromJson(file.readText()).walkIns.single().count)
    }

    @Test
    fun noteDownOrderSavesPriceAdvanceQtyAndSketch() {
        val sketch = OrderSketch.encode(listOf("#F4F7FF" to "10,20 30,40", "eraser" to "8,8 12,14"))
        assertEquals(2, OrderSketch.decode(sketch).size)
        val action = BusinessDesk.noteOrder(
            customer = "Rahul",
            phone = "9845012345",
            item = "Sofa",
            notes = "Left arm loose",
            qty = "2",
            unit = "pcs",
            priority = "Medium",
            amount = "45000",
            advance = "10000",
            sketch = sketch,
            photos = listOf("/data/order-photos/sofa.jpg"),
        )
        assertNotNull(action)
        action as BooksAction.Order
        assertEquals(45_000, action.amount)
        assertEquals(10_000, action.advance)
        assertEquals(2, action.qty)
        assertEquals("pcs", action.unit)
        assertEquals("Medium", action.priority)
        assertEquals(sketch, action.sketch)

        val file = File.createTempFile("kai-books", ".json")
        file.deleteOnExit()
        val store = BooksStore(file, BooksEngine())
        store.apply(action, 1_700_000_000_000L)
        val saved = booksSnapshotFromJson(file.readText()).orders.single()
        assertEquals(45_000, saved.amount)
        assertEquals(10_000, saved.advance)
        assertEquals(2, saved.qty)
        assertEquals("pcs", saved.unit)
        assertEquals("Medium", saved.priority)
        assertEquals(sketch, saved.sketch)
        assertEquals("/data/order-photos/sofa.jpg", saved.photos.single())
    }

    @Test
    fun catalogueSaveWritesTheBooksFile() {
        val action = BusinessDesk.catalogue("Sofa", "Seating", "45000", "28000", "84 inch")
        assertNotNull(action)
        val file = File.createTempFile("kai-books", ".json")
        file.deleteOnExit()
        val store = BooksStore(file, BooksEngine())
        store.apply(action!!, 1L)
        val piece = booksSnapshotFromJson(file.readText()).catalogue.single()
        assertEquals("Sofa", piece.name)
        assertEquals("Seating", piece.category)
        assertEquals(45_000, piece.price)
        assertEquals(28_000, piece.cost)
        assertEquals("84 inch", piece.size)
        assertEquals(BusinessPage.Catalogue, BusinessSection.open(BusinessPlace(), BusinessPage.Catalogue).page)
    }

    @Test
    fun moneyDueSaveWritesTheBooksFile() {
        val zone = ZoneId.of("Asia/Kolkata")
        val now = java.time.ZonedDateTime.of(2026, 11, 29, 17, 0, 0, 0, zone).toInstant().toEpochMilli()
        val action = BusinessDesk.moneyDue("Sharma Timber", DueParty.SUPPLIER, "12000", "2026-12-05", now, zone)
        assertNotNull(action)
        val file = File.createTempFile("kai-books", ".json")
        file.deleteOnExit()
        val store = BooksStore(file, BooksEngine(zone))
        val saved = store.apply(action!!, now)
        val due = booksSnapshotFromJson(file.readText()).dues.single()
        assertEquals("Sharma Timber", due.party)
        assertEquals(DueParty.SUPPLIER, due.who)
        assertEquals(12_000, due.amount)
        assertEquals(false, due.paid)
        assertNotNull(due.dueEpochMs)
        val paid = store.apply(BooksAction.MarkMoneyDuePaid(saved.snapshot.dues.single().id), now)
        assertEquals(true, booksSnapshotFromJson(file.readText()).dues.single().paid)
        assertTrue(paid.spoken.contains("did not send any money"))
        assertEquals(
            BusinessPage.MoneyDue,
            BusinessSection.open(BusinessPlace(Workplace.Factory), BusinessPage.MoneyDue).page,
        )
    }

    @Test
    fun threeDayMasterScreensExposeTheirLabels() {
        assertEquals(BusinessPage.Materials, BusinessSection.page(BusinessTab.Materials))
        assertEquals(BusinessPage.Staff, BusinessSection.page(BusinessTab.Staff))
        assertEquals(DayMasterScreens.Materials.title, BusinessPage.Materials.title)
        assertEquals("Morning material run", DayMasterScreens.Materials.subtitle)
        assertEquals("+ Add", DayMasterScreens.Materials.add)
        assertEquals("Share worker link", DayMasterScreens.Materials.share)
        assertEquals("Auto-order", DayMasterScreens.Materials.autoOrder)
        assertEquals("TODAY'S REQUIRED MATERIALS", DayMasterScreens.Materials.heading)
        assertEquals("No requests yet. Share the worker link or tap Add.", DayMasterScreens.Materials.empty)

        assertEquals(DayMasterScreens.Staff.title, BusinessPage.Staff.title)
        assertEquals("2 active staff", DayMasterScreens.Staff.active(2))
        assertEquals("+ Add", DayMasterScreens.Staff.add)
        assertEquals("unmarked", DayMasterScreens.Staff.unmarked)
        assertEquals("Save worker", DayMasterScreens.Staff.save)
        assertEquals("Worker name", DayMasterScreens.Staff.name)
        assertEquals("Phone", DayMasterScreens.Staff.phone)
        assertEquals("Role", DayMasterScreens.Staff.role)
        assertEquals("Rate", DayMasterScreens.Staff.rate)
        assertEquals("All", DayMasterScreens.Staff.roles.first())
        assertTrue(DayMasterScreens.Staff.roles.contains("Polish"))
        assertTrue(DayMasterScreens.Staff.pay.containsAll(listOf("Daily", "Monthly", "Per piece")))
        assertEquals("₹/pc", PayBasis.PIECE.per)
        assertEquals("₹/mo", PayBasis.MONTHLY.per)
        assertEquals("R", BusinessDesk.initial("Raju"))
        val polish = ShopWorker("w", "Raju", "", ShopRole.POLISH, PayBasis.PIECE, 40)
        assertEquals("Polish", BusinessDesk.makes(BooksSnapshot(), "Raju", ShopRole.POLISH))
        val sofa = BooksSnapshot(pieces = listOf(PieceLog("p", "Raju", "Charli Sofa", 2, 500, 1L)))
        val makes = BusinessDesk.makes(sofa, polish.name, polish.role)
        assertEquals("Polish, Charli Sofa", makes)
        assertTrue(!makes.contains("₹"))
        assertTrue(!makes.contains("/pc") && !makes.contains("/mo") && !makes.contains("/day"))
        assertEquals("Carpenter", BusinessDesk.makes(BooksSnapshot(), "Amit", ShopRole.CARPENTER))

        assertEquals(DayMasterScreens.Network.title, BusinessPage.Contacts.title)
        assertEquals("Buyers, suppliers & live price comparison", DayMasterScreens.Network.subtitle)
        assertEquals(listOf("Buyers", "Suppliers", "Compare"), DayMasterScreens.Network.tabs)
        assertEquals("Call", DayMasterScreens.Network.call)
        assertEquals("WhatsApp", DayMasterScreens.Network.whatsApp)
        assertEquals("Edit", DayMasterScreens.Network.edit)
        assertEquals("Delete", DayMasterScreens.Network.delete)
        assertEquals("Shop name", DayMasterScreens.Network.shop)
        assertEquals("Person", DayMasterScreens.Network.person)

        val zone = ZoneId.of("Asia/Kolkata")
        val now = java.time.ZonedDateTime.of(2026, 11, 29, 17, 0, 0, 0, zone).toInstant().toEpochMilli()
        val file = File.createTempFile("kai-books", ".json")
        file.deleteOnExit()
        val store = BooksStore(file, BooksEngine(zone))
        val worker = BusinessDesk.worker("Raju", "9811111111", ShopRole.POLISH, PayBasis.PIECE, "40")
        assertNotNull(worker)
        store.apply(worker!!, now)
        val savedWorker = booksSnapshotFromJson(file.readText()).workers.single()
        assertEquals("Raju", savedWorker.name)
        assertEquals(ShopRole.POLISH, savedWorker.role)
        assertEquals(PayBasis.PIECE, savedWorker.pay)
        assertEquals(40, savedWorker.rate)
        assertEquals("unmarked", BusinessDesk.attendanceWord(store.books.value, "Raju", now, zone))
        assertTrue(store.books.value.money.isEmpty())

        val contact = BusinessDesk.network(
            TradeRole.SUPPLIER,
            "Ravi Timber",
            "Ravi",
            "9800000001",
            listOf(PriceLine("Teak", 1500, "sheet")),
        )
        assertNotNull(contact)
        store.apply(contact!!, now)
        val saved = booksSnapshotFromJson(file.readText()).contacts.single()
        assertEquals("Ravi Timber", saved.shop)
        assertEquals("Ravi", saved.name)
        assertEquals("9800000001", saved.phone)
        assertEquals("Teak", saved.lines.single().product)
        assertEquals(1500, saved.lines.single().price)
        val compared = BusinessDesk.compare(store.books.value.contacts)
        assertEquals("Teak", compared.single().product)
        assertEquals("Ravi" to 1500L, compared.single().offers.single())
        store.apply(BooksAction.DeleteContact(saved.id), now)
        assertTrue(booksSnapshotFromJson(file.readText()).contacts.isEmpty())
    }
}
