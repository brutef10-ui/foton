package com.foton.assistant.actions

import android.provider.Settings

/**
 * Экраны настроек, которые открываются напрямую интентом. На этапе 3 к ним добавится карта
 * настроек One UI (глубокие пункты через Accessibility). Порядок интентов — от точного к запасному.
 */
enum class SettingsScreen(val title: String, val hint: String, vararg val actions: String) {
    MAIN("Настройки", "главный экран настроек", Settings.ACTION_SETTINGS),
    WIFI("Wi‑Fi", "вай-фай, беспроводная сеть", Settings.ACTION_WIFI_SETTINGS),
    BLUETOOTH("Bluetooth", "блютуз, наушники, подключение устройств", Settings.ACTION_BLUETOOTH_SETTINGS),
    CONNECTIONS("Подключения", "сети, мобильные данные, точка доступа", Settings.ACTION_WIRELESS_SETTINGS),
    AIRPLANE("Режим полёта", "авиарежим", Settings.ACTION_AIRPLANE_MODE_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS),
    MOBILE_DATA("Мобильные сети", "сим-карта, мобильный интернет", Settings.ACTION_NETWORK_OPERATOR_SETTINGS, Settings.ACTION_DATA_ROAMING_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS),
    DATA_USAGE("Использование данных", "трафик", Settings.ACTION_DATA_USAGE_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS),
    HOTSPOT("Точка доступа", "раздать интернет, модем", "android.settings.TETHER_SETTINGS", Settings.ACTION_WIRELESS_SETTINGS),
    VPN("VPN", "впн", Settings.ACTION_VPN_SETTINGS),
    NFC("NFC", "бесконтактная оплата, NFC", Settings.ACTION_NFC_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS),
    CAST("Трансляция экрана", "smart view, передать экран на телевизор", Settings.ACTION_CAST_SETTINGS),
    DISPLAY("Дисплей", "экран, яркость, тёмная тема, размер шрифта, время отключения экрана", Settings.ACTION_DISPLAY_SETTINGS),
    EYE_COMFORT("Защита зрения", "ночной режим, тёплые цвета", Settings.ACTION_NIGHT_DISPLAY_SETTINGS, Settings.ACTION_DISPLAY_SETTINGS),
    WALLPAPER("Обои", "обои и стиль", "android.intent.action.SET_WALLPAPER", Settings.ACTION_DISPLAY_SETTINGS),
    SOUND("Звуки и вибрация", "громкость, рингтон, вибрация", Settings.ACTION_SOUND_SETTINGS),
    NOTIFICATIONS("Уведомления", "уведомления приложений", "android.settings.ALL_APPS_NOTIFICATION_SETTINGS", "android.settings.NOTIFICATION_SETTINGS", Settings.ACTION_SETTINGS),
    DO_NOT_DISTURB("Не беспокоить", "режим не беспокоить, тишина", "android.settings.ZEN_MODE_PRIORITY_SETTINGS", "android.settings.ZEN_MODE_SETTINGS", Settings.ACTION_SOUND_SETTINGS),
    BATTERY("Батарея", "аккумулятор, энергосбережение, заряд", "android.intent.action.POWER_USAGE_SUMMARY", Settings.ACTION_BATTERY_SAVER_SETTINGS),
    APPS("Приложения", "список приложений, удалить или остановить приложение", Settings.ACTION_APPLICATION_SETTINGS, Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS),
    DEFAULT_APPS("Приложения по умолчанию", "браузер по умолчанию, цифровой помощник", Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
    STORAGE("Память", "хранилище, место на диске", Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
    LOCATION("Местоположение", "геолокация, GPS", Settings.ACTION_LOCATION_SOURCE_SETTINGS),
    SECURITY("Безопасность", "блокировка экрана, отпечаток, пароль, биометрия", Settings.ACTION_SECURITY_SETTINGS),
    PRIVACY("Конфиденциальность", "разрешения приложений, приватность", Settings.ACTION_PRIVACY_SETTINGS, Settings.ACTION_SECURITY_SETTINGS),
    ACCOUNTS("Учётные записи", "аккаунты, синхронизация, резервное копирование", Settings.ACTION_SYNC_SETTINGS),
    ACCESSIBILITY("Спец. возможности", "специальные возможности", Settings.ACTION_ACCESSIBILITY_SETTINGS),
    LANGUAGE("Язык", "язык системы", Settings.ACTION_LOCALE_SETTINGS),
    KEYBOARD("Клавиатура", "экранная клавиатура, способ ввода", Settings.ACTION_INPUT_METHOD_SETTINGS),
    PHYSICAL_KEYBOARD("Физическая клавиатура", "Book Cover Keyboard, раскладка, сочетания клавиш", Settings.ACTION_HARD_KEYBOARD_SETTINGS, Settings.ACTION_INPUT_METHOD_SETTINGS),
    DATE_TIME("Дата и время", "часовой пояс", Settings.ACTION_DATE_SETTINGS),
    HOME_SCREEN("Главный экран", "рабочий стол, лаунчер", Settings.ACTION_HOME_SETTINGS),
    DEVELOPER("Параметры разработчика", "для разработчиков, отладка по USB", Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
    ABOUT("Сведения о планшете", "версия Android, модель, о планшете", Settings.ACTION_DEVICE_INFO_SETTINGS),
    ;

    val key: String get() = name.lowercase()

    companion object {
        fun byKey(key: String): SettingsScreen? = entries.firstOrNull { it.key == key.trim().lowercase() }
    }
}
