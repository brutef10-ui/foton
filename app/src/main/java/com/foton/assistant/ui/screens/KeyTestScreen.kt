package com.foton.assistant.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.foton.assistant.service.FotonAccessibilityService
import com.foton.assistant.ui.SectionCard
import com.foton.assistant.ui.theme.FotonMuted

/** Живой просмотр кодов клавиш: только пока открыт экран, ничего не сохраняется. */
@Composable
fun KeyTestScreen(onBack: () -> Unit) {
    val serviceOn by FotonAccessibilityService.connected.collectAsState()
    val last by FotonAccessibilityService.keyTest.collectAsState()
    val lines = remember { mutableStateListOf<String>() }

    DisposableEffect(Unit) {
        FotonAccessibilityService.clearKeyTest()
        FotonAccessibilityService.keyTestEnabled = true
        onDispose {
            FotonAccessibilityService.keyTestEnabled = false
            FotonAccessibilityService.clearKeyTest()
        }
    }
    LaunchedEffect(last) {
        val e = last ?: return@LaunchedEffect
        lines.add(0, "${if (e.down) "↓" else "↑"} ${e.label}  (код ${e.keyCode}, скан ${e.scanCode})")
        while (lines.size > 14) lines.removeAt(lines.lastIndex)
    }

    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 760.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Тест клавиш", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Назад") }
            }
            SectionCard("Что видит Фотон") {
                Text(
                    "Нажимай клавиши на Book Cover Keyboard. Проверь клавишу Galaxy AI: если она появится здесь, " +
                        "её можно назначить через «Записать новое». Если нет — система забирает её себе; тогда назначь " +
                        "Фотона цифровым помощником в мастере настройки.",
                    style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                )
                if (!serviceOn) Text("Служба Фотона выключена — клавиши не видны.", color = MaterialTheme.colorScheme.error)
                if (lines.isEmpty() && serviceOn) Text("Жду нажатий…", color = FotonMuted)
                lines.forEach { Text(it, fontFamily = FontFamily.Monospace) }
            }
        }
    }
}
