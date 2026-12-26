package app.splitevenly.ui.screen.auth

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.splitevenly.domain.auth.PLAY_REVIEW_DEMO_EMAIL
import app.splitevenly.platform.isReduceMotionEnabled
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvField
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvKeyboardDoneBar
import app.splitevenly.ui.components.EvSpinner
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.components.EvenlyMark
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.imeAndDoneBarPadding
import app.splitevenly.ui.theme.EvenlyTheme

enum class MagicLinkState {
    Input, Sending, SigningIn, Sent, Resending, Resent, Verifying, WrongCode, Success;

    val acceptsCode get() = this == Sent || this == WrongCode || this == Resent
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun MagicLinkScreen(
    state: MagicLinkState = MagicLinkState.Input,
    error: String? = null,
    onBack: () -> Unit = {},
    onSend: (String) -> Unit = {},
    onVerify: (String) -> Unit = {},
    onEditCode: () -> Unit = {},
    onResend: () -> Unit = {},
    onPasswordSignIn: (String, String) -> Unit = { _, _ -> },
    allowPassword: Boolean = false,
    onSuccess: () -> Unit = {},
) {
    val c = EvenlyTheme.colors
    var email by remember { mutableStateOf("") }
    val isEmail = state == MagicLinkState.Input || state == MagicLinkState.Sending || state == MagicLinkState.SigningIn
    val focusManager = LocalFocusManager.current
    val reduced = remember { isReduceMotionEnabled() }
    val back = {
        when {
            state == MagicLinkState.Success -> onSuccess()
            state == MagicLinkState.Input || state.acceptsCode -> onBack()
        }
    }
    BackHandler(enabled = state != MagicLinkState.Input, onBack = back)
    Box(Modifier.fillMaxSize().background(c.page).systemBarsPadding()) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(52.dp).padding(start = 8.dp), contentAlignment = Alignment.CenterStart) {
                EvIconButton(EvIcons.Back, back, modifier = Modifier.semantics { contentDescription = "Back" })
            }
            if (isEmail) {
                EmailForm(email, { email = it }, state, error, allowPassword, onSend, onPasswordSignIn, reduced)
            } else {
                CodeForm(email.trim(), state, error, onVerify, onEditCode, onResend, onSuccess, reduced)
            }
        }
        EvKeyboardDoneBar(
            onDone = { focusManager.clearFocus() },
            modifier = Modifier.align(Alignment.BottomCenter),
            visible = state.acceptsCode,
        )
    }
}

@Composable
private fun EmailForm(
    email: String,
    onEmail: (String) -> Unit,
    state: MagicLinkState,
    error: String?,
    allowPassword: Boolean,
    onSend: (String) -> Unit,
    onPassword: (String, String) -> Unit,
    reduced: Boolean,
) {
    val c = EvenlyTheme.colors
    val focus = remember { FocusRequester() }
    var password by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    val busy = state != MagicLinkState.Input
    val showPassword = allowPassword || email.trim().equals(PLAY_REVIEW_DEMO_EMAIL, ignoreCase = true)
    val usePassword = showPassword && password.isNotEmpty()
    fun submit() {
        if (busy) return
        val address = email.trim()
        invalid = address.count { it == '@' } != 1 || address.startsWith('@') || address.endsWith('@') || address.any { it.isWhitespace() }
        when {
            invalid -> focus.requestFocus()
            usePassword -> onPassword(address, password)
            else -> onSend(address)
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(
        Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        Text("What's your email?", color = c.ink, fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp)
        Text("We'll send you a code to continue.", Modifier.padding(top = 6.dp, bottom = 22.dp), color = c.ink2, fontSize = 15.sp)
        EvTextField(
            email,
            {
                if (!busy) {
                    invalid = false
                    onEmail(it)
                }
            },
            modifier = Modifier.focusRequester(focus).semantics { contentDescription = "Email address" },
            keyboardType = KeyboardType.Email,
            identifier = true,
            onDone = ::submit,
        )
        // Keep the existing debug and Play review password path. Release users only see email.
        if (showPassword) {
            Spacer(Modifier.height(14.dp))
            EvField("Password (test accounts, optional)") {
                EvTextField(
                    password,
                    { if (!busy) password = it },
                    keyboardType = KeyboardType.Password,
                    visualTransformation = PasswordVisualTransformation(),
                    onDone = ::submit,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        val label = when {
            state == MagicLinkState.Sending -> "Sending..."
            state == MagicLinkState.SigningIn -> "Signing in..."
            usePassword -> "Sign in"
            else -> "Email me a code"
        }
        AuthButton(label, busy, reduced, ::submit)
        (if (invalid) "Enter a valid email address." else error)?.let { FeedbackLine(it) }
    }
}

@Composable
private fun AuthButton(label: String, busy: Boolean, reduced: Boolean, onClick: () -> Unit) {
    EvButton(onClick = { if (!busy) onClick() }, modifier = Modifier.height(50.dp)) {
        if (busy && !reduced) EvSpinner()
        Text(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun FeedbackLine(message: String, error: Boolean = true) {
    val c = EvenlyTheme.colors
    Text(
        message,
        Modifier.fillMaxWidth().padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = if (error) c.dangerFill else c.ink2,
        fontSize = 14.5.sp,
        textAlign = TextAlign.Center,
    )
}

@Suppress("DEPRECATION") // The common ClipboardManager reads text on both targets.
@Composable
private fun CodeForm(
    email: String,
    state: MagicLinkState,
    error: String?,
    onVerify: (String) -> Unit,
    onEdit: () -> Unit,
    onResend: () -> Unit,
    onSuccess: () -> Unit,
    reduced: Boolean,
) {
    val c = EvenlyTheme.colors
    val clipboard = LocalClipboardManager.current
    val focus = remember { FocusRequester() }
    var code by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf<String?>(null) }
    var shake by remember { mutableIntStateOf(0) }
    val wrong = state == MagicLinkState.WrongCode
    val checking = state == MagicLinkState.Verifying
    val success = state == MagicLinkState.Success
    fun edit(digits: String) {
        code = digits
        hint = null
        onEdit()
    }
    fun verify() {
        if (!state.acceptsCode) return
        if (isEmailOtpComplete(code)) {
            hint = null
            onVerify(code)
        } else {
            hint = "Enter all 6 digits."
            shake++
            focus.requestFocus()
        }
    }
    LaunchedEffect(state) {
        if (wrong) shake++
        if (state == MagicLinkState.Resent) code = ""
        if (state.acceptsCode) focus.requestFocus()
    }
    Column(
        Modifier.fillMaxWidth().imeAndDoneBarPadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val ring by animateFloatAsState(
            if (checking || success) 1f else 0f,
            animationSpec = if (reduced || success) snap() else tween(220),
        )
        Box(Modifier.size(96.dp, 68.dp).zIndex(1f), contentAlignment = Alignment.Center) {
            // Keep the envelope mounted during verification so a rejection only fades it back in.
            if (!success) Envelope(Modifier.alpha(1f - ring), reduced)
            if (ring > 0f) VerificationRing(Modifier.alpha(ring), success, onSuccess)
        }
        Column(
            Modifier.fillMaxWidth().padding(top = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val title = when {
                success -> "You're in"
                checking -> "Checking your code"
                wrong -> "Let's try again"
                else -> "Check your email"
            }
            Text(
                title, color = c.ink, fontSize = 26.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold,
                letterSpacing = (-0.6).sp, textAlign = TextAlign.Center,
            )
            Column(Modifier.padding(top = 6.dp).heightIn(min = 44.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val message = when {
                    success -> "Opening your groups"
                    checking -> "This only takes a moment."
                    wrong -> "That code isn't right"
                    else -> "Enter the code we sent to"
                }
                Text(message, color = if (wrong) c.dangerFill else c.ink2, fontSize = 15.sp, lineHeight = 22.sp)
                if (!checking && !wrong && !success) {
                    Text(email, color = c.ink, fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                }
            }
        }
        if (success) return@Column

        Spacer(Modifier.height(25.dp))
        CodeField(code, state, focus, shake, reduced, ::edit, ::verify)
        Box(Modifier.heightIn(min = 25.dp)) {
            val feedback = hint ?: error
            if (!checking && feedback != null) FeedbackLine(feedback)
            else if (state == MagicLinkState.Resent) FeedbackLine("New code sent", error = false)
        }
        AuthButton(if (checking) "Verifying..." else "Verify", checking, reduced, ::verify)
        if (checking) {
            Spacer(Modifier.height(48.dp))
        } else {
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                EvButton("Paste code", {
                    if (state.acceptsCode) {
                        val pasted = normalizeEmailOtp(clipboard.getText()?.text.orEmpty())
                        if (pasted.isEmpty()) hint = "Copy the code from your email first." else edit(pasted)
                        focus.requestFocus()
                    }
                }, variant = ButtonVariant.Text)
                val sending = state == MagicLinkState.Resending
                EvButton(if (sending) "Sending..." else "Resend", {
                    hint = null
                    onResend()
                }, variant = ButtonVariant.Text)
            }
        }
    }
}

@Composable
private fun CodeField(
    code: String,
    state: MagicLinkState,
    focus: FocusRequester,
    shake: Int,
    reduced: Boolean,
    edit: (String) -> Unit,
    verify: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val wrong = state == MagicLinkState.WrongCode
    val offset = remember { Animatable(0f) }
    LaunchedEffect(shake) {
        if (shake > 0 && !reduced) {
            offset.animateTo(0f, keyframes {
                durationMillis = 340
                -9f at 45
                8f at 110
                -5f at 180
                3f at 255
            })
        }
    }
    // One real input keeps selection, keyboard paste and the platform autofill service working.
    // Select the rejected token so typing replaces it, even when it was already eight digits.
    BasicTextField(
        value = TextFieldValue(code, if (wrong) TextRange(0, code.length) else TextRange(code.length)),
        onValueChange = {
            if (state.acceptsCode && it.text != code) {
                edit(editedEmailOtp(code, it.text, wrong))
            }
        },
        modifier = Modifier.widthIn(max = 304.dp).fillMaxWidth().focusRequester(focus).semantics {
            contentDescription = "Email code"
            contentType = ContentType.SmsOtpCode
        },
        readOnly = !state.acceptsCode,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { verify() }),
        decorationBox = { input ->
            Box {
                Box(Modifier.matchParentSize().alpha(0f)) { input() }
                Row(
                    Modifier.fillMaxWidth().graphicsLayer { translationX = offset.value.dp.toPx() }.clearAndSetSemantics {},
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val shape = RoundedCornerShape(13.dp)
                    repeat(6) { index ->
                        val current = state.acceptsCode && !wrong && code.length == index
                        val fill = when {
                            wrong -> if (c.isDark) c.dangerTint else Color(0xFFFFF4F4)
                            current -> c.page
                            else -> c.surface
                        }
                        val border = when {
                            wrong -> Modifier.border(1.5.dp, if (c.isDark) c.danger else Color(0xFFF2B8B9), shape)
                            current -> Modifier.border(2.dp, c.blueText, shape)
                            else -> Modifier
                        }
                        Box(
                            Modifier.weight(1f).height(54.dp).background(fill, shape).then(border),
                            contentAlignment = Alignment.Center,
                        ) {
                            val digits = otpBoxText(code, index)
                            if (current) CodeCaret(reduced)
                            else if (digits.isNotEmpty()) Text(
                                digits,
                                fontFamily = EvenlyTheme.monoFamily,
                                color = c.ink,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = if (digits.length == 1) 24.sp else 18.sp,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun CodeCaret(reduced: Boolean) {
    val opacity = if (reduced) 1f else {
        val blink by rememberInfiniteTransition().animateFloat(
            1f, 0f, infiniteRepeatable(tween(1000, easing = LinearEasing)),
        )
        if (blink > 0.5f) 1f else 0f
    }
    Spacer(Modifier.size(2.dp, 24.dp).alpha(opacity).background(EvenlyTheme.colors.blueText))
}

@Composable
private fun Envelope(modifier: Modifier, reduced: Boolean) {
    val c = EvenlyTheme.colors
    val flight = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!reduced) flight.animateTo(1f, keyframes {
            durationMillis = 950
            0.43f at 380
            1.025f at 790
        })
    }
    Box(
        modifier.size(96.dp, 68.dp).graphicsLayer {
            val p = flight.value
            translationY = (330 * (1f - p)).dp.toPx()
            rotationZ = -14 * (1f - p)
            scaleX = if (p < 0.43f) 0.35f + p * 4 else 1f + (1f - p) * 1.88f
            scaleY = scaleX
            alpha = (p * 3).coerceIn(0f, 1f)
        },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            fun point(x: Int, y: Int) = Offset(x.dp.toPx(), y.dp.toPx())
            drawRoundRect(c.blue, cornerRadius = CornerRadius(11.dp.toPx()))
            drawLine(c.bluePressed, point(4, 64), point(38, 33), 2.dp.toPx())
            drawLine(c.bluePressed, point(92, 64), point(58, 33), 2.dp.toPx())
            val flap = Path().apply {
                moveTo(2.dp.toPx(), 7.dp.toPx())
                quadraticTo(4.dp.toPx(), 0f, 11.dp.toPx(), 0f)
                lineTo(85.dp.toPx(), 0f)
                quadraticTo(92.dp.toPx(), 0f, 94.dp.toPx(), 7.dp.toPx())
                lineTo(55.dp.toPx(), 41.dp.toPx())
                quadraticTo(48.dp.toPx(), 47.dp.toPx(), 41.dp.toPx(), 41.dp.toPx())
                close()
            }
            drawPath(flap, Color(0xFF4C82F3))
            drawCircle(Color.White, 13.5.dp.toPx(), point(48, 36))
        }
        EvIcon(EvenlyMark, modifier = Modifier.offset(y = 2.dp), size = 15.dp, tint = c.blueText)
    }
}

@Composable
internal fun VerificationRing(
    modifier: Modifier = Modifier,
    success: Boolean = false,
    onSuccess: () -> Unit = {},
) {
    val c = EvenlyTheme.colors
    val reduced = remember { isReduceMotionEnabled() }
    val progress = remember { Animatable(0f) }
    val finish by rememberUpdatedState(onSuccess)
    LaunchedEffect(success) {
        if (success) {
            if (reduced) progress.snapTo(1f) else progress.animateTo(1f, tween(920, easing = LinearEasing))
            finish()
        }
    }
    val rotation = if (success || reduced) 0f else {
        val angle by rememberInfiniteTransition().animateFloat(
            0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)),
        )
        angle
    }
    Box(modifier.size(68.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val p = progress.value
            val trace = (p / 0.46f).coerceIn(0f, 1f)
            val fill = ((p - 0.46f) / 0.2f).coerceIn(0f, 1f)
            val check = ((p - 0.66f) / 0.3f).coerceIn(0f, 1f)
            val radius = (28.33f + 3f * trace).dp.toPx()
            drawCircle(c.blueTint2, radius, style = Stroke(4.7.dp.toPx()))
            drawArc(
                c.blueText, rotation - 90f, 100f + 260f * trace, false,
                topLeft = center - Offset(radius, radius), size = Size(radius * 2, radius * 2),
                style = Stroke(4.7.dp.toPx(), cap = StrokeCap.Round),
            )
            if (fill > 0f) drawCircle(c.blueText, radius * fill)
            if (check > 0f) {
                val a = Offset(22.dp.toPx(), 35.dp.toPx())
                val b = Offset(30.dp.toPx(), 43.dp.toPx())
                val end = Offset(46.dp.toPx(), 25.dp.toPx())
                drawLine(Color.White, a, lerp(a, b, (check * 3).coerceAtMost(1f)), 4.7.dp.toPx(), StrokeCap.Round)
                if (check > 1f / 3) drawLine(Color.White, b, lerp(b, end, (check * 3 - 1f) / 2), 4.7.dp.toPx(), StrokeCap.Round)
            }
        }
        if (!success) EvIcon(EvenlyMark, size = 21.dp, tint = c.blueText)
    }
}

@Preview
@Composable
private fun MagicLinkSentPreview() {
    EvenlyTheme { MagicLinkScreen(state = MagicLinkState.Sent) }
}

// TODO: Confirm the hosted OTP length is 6 before dropping 7- and 8-digit support.
// Keep six boxes, grouping extra digits in the final boxes so no submitted digit is invisible.
internal fun otpBoxText(code: String, index: Int): String {
    val firstPair = 12 - code.length
    return if (index < firstPair) code.getOrNull(index)?.toString().orEmpty()
    else code.drop(firstPair + (index - firstPair) * 2).take(2)
}

internal fun editedEmailOtp(previous: String, text: String, wrong: Boolean): String = normalizeEmailOtp(
    when {
        !wrong -> text
        text.length == previous.length - 1 && previous.startsWith(text) -> ""
        else -> text.removePrefix(previous)
    },
)

internal fun normalizeEmailOtp(text: String): String = text.filter { it in '0'..'9' }.take(8)

internal fun isEmailOtpComplete(code: String): Boolean = code.length in 6..8
