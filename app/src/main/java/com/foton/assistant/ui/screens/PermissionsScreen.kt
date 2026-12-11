package com.foton.assistant.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.foton.assistant.FotonApp
import com.foton.assistant.agent.PermissionCategory
import com.foton.assistant.agent.PermissionLevel
import com.foton.assistant.ui.SectionCard
import com.foton.assistant.ui.theme.FotonMuted

/** Разрешения по категориям действий: проверяет код до выполнения, модель обойти их не может. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionsScreen(app: FotonApp, onBack: () -> Unit) {
    val s by app.settings.state.collectAsState()

    fun set(c: PermissionCategory, l: PermissionLevel) {
        app.settings.update { it.copy(permissions = it.permissions + (c to l)) }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 760.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Разрешения", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = {
                    app.settings.update { it.copy(permissions = emptyMap()) }
                }) { Text("По умолчанию") }
                TextButton(onClick = onBack) { Text("Назад") }
            }
            Text(
                "Что Фотону можно делать самому. «Спрашивать» — перед действием у поля появится вопрос: Enter — да, Esc — нет. " +
                    "Проверку делает код приложения, а не модель.",
                color = FotonMuted,
            )
            for ((group, cats) in PermissionCategory.entries.groupBy { it.available }.toSortedMap(compareByDescending { it })) {
                SectionCard(if (group) "Действия, которые Фотон уже умеет" else "Появятся на следующих этапах") {
                    cats.forEach { c ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(c.title, style = MaterialTheme.typography.bodyLarge)
                            if (c.hint.isNotEmpty()) Text(c.hint, style = MaterialTheme.typography.bodySmall, color = FotonMuted)
                            val levels = PermissionLevel.entries
                            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                levels.forEachIndexed { i, l ->
                                    SegmentedButton(
                                        selected = s.permission(c) == l,
                                        onClick = { set(c, l) },
                                        shape = SegmentedButtonDefaults.itemShape(i, levels.size),
                                    ) { Text(l.title) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
