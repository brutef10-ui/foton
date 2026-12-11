package com.foton.assistant.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.foton.assistant.FotonApp
import com.foton.assistant.assistant.AssistantController
import com.foton.assistant.ui.SectionCard
import com.foton.assistant.ui.theme.FotonMuted
import com.foton.llama.PrefixSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch

/** Команда текстом вместо голоса: проверить, как Qwen понимает фразы, и замерить скорость. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TextTestScreen(app: FotonApp, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val controller = app.controller
    val llmStatus by controller.llmStatus.collectAsState()
    var input by rememberSaveable { mutableStateOf("открой ютуб") }
    var dryRun by rememberSaveable { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var run by remember { mutableStateOf<AssistantController.TextRun?>(null) }
    var question by remember { mutableStateOf<Pair<String, CompletableDeferred<Boolean>>?>(null) }

    question?.let { (q, answer) ->
        AlertDialog(
            onDismissRequest = { answer.complete(false); question = null },
            title = { Text("Разрешить?") },
            text = { Text(q) },
            confirmButton = { TextButton(onClick = { answer.complete(true); question = null }) { Text("Да") } },
            dismissButton = { TextButton(onClick = { answer.complete(false); question = null }) { Text("Нет") } },
        )
    }

    DisposableEffect(Unit) {
        controller.onTextTestOpened()
        onDispose {
            controller.abortText()
            controller.onTextTestClosed()
        }
    }

    fun go() {
        if (busy || input.isBlank()) return
        busy = true
        scope.launch {
            run = controller.textCommand(input, dryRun) { q ->
                val d = CompletableDeferred<Boolean>()
                question = q to d
                d.await()
            }
            busy = false
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 760.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Проверка текстом", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("Назад") }
            }
            Text(
                "Фраза идёт в Qwen так же, как распознанная речь. Модель держится в памяти, пока открыт этот экран.",
                color = FotonMuted,
            )

            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text("Команда") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { go() }),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("открой ютуб", "найди ютуберов про пиксель-арт", "открой телегу", "настройки батареи", "найди кофейню рядом", "меня зовут Артём, запомни", "сколько будет 2+2")
                    .forEach { ex -> AssistChip(onClick = { input = ex }, label = { Text(ex) }) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Без выполнения")
                    Text("Показать, что сделал бы Фотон, ничего не открывая.", style = MaterialTheme.typography.bodySmall, color = FotonMuted)
                }
                Switch(checked = dryRun, onCheckedChange = { dryRun = it })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(enabled = !busy && input.isNotBlank(), onClick = { go() }) { Text("Выполнить") }
                if (busy) OutlinedButton(onClick = { controller.abortText() }) { Text("Прервать") }
                Text(llmStatus, color = FotonMuted)
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())

            run?.let { r ->
                r.error?.let { SectionCard("Ошибка") { Text(it, color = MaterialTheme.colorScheme.error) } }
                r.result?.let { res ->
                    SectionCard("Ответ") {
                        Text(res.reply, color = if (res.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                        res.steps.forEach { st ->
                            Text("• ${st.call.name} ${st.call.arguments} → ${st.description}" + if (st.result.ok) "" else " ✗ ${st.result.message}",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    SectionCard("Скорость") {
                        res.stats.forEachIndexed { i, st ->
                            Text(
                                "Раунд ${i + 1}: команда ${st.promptTokens} ток за ${st.promptMs.toInt()} мс, " +
                                    "ответ ${st.genTokens} ток за ${st.genMs.toInt()} мс (%.1f ток/с)".format(st.tokensPerSecond),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Text("Всего на модель: ${res.llmMs} мс", style = MaterialTheme.typography.bodySmall)
                        r.load?.let { l ->
                            val src = when (l.prefixSource) {
                                PrefixSource.COMPUTED -> "посчитан заново и сохранён"
                                PrefixSource.FILE -> "прочитан с диска"
                                PrefixSource.MEMORY -> "уже в памяти"
                            }
                            Text(
                                (if (l.reused) "Модель уже была загружена. " else "Загрузка модели ${l.loadMs} мс. ") +
                                    "Системный промпт (${l.prefixTokens} ток) $src за ${l.prefixMs} мс.",
                                style = MaterialTheme.typography.bodySmall, color = FotonMuted,
                            )
                        }
                    }
                    SectionCard("Сырой ответ модели") {
                        res.raw.forEach { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
    }
}
