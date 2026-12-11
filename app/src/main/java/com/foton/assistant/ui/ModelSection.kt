package com.foton.assistant.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.foton.assistant.core.ModelChoice
import com.foton.assistant.core.ModelKind
import com.foton.assistant.model.DownloadState
import com.foton.assistant.model.ModelManager
import com.foton.assistant.ui.theme.FotonMuted
import kotlinx.coroutines.launch

/** Готов ли выбранный файл модели; пересчитывается при возврате в приложение и конце загрузки. */
@Composable
fun rememberModelReady(models: ModelManager, choice: ModelChoice): Boolean {
    val tick = rememberResumeTick()
    val state by models.state(choice.kind).collectAsState()
    return remember(tick, state, choice) { models.isReady(choice) }
}

/** Выбор варианта модели + скачивание/импорт файла с прогрессом. */
@Composable
fun <T : ModelChoice> ModelPicker(
    models: ModelManager,
    choices: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    note: String? = null,
) {
    val scope = rememberCoroutineScope()
    val kind: ModelKind = selected.kind
    val download by models.state(kind).collectAsState()
    var bump by remember { mutableIntStateOf(0) }
    val tick = rememberResumeTick() + bump
    val readyMap = remember(tick, download) { choices.associateWith { models.isReady(it) } }
    val ready = readyMap[selected] == true

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch { models.import(uri, selected); bump++ }
    }

    StatusLine(ready, if (ready) "${selected.title} — готова" else "Не скачана")
    choices.forEach { choice ->
        Row(
            Modifier.fillMaxWidth().selectable(selected = selected == choice, onClick = { onSelect(choice) }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected == choice, onClick = null)
            Column(Modifier.padding(start = 8.dp)) {
                Text(choice.title)
                if (readyMap[choice] == true && choice != selected) {
                    Text("файл уже скачан", style = MaterialTheme.typography.bodySmall, color = FotonMuted)
                }
            }
        }
    }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = FotonMuted) }
    when (val d = download) {
        is DownloadState.Running -> {
            val p = if (d.total > 0) d.bytes.toFloat() / d.total else 0f
            LinearProgressIndicator(progress = { p.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            Text("${d.bytes / 1_048_576} / ${d.total / 1_048_576} МБ", color = FotonMuted)
            OutlinedButton(onClick = { models.cancel(kind) }) { Text("Отменить") }
        }
        is DownloadState.Failed -> Text(d.message, color = MaterialTheme.colorScheme.error)
        else -> Unit
    }
    if (download !is DownloadState.Running) {
        val downloadable = (selected as? com.foton.assistant.core.LlmModelChoice)?.canDownload != false
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (downloadable) Button(onClick = { models.download(selected) }) { Text(if (ready) "Скачать заново" else "Скачать") }
            OutlinedButton(onClick = { fileLauncher.launch(arrayOf("*/*")) }) { Text("Выбрать файл") }
        }
        if (!downloadable) {
            Text(
                "Скачай .gguf в браузере (Q4_K_M, до ≈6 ГБ) и выбери его здесь. Шаблон чата должен быть как у Qwen3 (ChatML).",
                style = MaterialTheme.typography.bodySmall, color = FotonMuted,
            )
        }
    }
}
