# Dash Client

Клієнтський мод для Minecraft Java Edition 1.21.11. Меню Dash відкривається клавішею **Right Shift**.

## Major Update

- **Utility → Playlist.** Додавайте локальні MP3 та MP4. Плеєр перетворює аудіодоріжку MP4 на MP3 через встановлений FFmpeg. У черзі можна змінювати порядок треків, видаляти їх, перемикати, ставити на паузу, перемотувати й регулювати гучність. Черга зберігається між запусками.
- **Visuals → Atmosphere.** Lighting додає грозові розряди та змінює освітлення. Cosmic Sky додає планети, туманність і мерехтливі зірки. Sunset задає теплу палітру неба та плавні переходи кольорів. Кожний режим має власні налаштування.
- **Visuals → Target ESP.** Crystal, Cube та Circle обертаються навколо цілі за 2,5 секунди. У режимі Lighting форму контуру утворюють електричні дуги, синхронізовані зі спалахами грози.
- **Cosmetics.** China Hat залишився доступним у новому розділі разом з анімованими 3D-крилами Wings і локальним Goth Skin для моделей Wide та Slim.

Для імпорту MP4 вкажіть встановлений `ffmpeg.exe` через кнопку **FFmpeg** у Playlist або додайте FFmpeg до `PATH`. У Windows плеєр може відтворювати MP3 через системний аудіорушій.

## Вимоги

- Minecraft Java Edition **1.21.11**.
- Fabric Loader **0.19.5** і Fabric API для 1.21.11. Перевірена версія Fabric API — **0.141.6+1.21.11**.
- **JDK 25** для збірки та запуску через скрипти Dash.
- Sodium **0.8.14+mc1.21.11** за бажанням. Збірку перевірено з цією версією.

## Встановлення JAR у Minecraft Launcher

1. Завантажте `DashClient-Major-Update-1.21.11.jar` зі сторінки [Dash Client Major Update](../../releases/tag/v1.21.11-major-update).
2. Створіть профіль Fabric для Minecraft 1.21.11. Покладіть JAR Dash і JAR Fabric API в папку `mods` ігрового каталогу цього профілю. Залиште лише один JAR Dash у профілі.
3. Запустіть профіль у Minecraft Launcher. Використовуйте цей спосіб, якщо потрібна авторизація Microsoft.

## Запуск через DashClient-RTX.bat на Windows

Якщо у вас уже підготовлена локальна поставка Dash, збережіть її BAT, PowerShell-скрипти та бібліотеки й передайте шлях до нового JAR через змінну `DASH_CLIENT_JAR`. Виконайте в CMD у папці поставки, підставивши свій шлях.

```bat
set "DASH_CLIENT_JAR=D:\Downloads\DashClient-Major-Update-1.21.11.jar"
DashClient-RTX.bat
```

Цей профіль використовує наявні файли Minecraft, JDK 25 і локальні бібліотеки Fabric. Якщо Minecraft встановлено поза стандартними папками, задайте `DASH_MINECRAFT_HOME` зі шляхом до каталогу, що містить `assets`, `libraries` і `versions`. Профіль Dash має власні налаштування та збереження. Прямий запуск через BAT призначено для автономної гри.

Профіль RTX за замовчуванням використовує OpenGL і ліміт 840 FPS за умови, що в Minecraft вибрано **Без обмежень**. VSync або нижчий ліміт у грі можуть зменшити частоту кадрів. Скрипт задає режим **Висока продуктивність** у Windows для вибраного `java.exe`. Це системне налаштування діє й на інші програми, що використовують цей файл. Назва активного GPU є в рядку `OpenGL Renderer` журналу `run/rtx-profile/logs/latest.log`.

## Збірка та запуск із вихідного коду

Зберіть проєкт із JDK 25 за допомогою Gradle Wrapper. У вже підготовленому середовищі з локальним Gradle 9.7.1 та заповненим кешем Minecraft, Fabric і ресурсів доступна офлайн-збірка.

```bat
gradlew.bat --offline clean build
```

Готовий JAR з’явиться в `build/libs`. Для запуску з вихідного коду виконайте `DashClient-RTX.bat --source`. На Windows скрипт бере JDK з `JAVA_HOME` або стандартної папки встановлення. Для Gradle він використовує `GRADLE_USER_HOME` або `%USERPROFILE%\.gradle`. Якщо Gradle встановлено окремо, задайте `GRADLE_HOME`. Змінна `DASH_SODIUM_JAR` приймає абсолютний шлях до сумісного локального JAR Sodium. Архів вихідного коду GitHub містить проєкт і wrapper. Ігровий кеш, дистрибутив Gradle та сторонні моди готуються окремо.

## Pause

Натисніть **Pause** у меню Dash після входу у світ. Dash зупинить модулі й відтворення Playlist, а Minecraft залишиться відкритим. У локальному світі без LAN командою `/resume` можна відновити Dash у тому самому сеансі.

## License

This template is available under the CC0 license. Feel free to learn from it and incorporate it in your own projects.
