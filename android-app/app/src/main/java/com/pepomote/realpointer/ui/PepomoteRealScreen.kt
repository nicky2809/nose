package com.pepomote.realpointer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pepomote.realpointer.bluetooth.WiiButton
import com.pepomote.realpointer.bluetooth.WiiHidConnectionState

private val WiiCyan = Color(0xFF009AC7)
private val Slate900 = Color(0xFF0F172A)
private val Slate600 = Color(0xFF475569)
private val BorderLight = Color(0xFFE2E8F0)

@Composable
fun PepomoteRealScreen(
    hidConnectionState: WiiHidConnectionState,
    connectedHostName: String?,
    wiiLedMask: Int,
    onSyncWithWiiClick: () -> Unit,
    pressedButtons: Set<WiiButton>,
    onButtonChange: (WiiButton, Boolean) -> Unit,
    errorMessage: String?
) {
    val isActive = hidConnectionState != WiiHidConnectionState.UNREGISTERED

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFF4F6F9))
            .padding(horizontal = 20.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Barra única de conexión con la Wii
        Surface(
            color = Color.White,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, BorderLight, RoundedCornerShape(20.dp))
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Pepomote Wii",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = Slate900
                        )
                        val statusLabel = when (hidConnectionState) {
                            WiiHidConnectionState.UNREGISTERED -> "Desconectado"
                            WiiHidConnectionState.WAITING_SYNC -> "Presiona SYNC en tu Wii..."
                            WiiHidConnectionState.CONNECTING -> "Conectando con ${connectedHostName ?: "Wii"}..."
                            WiiHidConnectionState.CONNECTED -> "Conectado a ${connectedHostName ?: "Wii"}"
                        }
                        Text(
                            text = statusLabel,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = when (hidConnectionState) {
                                WiiHidConnectionState.CONNECTED -> Color(0xFF059669)
                                WiiHidConnectionState.WAITING_SYNC,
                                WiiHidConnectionState.CONNECTING -> WiiCyan
                                WiiHidConnectionState.UNREGISTERED -> Slate600
                            }
                        )
                    }

                    // 4 LEDs de jugador controlados por la Wii
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0x10, 0x20, 0x40, 0x80).forEachIndexed { idx, bit ->
                            val ledOn = (wiiLedMask and bit) != 0 &&
                                hidConnectionState == WiiHidConnectionState.CONNECTED
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(if (ledOn) Color(0xFF00B4F0) else Color(0xFFE2E8F0)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "${idx + 1}",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (ledOn) Color.White else Slate600
                                )
                            }
                        }
                    }
                }

                Button(
                    onClick = onSyncWithWiiClick,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isActive) Slate900 else WiiCyan
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Text(
                        text = if (isActive) "Desconectar" else "Conectar a Wii (SYNC)",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (errorMessage != null) {
                    Text(
                        text = errorMessage,
                        color = Color(0xFFB91C1C),
                        fontSize = 12.sp
                    )
                }
            }
        }

        // Control Wii limpio y ergonómico
        Surface(
            color = Color.White,
            shape = RoundedCornerShape(32.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .padding(top = 14.dp)
                .border(1.dp, BorderLight, RoundedCornerShape(32.dp))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 22.dp, horizontal = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                // Cruceta D-Pad
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    HoldWiiButton("▲", WiiButton.UP, pressedButtons, onButtonChange, 52.dp)
                    Row(horizontalArrangement = Arrangement.spacedBy(52.dp)) {
                        HoldWiiButton("◀", WiiButton.LEFT, pressedButtons, onButtonChange, 52.dp)
                        HoldWiiButton("▶", WiiButton.RIGHT, pressedButtons, onButtonChange, 52.dp)
                    }
                    HoldWiiButton("▼", WiiButton.DOWN, pressedButtons, onButtonChange, 52.dp)
                }

                // Gatillo B y Botón A
                Row(
                    horizontalArrangement = Arrangement.spacedBy(28.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HoldWiiButton(
                        label = "B",
                        button = WiiButton.B,
                        pressedButtons = pressedButtons,
                        onButtonChange = onButtonChange,
                        sizeDp = 68.dp,
                        baseColor = Slate900
                    )
                    HoldWiiButton(
                        label = "A",
                        button = WiiButton.A,
                        pressedButtons = pressedButtons,
                        onButtonChange = onButtonChange,
                        sizeDp = 84.dp,
                        baseColor = WiiCyan
                    )
                }

                // -, HOME, +
                Row(
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HoldWiiButton("-", WiiButton.MINUS, pressedButtons, onButtonChange, 48.dp)
                    HoldWiiButton(
                        label = "HOME",
                        button = WiiButton.HOME,
                        pressedButtons = pressedButtons,
                        onButtonChange = onButtonChange,
                        sizeDp = 54.dp,
                        baseColor = Color(0xFFE0F2FE)
                    )
                    HoldWiiButton("+", WiiButton.PLUS, pressedButtons, onButtonChange, 48.dp)
                }

                // 1 y 2
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    HoldWiiButton("1", WiiButton.ONE, pressedButtons, onButtonChange, 50.dp)
                    HoldWiiButton("2", WiiButton.TWO, pressedButtons, onButtonChange, 50.dp)
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
    }
}

@Composable
private fun HoldWiiButton(
    label: String,
    button: WiiButton,
    pressedButtons: Set<WiiButton>,
    onButtonChange: (WiiButton, Boolean) -> Unit,
    sizeDp: Dp,
    baseColor: Color = Color(0xFFE2E8F0)
) {
    val isPressed = button in pressedButtons
    val isDarkOrCyan = baseColor == Slate900 || baseColor == WiiCyan
    val bgColor = when {
        isPressed && isDarkOrCyan -> baseColor.copy(alpha = 0.78f)
        isPressed -> WiiCyan
        else -> baseColor
    }
    val textColor = when {
        isPressed || isDarkOrCyan -> Color.White
        baseColor == Color(0xFFE0F2FE) -> WiiCyan
        else -> Slate900
    }

    Box(
        modifier = Modifier
            .size(sizeDp)
            .clip(CircleShape)
            .background(bgColor)
            .border(1.dp, BorderLight, CircleShape)
            .pointerInput(button) {
                detectTapGestures(
                    onPress = {
                        onButtonChange(button, true)
                        try {
                            tryAwaitRelease()
                        } finally {
                            onButtonChange(button, false)
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = if (label.length > 2) 10.sp else 16.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
