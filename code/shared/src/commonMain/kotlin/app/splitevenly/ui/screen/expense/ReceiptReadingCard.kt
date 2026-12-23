package app.splitevenly.ui.screen.expense

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.listSaver
import app.splitevenly.ui.screen.bill.EditBillItemUi
import app.splitevenly.ui.screen.bill.ItemizedBillState
import app.splitevenly.ui.screen.bill.PriceDriver
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.receipt.ReceiptSummary
import app.splitevenly.platform.PickSource
import app.splitevenly.platform.isReduceMotionEnabled
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvenlyMark
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.screen.bill.EditBillState
import app.splitevenly.ui.theme.EvenlyTheme
import kotlin.math.floor

enum class ReceiptReadPhase { Preparing, Sending, Reading, Items, Success }
enum class ReceiptReadFailure { Unreadable, NotReceipt, Offline, Cooldown }

data class ReceiptReadingUi(
    val readId: Long,
    val pages: Int,
    val isFile: Boolean,
    val itemsOnly: Boolean,
    val phase: ReceiptReadPhase = ReceiptReadPhase.Preparing,
    val failure: ReceiptReadFailure? = null,
    val found: ReceiptSummary? = null,
    val draft: EditBillState? = null,
    val waitSeconds: Int = 0,
    val slowSending: Boolean = false,
    val successAnnouncement: String? = null,
)

data class ReceiptHandoff(
    val readId: Long,
    val quick: ReceiptReadUi.Read?,
    val draft: EditBillState?,
    val replacing: Boolean,
    val manual: Boolean,
)

@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.receiptEditorAccessibility(reading: Boolean): Modifier =
    if (reading) clearAndSetSemantics { hideFromAccessibility() } else this

/** The same modal sits above both editors. A tap outside never dismisses it. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ReceiptReadingCard(
    state: ReceiptReadingUi?,
    onFirstFrame: (Long) -> Unit,
    onCancel: () -> Unit,
    onManual: () -> Unit,
    onRetry: () -> Unit,
    onNewPhoto: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val heading = remember { FocusRequester() }
    var last by remember { mutableStateOf<ReceiptReadingUi?>(state) }
    androidx.compose.runtime.SideEffect { if (state != null) last = state }
    val shown = state ?: last ?: return
    LaunchedEffect(state?.readId) {
        if (state == null) return@LaunchedEffect
        focusManager.clearFocus(force = true)
        keyboard?.hide()
        withFrameNanos { onFirstFrame(state.readId) }
        heading.requestFocus()
    }
    BackHandler(enabled = state != null, onBack = onCancel)
    val reduceMotion = remember { isReduceMotionEnabled() }

    AnimatedVisibility(
        visible = state != null,
        enter = EnterTransition.None,
        exit = fadeOut(tween(if (reduceMotion) 0 else 400)),
    ) {
        val lock = if (state != null) {
            Modifier.pointerInput(Unit) { detectTapGestures { } }
                .semantics {
                    dialog()
                    dismiss { onCancel(); true }
                }
        } else {
            Modifier.semantics { hideFromAccessibility() }
        }
        Box(
            Modifier.fillMaxSize().background(c.ink.copy(alpha = 0.42f)).then(lock).padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            val success = shown.phase == ReceiptReadPhase.Success && shown.failure == null
            val title = when (shown.failure) {
                ReceiptReadFailure.Unreadable -> "Couldn't read this receipt"
                ReceiptReadFailure.NotReceipt -> "This doesn't look like a receipt"
                ReceiptReadFailure.Offline -> "You're offline"
                ReceiptReadFailure.Cooldown -> "Try again in a minute"
                null -> when (shown.phase) {
                    ReceiptReadPhase.Items -> "Reading the items"
                    ReceiptReadPhase.Success -> "Receipt read"
                    else -> "Reading your receipt"
                }
            }
            val description = when (shown.failure) {
                ReceiptReadFailure.Unreadable -> "It's still attached. Try again, or type it in."
                ReceiptReadFailure.NotReceipt -> "Try a clearer photo, or type it in."
                ReceiptReadFailure.Offline -> "Reading needs a connection. Your receipt stays attached."
                ReceiptReadFailure.Cooldown -> "Scanning is paused for a moment. Your receipt stays attached."
                null -> when {
                    success -> null
                    shown.waitSeconds >= 30 -> "Taking longer than usual"
                    shown.waitSeconds >= 10 -> "Still reading. Longer receipts take a bit more time"
                    shown.phase == ReceiptReadPhase.Preparing -> when {
                        shown.pages > 1 -> "Preparing ${shown.pages} pages"
                        shown.isFile -> "Preparing file"
                        else -> "Preparing photo"
                    }
                    shown.phase == ReceiptReadPhase.Sending && shown.slowSending ->
                        if (shown.pages > 1) "Sending ${shown.pages} pages" else "Sending photo"
                    shown.itemsOnly || shown.phase == ReceiptReadPhase.Items -> "Items fill in when it's done"
                    else -> "Title, amount and date fill in when it's done"
                }
            }
            Column(
                Modifier.widthIn(max = 320.dp).fillMaxWidth().animateEnterExit(
                    exit = scaleOut(tween(if (reduceMotion) 0 else 400), targetScale = 0.82f) +
                        slideOutVertically(tween(if (reduceMotion) 0 else 400)) { -it / 2 },
                ).clip(RoundedCornerShape(24.dp)).background(c.page)
                    .verticalScroll(rememberScrollState(), enabled = state != null).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ReceiptQuill(shown.pages, success, shown.failure != null, reduceMotion)
                if (shown.pages > 1) {
                    Text("${shown.pages} pages", color = c.blueText, fontSize = 12.sp,
                        modifier = Modifier.clip(RoundedCornerShape(99.dp)).background(c.blueTint)
                            .padding(horizontal = 10.dp, vertical = 4.dp))
                }
                Text(
                    title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.ink,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.focusRequester(heading).focusable(state != null).semantics {
                        liveRegion = LiveRegionMode.Polite
                        if (success) shown.successAnnouncement?.let { contentDescription = it }
                    },
                )
                if (shown.phase == ReceiptReadPhase.Items || success) {
                    FoundReceipt(shown)
                }
                description?.let {
                    Text(it, fontSize = 14.sp, color = c.ink2, textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                if (!success) {
                    val manualFirst = shown.failure == ReceiptReadFailure.Offline || shown.failure == ReceiptReadFailure.Cooldown
                    val failed = shown.failure != null
                    val manual = @Composable {
                        EvButton("Type it in myself", onManual, modifier = Modifier.heightIn(min = 48.dp), enabled = state != null,
                            variant = if (manualFirst || (!failed && shown.waitSeconds >= 30)) ButtonVariant.Primary else ButtonVariant.Secondary)
                    }
                    val retry = @Composable {
                        EvButton(
                            if (shown.failure == ReceiptReadFailure.NotReceipt) "Take a new photo" else "Try again",
                            if (shown.failure == ReceiptReadFailure.NotReceipt) onNewPhoto else onRetry,
                            modifier = Modifier.heightIn(min = 48.dp), enabled = state != null,
                            variant = if (manualFirst) ButtonVariant.Secondary else ButtonVariant.Primary,
                        )
                    }
                    if (failed && !manualFirst) retry()
                    manual()
                    if (manualFirst) retry()
                    if (!failed) {
                        Text("Cancel", color = c.blueText, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable(enabled = state != null, onClick = onCancel).heightIn(min = 48.dp).padding(horizontal = 24.dp, vertical = 15.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun FoundReceipt(state: ReceiptReadingUi) {
    val c = EvenlyTheme.colors
    val summary = state.found
    val draft = state.draft
    val merchant = summary?.merchantName ?: draft?.merchantName
    val date = summary?.printedDate ?: draft?.receiptDate
    val total = summary?.totalSubunits ?: draft?.detectedTotalSubunits ?: 0L
    val currency = summary?.currency ?: draft?.receiptCurrency
    if (merchant == null && date == null && total <= 0L) return
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        merchant?.let { Text(it, color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp) }
        date?.let { Text(it, color = c.ink2, fontSize = 12.sp) }
        if (currency != null && total > 0) Text(moneySubunits(total, currency), color = c.ink, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ReceiptQuill(pages: Int, success: Boolean, failed: Boolean, reduceMotion: Boolean) {
    val c = EvenlyTheme.colors
    val blue = Color(0xFF3762E3)
    val transition = rememberInfiniteTransition(label = "Receipt quill")
    val phase by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(1700, easing = LinearEasing)), label = "Writing")
    val pulse by transition.animateFloat(0.35f, 0.75f,
        infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "Reduced motion pulse")
    val progress = if (success) 1f else if (failed || reduceMotion) 0.48f else phase
    val lengths = listOf(45f, 45f, 39f, 33f)
    val line = floor(progress * 4).toInt().coerceIn(0, 3)
    val along = if (success) 1f else (progress * 4 - line).coerceIn(0f, 1f)
    Box(Modifier.size(148.dp, 126.dp), contentAlignment = Alignment.TopStart) {
        Canvas(Modifier.fillMaxSize()) {
            val unit = size.width / 148f
            val stroke = 5f * unit
            if (pages > 1) {
                for (page in 2 downTo 1) {
                    for (i in lengths.indices) {
                        val y = (40f + i * 17 - page * 5) * unit
                        drawLine(c.blueTint, Offset((45f + page * 8) * unit, y),
                            Offset((45f + page * 8 + lengths[i]) * unit, y), stroke, StrokeCap.Round)
                    }
                }
            }
            for (i in lengths.indices) {
                val y = (40f + i * 17) * unit
                val x = 43f * unit
                val fraction = when {
                    success || i < line -> 1f
                    i == line -> along
                    else -> 0f
                }
                drawLine(c.blue.copy(alpha = 0.18f), Offset(x, y), Offset(x + lengths[i] * unit, y), stroke, StrokeCap.Round)
                if (fraction > 0f) {
                    val ink = blue.copy(alpha = if (reduceMotion && !success) pulse else 1f)
                    drawLine(ink, Offset(x, y), Offset(x + lengths[i] * unit * fraction, y), stroke, StrokeCap.Round)
                }
                // Short, rounded marks trail the writing tip on the active line as it inks in.
                if (i == line && !success && !failed && !reduceMotion) {
                    for (tail in 5 downTo 0) {
                        val end = (lengths[i] * fraction - tail * 4f).coerceAtLeast(0f)
                        val start = (end - (3f + (1f - kotlin.math.abs(2f * along - 1f)) * 3f)).coerceAtLeast(0f)
                        if (end > start) drawLine(
                            blue.copy(alpha = 1f - tail * 0.15f),
                            Offset(x + start * unit, y), Offset(x + end * unit, y),
                            (5.8f - tail * 0.45f) * unit, StrokeCap.Round,
                        )
                    }
                }
            }
        }
        EvIcon(
            EvenlyMark, size = 42.dp, tint = blue,
            modifier = Modifier.offset(x = (40f + lengths[line] * along).dp, y = (4 + line * 17).dp),
        )
        if (success) {
            val pop = remember { Animatable(if (reduceMotion) 1f else 0.45f) }
            LaunchedEffect(Unit) { pop.animateTo(1f, tween(220)) }
            Box(Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 7.dp).size(34.dp)
                .scale(pop.value).clip(RoundedCornerShape(99.dp)).background(blue), contentAlignment = Alignment.Center) {
                EvIcon(EvIcons.Check, size = 20.dp, tint = Color.White)
            }
        }
    }
}

/** Two-tone source icons, sharing the receipt artwork's blue and pale fill. */
@Composable
internal fun ReceiptSourceIcon(source: PickSource) {
    val c = EvenlyTheme.colors
    Canvas(Modifier.size(24.dp)) {
        val u = size.width / 24f
        fun pt(x: Float, y: Float) = Offset(x * u, y * u)
        val detail = c.blueText
        val fill = c.blueTint
        val outline = Stroke(1.7f * u, cap = StrokeCap.Round)
        fun rounded(x: Float, y: Float, w: Float, h: Float) {
            val radius = androidx.compose.ui.geometry.CornerRadius(3f * u)
            drawRoundRect(fill, pt(x, y), Size(w * u, h * u), radius)
            drawRoundRect(detail, pt(x, y), Size(w * u, h * u), radius, style = outline)
        }
        when (source) {
            PickSource.Camera -> {
                rounded(3f, 6f, 18f, 14f)
                drawRoundRect(detail, pt(9f, 3.5f), Size(6f * u, 3.5f * u), androidx.compose.ui.geometry.CornerRadius(u))
                drawCircle(detail, 3.5f * u, pt(12f, 13f))
            }
            PickSource.Photos -> {
                rounded(3f, 4f, 18f, 16f)
                drawCircle(detail, 1.7f * u, pt(15.5f, 9f))
                drawPath(Path().apply {
                    moveTo(5f * u, 18f * u); lineTo(10f * u, 13f * u)
                    lineTo(13f * u, 16f * u); lineTo(16f * u, 13f * u)
                    lineTo(20f * u, 18f * u); close()
                }, detail)
            }
            PickSource.Files -> {
                rounded(5f, 3f, 14f, 18f)
                drawLine(detail, pt(8f, 12f), pt(16f, 12f), 2f * u, StrokeCap.Round)
                drawLine(detail, pt(8f, 16f), pt(14f, 16f), 2f * u, StrokeCap.Round)
            }
        }
    }
}

@Composable
internal fun ReceiptCancellationUndo(onUndo: (() -> Unit)?) {
    if (onUndo == null) return
    val c = EvenlyTheme.colors
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surface).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("Receipt removed", color = c.ink2, modifier = Modifier.weight(1f))
        Text("Undo", color = c.blueText, fontWeight = FontWeight.Bold,
            modifier = Modifier.clickable(onClick = onUndo).padding(8.dp))
    }
}

// Retain the pre-read draft across an Android configuration change while the route's ViewModel
// retains the OCR job. Raw typed text and the price driver survive, including incomplete rows.
private fun saveReceiptItems(items: List<EditBillItemUi>): List<List<Any?>> =
    items.map { listOf(it.id, it.label, it.quantity, it.eachText, it.totalText, it.driver.name) }

private fun restoreReceiptItems(rows: List<List<Any?>>): List<EditBillItemUi> =
    rows.map {
        EditBillItemUi(it[0] as String?, it[1] as String, it[2] as Int, it[3] as String,
            it[4] as String, PriceDriver.valueOf(it[5] as String))
    }

internal val ReceiptItemsSaver = listSaver<List<EditBillItemUi>, List<Any?>>(
    save = { saveReceiptItems(it) },
    restore = { restoreReceiptItems(it) },
)

internal val ReceiptItemizedSaver = listSaver<ItemizedBillState, Any>(
    save = {
        listOf(saveReceiptItems(it.items), it.taxText, it.gratuityText, it.otherChargesText,
            it.tipText, it.discountText, it.showUnverifiedNotice)
    },
    restore = {
        ItemizedBillState().apply {
            @Suppress("UNCHECKED_CAST")
            items = restoreReceiptItems(it[0] as List<List<Any?>>)
            taxText = it[1] as String
            gratuityText = it[2] as String
            otherChargesText = it[3] as String
            tipText = it[4] as String
            discountText = it[5] as String
            showUnverifiedNotice = it[6] as Boolean
        }
    },
)

internal val ReceiptDivideSaver = listSaver<DivideSplitState, Any>(
    save = { listOf(it.amountText, it.splitLabel, it.shareUnits, it.percentText, it.exactText) },
    restore = {
        @Suppress("UNCHECKED_CAST")
        DivideSplitState(null).apply {
            amountText = it[0] as String
            splitLabel = it[1] as String
            shareUnits = it[2] as Map<String, Int>
            percentText = it[3] as Map<String, String>
            exactText = it[4] as Map<String, String>
        }
    },
)

@Composable
internal fun ReceiptRowMark(pages: Int) {
    val c = EvenlyTheme.colors
    Box(Modifier.size(38.dp, 46.dp).clip(RoundedCornerShape(6.dp)).background(c.blueTint),
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(26.dp, 32.dp)) {
            val stroke = 2.dp.toPx()
            val rowWidth = size.width * 0.62f
            for (i in 0..3) {
                val y = size.height * (0.2f + i * 0.18f)
                if (pages > 1) {
                    drawLine(c.blue.copy(alpha = 0.20f), Offset(4.dp.toPx(), y - 3.dp.toPx()),
                        Offset(rowWidth + 4.dp.toPx(), y - 3.dp.toPx()), stroke, StrokeCap.Round)
                }
                drawLine(c.blueText, Offset(0f, y), Offset(if (i == 3) rowWidth * 0.65f else rowWidth, y), stroke, StrokeCap.Round)
            }
        }
        EvIcon(EvenlyMark, modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp), size = 19.dp, tint = Color(0xFF3762E3))
    }
}
