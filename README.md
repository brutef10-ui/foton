# Фотон

Локальный голосовой ассистент для Samsung Galaxy Tab S10 Ultra (One UI 9, Android 17).
Работает без интернета, включается сочетанием Ctrl+Shift на Book Cover Keyboard.

## Установка

1. На планшете открыть **Releases → последний релиз** этого репозитория и скачать `foton-0.1.N.apk`.
2. Установить (разрешить установку из браузера). Обновления ставятся поверх: ключ подписи постоянный.
3. Открыть Фотон → пройти мастер настройки.

## Этапы

- [x] **1. Оболочка**: служба спец. возможностей, перехват сочетания, сон/активный режим, пиксельный круг с реакцией на голос, Whisper (офлайн), вывод текста.
- [x] **2. Qwen3 8B** (llama.cpp, офлайн): вызов инструментов, «открой <приложение>», «открой настройки <раздел>», «сведения о <приложении>»; проверка текстом.
- [ ] 3. Действия через Accessibility + Shizuku, карта настроек One UI.
- [ ] 4. Разрешения, правила, память.
- [ ] 5. Claude Code через Termux.
- [ ] 6. Журнал и откат, уведомления, обучение показом.
- [ ] 7. Датасет и дообучение в Colab.

## Как устроено

| Часть | Где |
|---|---|
| Перехват Ctrl+Shift (без блокировки и записи клавиш) | `hotkey/HotkeyDetector.kt`, `service/FotonAccessibilityService.kt` |
| Режимы сна/активный, очередь фраз | `assistant/AssistantController.kt` |
| Микрофон, громкость, тон (YIN), «говорит/молчит», нарезка фраз | `audio/` |
| Whisper (whisper.cpp v1.9.6, JNI) | `whisper/` (модуль), `stt/` |
| Пиксельный круг 32×32, палитра, состояния | `overlay/PixelOrbRenderer.kt` |
| Окна поверх экрана | `overlay/OverlayManager.kt` |
| Foreground-служба микрофона | `service/ListeningService.kt` |
| Qwen3 (llama.cpp b13151, JNI), кэш системного промпта на диске | `llama/` (модуль), `llm/LlmService.kt` |
| Промпт Qwen3 (ChatML + инструменты, без размышлений) | `llm/QwenPrompt.kt` |
| Команда → модель → инструменты, проверка разрешений кодом | `agent/` |
| Поиск приложений по названию голосом, экраны настроек | `actions/` |
| Скачивание моделей | `model/ModelManager.kt` |
| Экраны (Compose) | `ui/` |

Модели в APK не входят: Whisper small (Q8, ≈265 МБ) и Qwen3 8B Q4_K_M (≈5 ГБ) скачиваются
в мастере настройки в `Android/data/com.foton.assistant/files/models/`.

## Сборка

GitHub Actions собирает APK на каждый push в `main` и выкладывает релиз.
Локально: `git submodule update --init && ./gradlew assembleRelease` (JDK 17+, Android SDK 36, NDK 29).
