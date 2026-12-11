package com.foton.assistant.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.foton.assistant.FotonApp
import com.foton.assistant.memory.Fact
import com.foton.assistant.ui.SectionCard
import com.foton.assistant.ui.theme.FotonMuted

/** Правила для Фотона, факты о пользователе и текущий разговор. */
@Composable
fun MemoryScreen(app: FotonApp, onBack: () -> Unit) {
    val s by app.settings.state.collectAsState()
    val facts by app.memory.facts.collectAsState()
    val dialog by app.memory.dialog.collectAsState()
    var rules by rememberSaveable { mutableStateOf(s.rules) }
    var newFact by rememberSaveable { mutableStateOf("") }
    val rulesChanged = rules != s.rules

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 760.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Правила и память", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Назад") }
            }

            SectionCard("Правила") {
                Text(
                    "По одному на строку. Фотон выполняет их всегда, они важнее общих указаний. " +
                        "Например: «Отвечай коротко», «Обращайся на ты», «Видео ищи только в YouTube».",
                    style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                )
                OutlinedTextField(
                    value = rules,
                    onValueChange = { rules = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
                    placeholder = { Text("Отвечай коротко\nОбращайся на ты") },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(enabled = rulesChanged, onClick = { app.settings.update { it.copy(rules = rules.trim()) } }) { Text("Сохранить") }
                    if (rulesChanged) OutlinedButton(onClick = { rules = s.rules }) { Text("Отменить") }
                    Text("${s.ruleList.size} правил", color = FotonMuted)
                }
                Text(
                    "Новые правила начинают действовать при следующем включении Фотона или после «Новый разговор» (↺ у поля).",
                    style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                )
            }

            SectionCard("Что Фотон знает обо мне") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Запоминать из разговора")
                        Text(
                            "Когда Фотон засыпает, он выписывает из разговора факты: интересы, стиль общения, предпочтения. " +
                                "Просьбу «запомни …» выполняет сразу.",
                            style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                        )
                    }
                    Switch(checked = s.autoMemory, onCheckedChange = { v -> app.settings.update { it.copy(autoMemory = v) } })
                }
                if (facts.isEmpty()) Text("Пока ничего.", color = FotonMuted)
                facts.asReversed().forEach { f ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.text)
                            Text(f.source.title, style = MaterialTheme.typography.bodySmall, color = FotonMuted)
                        }
                        TextButton(onClick = { app.memory.removeFact(f.id) }) { Text("Удалить") }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newFact,
                        onValueChange = { newFact = it },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Добавить факт, например «Люблю пиксель-арт»") },
                    )
                    Button(enabled = newFact.isNotBlank(), onClick = {
                        app.memory.addFact(newFact, Fact.Source.MANUAL)
                        newFact = ""
                    }) { Text("Добавить") }
                }
                if (facts.isNotEmpty()) OutlinedButton(onClick = { app.memory.clearFacts() }) { Text("Забыть всё") }
            }

            SectionCard("Как я пишу") {
                val style by app.memory.style.collectAsState()
                Text(
                    if (style.isEmpty()) "Пока пусто. Когда Фотон читает твои переписки, он запоминает твои сообщения как образцы — и отвечает людям так же."
                    else "Образцов твоих сообщений: ${style.size}. По ним Фотон пишет «как ты».",
                    color = FotonMuted,
                )
                style.takeLast(8).forEach { Text("«$it»", style = MaterialTheme.typography.bodySmall) }
                if (style.isNotEmpty()) OutlinedButton(onClick = { app.memory.clearStyle() }) { Text("Забыть образцы") }
            }

            SectionCard("Текущий разговор") {
                Text(
                    if (dialog.isEmpty()) "Пусто." else "Фотон помнит ${dialog.size} последних обменов. " +
                        "Разговор начинается заново после 3 часов тишины или по ↺ у поля.",
                    color = FotonMuted,
                )
                dialog.takeLast(6).forEach { e ->
                    Text("› ${e.userText}", style = MaterialTheme.typography.bodyMedium)
                    Text(e.reply.take(200), style = MaterialTheme.typography.bodySmall, color = FotonMuted)
                }
                if (dialog.isNotEmpty()) OutlinedButton(onClick = { app.controller.newDialog() }) { Text("Начать новый разговор") }
            }
        }
    }
}
