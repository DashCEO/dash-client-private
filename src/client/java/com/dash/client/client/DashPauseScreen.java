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
    private enum Status { PAUSED, WRITING, QUEUED, FAILED }
    private Status status = Status.PAUSED;
    private List<FormattedCharSequence> lines = List.of();

    DashPauseScreen() {
        super(Component.literal(text("DashClient призупинено", "DashClient приостановлен", "DashClient paused")));
    }

    private Component description() {
        return Component.literal(switch (status) {
            case PAUSED -> text("Модулі вимкнено до перезапуску гри. Minecraft продовжує працювати.",
                    "Модули отключены до перезапуска игры. Minecraft продолжает работать.",
                    "Modules are off until you restart the game. Minecraft keeps running.");
            case WRITING -> text("Зберігаємо запит для Loader…", "Сохраняем запрос для Loader…", "Saving the request for Loader…");
            case QUEUED -> text("Запит збережено. Повністю закрийте Minecraft. Якщо Loader закритий, відкрийте його для завершення видалення.",
                    "Запрос сохранён. Полностью закройте Minecraft. Если Loader закрыт, откройте его для завершения удаления.",
                    "Request saved. Quit Minecraft completely. If Loader is closed, open it to finish removal.");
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
                Component.literal(text("Після виходу з Minecraft Loader видалить тільки JAR DashClient із цієї інсталяції. Інші моди й налаштування залишаться.",
                        "После выхода из Minecraft Loader удалит только JAR DashClient из этой установки. Другие моды и настройки сохранятся.",
                        "After Minecraft exits, Loader will remove only the DashClient JAR from this instance. Other mods and settings will stay.")),
                Component.literal(text("Видалити", "Удалить", "Remove")),
                Component.literal(text("Скасувати", "Отмена", "Cancel"))) {
            @Override protected void setInitialFocus() { setInitialFocus(noButton); }
            @Override public boolean isPauseScreen() { return false; }
        });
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
