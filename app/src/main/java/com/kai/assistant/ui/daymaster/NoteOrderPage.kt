package com.kai.assistant.ui.daymaster

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kai.assistant.books.BooksAction
import com.kai.assistant.books.OrderSketch
import com.kai.assistant.daymaster.BusinessDesk
import java.io.File
import java.util.UUID

private data class DrawnStroke(val color: String, val points: List<Offset>, val erase: Boolean)

private val penColours = listOf("#F4F7FF", "#E4B15A", "#F07167", "#7EB6FF", "#7DDE92")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NoteOrderPage(
    save: (BooksAction?) -> Unit,
    now: Long = System.currentTimeMillis(),
    zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
) {
    val context = LocalContext.current
    var customer by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var product by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var qty by remember { mutableStateOf("1") }
    var unit by remember { mutableStateOf("pcs") }
    var priority by remember { mutableStateOf("Medium") }
    var price by remember { mutableStateOf("") }
    var advance by remember { mutableStateOf("") }
    var deliver by remember { mutableStateOf("") }
    val strokes = remember { mutableStateListOf<DrawnStroke>() }
    var active by remember { mutableStateOf<DrawnStroke?>(null) }
    var pen by remember { mutableStateOf(penColours.first()) }
    var erasing by remember { mutableStateOf(false) }
    val photos = remember { mutableStateListOf<String>() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val path = uri?.let { copyReferencePhoto(context, it) }
        if (path != null) photos.add(path)
    }

    DayMasterCard {
        Text("Customer", color = DayMasterColors.Muted)
        DayMasterField(customer, { customer = it }, "Customer")
        DayMasterField(phone, { phone = it }, "Phone")
        DayMasterField(product, { product = it }, "Product")
        DayMasterField(notes, { notes = it }, "Notes")
    }
    DayMasterCard {
        Text("Quantity", color = DayMasterColors.Muted)
        DayMasterField(qty, { qty = it }, "Quantity")
        Text("Unit", color = DayMasterColors.Muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("pcs", "set", "m").forEach { choice ->
                DayMasterChip(selected = unit == choice, label = choice, onClick = { unit = choice })
            }
        }
        Text("Priority", color = DayMasterColors.Muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Low", "Medium", "High").forEach { choice ->
                DayMasterChip(selected = priority == choice, label = choice, onClick = { priority = choice })
            }
        }
    }
    DayMasterCard {
        Text("Sketch", color = DayMasterColors.Ink)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            penColours.forEach { colour ->
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color(android.graphics.Color.parseColor(colour)))
                        .border(
                            width = if (!erasing && pen == colour) 3.dp else 1.dp,
                            color = if (!erasing && pen == colour) DayMasterColors.Gold else DayMasterColors.Line,
                            shape = CircleShape,
                        )
                        .clickable {
                            pen = colour
                            erasing = false
                        },
                )
            }
            TextButton(onClick = { erasing = true }) {
                Text("Eraser", color = if (erasing) DayMasterColors.Gold else DayMasterColors.Accent)
            }
            TextButton(onClick = {
                strokes.clear()
                active = null
            }) { Text("Clear", color = DayMasterColors.Accent) }
        }
        val shown = if (active == null) strokes.toList() else strokes + active!!
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(DayMasterColors.NavyDeep)
                .pointerInput(pen, erasing) {
                    detectDragGestures(
                        onDragStart = { start ->
                            active = DrawnStroke(if (erasing) "eraser" else pen, listOf(start), erasing)
                        },
                        onDrag = { change, _ ->
                            val stroke = active ?: return@detectDragGestures
                            active = stroke.copy(points = stroke.points + change.position)
                            change.consume()
                        },
                        onDragEnd = {
                            active?.let { strokes.add(it) }
                            active = null
                        },
                        onDragCancel = { active = null },
                    )
                },
        ) {
            shown.forEach { stroke ->
                if (stroke.points.isEmpty()) return@forEach
                val path = Path().apply {
                    moveTo(stroke.points.first().x, stroke.points.first().y)
                    stroke.points.drop(1).forEach { lineTo(it.x, it.y) }
                }
                drawPath(
                    path = path,
                    color = if (stroke.erase) DayMasterColors.NavyDeep else Color(android.graphics.Color.parseColor(stroke.color)),
                    style = Stroke(
                        width = if (stroke.erase) 28f else 4f,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
        }
    }
    DayMasterCard {
        Text("Reference photos", color = DayMasterColors.Ink)
        Text("Kept on this phone.", color = DayMasterColors.Muted)
        Button(
            onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            colors = ButtonDefaults.buttonColors(containerColor = DayMasterColors.NavyDeep, contentColor = DayMasterColors.Ink),
        ) { Text("Add photo") }
        photos.forEach { path ->
            val bitmap = remember(path) { BitmapFactory.decodeFile(path)?.asImageBitmap() }
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "Reference photo",
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .clip(RoundedCornerShape(14.dp)),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Text(File(path).name, color = DayMasterColors.Muted)
            }
        }
    }
    DayMasterCard {
        DayMasterField(price, { price = it }, "Total price")
        DayMasterField(advance, { advance = it }, "Advance")
        DayMasterField(deliver, { deliver = it }, "Delivery date")
        Button(
            onClick = {
                val sketch = OrderSketch.encode(strokes.map { stroke ->
                    stroke.color to stroke.points.joinToString(" ") { point ->
                        "${point.x.toInt()},${point.y.toInt()}"
                    }
                })
                save(
                    BusinessDesk.noteOrder(
                        customer = customer,
                        phone = phone,
                        item = product,
                        notes = notes,
                        qty = qty,
                        unit = unit,
                        priority = priority,
                        amount = price,
                        advance = advance,
                        sketch = sketch,
                        photos = photos.toList(),
                        deliverEpochMs = BusinessDesk.parseDelivery(deliver, now, zone),
                    ),
                )
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = DayMasterColors.Accent, contentColor = DayMasterColors.NavyDeep),
        ) { Text("Save order") }
    }
}

private fun copyReferencePhoto(context: android.content.Context, uri: Uri): String? = runCatching {
    val dir = File(context.filesDir, "order-photos").apply { mkdirs() }
    val dest = File(dir, "${UUID.randomUUID()}.jpg")
    context.contentResolver.openInputStream(uri)?.use { input ->
        dest.outputStream().use { input.copyTo(it) }
    } ?: return null
    dest.absolutePath
}.getOrNull()
