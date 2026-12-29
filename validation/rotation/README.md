# Перевірка RW у Trigger Bot

Проєкт використовує Minecraft 1.21.11, Fabric Loader 0.19.5 та Fabric API 0.141.6+1.21.11. Збірка потребує JDK 25, а запуск тестової гри та математичних тестів використовує JDK 21.

## Команди з кореня проєкту в PowerShell

```powershell
.\gradlew.bat --offline --no-parallel --max-workers=2 "-Pversion=1.0.55-rw.1" -PdashGameJava21 -I validation/rotation/rw.init.gradle checkRw
.\gradlew.bat --offline --no-parallel --max-workers=2 "-Pversion=1.0.55-rw.1" -PdashGameJava21 build
.\gradlew.bat --offline --no-daemon --no-parallel --max-workers=2 "-Pversion=1.0.55-rw.1" -PdashGameJava21 -I validation/rotation/rw.init.gradle runRtxSafeClient
```

Параметр `--offline` підходить за наявності залежностей у кеші Gradle.

Математичний тест використовує справжні класи геометрії Minecraft і код RW. Файл `build/rw-math/rw-trace.csv` містить по 120 тактів для двох сценаріїв із фіксованим початковим зерном. Поле `allowed` означає дозвіл контролера. За виконання атаки відповідають штатні перевірки Trigger Bot.

Ігрова перевірка Windows запускається у новому світі в `validation/rotation/run/rw-<UUID>`. Публічний мультиплеєр вимкнено. Використовуються два тестові гравці на вбудованому сервері й тимчасові засоби керування фокусом вікна з наявних тестів Warden. Критерій успіху — `RW_SMOKE PASS ALL` у журналі цього запуску.

Для перевірки готового клієнта завдання `remapRwSmoke` створює окремий `build/rw-qa/rw-qa.jar` для тестового інстансу. Мод вимагає параметра JVM `-Ddash.rw.test=<абсолютна директорія нового тестового інстансу>` і перевіряє відповідність директорії. Тести автоматично створюють світ, змінюють тестові налаштування і завершують гру. Не додавай цей тестовий мод до звичайної папки mods. Звичайне завдання `build` не включає тестовий мод до клієнта.
