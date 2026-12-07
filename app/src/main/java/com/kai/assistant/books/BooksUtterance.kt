package com.kai.assistant.books

import com.kai.assistant.business.MaterialRequestParser
import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

/**
 * Turns a books sentence into a ledger entry. Returns null when the sentence is not books,
 * so calls, messages and other phone commands keep their own matchers.
 */
object BooksUtterance {
    private const val AMOUNT = """(?<amount>\d+(?:\.\d+)?)(?:\s*(?<unit>k|thousand|lakh|lakhs|lac|lacs))?"""
    private const val ADVANCE =
        """(?:\s+advance(?:\s+of)?\s+(?<advance>\d+(?:\.\d+)?)(?:\s*(?<advanceUnit>k|thousand|lakh|lakhs|lac|lacs))?)?"""
    private const val DAY = """(?<day>\d{1,2})(?:st|nd|rd|th)?"""
    private const val BILL_KIND = """(?<kind>rent|electricity|electric|power|current|water|bescom)"""

    fun parse(raw: String, now: ZonedDateTime = ZonedDateTime.now()): BooksAction? {
        val text = prepare(raw)
        if (text.isBlank()) return null
        summary(text)?.let { return it }
        markBill(text)?.let { return it }
        bill(text, now)?.let { return it }
        walkIns(text)?.let { return it }
        attendance(text)?.let { return it }
        staffWage(text)?.let { return it }
        shopQuote(text)?.let { return it }
        acceptQuote(text)?.let { return it }
        gstBill(text)?.let { return it }
        shopTask(text, now)?.let { return it }
        counterSale(text)?.let { return it }
        order(text, now)?.let { return it }
        complaint(text)?.let { return it }
        production(text)?.let { return it }
        tradeContact(text)?.let { return it }
        supplierTotal(text)?.let { return it }
        customerPayment(text)?.let { return it }
        labour(text, now)?.let { return it }
        labourMaterial(text)?.let { return it }
        shopMaterial(text)?.let { return it }
        material(text)?.let { return it }
        receivable(text)?.let { return it }
        debt(text, now)?.let { return it }
        vendor(text, now)?.let { return it }
        money(text)?.let { return it }
        return null
    }

    private fun prepare(raw: String): String {
        var text = raw.lowercase()
            .replace(Regex("""\b([ap])\s*\.\s*m\b\.?"""), "$1m")
            .replace("₹", " ")
            .replace(Regex("""\b(?:rs\.?|rupees?|inr)\b"""), " ")
            .replace(Regex("""\blabor\b"""), "labour")
            .replace(Regex("""\bdepth\b"""), "debt")
            .replace(Regex("""\b(?:io|i)\s+treac\b"""), "i owe")
            .replace(Regex("""\bpayed\b"""), "paid")
            .replace(Regex("""\b(?:compaint|complant|complain)\b"""), "complaint")
            .replace(Regex("""\b(?:matress|mattras|matrass)\b"""), "mattress")
            .replace(Regex("""\bply\s+wood\b"""), "plywood")
            .replace(Regex("""\b(?:upholstry|upholstery)\b"""), "upholstery")
            .replace(Regex("""\b(?:carpentar|carpainter|karpenter)\b"""), "carpenter")
            .replace(",", "")
            .replace(Regex("""[?.!]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        text = Regex("""^(?:hey\s+kai\s+)+""").replace(text, "")
        text = Regex("""^(?:please\s+)+""").replace(text, "")
        text = Regex("""\s+please$""").replace(text, "")
        return text.trim()
    }

    private fun summary(text: String): BooksAction.Summary? {
        val all = setOf(
            "business summary",
            "books summary",
            "how are the books",
            "how are my books",
            "how are the business books",
            "how's the business",
            "hows the business",
            "how is the business",
            "show my books",
            "show the books",
            "show business books",
            "open books",
            "open the books",
            "open business books",
            "open my books",
            "business books",
            "my books",
        )
        if (text in all || text.startsWith("how are the books") || text.startsWith("how are my books")) {
            return BooksAction.Summary(SummaryFocus.ALL)
        }
        if (text in setOf("what do i owe", "what i owe", "how much do i owe", "who do i owe", "what's my debt", "whats my debt", "what is my debt", "my debt") ||
            text.startsWith("what do i owe") || text.startsWith("how much do i owe")
        ) {
            return BooksAction.Summary(SummaryFocus.I_OWE)
        }
        if (text in setOf("who owes me", "who owes us", "what's owed to me", "whats owed to me", "what is owed to me", "customer pending", "pending money")) {
            return BooksAction.Summary(SummaryFocus.OWED_TO_ME)
        }
        if (text in setOf("sales today", "today's sales", "todays sales", "sales this month", "how much did i sell", "what's my sales", "whats my sales", "what are my sales")) {
            return BooksAction.Summary(SummaryFocus.SALES)
        }
        if (text in setOf("money in today", "money out today", "cash today")) {
            return BooksAction.Summary(SummaryFocus.CASH_TODAY)
        }
        if (text in setOf("money this week", "cash this week")) {
            return BooksAction.Summary(SummaryFocus.CASH_WEEK)
        }
        if (text in setOf("money this month", "cash this month")) {
            return BooksAction.Summary(SummaryFocus.CASH_MONTH)
        }
        return null
    }

    private fun markBill(text: String): BooksAction? {
        val patterns = listOf(
            Regex("""^(?:mark\s+)?(?:the\s+)?$BILL_KIND\s+bill\s+(?:as\s+)?paid$"""),
            Regex("""^paid\s+(?:the\s+)?$BILL_KIND\s+bill$"""),
            Regex("""^(?:mark\s+)?(?:the\s+)?$BILL_KIND\s+paid$"""),
        )
        val match = patterns.firstNotNullOfOrNull { it.matchEntire(text) } ?: return null
        return BooksAction.MarkBillPaid(kind = billKind(match.groups["kind"]?.value.orEmpty()))
    }

    private fun bill(text: String, now: ZonedDateTime): BooksAction? {
        val specific = Regex("""^$BILL_KIND(?:\s+bill)?\s+$AMOUNT\s+due\s+on\s+(?:the\s+)?$DAY$""").matchEntire(text)
        if (specific != null) {
            val amount = amount(specific) ?: return null
            val due = dueDay(specific, now) ?: return null
            val kind = billKind(specific.groups["kind"]?.value.orEmpty())
            return BooksAction.Bill(kind, kind.label, amount, due)
        }
        val other = Regex(
            """^(?:other|misc|miscellaneous)\s+bill\s+(?<label>.+?)\s+$AMOUNT\s+due\s+on\s+(?:the\s+)?$DAY$""",
        ).matchEntire(text)
        if (other != null) {
            val amount = amount(other) ?: return null
            val due = dueDay(other, now) ?: return null
            return BooksAction.Bill(BillKind.OTHER, titleParty(other.groups["label"]?.value.orEmpty()), amount, due)
        }
        val named = Regex("""^(?<label>.+?)\s+bill\s+$AMOUNT\s+due\s+on\s+(?:the\s+)?$DAY$""").matchEntire(text)
        if (named != null) {
            val amount = amount(named) ?: return null
            val due = dueDay(named, now) ?: return null
            return BooksAction.Bill(BillKind.OTHER, titleParty(named.groups["label"]?.value.orEmpty()), amount, due)
        }
        return bareBill(text)
    }

    /** "rent 15000" and "demo rent 15000" when no due day was said. */
    private fun bareBill(text: String): BooksAction.Bill? {
        val match = Regex("""^(?:(?<demo>demo)\s+)?$BILL_KIND(?:\s+(?<bill>bill))?\s+$AMOUNT$""").matchEntire(text)
            ?: return null
        val token = match.groups["kind"]?.value.orEmpty()
        val needsBillWord = token in setOf("electric", "power", "current", "bescom")
        if (needsBillWord && match.groups["bill"] == null) return null
        val rupees = amount(match) ?: return null
        val kind = billKind(token)
        val label = if (match.groups["demo"] != null) "demo ${kind.label}" else kind.label
        return BooksAction.Bill(kind, titleParty(label), rupees, dueEpochMs = null)
    }

    private fun order(text: String, now: ZonedDateTime): BooksAction? {
        wantedOrder(text, now)?.let { return it }
        Regex(
            """^(?:(?:you|i|we)\s+)?(?:recorded\s+)?(?:selling|sold)\s+(?:a|an|the)\s+(?<item>.+?)\s+for\s+$AMOUNT$ADVANCE$""",
        ).matchEntire(text)?.let { match ->
            val amount = amount(match) ?: return null
            return BooksAction.Order(
                customer = "",
                item = titleParty(match.groups["item"]?.value.orEmpty()),
                amount = amount,
                advance = advance(match),
            )
        }
        Regex("""^sold\s+(?<customer>.+?)\s+(?:a|an|the)\s+(?<item>.+?)\s+for\s+$AMOUNT$ADVANCE$""")
            .matchEntire(text)
            ?.let { match ->
                val amount = amount(match) ?: return null
                return BooksAction.Order(
                    customer = titleParty(match.groups["customer"]?.value.orEmpty()),
                    item = titleParty(match.groups["item"]?.value.orEmpty()),
                    amount = amount,
                    advance = advance(match),
                )
            }
        Regex("""^sold\s+(?:a|an|the)\s+(?<item>.+?)\s+for\s+$AMOUNT$ADVANCE$""").matchEntire(text)?.let { match ->
            val amount = amount(match) ?: return null
            return BooksAction.Order(
                customer = "",
                item = titleParty(match.groups["item"]?.value.orEmpty()),
                amount = amount,
                advance = advance(match),
            )
        }
        Regex("""^(?<customer>.+?)\s+ordered\s+(?:a|an|the)\s+(?<item>.+?)\s+for\s+$AMOUNT$ADVANCE$""")
            .matchEntire(text)
            ?.let { match ->
                val amount = amount(match) ?: return null
                return BooksAction.Order(
                    customer = titleParty(match.groups["customer"]?.value.orEmpty()),
                    item = titleParty(match.groups["item"]?.value.orEmpty()),
                    amount = amount,
                    advance = advance(match),
                )
            }
        Regex(
            """^(?:new\s+)?order\s+from\s+(?<customer>.+?)\s+(?:for\s+)?(?:a\s+|an\s+|the\s+)?(?<item>.+?)\s+(?:for\s+)?$AMOUNT$ADVANCE$""",
        ).matchEntire(text)?.let { match ->
            val amount = amount(match) ?: return null
            return BooksAction.Order(
                customer = titleParty(match.groups["customer"]?.value.orEmpty()),
                item = titleParty(match.groups["item"]?.value.orEmpty()),
                amount = amount,
                advance = advance(match),
            )
        }
        return null
    }

    private fun wantedOrder(text: String, now: ZonedDateTime): BooksAction.Order? {
        val match = Regex(
            """^(?<customer>.+?)\s+(?:wants|wanted|needs|need|asked\s+for|would\s+like|looking\s+for)\s+""" +
                """(?:a\s+|an\s+|the\s+)?(?<item>.+?)\s+for\s+$AMOUNT$ADVANCE""" +
                """(?:\s+(?:to\s+)?deliver(?:y)?(?:\s+(?:on|by|for))?\s+(?<when>.+))?$""",
        ).matchEntire(text) ?: return null
        val customer = match.groups["customer"]?.value.orEmpty()
        if (customer.isBlank() || customer in setOf("i", "we", "you")) return null
        val amount = amount(match) ?: return null
        val item = match.groups["item"]?.value.orEmpty()
        if (item.isBlank()) return null
        return BooksAction.Order(
            customer = titleParty(customer),
            item = titleParty(item),
            amount = amount,
            advance = advance(match),
            deliverEpochMs = deliveryWhen(match.groups["when"]?.value, now),
        )
    }

    private fun attendance(text: String): BooksAction.Attendance? {
        val absent = Regex(
            """^(?:mark\s+)?(?<worker>.+?)\s+(?:did\s+not|didn't|didnt)\s+(?:come|show)(?:\s+today)?$""",
        ).matchEntire(text)
        if (absent != null) return attendanceOf(absent.groups["worker"]?.value, present = false)
        val here = Regex(
            """^(?:mark\s+)?(?<worker>.+?)\s+(?:came|showed\s+up)(?:\s+in)?(?:\s+today)?$""",
        ).matchEntire(text)
        if (here != null) return attendanceOf(here.groups["worker"]?.value, present = true)
        val marked = Regex(
            """^(?:mark\s+)?(?<worker>.+?)\s+(?:is|was|as|marked)?\s*(?<state>present|absent|here|away)(?:\s+today)?$""",
        ).matchEntire(text) ?: return null
        val present = marked.groups["state"]?.value in setOf("present", "here")
        return attendanceOf(marked.groups["worker"]?.value, present)
    }

    private fun attendanceOf(raw: String?, present: Boolean): BooksAction.Attendance? {
        val worker = raw?.trim().orEmpty()
        if (worker.isBlank() || worker.any { it.isDigit() }) return null
        if (worker in setOf("i", "we", "you", "he", "she", "they", "the", "a", "it")) return null
        return BooksAction.Attendance(titleParty(worker), present)
    }

    private fun staffWage(text: String): BooksAction.StaffWage? {
        val advance = listOf(
            Regex("""^(?<worker>.+?)\s+(?:took|taken|got|has\s+taken)\s+$AMOUNT\s+advance$"""),
            Regex("""^(?<worker>.+?)\s+(?:took|taken|has\s+taken)\s+(?:an?\s+)?advance\s+(?:of\s+)?$AMOUNT$"""),
        ).firstNotNullOfOrNull { it.matchEntire(text) }
        if (advance != null) {
            val worker = wageWorker(advance.groups["worker"]?.value) ?: return null
            val amount = amount(advance) ?: return null
            return BooksAction.StaffWage(worker, amount, WageKind.ADVANCE)
        }
        val salary = listOf(
            Regex("""^(?:pay|paid|paying)\s+(?<worker>.+?)\s+$AMOUNT\s+(?:as\s+)?salary$"""),
            Regex("""^(?:pay|paid|paying)\s+salary\s+(?:of\s+)?$AMOUNT\s+(?:to|for)\s+(?<worker>.+)$"""),
            Regex("""^salary\s+(?:for|to|of)\s+(?<worker>.+?)\s+(?:is\s+|of\s+)?$AMOUNT$"""),
            Regex("""^(?<worker>.+?)(?:'s)?\s+salary\s+(?:is\s+|of\s+)?$AMOUNT$"""),
        ).firstNotNullOfOrNull { it.matchEntire(text) } ?: return null
        val worker = wageWorker(salary.groups["worker"]?.value) ?: return null
        val rupees = amount(salary) ?: return null
        return BooksAction.StaffWage(worker, rupees, WageKind.SALARY)
    }

    private fun wageWorker(raw: String?): String? {
        val worker = raw?.trim().orEmpty().removePrefix("the ")
        if (worker.isBlank() || worker.any { it.isDigit() }) return null
        if (worker in setOf("i", "we", "you", "me", "him", "her")) return null
        return titleParty(worker)
    }

    private fun shopQuote(text: String): BooksAction.Quote? {
        val patterns = listOf(
            Regex(
                """^give\s+(?<customer>.+?)\s+a\s+quote\s+for\s+""" +
                    """(?:a\s+|an\s+|the\s+)?(?<item>.+?)\s+for\s+$AMOUNT$""",
            ),
            Regex(
                """^(?:give\s+)?(?:a\s+)?quote\s+(?:for\s+)?(?<customer>.+?)\s+""" +
                    """(?:a\s+|an\s+|the\s+)?(?<item>.+?)\s+for\s+$AMOUNT$""",
            ),
            Regex(
                """^(?:a\s+)?quotation\s+(?:for\s+)?(?<customer>.+?)\s+""" +
                    """(?:for\s+)?(?:a\s+|an\s+|the\s+)?(?<item>.+?)\s+(?:for\s+)?$AMOUNT$""",
            ),
        )
        val match = patterns.firstNotNullOfOrNull { it.matchEntire(text) } ?: return null
        val customer = titleParty(match.groups["customer"]?.value.orEmpty())
        val item = titleParty(match.groups["item"]?.value.orEmpty())
        if (customer.isBlank() || item.isBlank() || customer in setOf("I", "We", "A")) return null
        val rupees = amount(match) ?: return null
        return BooksAction.Quote(customer, item, rupees)
    }

    private fun acceptQuote(text: String): BooksAction.AcceptQuote? {
        val patterns = listOf(
            Regex(
                """^accept\s+(?:the\s+)?(?<customer>.+?)(?:'s|’s)\s+(?:a\s+|an\s+|the\s+)?(?<item>.+?)\s+quote$""",
            ),
            Regex(
                """^accept\s+(?:the\s+)?(?<customer>.+?)\s+(?:a\s+|an\s+|the\s+)?(?<item>.+?)\s+quote$""",
            ),
            Regex(
                """^accept\s+(?:the\s+)?quote\s+for\s+(?<customer>.+?)(?:'s|’s)?\s+(?:a\s+|an\s+|the\s+)?(?<item>.+)$""",
            ),
        )
        val match = patterns.firstNotNullOfOrNull { it.matchEntire(text) } ?: return null
        val customer = titleParty(match.groups["customer"]?.value.orEmpty().removeSuffix("'s").removeSuffix("’s"))
        val item = titleParty(match.groups["item"]?.value.orEmpty())
        if (customer.isBlank() || item.isBlank()) return null
        return BooksAction.AcceptQuote(customer, item)
    }

    private fun gstBill(text: String): BooksAction.GstBill? {
        val match = Regex(
            """^gst\s+(?:bill|invoice)\s+for\s+(?<customer>.+?)(?:'s|’s)\s+(?:a\s+|an\s+|the\s+)?(?<item>.+)$""",
        ).matchEntire(text) ?: Regex(
            """^gst\s+(?:bill|invoice)\s+for\s+(?<customer>\S+)\s+(?:a\s+|an\s+|the\s+)?(?<item>.+)$""",
        ).matchEntire(text) ?: return null
        val customer = titleParty(match.groups["customer"]?.value.orEmpty())
        val item = titleParty(match.groups["item"]?.value.orEmpty())
        if (customer.isBlank() || item.isBlank()) return null
        return BooksAction.GstBill(customer, item)
    }

    private fun walkIns(text: String): BooksAction.WalkIns? {
        val spoken = numberWords(text)
        val patterns = listOf(
            Regex("""^(?:we\s+|i\s+)?(?:had|got|have|saw|counted|add|plus|added)\s+(?<count>\d+)\s+walk[\s-]*ins?(?:\s+today)?$"""),
            Regex("""^(?<count>\d+)\s+walk[\s-]*ins?(?:\s+today)?$"""),
            Regex("""^(?<count>\d+)\s+(?:customers|people|groups)\s+walked\s+in(?:\s+today)?$"""),
            Regex("""^walk[\s-]*ins?(?:\s+today)?\s+(?<count>\d+)$"""),
            Regex("""^today(?:'s|s)?\s+walk[\s-]*ins?\s+(?<count>\d+)$"""),
        )
        val count = patterns.firstNotNullOfOrNull { it.matchEntire(spoken)?.groups?.get("count")?.value?.toIntOrNull() }
            ?: return null
        if (count <= 0 || count > 10_000) return null
        return BooksAction.WalkIns(count)
    }

    private fun counterSale(text: String): BooksAction.CounterSale? {
        val tender = """(?<tender>cash|upi|gpay|google\s+pay|phone\s*pe|paytm|card|debit(?:\s+card)?|credit(?:\s+card)?)"""
        val match = Regex(
            """^(?:(?:i|we)\s+)?(?:sold|sale\s+of|counter\s+sale(?:\s+of)?)\s+(?:a\s+|an\s+|the\s+)?""" +
                """(?<item>.+?)\s+for\s+$AMOUNT(?:\s+(?:by|in|on|via|using|through))?\s+$tender$""",
        ).matchEntire(text) ?: return null
        val amount = amount(match) ?: return null
        val item = match.groups["item"]?.value.orEmpty()
        if (item.isBlank()) return null
        return BooksAction.CounterSale(titleParty(item), amount, tenderOf(match.groups["tender"]?.value.orEmpty()))
    }

    private fun complaint(text: String): BooksAction.Complaint? {
        val from = Regex(
            """^(?:log\s+(?:a\s+)?)?complaint\s+from\s+(?<customer>.+?)\s+(?<issue>(?:about|that|regarding|the)\s+.+)$""",
        ).matchEntire(text)
        if (from != null) return complaintOf(from)
        val said = Regex(
            """^(?<customer>.+?)\s+(?:complained|has\s+a\s+complaint)\s+(?<issue>(?:about\s+|that\s+|the\s+)?.+)$""",
        ).matchEntire(text) ?: return null
        return complaintOf(said)
    }

    private fun complaintOf(match: MatchResult): BooksAction.Complaint? {
        val customer = match.groups["customer"]?.value.orEmpty()
        val issue = match.groups["issue"]?.value.orEmpty()
            .removePrefix("about ").removePrefix("that ").removePrefix("regarding ").trim()
        if (customer.isBlank() || customer.any { it.isDigit() } || issue.length < 3) return null
        if (customer in setOf("i", "we", "a", "the")) return null
        return BooksAction.Complaint(titleParty(customer), issue)
    }

    private fun shopTask(text: String, now: ZonedDateTime): BooksAction.ShopTask? {
        val spoken = numberWords(text).replace(Regex("""\bo'?\s?clock\b"""), "").replace(Regex("""\s+"""), " ").trim()
        val clock = """(?<hour>\d{1,2})(?::(?<minute>\d{2}))?\s*(?<meridiem>am|pm)?"""
        val lead = Regex(
            """^(?<kind>remind\s+me|reminder|set\s+(?:a\s+)?reminder|add\s+(?:a\s+)?(?:shop\s+)?task|(?:shop\s+)?task|today'?s?\s+task)\s+""" +
                """at\s+$clock\s+(?:to\s+)?(?<title>.+)$""",
        ).matchEntire(spoken)
        val tail = Regex(
            """^(?<kind>remind\s+me|reminder|add\s+(?:a\s+)?(?:shop\s+)?task|(?:shop\s+)?task)\s+(?:to\s+)?(?<title>.+?)\s+at\s+$clock$""",
        ).matchEntire(spoken)
        val match = lead ?: tail ?: return null
        val title = match.groups["title"]?.value?.trim().orEmpty()
        if (title.length < 3) return null
        val explicitTask = match.groups["kind"]?.value.orEmpty().contains("task")
        if (!explicitTask && !shopWork(title)) return null
        val hour = match.groups["hour"]?.value?.toIntOrNull() ?: return null
        if (hour !in 0..23) return null
        val minute = match.groups["minute"]?.value?.toIntOrNull() ?: 0
        if (minute !in 0..59) return null
        val at = nextClockMillis(now, hour, minute, match.groups["meridiem"]?.value?.ifBlank { null })
        return BooksAction.ShopTask(title, at, taskKind(title))
    }

    private fun production(text: String): BooksAction.Production? {
        val patterns = listOf(
            Regex("""^(?:the\s+)?(?<item>.+?)\s+job\s+(?:is\s+|was\s+)?(?:now\s+)?(?:in|at|on)\s+(?<stage>.+)$"""),
            Regex("""^(?:move|put|shift|send)\s+(?:the\s+)?(?<item>.+?)\s+job\s+(?:to|into|in)\s+(?<stage>.+)$"""),
            Regex("""^(?:the\s+)?(?<item>.+?)\s+is\s+(?:now\s+)?in\s+(?<stage>.+)$"""),
        )
        for (pattern in patterns) {
            val match = pattern.matchEntire(text) ?: continue
            val stage = shopStage(match.groups["stage"]?.value.orEmpty()) ?: continue
            val item = match.groups["item"]?.value.orEmpty()
            if (item.isBlank() || item in setOf("it", "this", "that", "the job")) continue
            return BooksAction.Production(titleParty(item), stage)
        }
        return null
    }

    private fun tradeContact(text: String): BooksAction.TradeContact? {
        val match = Regex(
            """^(?<role>supplier|buyer)\s+(?<name>.+?)\s+""" +
                """(?:sells|sold|supplies|supply|buys|bought|has|offers|for)\s+""" +
                """(?<product>.+?)\s+(?:at|for)\s+(?<price>.+)$""",
        ).matchEntire(text) ?: return null
        val parsed = parseLeadingRupees(match.groups["price"]?.value.orEmpty()) ?: return null
        val unit = tradeUnit(parsed.second) ?: return null
        val name = match.groups["name"]?.value.orEmpty()
        val product = match.groups["product"]?.value.orEmpty()
        if (name.isBlank() || product.isBlank()) return null
        val role = if (match.groups["role"]?.value == "buyer") TradeRole.BUYER else TradeRole.SUPPLIER
        return BooksAction.TradeContact(role, titleParty(name), titleParty(product), parsed.first, unit)
    }

    /**
     * "total bill 15000 from Ravi" is the supplier's total for a material request.
     * It is money still to pay, not a payment and not a backend question.
     */
    private fun supplierTotal(text: String): BooksAction.MoneyOwed? {
        if (Regex("""\b(?:upi|gpay|phonepe|paytm|payment|paid|pay)\b""").containsMatchIn(text)) return null
        val patterns = listOf(
            Regex("""^(?:the\s+)?total\s+bill\s+(?:of\s+|is\s+|hai\s+)?$AMOUNT\s+from\s+(?<party>.+)$"""),
            Regex("""^(?:the\s+)?bill\s+(?:of\s+|is\s+|hai\s+)?$AMOUNT\s+from\s+(?<party>.+)$"""),
            Regex("""^(?:the\s+)?total\s+(?:of\s+|is\s+|hai\s+)?$AMOUNT\s+from\s+(?<party>.+)$"""),
            Regex("""^(?:the\s+)?(?:total\s+bill|bill|total)\s+from\s+(?<party>.+?)\s+(?:is\s+|of\s+|hai\s+)?$AMOUNT$"""),
        )
        val match = patterns.firstNotNullOfOrNull { it.matchEntire(text) } ?: return null
        val rupees = amount(match) ?: return null
        val party = match.groups["party"]?.value.orEmpty().trim()
        if (party.isBlank() || party.any { it.isDigit() } || party in setOf("me", "us", "you")) return null
        return BooksAction.MoneyOwed(
            party = titleParty(party),
            who = DueParty.SUPPLIER,
            amount = rupees,
            dueEpochMs = null,
            linkOpenRequest = true,
        )
    }

    private fun customerPayment(text: String): BooksAction.Money? {
        val patterns = listOf(
            Regex("""^(?<party>.+?)\s+(?:has\s+)?paid\s+(?:me\s+|us\s+)?$AMOUNT$"""),
            Regex("""^payment\s+(?:of\s+)?$AMOUNT\s+from\s+(?<party>.+)$"""),
            Regex("""^payment\s+from\s+(?<party>.+?)\s+(?:of\s+)?$AMOUNT$"""),
            Regex("""^(?<party>.+?)\s+(?:has\s+)?paid\s+(?:me\s+|us\s+)?$AMOUNT\s+for\s+(?:the\s+|a\s+|an\s+)?(?<item>.+)$"""),
        )
        val match = patterns.firstNotNullOfOrNull { it.matchEntire(text) } ?: return null
        val party = match.groups["party"]?.value.orEmpty()
        if (party.isBlank() || party in setOf("i", "we", "you") || party.any { it.isDigit() }) return null
        if (Regex("""\b(?:rent|electricity|electric|water|bill|labour|vendor)\b""").containsMatchIn(party)) return null
        val rupees = amount(match) ?: return null
        val item = named(match, "item")
        val note = if (item.isNullOrBlank()) "Payment from ${titleParty(party)}" else "Payment for ${titleParty(item)}"
        return BooksAction.Money(
            direction = MoneyDirection.IN,
            scope = MoneyScope.BUSINESS,
            amount = rupees,
            party = titleParty(party),
            note = note,
        )
    }

    private fun shopMaterial(text: String): BooksAction.PurchaseOrder? {
        val match = Regex(
            """^(?:we\s+|i\s+)?(?:need|needs|needed|require|required|want|wanted)\s+(?<rest>.+)$""",
        ).matchEntire(text) ?: Regex(
            """^(?:material|materials)\s+(?<rest>.+?)\s+(?:needed|required|please)$""",
        ).matchEntire(text) ?: return null
        val lines = MaterialRequestParser.parse(match.groups["rest"]?.value.orEmpty())
        if (lines.isEmpty()) return null
        return BooksAction.PurchaseOrder(
            supplier = "",
            requestedBy = "Shop",
            lines = MaterialRequestParser.describe(lines),
        )
    }

    private fun labour(text: String, now: ZonedDateTime): BooksAction? {
        val patterns = listOf(
            Regex("""^labour\s+paid\s+(?:to\s+)?(?<worker>.+?)\s+$AMOUNT(?:\s+(?:for\s+)?(?<when>today|yesterday))?$""") to true,
            Regex("""^paid\s+labour\s+(?:to\s+)?(?<worker>.+?)\s+$AMOUNT(?:\s+(?:for\s+)?(?<when>today|yesterday))?$""") to true,
            Regex("""^labour\s+due\s+(?:to\s+)?(?<worker>.+?)\s+$AMOUNT(?:\s+(?:for\s+)?(?<when>today|yesterday))?$""") to false,
            Regex("""^(?<worker>.+?)\s+labour\s+$AMOUNT\s+due(?:\s+(?:for\s+)?(?<when>today|yesterday))?$""") to false,
            Regex("""^paid\s+(?<worker>.+?)\s+$AMOUNT\s+(?:for\s+)?labour(?:\s+(?:for\s+)?(?<when>today|yesterday))?$""") to true,
            Regex("""^paid\s+(?<worker>.+?)\s+$AMOUNT\s+for\s+(?<when>today|yesterday)$""") to true,
        )
        for ((pattern, paid) in patterns) {
            val match = pattern.matchEntire(text) ?: continue
            val amount = amount(match) ?: return null
            val worker = match.groups["worker"]?.value.orEmpty()
            if (worker.any { it.isDigit() }) return null
            return BooksAction.Labour(
                worker = titleParty(worker),
                dayEpochMs = workDay(match.groups["when"]?.value, now),
                amount = amount,
                paid = paid,
            )
        }
        return null
    }

    /**
     * "labour needs 10 sheets of plywood" is a workshop material request, not a wage
     * and not a web search. The supplier is filled in from stock when the books are updated.
     */
    private fun labourMaterial(text: String): BooksAction? {
        val match = Regex(
            """^(?:that\s+|the\s+)?labour\s+(?:needs|need|needed|requires|required|wants|wanted|asked\s+for)\s+(?<rest>.+)$""",
        ).matchEntire(text) ?: return null
        val lines = MaterialRequestParser.parse(match.groups["rest"]?.value.orEmpty())
        if (lines.isEmpty()) return null
        return BooksAction.PurchaseOrder(
            supplier = "",
            requestedBy = "Labour",
            lines = MaterialRequestParser.describe(lines),
        )
    }

    private fun material(text: String): BooksAction? {
        val stock = Regex(
            """^(?<item>.+?)\s+stock\s+(?<qty>\d+(?:\.\d+)?)\s*(?<stockUnit>sheets|pcs|pieces|kg|kgs|feet|ft|litres?|ltr|units?)?\s+reorder(?:\s+(?:level|at))?\s+(?<reorder>\d+(?:\.\d+)?)(?:\s+(?:from|supplier)\s+(?<supplier>.+))?$""",
        ).matchEntire(text)
        if (stock != null) {
            return materialAction(stock)
        }
        val added = Regex(
            """^(?:add\s+)?(?:raw\s+)?material\s+(?<item>.+?)\s+(?:qty\s+)?(?<qty>\d+(?:\.\d+)?)\s*(?<stockUnit>sheets|pcs|pieces|kg|kgs|feet|ft|litres?|ltr|units?)?\s+supplier\s+(?<supplier>.+?)\s+reorder(?:\s+(?:level|at))?\s+(?<reorder>\d+(?:\.\d+)?)$""",
        ).matchEntire(text) ?: return null
        return materialAction(added)
    }

    private fun materialAction(match: MatchResult): BooksAction.Material? {
        val qty = match.groups["qty"]?.value?.toDoubleOrNull() ?: return null
        val reorder = match.groups["reorder"]?.value?.toDoubleOrNull() ?: return null
        return BooksAction.Material(
            item = titleParty(match.groups["item"]?.value.orEmpty()),
            qty = qty,
            unit = match.groups["stockUnit"]?.value.orEmpty(),
            supplier = titleParty(match.groups["supplier"]?.value.orEmpty()),
            reorderLevel = reorder,
        )
    }

    private fun receivable(text: String): BooksAction? {
        val patterns = listOf(
            Regex("""^(?<customer>.+?)\s+owes\s+(?:me|us)\s+$AMOUNT$"""),
            Regex("""^(?:pending|due)\s+from\s+(?<customer>.+?)\s+$AMOUNT$"""),
            Regex("""^customer\s+pending\s+(?<customer>.+?)\s+$AMOUNT$"""),
        )
        val match = patterns.firstNotNullOfOrNull { it.matchEntire(text) } ?: return null
        val amount = amount(match) ?: return null
        return BooksAction.Receivable(titleParty(match.groups["customer"]?.value.orEmpty()), amount)
    }

    private fun debt(text: String, now: ZonedDateTime): BooksAction? {
        val loan = Regex(
            """^(?:a\s+)?(?:(?<demo>demo)\s+)?bank\s+loan\s+$AMOUNT(?:\s+due\s+on\s+(?:the\s+)?$DAY)?$""",
        ).matchEntire(text) ?: Regex(
            """^(?:i\s+)?(?:received|got)\s+$AMOUNT\s+(?:as\s+)?(?:a\s+)?(?:(?<demo>demo)\s+)?bank\s+loan(?:\s+due\s+on\s+(?:the\s+)?$DAY)?$""",
        ).matchEntire(text)
        if (loan != null) {
            val amount = amount(loan) ?: return null
            val lender = if (loan.groups["demo"] != null) "demo bank" else "bank"
            return BooksAction.OwnerDebt(titleParty(lender), amount, dueDayOrNull(loan, now))
        }
        oweAmountTo(text, now)?.let { return it }
        val explicit = listOf(
            Regex("""^(?:my\s+)?owner\s+debt\s+(?:to\s+)?(?<party>.+?)\s+(?:is\s+)?$AMOUNT(?:\s+due\s+on\s+(?:the\s+)?$DAY)?$"""),
            Regex("""^my\s+debt\s+(?:to\s+)?(?<party>.+?)\s+(?:is\s+)?$AMOUNT(?:\s+due\s+on\s+(?:the\s+)?$DAY)?$"""),
            Regex("""^loan\s+from\s+(?<party>.+?)\s+$AMOUNT(?:\s+due\s+on\s+(?:the\s+)?$DAY)?$"""),
            Regex("""^i\s+borrowed\s+$AMOUNT\s+from\s+(?<party>.+)$"""),
        )
        for (pattern in explicit) {
            val match = pattern.matchEntire(text) ?: continue
            val amount = amount(match) ?: return null
            val party = titleParty(match.groups["party"]?.value.orEmpty())
            if (party.isBlank()) return null
            return BooksAction.OwnerDebt(party, amount, dueDayOrNull(match, now))
        }
        return null
    }

    /** "I owe 322000 to Poppy mattress", including depth/lakh and a loose "I owe". */
    private fun oweAmountTo(text: String, now: ZonedDateTime): BooksAction.OwnerDebt? {
        val patterns = listOf(
            Regex("""^i\s+owe\s+(?<money>.+?)\s+to\s+(?:the\s+)?(?<party>.+?)(?:\s+due\s+on\s+(?:the\s+)?$DAY)?$"""),
            Regex("""^i\s+have\s+(?:a\s+)?debt\s+of\s+(?<money>.+?)\s+to\s+(?:the\s+)?(?<party>.+?)(?:\s+due\s+on\s+(?:the\s+)?$DAY)?$"""),
        )
        for (pattern in patterns) {
            val match = pattern.matchEntire(text) ?: continue
            val parsed = parseLeadingRupees(match.groups["money"]?.value.orEmpty()) ?: return null
            if (parsed.second.isNotBlank()) return null
            val party = titleParty(match.groups["party"]?.value.orEmpty())
            if (party.isBlank()) return null
            return BooksAction.OwnerDebt(party, parsed.first, dueDayOrNull(match, now))
        }
        return null
    }

    private fun vendor(text: String, now: ZonedDateTime): BooksAction? {
        val patterns = listOf(
            Regex("""^i\s+owe\s+(?:the\s+)?(?<party>.+?)\s+$AMOUNT(?:\s+due\s+on\s+(?:the\s+)?$DAY)?$"""),
            Regex("""^(?:owe|owing)\s+(?:the\s+)?(?:supplier|vendor)\s+(?<party>.+?)\s+$AMOUNT(?:\s+due\s+on\s+(?:the\s+)?$DAY)?$"""),
            Regex("""^(?:supplier|vendor)\s+(?<party>.+?)\s+(?:is\s+)?owed\s+$AMOUNT(?:\s+due\s+on\s+(?:the\s+)?$DAY)?$"""),
            Regex("""^vendor\s+payment\s+$AMOUNT\s+to\s+(?:the\s+)?(?<party>.+?)(?:\s+due\s+on\s+(?:the\s+)?$DAY)?$"""),
            Regex("""^vendor\s+(?:payment\s+)?(?:due\s+)?(?:to\s+)?(?<party>.+?)\s+$AMOUNT(?:\s+due\s+on\s+(?:the\s+)?$DAY)?$"""),
        )
        val match = patterns.firstNotNullOfOrNull { it.matchEntire(text) } ?: return null
        val amount = amount(match) ?: return null
        val party = titleParty(match.groups["party"]?.value.orEmpty())
        if (party.isBlank()) return null
        val due = dueDayOrNull(match, now)
        if (isOwnerDebtParty(party)) return BooksAction.OwnerDebt(party, amount, due)
        return BooksAction.MoneyOwed(party, DueParty.SUPPLIER, amount, due)
    }

    private fun money(text: String): BooksAction? {
        Regex("""^(?:i\s+)?(?:paid\s+)?(?:an\s+)?advance(?:\s+of)?\s+$AMOUNT\s+to\s+(?:the\s+)?(?<party>.+)$""")
            .matchEntire(text)
            ?.let { match ->
                val amount = amount(match) ?: return null
                val party = titleParty(match.groups["party"]?.value.orEmpty())
                if (party.isBlank()) return null
                return BooksAction.Money(
                    direction = MoneyDirection.OUT,
                    scope = MoneyScope.BUSINESS,
                    amount = amount,
                    party = party,
                    note = "Advance to $party",
                )
            }
        Regex("""^(?:a\s+)?(?:(?<demo>demo)\s+)?personal\s+(?<party>.+?)\s+$AMOUNT$""").matchEntire(text)?.let { match ->
            val rupees = amount(match) ?: return null
            val party = match.groups["party"]?.value.orEmpty()
            val named = if (match.groups["demo"] != null && !party.startsWith("demo")) "demo $party" else party
            return BooksAction.Money(MoneyDirection.OUT, MoneyScope.PERSONAL, rupees, titleParty(named))
        }
        Regex("""^(?<scope>personal|business)\s+expense\s+$AMOUNT(?:\s+(?:for|on)\s+(?<party>.+))?$""")
            .matchEntire(text)
            ?.let { match ->
                val amount = amount(match) ?: return null
                val scope = if (match.groups["scope"]?.value == "personal") MoneyScope.PERSONAL else MoneyScope.BUSINESS
                return BooksAction.Money(MoneyDirection.OUT, scope, amount, titleParty(match.groups["party"]?.value.orEmpty()))
            }
        Regex("""^(?:i\s+)?(?:received|got)\s+$AMOUNT\s+from\s+(?:the\s+)?(?<party>.+)$""").matchEntire(text)?.let { match ->
            val amount = amount(match) ?: return null
            return BooksAction.Money(MoneyDirection.IN, MoneyScope.BUSINESS, amount, titleParty(match.groups["party"]?.value.orEmpty()))
        }
        Regex("""^money\s+in\s+$AMOUNT(?:\s+from\s+(?:the\s+)?(?<party>.+))?$""").matchEntire(text)?.let { match ->
            val amount = amount(match) ?: return null
            return BooksAction.Money(MoneyDirection.IN, MoneyScope.BUSINESS, amount, titleParty(match.groups["party"]?.value.orEmpty()))
        }
        Regex("""^(?:i\s+)?paid\s+$AMOUNT\s+(?:for|on)\s+(?<party>.+)$""").matchEntire(text)?.let { match ->
            val rupees = amount(match) ?: return null
            val party = match.groups["party"]?.value.orEmpty()
            val scope = if (Regex("""\bpersonal\b""").containsMatchIn(party)) MoneyScope.PERSONAL else MoneyScope.BUSINESS
            return BooksAction.Money(MoneyDirection.OUT, scope, rupees, titleParty(party))
        }
        Regex("""^(?:i\s+)?paid\s+$AMOUNT\s+to\s+(?:the\s+)?(?<party>.+)$""").matchEntire(text)?.let { match ->
            val amount = amount(match) ?: return null
            val party = match.groups["party"]?.value.orEmpty()
            val scope = if (party.contains("personal")) MoneyScope.PERSONAL else MoneyScope.BUSINESS
            return BooksAction.Money(MoneyDirection.OUT, scope, amount, titleParty(party))
        }
        Regex("""^(?:i\s+)?spent\s+$AMOUNT\s+on\s+(?<party>.+)$""").matchEntire(text)?.let { match ->
            val amount = amount(match) ?: return null
            val party = match.groups["party"]?.value.orEmpty()
            val scope = if (Regex("""\bpersonal\b""").containsMatchIn(party)) MoneyScope.PERSONAL else MoneyScope.BUSINESS
            return BooksAction.Money(MoneyDirection.OUT, scope, amount, titleParty(party))
        }
        Regex("""^money\s+out\s+$AMOUNT(?:\s+(?:for|on)\s+(?<party>.+))?$""").matchEntire(text)?.let { match ->
            val amount = amount(match) ?: return null
            return BooksAction.Money(MoneyDirection.OUT, MoneyScope.BUSINESS, amount, titleParty(match.groups["party"]?.value.orEmpty()))
        }
        return null
    }

    private fun numberWords(text: String): String {
        var out = text.replace(Regex("""\ba\s+couple\s+of\b"""), "2")
        val words = listOf(
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
            "ten", "eleven", "twelve",
        )
        words.forEachIndexed { index, word ->
            out = Regex("""\b$word\b""").replace(out, index.toString())
        }
        return out
    }

    private fun tenderOf(raw: String): Tender = when {
        raw.contains("upi") || raw.contains("gpay") || raw.contains("phone") || raw.contains("paytm") -> Tender.UPI
        raw.contains("credit") && !raw.contains("card") -> Tender.CREDIT
        raw.contains("card") || raw.contains("debit") -> Tender.CARD
        else -> Tender.CASH
    }

    private fun shopWork(title: String): Boolean = Regex(
        """\b(carpenters?|upholster\w*|polish\w*|deliver\w*|sofas?|plywood|fabrics?|foams?|showroom|factory|mattress(?:es)?|teak|customers?|workshop|workers?)\b""",
    ).containsMatchIn(title)

    private fun taskKind(title: String): String = when {
        Regex("""\bexercise\b""").containsMatchIn(title) -> "exercise"
        Regex("""\bbreak\b""").containsMatchIn(title) -> "break"
        Regex("""\bmeeting\b""").containsMatchIn(title) -> "meeting"
        Regex("""\bpersonal\b""").containsMatchIn(title) -> "personal"
        else -> "work"
    }

    private fun shopStage(raw: String): ShopStage? {
        val token = raw.trim().removePrefix("the ").trim()
        return when (token) {
            "design", "designing", "design stage" -> ShopStage.DESIGN
            "cutting", "cut" -> ShopStage.CUTTING
            "carpentry", "carpenter" -> ShopStage.CARPENTRY
            "assembly", "assembling" -> ShopStage.ASSEMBLY
            "upholstery", "upholstering" -> ShopStage.UPHOLSTERY
            "finishing", "finish", "polishing", "polish" -> ShopStage.FINISHING
            "quality", "quality check", "qc", "checking" -> ShopStage.QUALITY
            "ready", "done" -> ShopStage.READY
            else -> when {
                token.startsWith("carpent") -> ShopStage.CARPENTRY
                token.startsWith("uphol") -> ShopStage.UPHOLSTERY
                else -> null
            }
        }
    }

    private fun deliveryWhen(raw: String?, now: ZonedDateTime): Long? {
        if (raw.isNullOrBlank()) return null
        val token = raw.trim().removePrefix("the ").removePrefix("this ").trim()
        val dayStart = { date: java.time.LocalDate ->
            date.atStartOfDay(now.zone).toInstant().toEpochMilli()
        }
        when (token) {
            "today" -> return dayStart(now.toLocalDate())
            "tomorrow" -> return dayStart(now.toLocalDate().plusDays(1))
            "day after tomorrow" -> return dayStart(now.toLocalDate().plusDays(2))
        }
        val weekdays = mapOf(
            "monday" to DayOfWeek.MONDAY, "mon" to DayOfWeek.MONDAY,
            "tuesday" to DayOfWeek.TUESDAY, "tue" to DayOfWeek.TUESDAY, "tues" to DayOfWeek.TUESDAY,
            "wednesday" to DayOfWeek.WEDNESDAY, "wed" to DayOfWeek.WEDNESDAY,
            "thursday" to DayOfWeek.THURSDAY, "thu" to DayOfWeek.THURSDAY,
            "thur" to DayOfWeek.THURSDAY, "thurs" to DayOfWeek.THURSDAY,
            "friday" to DayOfWeek.FRIDAY, "fri" to DayOfWeek.FRIDAY,
            "saturday" to DayOfWeek.SATURDAY, "sat" to DayOfWeek.SATURDAY,
            "sunday" to DayOfWeek.SUNDAY, "sun" to DayOfWeek.SUNDAY,
        )
        weekdays[token]?.let { day ->
            return dayStart(now.toLocalDate().with(TemporalAdjusters.nextOrSame(day)))
        }
        val day = Regex("""^(\d{1,2})(?:st|nd|rd|th)?$""").find(token)?.groupValues?.get(1)?.toIntOrNull()
        return if (day != null) dueOnDayOfMonth(day, now) else null
    }

    private fun tradeUnit(rest: String): String? {
        var token = rest.trim()
        if (token.isBlank() || token == "each") return ""
        token = token.removePrefix("a ").removePrefix("an ").removePrefix("per ").removePrefix("/").trim()
        if (token.isBlank() || token == "each") return ""
        if (token.any { it.isDigit() } || token.contains(" ")) return null
        return when (token) {
            "sheet", "sheets" -> "sheet"
            "piece", "pieces", "pc", "pcs" -> "piece"
            "kg", "kgs", "kilo" -> "kg"
            "foot", "feet", "ft" -> "foot"
            "set", "sets" -> "set"
            "metre", "meter", "mtr" -> "metre"
            else -> if (token.length in 2..16 && token.all { it.isLetter() }) token else null
        }
    }

    private fun amount(match: MatchResult, number: String = "amount", unit: String = "unit"): Long? =
        parseAmount(match.groups[number]?.value.orEmpty(), match.groups[unit]?.value)

    private fun advance(match: MatchResult): Long =
        parseAmount(match.groups["advance"]?.value.orEmpty(), match.groups["advanceUnit"]?.value) ?: 0

    private fun dueDay(match: MatchResult, now: ZonedDateTime): Long? {
        val day = match.groups["day"]?.value?.toIntOrNull() ?: return null
        return dueOnDayOfMonth(day, now)
    }

    private fun dueDayOrNull(match: MatchResult, now: ZonedDateTime): Long? {
        val day = named(match, "day") ?: return null
        return dueOnDayOfMonth(day.toIntOrNull() ?: return null, now)
    }

    private fun named(match: MatchResult, name: String): String? = try {
        match.groups[name]?.value?.ifBlank { null }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun workDay(token: String?, now: ZonedDateTime): Long {
        val date = if (token == "yesterday") now.toLocalDate().minusDays(1) else now.toLocalDate()
        return date.atStartOfDay(now.zone).toInstant().toEpochMilli()
    }

    private fun billKind(token: String): BillKind = when (token) {
        "rent" -> BillKind.RENT
        "water" -> BillKind.WATER
        "electricity", "electric", "power", "current", "bescom" -> BillKind.ELECTRICITY
        else -> BillKind.OTHER
    }

    private fun isOwnerDebtParty(party: String): Boolean =
        Regex("""\b(bank|loan|lender|emi|finance|nbfc)\b""", RegexOption.IGNORE_CASE).containsMatchIn(party)
}
