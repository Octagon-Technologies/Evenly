package app.splitevenly.ui.screen.auth

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.theme.EvenlyTheme

/**
 * Six boxes over one real input, which keeps keyboard paste and the platform's code autofill working.
 * It stays editable to the keyboard while a code is being checked (edits are dropped by the caller), because
 * making it read-only closes the keyboard and a rejected code then has to bring it back.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun CodeField(
    code: CodeEntry,
    state: MagicLinkState,
    focus: FocusRequester,
    shake: Int,
    reduced: Boolean,
    onEdit: (CodeEntry) -> Unit,
    onDone: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val keyboard = LocalSoftwareKeyboardController.current
    val wrong = state == MagicLinkState.WrongCode
    val current by rememberUpdatedState(code)
    val edit by rememberUpdatedState(onEdit)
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
    BasicTextField(
        value = TextFieldValue(code.slots, code.selection),
        onValueChange = { if (it.text != code.slots) onEdit(code.edited(it.text)) },
        modifier = Modifier.widthIn(max = 304.dp).fillMaxWidth().focusRequester(focus).semantics {
            contentDescription = "Email code"
            contentType = ContentType.SmsOtpCode
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        decorationBox = { input ->
            Box {
                Box(Modifier.matchParentSize().alpha(0f)) { input() }
                Row(
                    Modifier.fillMaxWidth().graphicsLayer { translationX = offset.value.dp.toPx() }.clearAndSetSemantics {},
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val shape = RoundedCornerShape(13.dp)
                    repeat(CODE_LENGTH) { index ->
                        val active = state.acceptsCode && code.cursor == index
                        val fill = when {
                            wrong -> if (c.isDark) c.dangerTint else Color(0xFFFFF4F4)
                            active -> c.page
                            else -> c.surface
                        }
                        val border = when {
                            active -> Modifier.border(2.dp, c.blueText, shape)
                            wrong -> Modifier.border(1.5.dp, if (c.isDark) c.danger else Color(0xFFF2B8B9), shape)
                            else -> Modifier
                        }
                        Box(
                            Modifier.weight(1f).height(54.dp).background(fill, shape).then(border).pointerInput(index) {
                                detectTapGestures {
                                    edit(current.moveTo(index))
                                    focus.requestFocus()
                                    keyboard?.show()
                                }
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            val digit = code.digitAt(index)
                            if (digit.isNotEmpty()) {
                                Text(
                                    digit,
                                    fontFamily = EvenlyTheme.monoFamily,
                                    color = c.ink,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 24.sp,
                                    maxLines = 1,
                                )
                            } else if (active) {
                                CodeCaret(reduced)
                            }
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
