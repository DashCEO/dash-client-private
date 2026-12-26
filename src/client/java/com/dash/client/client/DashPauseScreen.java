package com.dash.client.client;

import com.dash.client.client.runtime.LoaderRuntimeBridge;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import static com.dash.client.client.DashLanguage.text;

/** Vanilla controls stay usable after the Dash renderer and input hooks have stopped. */
final class DashPauseScreen extends Screen {
    private enum Status { PAUSED, WRITING, QUEUED, REMOVED, FAILED }
    private Status status = Status.PAUSED;
    private List<FormattedCharSequence> lines = List.of();
    private boolean checking;
    private int checkInTicks;

    DashPauseScreen() {
        super(Component.literal(text("DashVisuals призупинено", "DashVisuals приостановлен", "DashVisuals paused")));
    }

    private Component description() {
        return Component.literal(switch (status) {
            case PAUSED -> LoaderRuntimeBridge.usesSessionCache()
                    ? text("Модулі вимкнено. Можна видалити DashVisuals. Копія з кешу залишиться завантаженою до виходу з гри.",
                           "Модули отключены. Можно удалить DashVisuals. Копия из кеша останется загруженной до выхода из игры.",
                           "Modules are off. You can remove DashVisuals now. The cached copy stays loaded until you quit Minecraft.")
                    : text("Модулі вимкнено. Якщо Java тримає JAR відкритим, Loader видалить його після закриття гри.",
                           "Модули отключены. Если Java держит JAR открытым, Loader удалит его после закрытия игры.",
                           "Modules are off. If Java holds the JAR open, Loader will remove it after you quit Minecraft.");
            case WRITING -> text("Зберігаємо запит для Loader…", "Сохраняем запрос для Loader…", "Saving the request for Loader…");
            case QUEUED -> text("Запит збережено. Відкрийте DashVisuals Loader, якщо він закритий. Він видалить DashVisuals, щойно файл звільниться.",
                    "Запрос сохранён. Откройте DashVisuals Loader, если он закрыт. Он удалит DashVisuals, как только файл освободится.",
                    "Request saved. Open DashVisuals Loader if closed. It will remove DashVisuals as soon as the file is free.");
            case REMOVED -> text("DashVisuals видалено й призупинено до виходу з гри. Налаштування та інші моди збережено.",
                    "DashVisuals удалён и приостановлен до выхода из игры. Настройки и другие моды сохранены.",
                    "DashVisuals removed and paused until you quit. Your settings and other mods are unchanged.");
            case FAILED -> text("Запит не збережено. Перевірте, чи Loader встановив цей JAR і чи доступна папка гри для запису.",
                    "Запрос не сохранён. Проверьте, что Loader установил этот JAR и папка игры доступна для записи.",
                    "Request not saved. Check that Loader installed this JAR and the game folder is writable.");
        });
    }

    @Override protected void init() {
        lines = font.split(description(), Math.min(320, width - 30));
        int y = height / 2 + (lines.size() * 12) / 2 + 14;
        boolean canRemove = status == Status.PAUSED || status == Status.FAILED;
        int w = Math.min(148, (width - 24) / 2);
        addRenderableWidget(Button.builder(Component.literal(text("Готово", "Готово", "Done")), button -> onClose())
                .bounds(width / 2 - (canRemove ? w + 3 : w / 2), y, w, 20).build());
        if (canRemove) {
            addRenderableWidget(Button.builder(Component.literal("Remove DashVisuals"), button -> confirmRemoval())
                    .bounds(width / 2 + 3, y, w, 20).build());
        }
    }

    private void confirmRemoval() {
        minecraft.setScreen(new ConfirmScreen(confirmed -> {
            if (confirmed) status = Status.WRITING;
            minecraft.setScreen(this);
            if (!confirmed) return;
            rebuildWidgets();
            var client = minecraft;
            LoaderRuntimeBridge.requestRemoval().whenComplete((ok, error) -> client.execute(() -> {
                status = Boolean.TRUE.equals(ok) && error == null ? Status.QUEUED : Status.FAILED;
                if (client.screen == this) rebuildWidgets();
                else client.gui.getChat().addMessage(Component.literal("[Dash] ").append(description()));
            }));
        }, Component.literal(text("Видалити DashVisuals із Minecraft?", "Удалить DashVisuals из Minecraft?", "Remove DashVisuals from Minecraft?")),
                Component.literal(text("Loader видалить лише .dash-visuals/mods/dash-visuals.jar, щойно файл звільниться. Не видаляйте спільну папку config під час гри.",
                        "Loader удалит только .dash-visuals/mods/dash-visuals.jar, когда файл освободится. Не удаляйте общую папку config во время игры.",
                        "Loader will remove only .dash-visuals/mods/dash-visuals.jar when it is free. Keep the shared config folder in place while playing.")),
                Component.literal(text("Видалити", "Удалить", "Remove")),
                Component.literal(text("Скасувати", "Отмена", "Cancel"))) {
            @Override protected void setInitialFocus() { setInitialFocus(noButton); }
            @Override public boolean isPauseScreen() { return false; }
        });
    }

    @Override public void tick() {
        super.tick();
        if (status != Status.QUEUED || checking || checkInTicks-- > 0) return;
        checking = true;
        checkInTicks = 20;
        var client = minecraft;
        LoaderRuntimeBridge.installationRemoved().whenComplete((removed, error) -> client.execute(() -> {
            checking = false;
            if (client.screen == this && status == Status.QUEUED && error == null && Boolean.TRUE.equals(removed)) {
                status = Status.REMOVED;
                rebuildWidgets();
            }
        }));
    }

    @Override public void render(GuiGraphics graphics, int x, int y, float delta) {
        int top = height / 2 - (lines.size() * 12) / 2;
        graphics.drawCenteredString(font, title, width / 2, top - 24, 0xFFFFFFFF);
        for (var line : lines) {
            graphics.drawCenteredString(font, line, width / 2, top, status == Status.FAILED ? 0xFFFFAAAA : 0xFFDDDDDD);
            top += 12;
        }
        super.render(graphics, x, y, delta);
    }

    @Override public Component getNarrationMessage() { return title.copy().append(". ").append(description()); }
    @Override public boolean isPauseScreen() { return false; }
}

