package com.foton.assistant.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.foton.assistant.FotonApp
import com.foton.assistant.claude.ClaudeBridge
import com.foton.assistant.research.Research
import com.foton.assistant.ui.SectionCard
import com.foton.assistant.ui.theme.FotonMuted
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Исследования: запуск, прогресс, отчёты. */
@Composable
fun ResearchScreen(app: FotonApp, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val items by app.controller.research.items.collectAsState()
    var openId by rememberSaveable { mutableStateOf<Long?>(null) }
    var task by rememberSaveable { mutableStateOf("") }
    var withClaude by rememberSaveable { mutableStateOf(true) }
    val claudeReady = app.controller.claude.status() == ClaudeBridge.Status.Ready
    val fmt = SimpleDateFormat("d MMM, HH:mm", Locale.forLanguageTag("ru"))

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 860.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Исследования", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                if (openId != null) TextButton(onClick = { openId = null }) { Text("К списку") }
                TextButton(onClick = onBack) { Text("Назад") }
            }

            val open = items.firstOrNull { it.id == openId }
            if (open != null) {
                SectionCard(open.task) {
                    Text("${open.status.title} · ${fmt.format(Date(open.started))} · источников: ${open.sources}" +
                        if (open.claude.isNotEmpty()) " · Claude: ${open.claude}" else "", color = FotonMuted)
                    if (open.status == Research.Status.RUNNING) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(open.progress)
                        OutlinedButton(onClick = { app.controller.cancelResearch(open.id) }) { Text("Остановить") }
                    }
                    if (open.report.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Отчёт", open.report))
                            }) { Text("Копировать") }
                            OutlinedButton(onClick = {
                                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                                    .putExtra(Intent.EXTRA_SUBJECT, open.task).putExtra(Intent.EXTRA_TEXT, open.report)
                                ctx.startActivity(Intent.createChooser(send, "Поделиться отчётом"))
                            }) { Text("Поделиться") }
                            TextButton(onClick = { app.controller.research.remove(open.id); openId = null }) { Text("Удалить") }
                        }
                        SelectionContainer { Text(open.report, style = MaterialTheme.typography.bodyMedium) }
                    } else if (open.status != Research.Status.RUNNING) {
                        Text(open.progress, color = MaterialTheme.colorScheme.error)
                    }
                }
                return@Column
            }

            SectionCard("Новое исследование") {
                Text(
                    "Фотон составит план, найдёт и прочитает источники, посмотрит, что снимают на YouTube, поищет недостающее " +
                        "и напишет отчёт: спрос, конкуренты, покупатели, экономика, риски, вывод. Идёт в фоне 10–30 минут. " +
                        "Можно и голосом в поле: «исследуй потенциал …».",
                    style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                )
                OutlinedTextField(
                    value = task, onValueChange = { task = it }, modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Например: потенциал кофейни у метро в Казани") },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Советоваться с Claude")
                        Text(
                            if (claudeReady) "Claude проверит расчёты, дополнит поиском и даст финальную версию."
                            else "Claude Code не подключён: Мастер настройки → «Claude».",
                            style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                        )
                    }
                    Switch(checked = withClaude && claudeReady, enabled = claudeReady, onCheckedChange = { withClaude = it })
                }
                Button(enabled = task.isNotBlank(), onClick = {
                    openId = app.controller.startResearch(task.trim(), withClaude && claudeReady)
                    task = ""
                }) { Text("Начать") }
            }

            if (items.isEmpty()) Text("Пока ни одного исследования.", color = FotonMuted)
            items.forEach { r ->
                Column(Modifier.fillMaxWidth().clickable { openId = r.id }) {
                    SectionCard(r.task) {
                        Text("${r.status.title} · ${fmt.format(Date(r.started))}" + if (r.status == Research.Status.RUNNING) " · ${r.progress}" else "",
                            color = FotonMuted, style = MaterialTheme.typography.bodySmall)
                        if (r.status == Research.Status.RUNNING) LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}
