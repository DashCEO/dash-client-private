# DashVisuals 1.0.54

Окрема збірка для Minecraft Java 1.21.11, Java 21 x64 і Fabric Loader 0.19.5 або новішої сумісної версії. Для Windows використовуйте **DashVisualsLoader.exe**. Він перевіряє окремий підписаний канал DashVisuals. Ставте файл **DashVisuals-1.0.54.mrpack** в окремий інстанс, якщо використовуєте лаунчер із підтримкою Modrinth. Не додавайте моди двох видань в один список активних модів.

## Керування

- **Right Shift** відкриває меню.
- Утримуйте **C** для наближення. Колесо миші змінює масштаб.
- Утримуйте **лівий Alt** для вільного огляду. Відпустіть для повернення камери.
- У категорії **FT Helper** доступні розпізнавання предметів, таймери, HUD, зони дії, Radius і таймер TNT. Параметри невідомих серверних зон потребують підтверджених даних. Коло Radius показує відстань від гравця.
- **Atmosphere** додає кольори й ефекти до неба активного шейдерпака. **Wet World** вмикає екранні відбиття. Видимість відбиттів залежить від геометрії в кадрі.

## Графіка

З увімкненими шейдерами усі 11 стилів **Target ESP**, **China Hat** та **Ore Highlight** малюються після обробки кадру в Iris. Збережено перевірку видимості цілі. Коли шейдери вимкнено, ці ефекти використовують звичайний етап рендерингу Minecraft.

У чистому профілі завантажується [Complementary Reimagined r5.8.1](https://modrinth.com/shader/complementary-reimagined/version/yCCduG44) від **EminGTR / Complementary Development** із [Iris](https://modrinth.com/mod/iris/version/ka9PDlsN) та [Sodium](https://modrinth.com/mod/sodium/version/rkdTcxoT). За інтеграцію й підтримку збірки відповідає команда DashVisuals. Пакет завантажується з Modrinth без змін. Якщо ви раніше вибрали інший пакет або вимкнули шейдери, вибір збережеться. Змінити його можна у стандартних налаштуваннях Iris.

## Збірка й перевірка

```powershell
.\gradlew.bat -I validation/visuals/visuals.init.gradle build remapVisualsSmoke
python tools/release/BuildGraphicsPack.py build/libs/dash-visuals-1.0.54.jar build/pack
python validation/visuals/VerifyGraphicsPack.py build/pack/DashVisuals-1.0.54.mrpack build/libs/dash-visuals-1.0.54.jar build/qa-new
cmake -S loader -B build/loader -A x64
cmake --build build/loader --config Release
ctest --test-dir build/loader -C Release --output-on-failure
```

Для перевірки використовуйте окремий локальний світ і тестовий мод зі збірки remapVisualsSmoke. Перевірки меню й клавіш запускаються з властивістю JVM `-Ddash.visuals.keys=true`. Задайте `-Ddash.visuals.test=<абсолютна папка гри>`. Тестовий мод не входить до публічного JAR.
