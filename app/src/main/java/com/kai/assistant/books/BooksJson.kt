package com.kai.assistant.books

import org.json.JSONArray
import org.json.JSONObject

fun BooksSnapshot.toJson(): JSONObject = JSONObject()
    .put("version", 1)
    .put("money", money.toJson { it.toJson() })
    .put("orders", orders.toJson { it.toJson() })
    .put("labour", labour.toJson { it.toJson() })
    .put("materials", materials.toJson { it.toJson() })
    .put("vendorDues", vendorDues.toJson { it.toJson() })
    .put("receivables", receivables.toJson { it.toJson() })
    .put("debts", debts.toJson { it.toJson() })
    .put("bills", bills.toJson { it.toJson() })
    .put("purchaseOrders", purchaseOrders.toJson { it.toJson() })
    .put("supplierBills", supplierBills.toJson { it.toJson() })
    .put("walkIns", walkIns.toJson { it.toJson() })
    .put("sales", sales.toJson { it.toJson() })
    .put("complaints", complaints.toJson { it.toJson() })
    .put("tasks", tasks.toJson { it.toJson() })
    .put("contacts", contacts.toJson { it.toJson() })
    .put("production", production.toJson { it.toJson() })
    .put("attendance", attendance.toJson { it.toJson() })
    .put("wages", wages.toJson { it.toJson() })
    .put("catalogue", catalogue.toJson { it.toJson() })
    .put("pieces", pieces.toJson { it.toJson() })
    .put("dues", dues.toJson { it.toJson() })
    .put("shop", shop.toJson())
    .put("workers", workers.toJson { it.toJson() })
    .put("leads", leads.toJson { it.toJson() })
    .put("visits", visits.toJson { it.toJson() })
    .put("outbox", outbox.toJson { it.toJson() })
    .put("activity", activity.toJson { it.toJson() })
    .put("locations", locations.toJson { it.toJson() })
    .put("reviews", reviews.toJson { it.toJson() })
    .put("campaigns", campaigns.toJson { it.toJson() })
    .put("dealers", dealers.toJson { it.toJson() })
    .put("desk", desk.toJson())

fun booksSnapshotFromJson(raw: String): BooksSnapshot {
    val json = JSONObject(raw)
    return BooksSnapshot(
        money = json.optJSONArray("money").toList { moneyFromJson(it) },
        orders = json.optJSONArray("orders").toList { orderFromJson(it) },
        labour = json.optJSONArray("labour").toList { labourFromJson(it) },
        materials = json.optJSONArray("materials").toList { materialFromJson(it) },
        vendorDues = json.optJSONArray("vendorDues").toList { vendorFromJson(it) },
        receivables = json.optJSONArray("receivables").toList { receivableFromJson(it) },
        debts = json.optJSONArray("debts").toList { debtFromJson(it) },
        bills = json.optJSONArray("bills").toList { billFromJson(it) },
        purchaseOrders = json.optJSONArray("purchaseOrders").toList { purchaseOrderFromJson(it) },
        supplierBills = json.optJSONArray("supplierBills").toList { supplierBillFromJson(it) },
        walkIns = json.optJSONArray("walkIns").toList { walkInFromJson(it) },
        sales = json.optJSONArray("sales").toList { saleFromJson(it) },
        complaints = json.optJSONArray("complaints").toList { complaintFromJson(it) },
        tasks = json.optJSONArray("tasks").toList { taskFromJson(it) },
        contacts = json.optJSONArray("contacts").toList { contactFromJson(it) },
        production = json.optJSONArray("production").toList { productionFromJson(it) },
        attendance = json.optJSONArray("attendance").toList { attendanceFromJson(it) },
        wages = json.optJSONArray("wages").toList { wageFromJson(it) },
        catalogue = json.optJSONArray("catalogue").toList { catalogueFromJson(it) },
        pieces = json.optJSONArray("pieces").toList { pieceFromJson(it) },
        dues = json.optJSONArray("dues").toList { dueFromJson(it) },
        shop = shopFromJson(json.optJSONObject("shop")),
        workers = json.optJSONArray("workers").toList { workerFromJson(it) },
        leads = json.optJSONArray("leads").toList { leadFromJson(it) },
        visits = json.optJSONArray("visits").toList { visitFromJson(it) },
        outbox = json.optJSONArray("outbox").toList { outboxFromJson(it) },
        activity = json.optJSONArray("activity").toList { activityFromJson(it) },
        locations = json.optJSONArray("locations").toList { locationFromJson(it) },
        reviews = json.optJSONArray("reviews").toList { reviewFromJson(it) },
        campaigns = json.optJSONArray("campaigns").toList { campaignFromJson(it) },
        dealers = json.optJSONArray("dealers").toList { dealerFromJson(it) },
        desk = deskFromJson(json.optJSONObject("desk")),
    )
}

private fun MoneyEntry.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("direction", direction.name)
    .put("scope", scope.name)
    .put("amount", amount)
    .put("party", party)
    .put("note", note)
    .put("at", atEpochMs)

private fun moneyFromJson(json: JSONObject): MoneyEntry? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    val direction = enumOrNull<MoneyDirection>(json.optString("direction")) ?: return null
    val scope = enumOrNull<MoneyScope>(json.optString("scope")) ?: MoneyScope.BUSINESS
    return MoneyEntry(id, direction, scope, json.optLong("amount"), json.optString("party"), json.optString("note"), json.optLong("at"))
}

private fun FurnitureOrder.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("customer", customer)
    .put("item", item)
    .put("amount", amount)
    .put("advance", advance)
    .put("status", status.name)
    .put("at", atEpochMs)
    .put("deliver", deliverEpochMs ?: JSONObject.NULL)
    .put("qty", qty)
    .put("unit", unit)
    .put("priority", priority)
    .put("phone", phone)
    .put("notes", notes)
    .put("sketch", sketch)
    .put("photos", JSONArray(photos))
    .put("slot", deliverSlot)
    .put("drive", driveStatus?.name ?: JSONObject.NULL)

private fun orderFromJson(json: JSONObject): FurnitureOrder? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    val status = enumOrNull<OrderStatus>(json.optString("status")) ?: OrderStatus.ORDERED
    val deliver = if (!json.has("deliver") || json.isNull("deliver")) null else json.optLong("deliver")
    val photos = buildList {
        val array = json.optJSONArray("photos") ?: return@buildList
        for (index in 0 until array.length()) {
            val path = array.optString(index)
            if (path.isNotBlank()) add(path)
        }
    }
    val driveRaw = json.optString("drive")
    val drive = if (driveRaw.isBlank() || json.isNull("drive")) null else enumOrNull<DriveStatus>(driveRaw)
    return FurnitureOrder(
        id = id,
        customer = json.optString("customer"),
        item = json.optString("item"),
        amount = json.optLong("amount"),
        advance = json.optLong("advance"),
        status = status,
        atEpochMs = json.optLong("at"),
        deliverEpochMs = deliver,
        qty = json.optInt("qty", 1).coerceAtLeast(1),
        unit = json.optString("unit").ifBlank { "pcs" },
        priority = json.optString("priority").ifBlank { "Medium" },
        phone = json.optString("phone"),
        notes = json.optString("notes"),
        sketch = json.optString("sketch"),
        photos = photos,
        deliverSlot = json.optString("slot"),
        driveStatus = drive,
    )
}

private fun LabourEntry.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("worker", worker)
    .put("day", dayEpochMs)
    .put("amount", amount)
    .put("paid", paid)

private fun labourFromJson(json: JSONObject): LabourEntry? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    return LabourEntry(id, json.optString("worker"), json.optLong("day"), json.optLong("amount"), json.optBoolean("paid"))
}

private fun MaterialStock.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("item", item)
    .put("qty", qty)
    .put("unit", unit)
    .put("supplier", supplier)
    .put("reorder", reorderLevel)

private fun materialFromJson(json: JSONObject): MaterialStock? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    return MaterialStock(
        id = id,
        item = json.optString("item"),
        qty = json.optDouble("qty"),
        unit = json.optString("unit"),
        supplier = json.optString("supplier"),
        reorderLevel = json.optDouble("reorder"),
    )
}

private fun VendorDue.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("vendor", vendor)
    .put("amount", amount)
    .put("due", dueEpochMs ?: JSONObject.NULL)
    .put("paid", paid)

private fun vendorFromJson(json: JSONObject): VendorDue? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    val due = if (json.isNull("due")) null else json.optLong("due")
    return VendorDue(id, json.optString("vendor"), json.optLong("amount"), due, json.optBoolean("paid"))
}

private fun Receivable.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("customer", customer)
    .put("amount", amount)
    .put("settled", settled)

private fun receivableFromJson(json: JSONObject): Receivable? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    return Receivable(id, json.optString("customer"), json.optLong("amount"), json.optBoolean("settled"))
}

private fun OwnerDebt.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("lender", lender)
    .put("balance", balance)
    .put("due", dueEpochMs ?: JSONObject.NULL)

private fun debtFromJson(json: JSONObject): OwnerDebt? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    val due = if (json.isNull("due")) null else json.optLong("due")
    return OwnerDebt(id, json.optString("lender"), json.optLong("balance"), due)
}

private fun Bill.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("kind", kind.name)
    .put("label", label)
    .put("amount", amount)
    .put("due", dueEpochMs ?: JSONObject.NULL)
    .put("paid", paid)

private fun PurchaseOrderRecord.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("supplier", supplier)
    .put("requestedBy", requestedBy)
    .put("lines", lines)
    .put("at", atEpochMs)

private fun purchaseOrderFromJson(json: JSONObject): PurchaseOrderRecord? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    return PurchaseOrderRecord(
        id = id,
        supplier = json.optString("supplier"),
        requestedBy = json.optString("requestedBy"),
        lines = json.optString("lines"),
        atEpochMs = json.optLong("at"),
    )
}

private fun SupplierBillRecord.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("supplier", supplier)
    .put("bill", billAmount)
    .put("advance", advance)
    .put("payable", payable)
    .put("at", atEpochMs)

private fun supplierBillFromJson(json: JSONObject): SupplierBillRecord? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    return SupplierBillRecord(
        id = id,
        supplier = json.optString("supplier"),
        billAmount = json.optLong("bill"),
        advance = json.optLong("advance"),
        payable = json.optLong("payable"),
        atEpochMs = json.optLong("at"),
    )
}

private fun WalkInDay.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("day", dayEpochMs)
    .put("count", count)

private fun walkInFromJson(json: JSONObject): WalkInDay? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    return WalkInDay(id, json.optLong("day"), json.optInt("count"))
}

private fun CounterSale.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("item", item)
    .put("amount", amount)
    .put("tender", tender.name)
    .put("at", atEpochMs)
    .put("paid", paid)
    .put("customer", customer)

private fun saleFromJson(json: JSONObject): CounterSale? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    val tender = enumOrNull<Tender>(json.optString("tender")) ?: return null
    val paid = if (json.has("paid")) json.optBoolean("paid") else tender != Tender.CREDIT
    return CounterSale(
        id = id,
        item = json.optString("item"),
        amount = json.optLong("amount"),
        tender = tender,
        atEpochMs = json.optLong("at"),
        paid = paid,
        customer = json.optString("customer"),
    )
}

private fun ComplaintRecord.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("customer", customer)
    .put("issue", issue)
    .put("at", atEpochMs)
    .put("phone", phone)
    .put("address", address)
    .put("priority", priority.name)
    .put("resolved", resolved)

private fun complaintFromJson(json: JSONObject): ComplaintRecord? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    val priority = enumOrNull<ComplaintPriority>(json.optString("priority")) ?: ComplaintPriority.MEDIUM
    return ComplaintRecord(
        id = id,
        customer = json.optString("customer"),
        issue = json.optString("issue"),
        atEpochMs = json.optLong("at"),
        phone = json.optString("phone"),
        address = json.optString("address"),
        priority = priority,
        resolved = json.optBoolean("resolved"),
    )
}

private fun ShopTask.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("title", title)
    .put("at", atEpochMs)
    .put("kind", kind)
    .put("done", done)

private fun taskFromJson(json: JSONObject): ShopTask? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    return ShopTask(
        id = id,
        title = json.optString("title"),
        atEpochMs = json.optLong("at"),
        kind = json.optString("kind").ifBlank { "work" },
        done = json.optBoolean("done"),
    )
}

private fun TradeContact.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("role", role.name)
    .put("name", name)
    .put("product", product)
    .put("price", price)
    .put("unit", unit)
    .put("shop", shop)
    .put("phone", phone)
    .put("lines", lines.toJson { it.toJson() })

private fun PriceLine.toJson(): JSONObject = JSONObject()
    .put("product", product)
    .put("price", price)
    .put("unit", unit)

private fun priceLineFromJson(json: JSONObject): PriceLine? {
    val product = json.optString("product")
    if (product.isBlank()) return null
    return PriceLine(product, json.optLong("price"), json.optString("unit"))
}

private fun contactFromJson(json: JSONObject): TradeContact? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    val role = enumOrNull<TradeRole>(json.optString("role")) ?: return null
    return TradeContact(
        id = id,
        role = role,
        name = json.optString("name"),
        product = json.optString("product"),
        price = json.optLong("price"),
        unit = json.optString("unit"),
        shop = json.optString("shop"),
        phone = json.optString("phone"),
        lines = json.optJSONArray("lines").toList { priceLineFromJson(it) },
    )
}

private fun ShopWorker.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("name", name)
    .put("phone", phone)
    .put("role", role.name)
    .put("pay", pay.name)
    .put("rate", rate)

private fun workerFromJson(json: JSONObject): ShopWorker? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    val role = enumOrNull<ShopRole>(json.optString("role")) ?: return null
    val pay = enumOrNull<PayBasis>(json.optString("pay")) ?: return null
    return ShopWorker(id, json.optString("name"), json.optString("phone"), role, pay, json.optLong("rate"))
}

private fun ProductionJob.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("item", item)
    .put("stage", stage.name)
    .put("at", atEpochMs)
    .put("notes", notes)

private fun productionFromJson(json: JSONObject): ProductionJob? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    val stage = enumOrNull<ShopStage>(json.optString("stage")) ?: return null
    return ProductionJob(id, json.optString("item"), stage, json.optLong("at"), json.optString("notes"))
}

private fun AttendanceMark.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("worker", worker)
    .put("day", dayEpochMs)
    .put("present", present)

private fun attendanceFromJson(json: JSONObject): AttendanceMark? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    return AttendanceMark(id, json.optString("worker"), json.optLong("day"), json.optBoolean("present"))
}

private fun WageEntry.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("worker", worker)
    .put("amount", amount)
    .put("kind", kind.name)
    .put("at", atEpochMs)

private fun wageFromJson(json: JSONObject): WageEntry? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    val kind = enumOrNull<WageKind>(json.optString("kind")) ?: return null
    return WageEntry(id, json.optString("worker"), json.optLong("amount"), kind, json.optLong("at"))
}

private fun CataloguePiece.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("name", name)
    .put("category", category)
    .put("price", price)
    .put("cost", cost)
    .put("size", size)
    .put("qty", qty)
    .put("onFloor", onFloor)
    .put("at", atEpochMs)
    .put("warranty", warrantyMonths)

private fun catalogueFromJson(json: JSONObject): CataloguePiece? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    return CataloguePiece(
        id = id,
        name = json.optString("name"),
        category = json.optString("category"),
        price = json.optLong("price"),
        cost = json.optLong("cost"),
        size = json.optString("size"),
        qty = json.optInt("qty", 0).coerceAtLeast(0),
        onFloor = json.optBoolean("onFloor", false),
        atEpochMs = json.optLong("at"),
        warrantyMonths = json.optInt("warranty", 0).coerceAtLeast(0),
    )
}

private fun PieceLog.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("worker", worker)
    .put("item", item)
    .put("count", count)
    .put("rate", rate)
    .put("at", atEpochMs)

private fun pieceFromJson(json: JSONObject): PieceLog? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    return PieceLog(
        id,
        json.optString("worker"),
        json.optString("item"),
        json.optInt("count"),
        json.optLong("rate"),
        json.optLong("at"),
    )
}

private fun MoneyDue.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("party", party)
    .put("who", who.name)
    .put("amount", amount)
    .put("due", dueEpochMs ?: JSONObject.NULL)
    .put("paid", paid)
    .put("order", order)

private fun dueFromJson(json: JSONObject): MoneyDue? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    val who = enumOrNull<DueParty>(json.optString("who")) ?: return null
    val due = if (!json.has("due") || json.isNull("due")) null else json.optLong("due")
    return MoneyDue(
        id,
        json.optString("party"),
        who,
        json.optLong("amount"),
        due,
        json.optBoolean("paid"),
        json.optString("order"),
    )
}

private fun ShopSettings.toJson(): JSONObject = JSONObject()
    .put("shopName", shopName)
    .put("phone", phone)
    .put("gstin", gstin)
    .put("address", address)

private fun shopFromJson(json: JSONObject?): ShopSettings {
    if (json == null) return ShopSettings()
    return ShopSettings(
        shopName = json.optString("shopName"),
        phone = json.optString("phone"),
        gstin = json.optString("gstin"),
        address = json.optString("address"),
    )
}

private fun DeskSettings.toJson(): JSONObject = JSONObject()
    .put("shopName", shopName)
    .put("gstin", gstin)
    .put("state", state)
    .put("discountLimitPct", discountLimitPct)
    .put("captureTarget", captureTarget)

private fun deskFromJson(json: JSONObject?): DeskSettings {
    if (json == null) return DeskSettings()
    return DeskSettings(
        shopName = json.optString("shopName"),
        gstin = json.optString("gstin"),
        state = json.optString("state"),
        discountLimitPct = json.optInt("discountLimitPct", 10),
        captureTarget = json.optInt("captureTarget", 0).coerceAtLeast(0),
    )
}

private fun DeskLead.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("customer", customer)
    .put("phone", phone)
    .put("liked", liked)
    .put("budget", budget)
    .put("room", room)
    .put("source", source)
    .put("notes", notes)
    .put("stage", stage.name)
    .put("at", atEpochMs)

private fun leadFromJson(json: JSONObject): DeskLead? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    val stage = enumOrNull<LeadStage>(json.optString("stage")) ?: LeadStage.NEW
    return DeskLead(
        id = id,
        customer = json.optString("customer"),
        phone = json.optString("phone"),
        liked = json.optString("liked"),
        budget = json.optLong("budget"),
        room = json.optString("room"),
        source = json.optString("source"),
        notes = json.optString("notes"),
        stage = stage,
        atEpochMs = json.optLong("at"),
    )
}

private fun DeskVisit.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("customer", customer)
    .put("phone", phone)
    .put("at", atEpochMs)
    .put("note", note)
    .put("done", done)

private fun visitFromJson(json: JSONObject): DeskVisit? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    return DeskVisit(
        id = id,
        customer = json.optString("customer"),
        phone = json.optString("phone"),
        atEpochMs = json.optLong("at"),
        note = json.optString("note"),
        done = json.optBoolean("done"),
    )
}

private fun OutboxMessage.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("kind", kind.name)
    .put("toName", toName)
    .put("toPhone", toPhone)
    .put("body", body)
    .put("at", atEpochMs)
    .put("orderId", orderId)
    .put("leadId", leadId)

private fun outboxFromJson(json: JSONObject): OutboxMessage? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    val kind = enumOrNull<OutboxKind>(json.optString("kind")) ?: OutboxKind.OTHER
    return OutboxMessage(
        id = id,
        kind = kind,
        toName = json.optString("toName"),
        toPhone = json.optString("toPhone"),
        body = json.optString("body"),
        atEpochMs = json.optLong("at"),
        orderId = json.optString("orderId"),
        leadId = json.optString("leadId"),
    )
}

private fun DeskActivity.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("text", text)
    .put("at", atEpochMs)
    .put("section", section)

private fun activityFromJson(json: JSONObject): DeskActivity? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    return DeskActivity(
        id = id,
        text = json.optString("text"),
        atEpochMs = json.optLong("at"),
        section = json.optString("section"),
    )
}

private fun DeskLocation.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("name", name)
    .put("kind", kind.name)
    .put("address", address)

private fun locationFromJson(json: JSONObject): DeskLocation? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    val kind = enumOrNull<LocationKind>(json.optString("kind")) ?: LocationKind.SHOWROOM
    return DeskLocation(
        id = id,
        name = json.optString("name"),
        kind = kind,
        address = json.optString("address"),
    )
}

private fun DeskReview.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("customer", customer)
    .put("text", text)
    .put("at", atEpochMs)
    .put("posted", posted)

private fun reviewFromJson(json: JSONObject): DeskReview? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    return DeskReview(
        id = id,
        customer = json.optString("customer"),
        text = json.optString("text"),
        atEpochMs = json.optLong("at"),
        posted = json.optBoolean("posted"),
    )
}

private fun DeskCampaign.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("title", title)
    .put("offer", offer)
    .put("at", atEpochMs)

private fun campaignFromJson(json: JSONObject): DeskCampaign? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    return DeskCampaign(
        id = id,
        title = json.optString("title"),
        offer = json.optString("offer"),
        atEpochMs = json.optLong("at"),
    )
}

private fun DeskDealer.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("name", name)
    .put("phone", phone)
    .put("city", city)

private fun dealerFromJson(json: JSONObject): DeskDealer? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    return DeskDealer(
        id = id,
        name = json.optString("name"),
        phone = json.optString("phone"),
        city = json.optString("city"),
    )
}

private fun billFromJson(json: JSONObject): Bill? {
    val id = json.optString("id")
    if (id.isBlank()) return null
    val kind = enumOrNull<BillKind>(json.optString("kind")) ?: return null
    val due = if (!json.has("due") || json.isNull("due")) null else json.optLong("due")
    return Bill(id, kind, json.optString("label"), json.optLong("amount"), due, json.optBoolean("paid"))
}

private inline fun <T> List<T>.toJson(encode: (T) -> JSONObject): JSONArray {
    val array = JSONArray()
    forEach { array.put(encode(it)) }
    return array
}

private inline fun <T> JSONArray?.toList(decode: (JSONObject) -> T?): List<T> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { index -> optJSONObject(index)?.let(decode) }
}

private inline fun <reified T : Enum<T>> enumOrNull(raw: String): T? =
    enumValues<T>().firstOrNull { it.name == raw }
