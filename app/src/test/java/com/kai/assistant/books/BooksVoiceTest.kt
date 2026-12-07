package com.kai.assistant.books

import com.kai.assistant.tools.LocalCommand
import com.kai.assistant.tools.LocalIntentRouter
import com.kai.assistant.tools.planLocalSteps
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

class BooksVoiceTest {
    private val router = LocalIntentRouter()
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = ZonedDateTime.of(2026, 11, 25, 14, 30, 0, 0, zone)

    @Test
    fun ownerPhrasesStayOnThePhone() {
        val phrases = listOf(
            "I paid 5000 to the wood supplier",
            "Hey KAI, I paid 5000 to the wood supplier",
            "Rahul owes me 12000",
            "electricity bill 2400 due on the 5th",
            "sold a sofa for 45000 advance 10000",
            "Hey KAI, sold a sofa for 45000 advance 10000 please",
        )
        phrases.forEach { phrase ->
            val match = router.match(phrase)
            assertNotNull("\"$phrase\" fell through to chat", match)
            assertTrue(match!!.command is LocalCommand.Books)
            assertTrue(match.command.staysOnDevice())
            assertFalse(match.requiresConfirmation)
            assertFalse(match.command is LocalCommand.SendWhatsApp)
            assertFalse(match.command is LocalCommand.CallContact)
            assertFalse(match.command is LocalCommand.SendSms)
        }
    }

    @Test
    fun paidToTheWoodSupplierIsMoneyOut() {
        val action = books("I paid 5000 to the wood supplier") as BooksAction.Money
        assertEquals(MoneyDirection.OUT, action.direction)
        assertEquals(MoneyScope.BUSINESS, action.scope)
        assertEquals(5_000, action.amount)
        assertEquals("Wood Supplier", action.party)
    }

    @Test
    fun rahulOwesMeIsAReceivable() {
        val action = books("Rahul owes me 12000") as BooksAction.Receivable
        assertEquals("Rahul", action.customer)
        assertEquals(12_000, action.amount)
    }

    @Test
    fun electricityBillLandsOnTheNextFifth() {
        val action = books("electricity bill 2400 due on the 5th") as BooksAction.Bill
        assertEquals(BillKind.ELECTRICITY, action.kind)
        assertEquals(2_400, action.amount)
        val due = java.time.Instant.ofEpochMilli(action.dueEpochMs!!).atZone(zone)
        assertEquals(5, due.dayOfMonth)
        assertEquals(12, due.monthValue)
        assertEquals(2026, due.year)
    }

    @Test
    fun sofaSaleCarriesAmountAndAdvance() {
        val action = books("sold a sofa for 45000 advance 10000") as BooksAction.Order
        assertEquals("Sofa", action.item)
        assertEquals(45_000, action.amount)
        assertEquals(10_000, action.advance)
        assertEquals("", action.customer)
    }

    @Test
    fun otherBooksPhrases() {
        val personal = books("personal expense 400 for lunch") as BooksAction.Money
        assertEquals(MoneyScope.PERSONAL, personal.scope)
        assertEquals(400, personal.amount)
        val labour = books("labour due to Raju 800") as BooksAction.Labour
        assertEquals("Raju", labour.worker)
        assertFalse(labour.paid)
        val summary = books("how are the books") as BooksAction.Summary
        assertEquals(SummaryFocus.ALL, summary.focus)
        assertTrue(books("what do i owe") is BooksAction.Summary)
        assertTrue(books("who owes me") is BooksAction.Summary)
        val lunch = books("personal lunch 400") as BooksAction.Money
        assertEquals(MoneyScope.PERSONAL, lunch.scope)
        assertEquals(MoneyDirection.OUT, lunch.direction)
        assertEquals(400, lunch.amount)
        assertEquals("Lunch", lunch.party)
        val lunchNamed = books("a personal lunch 400") as BooksAction.Money
        assertEquals("Lunch", lunchNamed.party)
        val demoLunch = books("demo personal lunch 400") as BooksAction.Money
        assertEquals("Demo Lunch", demoLunch.party)
        val rent = books("rent 15000") as BooksAction.Bill
        assertEquals(BillKind.RENT, rent.kind)
        assertEquals(15_000, rent.amount)
        assertNull(rent.dueEpochMs)
        assertEquals("Rent", rent.label)
        val demoRent = books("demo rent 15000") as BooksAction.Bill
        assertEquals("Demo Rent", demoRent.label)
        assertNull(demoRent.dueEpochMs)
        val loan = books("bank loan 50000") as BooksAction.OwnerDebt
        assertEquals("Bank", loan.lender)
        assertEquals(50_000, loan.amount)
        assertNull(loan.dueEpochMs)
        val demoLoan = books("a demo bank loan 50000") as BooksAction.OwnerDebt
        assertEquals("Demo Bank", demoLoan.lender)
        val paidRent = books("I paid 15000 for rent") as BooksAction.Money
        assertEquals(MoneyDirection.OUT, paidRent.direction)
        assertEquals(MoneyScope.BUSINESS, paidRent.scope)
        assertEquals(15_000, paidRent.amount)
        assertEquals("Rent", paidRent.party)
        val debt = books("I owe the bank 200000") as BooksAction.OwnerDebt
        assertEquals("Bank", debt.lender)
        val vendor = books("I owe the wood supplier 15000 due on the 10th") as BooksAction.MoneyOwed
        assertEquals("Wood Supplier", vendor.party)
        assertEquals(com.kai.assistant.books.DueParty.SUPPLIER, vendor.who)
        assertEquals(10, java.time.Instant.ofEpochMilli(vendor.dueEpochMs!!).atZone(zone).dayOfMonth)
        val owed = books("owe supplier DemoMart 3000") as BooksAction.MoneyOwed
        assertEquals("Demomart", owed.party)
        assertEquals(com.kai.assistant.books.DueParty.SUPPLIER, owed.who)
        assertEquals(3000, owed.amount)
    }

    @Test
    fun debtToANameSavesOnThePhone() {
        val phrases = listOf(
            "I owe 322000 to Poppy mattress" to 322_000L,
            "I have a debt of 322000 to Poppy mattress" to 322_000L,
            "I have a depth of 3 lakh 22,000 to Poppy mattress" to 322_000L,
            "Io Treac 22,000 to Poppy mattress" to 22_000L,
        )
        phrases.forEach { (phrase, rupees) ->
            val match = router.match(phrase)
            assertNotNull("\"$phrase\" fell through to chat", match)
            assertTrue(match!!.command.staysOnDevice())
            val debt = (match.command as LocalCommand.Books).action as BooksAction.OwnerDebt
            assertEquals(phrase, "Poppy Mattress", debt.lender)
            assertEquals(phrase, rupees, debt.amount)
            val outcome = BooksEngine(zone = zone, ids = { "debt" }).apply(
                BooksSnapshot(),
                debt,
                now.toInstant().toEpochMilli(),
            )
            assertEquals(rupees, outcome.snapshot.debts.single().balance)
            assertEquals("Poppy Mattress", outcome.snapshot.debts.single().lender)
            assertTrue(outcome.spoken.contains("Poppy Mattress"))
            assertTrue(outcome.spoken.contains(formatRupees(rupees)))
            assertFalse(outcome.spoken.contains("say \"I owe"))
        }
        val parsed = parseLeadingRupees("3 lakh 22000")
        assertEquals(322_000L, parsed?.first)
        assertEquals("", parsed?.second)
    }

    @Test
    fun saleAndLabourMaterialStayInTheBooks() {
        val sale = books("sold a sofa for 25000") as BooksAction.Order
        assertEquals("Sofa", sale.item)
        assertEquals(25_000, sale.amount)
        assertEquals(0, sale.advance)
        val recorded = books("You recorded selling a sofa for 25,000") as BooksAction.Order
        assertEquals("Sofa", recorded.item)
        assertEquals(25_000, recorded.amount)
        val spoken = books("I sold a sofa for 25000") as BooksAction.Order
        assertEquals(25_000, spoken.amount)

        val labour = books("labour needs 10 sheets of plywood") as BooksAction.PurchaseOrder
        assertEquals("Labour", labour.requestedBy)
        assertEquals("", labour.supplier)
        assertEquals("Plywood 10 sheet", labour.lines)
        val american = books("that labor needs 10 sheets of plywood") as BooksAction.PurchaseOrder
        assertEquals("Plywood 10 sheet", american.lines)

        val both = "You recorded selling a sofa for 25,000, and that labor needs 10 sheets of plywood."
        val plan = planLocalSteps(both) { router.match(it) }
        assertEquals(2, plan!!.size)
        assertTrue(plan[0].command is LocalCommand.Books)
        assertTrue(plan[1].command is LocalCommand.Books)
        val order = (plan[0].command as LocalCommand.Books).action as BooksAction.Order
        val request = (plan[1].command as LocalCommand.Books).action as BooksAction.PurchaseOrder
        assertEquals(25_000, order.amount)
        assertEquals("Plywood 10 sheet", request.lines)
        assertNull(researchQuery(both))
        assertNull(researchQuery("sold a sofa for 25000"))
        assertNull(researchQuery("labour needs 10 sheets of plywood"))
    }

    @Test
    fun callsAndMessagesAreNotBooks() {
        assertTrue(router.match("call the wood supplier")!!.command is LocalCommand.CallContact)
        assertFalse(router.match("whatsapp kaif the sofa is ready")!!.command is LocalCommand.Books)
        assertNull(BooksUtterance.parse("call the wood supplier", now))
        assertNull(BooksUtterance.parse("whatsapp kaif the sofa is ready", now))
        assertNull(BooksUtterance.parse("remind me to pay the electricity bill", now))
    }

    private fun books(phrase: String): BooksAction {
        val parsed = BooksUtterance.parse(phrase, now)
        assertNotNull(phrase, parsed)
        assertTrue(router.match(phrase)!!.command is LocalCommand.Books)
        return parsed!!
    }
}
