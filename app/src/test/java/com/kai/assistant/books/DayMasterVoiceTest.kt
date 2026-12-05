package com.kai.assistant.books

import com.kai.assistant.tools.LocalCommand
import com.kai.assistant.tools.LocalIntentRouter
import com.kai.assistant.tools.researchQuery
import com.kai.assistant.tools.staysOnDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class DayMasterVoiceTest {
    private val router = LocalIntentRouter()
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = ZonedDateTime.of(2026, 11, 25, 14, 30, 0, 0, zone)
    private val nowMs = now.toInstant().toEpochMilli()
    private var nextId = 0
    private val engine = BooksEngine(zone = zone, ids = { "dm-${nextId++}" })

    @Test
    fun dayMasterPhrasesStayOnThePhone() {
        val phrases = listOf(
            "3 walk-ins today",
            "we had 3 walk ins",
            "Rahul wants a sofa for 45000, advance 10000, deliver Friday",
            "Rahul paid 5000",
            "sold a mattress for 12000 cash",
            "sold a mattress for 12000 on UPI",
            "sold a mattress for 12000 by card",
            "complaint from Rahul, the sofa leg is loose",
            "remind me at 5 to call the carpenter",
            "need 10 sheets of plywood",
            "supplier Ravi sells plywood at 80 a sheet",
            "sofa job is in carpentry",
        )
        phrases.forEach { phrase ->
            val match = router.match(phrase)
            assertNotNull("\"$phrase\" fell through", match)
            assertTrue("\"$phrase\" left the phone", match!!.command.staysOnDevice())
            assertTrue(match.command is LocalCommand.Books)
            assertFalse(match.requiresConfirmation)
            assertNull(researchQuery(phrase))
        }
    }

    @Test
    fun walkInsAddToToday() {
        val first = apply("3 walk-ins today")
        assertEquals(3, first.snapshot.walkIns.single().count)
        assertTrue(first.spoken.contains("Today's walk-ins are 3"))
        val second = engine.apply(first.snapshot, BooksUtterance.parse("add three walk-ins", now)!!, nowMs)
        assertEquals(6, second.snapshot.walkIns.single().count)
        assertTrue(second.spoken.contains("Today's walk-ins are 6"))
        val loose = books("Hey KAI, we got 2 walkins today please") as BooksAction.WalkIns
        assertEquals(2, loose.count)
    }

    @Test
    fun orderKeepsAdvanceAndFriday() {
        val phrases = listOf(
            "Rahul wants a sofa for 45000, advance 10000, deliver Friday" to 10_000L,
            "Rahul wants a sofa for 45,000 advance of 10000 delivery on Friday" to 10_000L,
            "Rahul needs a sofa for 45000 deliver fri" to 0L,
        )
        phrases.forEach { (phrase, advance) ->
            val action = books(phrase) as BooksAction.Order
            assertEquals(phrase, "Rahul", action.customer)
            assertEquals(phrase, "Sofa", action.item)
            assertEquals(phrase, 45_000, action.amount)
            assertEquals(phrase, advance, action.advance)
            val deliver = java.time.Instant.ofEpochMilli(action.deliverEpochMs!!).atZone(zone)
            assertEquals(phrase, 27, deliver.dayOfMonth)
            assertEquals(phrase, 11, deliver.monthValue)
        }
        val saved = apply("Rahul wants a sofa for 45000, advance 10000, deliver Friday")
        assertEquals(10_000, saved.snapshot.money.single().amount)
        assertEquals(MoneyDirection.IN, saved.snapshot.money.single().direction)
        assertTrue(saved.spoken.contains("27 Nov"))
        assertTrue(saved.spoken.contains("I did not message anyone"))
        val restored = booksSnapshotFromJson(saved.snapshot.toJson().toString())
        assertEquals(saved.snapshot, restored)
    }

    @Test
    fun customerPaymentSettlesTheOrder() {
        val ordered = apply("Rahul wants a sofa for 45000, advance 10000, deliver Friday")
        val paid = engine.apply(ordered.snapshot, BooksUtterance.parse("Rahul paid 5000", now)!!, nowMs)
        assertEquals(15_000, paid.snapshot.orders.single().advance)
        assertEquals(MoneyDirection.IN, paid.snapshot.money.last().direction)
        assertEquals(5_000, paid.snapshot.money.last().amount)
        assertTrue(paid.spoken.contains("Rahul"))
        assertTrue(paid.spoken.contains("₹5,000"))
        val loose = books("payment from Rahul of 5000") as BooksAction.Money
        assertEquals(MoneyDirection.IN, loose.direction)
        assertEquals("Rahul", loose.party)
        assertEquals(5_000, loose.amount)
        val me = books("Rahul paid me 5,000") as BooksAction.Money
        assertEquals(5_000, me.amount)
    }

    @Test
    fun counterSaleIsPaidAndSeparateFromAnOrder() {
        val cash = apply("sold a mattress for 12000 cash")
        assertTrue(cash.snapshot.orders.isEmpty())
        assertEquals(Tender.CASH, cash.snapshot.sales.single().tender)
        assertEquals("Mattress", cash.snapshot.sales.single().item)
        assertEquals(12_000, cash.snapshot.sales.single().amount)
        assertEquals(12_000, cash.snapshot.money.single().amount)
        assertTrue(cash.spoken.contains("cash"))
        assertTrue(cash.spoken.contains("counter"))
        assertEquals(Tender.UPI, (books("sold a mattress for 12,000 on UPI") as BooksAction.CounterSale).tender)
        assertEquals(Tender.CARD, (books("sold a mattress for 12000 by card") as BooksAction.CounterSale).tender)
        assertEquals(Tender.UPI, (books("sold a matress for 12000 gpay") as BooksAction.CounterSale).tender)
        val plain = books("sold a mattress for 12000")
        assertTrue(plain is BooksAction.Order)
    }

    @Test
    fun complaintIsSavedWithoutAMessage() {
        val saved = apply("complaint from Rahul, the sofa leg is loose")
        assertEquals("Rahul", saved.snapshot.complaints.single().customer)
        assertEquals("The sofa leg is loose", saved.snapshot.complaints.single().issue)
        assertTrue(saved.spoken.contains("Rahul"))
        assertTrue(saved.spoken.contains("sofa leg"))
        assertTrue(saved.spoken.contains("I did not message anyone"))
        val said = books("Rahul complained the sofa leg is loose") as BooksAction.Complaint
        assertEquals("Rahul", said.customer)
        assertTrue(said.issue.contains("sofa leg"))
        val logged = books("log a complaint from Rahul about the sofa leg is loose") as BooksAction.Complaint
        assertEquals("Rahul", logged.customer)
    }

    @Test
    fun shopTaskIsInTheBooksAndMomStaysAReminder() {
        val action = books("remind me at 5 to call the carpenter") as BooksAction.ShopTask
        assertEquals("call the carpenter", action.title)
        assertEquals("work", action.kind)
        val at = java.time.Instant.ofEpochMilli(action.atEpochMs).atZone(zone)
        assertEquals(17, at.hour)
        assertEquals(0, at.minute)
        assertEquals(25, at.dayOfMonth)
        val saved = apply("remind me at 5 to call the carpenter")
        assertEquals("Call the carpenter", saved.snapshot.tasks.single().title)
        assertTrue(saved.spoken.contains("5:00 p.m."))
        assertTrue(saved.spoken.contains("carpenter"))
        val afternoon = books("remind me at 5 pm to call the carpenter") as BooksAction.ShopTask
        assertEquals(action.atEpochMs, afternoon.atEpochMs)
        val taskWord = books("add a task at 5 to call the carpenter") as BooksAction.ShopTask
        assertTrue(taskWord.title.contains("carpenter"))
        val mom = router.match("remind me at 5 to call mom")!!.command
        assertTrue(mom is LocalCommand.SetReminder)
        assertFalse(mom is LocalCommand.Books)
        assertNull(BooksUtterance.parse("remind me to pay the electricity bill", now))
        assertNull(BooksUtterance.parse("remind me at 5 to call mom", now))
    }

    @Test
    fun materialRequestDoesNotInventAPrice() {
        val saved = apply("need 10 sheets of plywood")
        val order = saved.snapshot.purchaseOrders.single()
        assertEquals("Shop", order.requestedBy)
        assertEquals("Not assigned", order.supplier)
        assertEquals("Plywood 10 sheet", order.lines)
        assertTrue(saved.spoken.contains("nobody was messaged"))
        assertFalse(saved.spoken.contains("₹"))
        val we = books("we need 10 sheets of plywood") as BooksAction.PurchaseOrder
        assertEquals("Plywood 10 sheet", we.lines)
        val shorter = books("I need 10 sheets plywood") as BooksAction.PurchaseOrder
        assertEquals("Plywood 10 sheet", shorter.lines)
        val labour = books("labour needs 10 sheets of plywood") as BooksAction.PurchaseOrder
        assertEquals("Labour", labour.requestedBy)
    }

    @Test
    fun supplierAndBuyerPricesStayOnThePhone() {
        val saved = apply("supplier Ravi sells plywood at 80 a sheet")
        val contact = saved.snapshot.contacts.single()
        assertEquals(TradeRole.SUPPLIER, contact.role)
        assertEquals("Ravi", contact.name)
        assertEquals("Plywood", contact.product)
        assertEquals(80, contact.price)
        assertEquals("sheet", contact.unit)
        assertTrue(saved.spoken.contains("Ravi"))
        assertTrue(saved.spoken.contains("₹80"))
        assertTrue(saved.spoken.contains("I did not message"))
        val updated = engine.apply(
            saved.snapshot,
            BooksUtterance.parse("supplier Ravi sells plywood at 90 per sheet", now)!!,
            nowMs,
        )
        assertEquals(1, updated.snapshot.contacts.size)
        assertEquals(90, updated.snapshot.contacts.single().price)
        val buyer = books("buyer Meena buys sofas at 40000") as BooksAction.TradeContact
        assertEquals(TradeRole.BUYER, buyer.role)
        assertEquals("Meena", buyer.name)
        assertEquals("Sofas", buyer.product)
        assertEquals(40_000, buyer.price)
    }

    @Test
    fun productionStageUpdatesTheSameJob() {
        val saved = apply("sofa job is in carpentry")
        assertEquals(ShopStage.CARPENTRY, saved.snapshot.production.single().stage)
        assertEquals("Sofa", saved.snapshot.production.single().item)
        assertTrue(saved.spoken.contains("Carpentry"))
        val moved = engine.apply(
            saved.snapshot,
            BooksUtterance.parse("move the sofa job to upholstery", now)!!,
            nowMs,
        )
        assertEquals(1, moved.snapshot.production.size)
        assertEquals(ShopStage.UPHOLSTERY, moved.snapshot.production.single().stage)
        val loose = books("the sofa is in carpentry") as BooksAction.Production
        assertEquals(ShopStage.CARPENTRY, loose.stage)
        val withOrder = BooksSnapshot(
            orders = listOf(
                FurnitureOrder("o1", "Rahul", "Sofa", 45_000, 10_000, OrderStatus.ORDERED, nowMs),
            ),
        )
        val started = engine.apply(withOrder, BooksUtterance.parse("sofa job is in carpentry", now)!!, nowMs)
        assertEquals(OrderStatus.IN_PRODUCTION, started.snapshot.orders.single().status)
    }

    @Test
    fun attendanceSalaryQuoteAndGstStayOnThePhone() {
        listOf(
            "Rahul is present today",
            "Rahul is absent today",
            "pay Rahul 8000 salary",
            "Rahul took 2000 advance",
            "quote Priya a sofa for 40000",
            "accept Priya's sofa quote",
            "GST bill for Rahul's sofa",
        ).forEach { phrase ->
            val match = router.match(phrase)
            assertNotNull("\"$phrase\" fell through", match)
            assertTrue(match!!.command.staysOnDevice())
            assertTrue(match.command is LocalCommand.Books)
            assertNull(researchQuery(phrase))
        }
    }

    @Test
    fun attendanceIsOneMarkForTheDay() {
        val present = apply("Rahul is present today")
        assertTrue(present.snapshot.attendance.single().present)
        assertEquals("Rahul", present.snapshot.attendance.single().worker)
        assertTrue(present.spoken.contains("Rahul is present today"))
        val absent = engine.apply(present.snapshot, BooksUtterance.parse("Rahul is absent today", now)!!, nowMs)
        assertEquals(1, absent.snapshot.attendance.size)
        assertFalse(absent.snapshot.attendance.single().present)
        assertTrue(absent.spoken.contains("absent"))
        val loose = books("mark Rahul present") as BooksAction.Attendance
        assertTrue(loose.present)
        assertEquals("Rahul", loose.worker)
        val away = books("Rahul didn't come today") as BooksAction.Attendance
        assertFalse(away.present)
    }

    @Test
    fun salaryIsNotAnAdvance() {
        val salary = apply("pay Rahul 8000 salary")
        val paid = salary.snapshot.wages.single()
        assertEquals(WageKind.SALARY, paid.kind)
        assertEquals("Rahul", paid.worker)
        assertEquals(8_000, paid.amount)
        assertEquals(MoneyDirection.OUT, salary.snapshot.money.single().direction)
        assertFalse(salary.snapshot.money.single().note.contains("advance", ignoreCase = true))
        assertTrue(salary.spoken.contains("Salary"))
        assertTrue(salary.spoken.contains("₹8,000"))
        assertTrue(salary.spoken.contains("I did not send any money"))
        val named = books("Rahul salary 8000") as BooksAction.StaffWage
        assertEquals(WageKind.SALARY, named.kind)
        val advance = apply("Rahul took 2000 advance")
        assertEquals(WageKind.ADVANCE, advance.snapshot.wages.single().kind)
        assertEquals(2_000, advance.snapshot.wages.single().amount)
        assertTrue(advance.snapshot.money.single().note.contains("Advance"))
        assertTrue(advance.spoken.contains("advance"))
        assertFalse(advance.spoken.contains("Salary"))
        val stillAdvance = books("advance 5000 to Sharma Timber") as BooksAction.Money
        assertTrue(stillAdvance.note.contains("Advance"))
        assertEquals("Sharma Timber", stillAdvance.party)
        val took = books("Rahul took an advance of 2000") as BooksAction.StaffWage
        assertEquals(WageKind.ADVANCE, took.kind)
        assertEquals(2_000, took.amount)
    }

    @Test
    fun quoteBecomesAnOrderOnlyWhenAccepted() {
        val quoted = apply("quote Priya a sofa for 40000")
        val quote = quoted.snapshot.orders.single()
        assertEquals(OrderStatus.QUOTE, quote.status)
        assertEquals("Priya", quote.customer)
        assertEquals("Sofa", quote.item)
        assertEquals(40_000, quote.amount)
        assertTrue(quoted.snapshot.money.isEmpty())
        assertTrue(quoted.spoken.contains("not an order yet"))
        val again = books("give Priya a quote for a sofa for 40,000") as BooksAction.Quote
        assertEquals(40_000, again.amount)
        val early = engine.apply(quoted.snapshot, BooksUtterance.parse("GST bill for Priya's sofa", now)!!, nowMs)
        assertEquals(quoted.snapshot, early.snapshot)
        assertTrue(early.spoken.contains("still a quote"))
        assertTrue(early.spoken.contains("I did not file a return"))
        val accepted = engine.apply(quoted.snapshot, BooksUtterance.parse("accept Priya's sofa quote", now)!!, nowMs)
        assertEquals(1, accepted.snapshot.orders.size)
        assertEquals(OrderStatus.ORDERED, accepted.snapshot.orders.single().status)
        assertTrue(accepted.spoken.contains("now an order"))
        assertTrue(accepted.spoken.contains("I did not message anyone"))
        val loose = books("accept the quote for Priya sofa") as BooksAction.AcceptQuote
        assertEquals("Priya", loose.customer)
        assertEquals("Sofa", loose.item)
    }

    @Test
    fun gstBillSpeaksTheInclusiveSplitAndSavesNothing() {
        val (taxable, cgst, sgst) = gstInclusiveSplit(40_000)
        assertEquals(40_000, taxable + cgst + sgst)
        assertEquals(3_051, cgst)
        assertEquals(3_051, sgst)
        assertEquals("9401", furnitureHsn("Sofa"))
        assertEquals("9403", furnitureHsn("Bed"))
        val ordered = apply("Rahul wants a sofa for 45000, advance 10000, deliver Friday")
        val bill = engine.apply(ordered.snapshot, BooksUtterance.parse("GST bill for Rahul's sofa", now)!!, nowMs)
        assertEquals(ordered.snapshot, bill.snapshot)
        val split = gstInclusiveSplit(45_000)
        assertEquals(45_000, split.first + split.second + split.third)
        assertTrue(bill.spoken.contains("inclusive of 18% GST"))
        assertTrue(bill.spoken.contains("CGST"))
        assertTrue(bill.spoken.contains("SGST"))
        assertTrue(bill.spoken.contains(formatRupees(split.first)))
        assertTrue(bill.spoken.contains("HSN 9401"))
        assertTrue(bill.spoken.contains("I did not file a return"))
        assertFalse(bill.spoken.contains("http"))
        val plain = books("gst invoice for Rahul sofa") as BooksAction.GstBill
        assertEquals("Rahul", plain.customer)
        assertEquals("Sofa", plain.item)
        val missing = apply("GST bill for Nobody's table")
        assertTrue(missing.snapshot.orders.isEmpty())
        assertTrue(missing.spoken.contains("Nothing was saved"))
        assertTrue(missing.spoken.contains("I did not file a return"))
    }

    @Test
    fun materialListAndSupplierTotalStayOnThePhone() {
        listOf("need 10 teak", "total bill 15000 from Ravi").forEach { phrase ->
            val match = router.match(phrase)
            assertNotNull("\"$phrase\" fell through", match)
            assertTrue(match!!.command.staysOnDevice())
            assertTrue(match.command is LocalCommand.Books)
            assertNull(researchQuery(phrase))
        }
        val bare = books("need 10 teak") as BooksAction.PurchaseOrder
        assertEquals("", bare.supplier)
        assertEquals("Teak 10", bare.lines)
        val contact = apply("supplier Ravi sells teak at 1500 a sheet")
        assertEquals("Ravi", contact.snapshot.contacts.single().name)
        assertEquals("Teak", contact.snapshot.contacts.single().product)
        val request = engine.apply(contact.snapshot, bare, nowMs)
        val order = request.snapshot.purchaseOrders.single()
        assertEquals("Ravi", order.supplier)
        assertEquals("Teak 10", order.lines)
        assertTrue(request.spoken.contains("The list is for Ravi"))
        assertFalse(request.spoken.contains("₹"))
        assertFalse(request.spoken.contains("1500"))
        val bill = engine.apply(
            request.snapshot,
            books("total bill 15000 from Ravi"),
            nowMs,
        )
        val due = bill.snapshot.dues.single()
        assertEquals("Ravi", due.party)
        assertEquals(DueParty.SUPPLIER, due.who)
        assertEquals(15_000L, due.amount)
        assertTrue(due.order.contains("Teak"))
        assertFalse(due.paid)
        assertTrue(bill.snapshot.money.isEmpty())
        assertTrue(bill.spoken.contains("I did not send any money"))
        val notice = bill.ownerNotice
        assertNotNull(notice)
        assertEquals("Money due: Ravi", notice!!.title)
        assertTrue(notice.body.contains("₹15,000"))
        assertTrue(notice.body.contains("Teak"))
        assertTrue(notice.body.contains("I did not pay"))
        assertTrue(notice.body.contains("did not send UPI"))
        val marked = engine.apply(bill.snapshot, BooksAction.MarkMoneyDuePaid(due.id), nowMs)
        assertTrue(marked.snapshot.dues.single().paid)
        assertTrue(marked.snapshot.money.isEmpty())
        assertNull(marked.ownerNotice)
    }

    @Test
    fun olderBooksFileStillLoads() {
        val raw = """{"version":1,"orders":[{"id":"o","customer":"A","item":"Bed","amount":1,"advance":0,"status":"ORDERED","at":1}]}"""
        val snapshot = booksSnapshotFromJson(raw)
        assertEquals(1, snapshot.orders.single().amount)
        assertNull(snapshot.orders.single().deliverEpochMs)
        assertTrue(snapshot.walkIns.isEmpty())
        assertTrue(snapshot.sales.isEmpty())
        assertTrue(snapshot.tasks.isEmpty())
        assertTrue(snapshot.contacts.isEmpty())
        assertTrue(snapshot.production.isEmpty())
    }

    private fun books(phrase: String): BooksAction {
        val parsed = BooksUtterance.parse(phrase, now)
        assertNotNull(phrase, parsed)
        assertTrue(phrase, router.match(phrase)!!.command is LocalCommand.Books)
        return parsed!!
    }

    private fun apply(phrase: String): BooksOutcome {
        val action = BooksUtterance.parse(phrase, now) ?: error("Did not understand: $phrase")
        return engine.apply(BooksSnapshot(), action, nowMs)
    }
}
