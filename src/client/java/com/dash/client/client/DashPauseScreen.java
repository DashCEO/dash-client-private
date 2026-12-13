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
        super(Component.literal(text("DashClient призупинено", "DashClient приостановлен", "DashClient paused")));
    }

    private Component description() {
        return Component.literal(switch (status) {
            case PAUSED -> LoaderRuntimeBridge.usesSessionCache()
                    ? text("Модулі вимкнено. JAR у mods можна видалити зараз. Копія з кешу залишиться завантаженою до виходу з гри.",
                           "Модули отключены. JAR в mods можно удалить сейчас. Копия из кеша останется загруженной до выхода из игры.",
                           "Modules are off. You can remove the JAR in mods now. The cached copy stays loaded until you quit Minecraft.")
                    : text("Модулі вимкнено. Якщо Java тримає JAR відкритим, Loader видалить його після закриття гри.",
                           "Модули отключены. Если Java держит JAR открытым, Loader удалит его после закрытия игры.",
                           "Modules are off. If Java holds the JAR open, Loader will remove it after you quit Minecraft.");
            case WRITING -> text("Зберігаємо запит для Loader…", "Сохраняем запрос для Loader…", "Saving the request for Loader…");
            case QUEUED -> text("Запит збережено. Відкрийте Loader, якщо він закритий. Він видалить JAR із mods, щойно файл звільниться.",
                    "Запрос сохранён. Откройте Loader, если он закрыт. Он удалит JAR из mods, как только файл освободится.",
                    "Request saved. Open Loader if closed. It will remove the JAR from mods as soon as the file is free.");
            case REMOVED -> text("Перевірено. DashClient JAR видалено з mods. Модулі вимкнені, завантажений код залишиться в пам’яті до виходу з гри.",
                    "Проверено. DashClient JAR удалён из mods. Модули отключены, загруженный код останется в памяти до выхода из игры.",
                    "Verified. The DashClient JAR is gone from mods. Modules are off. Loaded code remains in memory until you quit.");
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
            addRenderableWidget(Button.builder(Component.literal("Remove DashClient"), button -> confirmRemoval())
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
        }, Component.literal(text("Видалити DashClient із Minecraft?", "Удалить DashClient из Minecraft?", "Remove DashClient from Minecraft?")),
                Component.literal(text("Loader видалить тільки mods/dash-client.jar, щойно він буде вільним. Інші моди, налаштування та кеш залишаться.",
                        "Loader удалит только mods/dash-client.jar, как только он освободится. Другие моды, настройки и кеш останутся.",
                        "Loader will remove only mods/dash-client.jar once it is free. Other mods, settings and the cache will remain.")),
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
