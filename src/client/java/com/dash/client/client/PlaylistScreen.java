package com.dash.client.client;

import static com.dash.client.client.DashLanguage.text;

import com.mojang.logging.LogUtils;
import java.io.File;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.JFileChooser;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileFilter;
import javax.swing.filechooser.FileNameExtensionFilter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

final class PlaylistScreen extends Screen {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int TEXT = 0xFFF1F4F8;
    private static final int MUTED = 0xFFA8B2C0;
    private static final int ROW = 17;
    private static final int GAP = 4;
    private static final long CONTROL_DELAY = TimeUnit.MILLISECONDS.toNanos(170);
    private final Screen parent;
    private Font uiFont;
    private int x, y, panelWidth, panelHeight, listY, listBottom, visibleRows, scroll;
    private Playlist.Track selection;
    private TileButton play, stop, previous, next, earlier, later, remove, add, chooseFfmpeg;
    private PlaylistSlider seek, volume;
    private boolean choosing;
    private JFileChooser dialog; // Accessed on Swing's event dispatch thread.
    private long seekChanged, volumeChanged;
    private String dialogStatus = "";

    PlaylistScreen(Screen parent) {
        super(Component.literal(text("Плейлист", "Плейлист", "Playlist")));
        this.parent = parent;
    }

    @Override
    protected void init() {
        Playlist.load();
        uiFont = DashTypography.font(font);
        panelWidth = Math.min(414, width - 12);
        panelHeight = Math.min(236, height - 10);
        x = (width - panelWidth) / 2;
        y = (height - panelHeight) / 2;
        int inner = insideWidth();
        seek = addRenderableWidget(new PlaylistSlider(left(), y + 52, inner, true));

        int cell = (inner - 4 * GAP) / 5;
        int transport = y + 73;
        previous = button(left(), transport, cell, text("Назад", "Назад", "Previous"), false,
                control -> movePlayback(-1));
        play = button(left() + cell + GAP, transport, cell, playLabel(), true,
                control -> Playlist.toggle(minecraft, selected()));
        stop = button(left() + 2 * (cell + GAP), transport, cell, text("Стоп", "Стоп", "Stop"), false,
                control -> Playlist.stop());
        next = button(left() + 3 * (cell + GAP), transport, cell, text("Далі", "Далее", "Next"), false,
                control -> movePlayback(1));
        int volumeX = left() + 4 * (cell + GAP);
        volume = addRenderableWidget(new PlaylistSlider(volumeX, transport, left() + inner - volumeX, false));

        listY = y + 107;
        int actionsY = y + panelHeight - 46;
        visibleRows = Math.max(1, (actionsY - listY - 3) / ROW);
        listBottom = listY + visibleRows * ROW;
        int third = (inner - 2 * GAP) / 3;
        int middle = left() + third + GAP;
        int right = middle + third + GAP;
        int rightWidth = left() + inner - right;
        earlier = button(left(), actionsY, third, text("↑ Перемістити", "↑ Переместить", "↑ Move up"), false,
                control -> reorder(-1));
        later = button(middle, actionsY, third, text("↓ Перемістити", "↓ Переместить", "↓ Move down"), false,
                control -> reorder(1));
        remove = button(right, actionsY, rightWidth, text("Видалити", "Удалить", "Remove"), false,
                control -> removeSelection());
        add = button(left(), actionsY + 21, third, text("Додати MP3 / MP4", "Добавить MP3 / MP4", "Add MP3 / MP4"), true,
                control -> pickFiles(false));
        chooseFfmpeg = button(middle, actionsY + 21, third, ffmpegLabel(), false, control -> pickFiles(true));
        button(right, actionsY + 21, rightWidth, text("Готово", "Готово", "Done"), false, control -> onClose());
        updateControls();
    }

    private int left() { return x + 11; }
    private int insideWidth() { return panelWidth - 22; }

    private TileButton button(int left, int top, int buttonWidth, String label, boolean primary, Button.OnPress action) {
        return addRenderableWidget(new TileButton(left, top, buttonWidth, Component.literal(label), primary, action));
    }

    @Override
    public void tick() {
        long now = System.nanoTime();
        if (seekChanged != 0 && now - seekChanged >= CONTROL_DELAY) commitSeek();
        if (volumeChanged != 0 && now - volumeChanged >= CONTROL_DELAY) commitVolume();
        updateControls();
    }

    private void updateControls() {
        if (play == null) return;
        List<Playlist.Track> tracks = Playlist.tracks();
        int index = tracks.indexOf(selected());
        boolean available = !SaveMode.isPaused();
        play.active = available && index >= 0;
        previous.active = next.active = play.active;
        stop.active = available && Playlist.current() != null;
        seek.active = stop.active;
        volume.active = available;
        earlier.active = available && index > 0;
        later.active = available && index >= 0 && index < tracks.size() - 1;
        remove.active = available && index >= 0;
        add.active = available && !choosing && !Playlist.isImporting();
        chooseFfmpeg.active = add.active;
        buttonLabel(play, playLabel());
        buttonLabel(chooseFfmpeg, ffmpegLabel());
        scroll = Math.clamp(scroll, 0, Math.max(0, tracks.size() - visibleRows));
        Playlist.Track current = Playlist.current();
        if (seekChanged == 0) seek.sync(current == null ? 0 : Playlist.position() / current.duration());
    }

    private static void buttonLabel(AbstractWidget button, String label) {
        if (!button.getMessage().getString().equals(label)) button.setMessage(Component.literal(label));
    }

    private String playLabel() {
        if (Playlist.isPlaying() && Playlist.current().equals(selected())) {
            return text("Пауза", "Пауза", "Pause");
        }
        return text("Відтворити", "Воспроизвести", "Play");
    }

    private static String ffmpegLabel() {
        return Playlist.hasFfmpeg() ? "FFmpeg…" : text("Вибрати FFmpeg", "Выбрать FFmpeg", "Choose FFmpeg");
    }

    private Playlist.Track selected() {
        List<Playlist.Track> tracks = Playlist.tracks();
        if (selection != null && tracks.contains(selection)) return selection;
        Playlist.Track current = Playlist.current();
        return current != null ? current : tracks.isEmpty() ? null : tracks.getFirst();
    }

    private void movePlayback(int direction) {
        Playlist.Track track = Playlist.skip(minecraft, selected(), direction);
        if (track != null) {
            selection = track;
            revealTrack();
        }
    }

    private void reorder(int direction) {
        selection = selected();
        if (Playlist.reorder(selection, direction)) revealTrack();
    }

    private void removeSelection() {
        Playlist.Track track = selected();
        int index = Playlist.tracks().indexOf(track);
        if (!Playlist.remove(track)) return;
        List<Playlist.Track> tracks = Playlist.tracks();
        selection = tracks.isEmpty() ? null : tracks.get(Math.min(index, tracks.size() - 1));
        revealTrack();
    }

    private void revealTrack() {
        int index = Playlist.tracks().indexOf(selection);
        if (index < scroll) scroll = Math.max(0, index);
        if (index >= scroll + visibleRows) scroll = index - visibleRows + 1;
        updateControls();
    }

    @Override
    public void onFilesDrop(List<Path> files) {
        dialogStatus = "";
        Playlist.importFiles(minecraft, files);
    }

    private void pickFiles(boolean executable) {
        if (choosing || minecraft == null || SaveMode.isPaused()) return;
        choosing = true;
        dialogStatus = "";
        Minecraft client = minecraft;
        SwingUtilities.invokeLater(() -> {
            List<Path> files = List.of();
            boolean failed = false;
            try {
                JFileChooser chooser = new JFileChooser();
                dialog = chooser;
                chooser.setDialogTitle(executable ? ffmpegLabel() : text("Імпорт музики", "Импорт музыки", "Import music"));
                chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
                chooser.setMultiSelectionEnabled(!executable);
                chooser.setAcceptAllFileFilterUsed(false);
                chooser.setFileFilter(executable ? new FfmpegFilter()
                        : new FileNameExtensionFilter("MP3 / MP4", "mp3", "mp4"));
                if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                    files = executable ? List.of(chooser.getSelectedFile().toPath())
                            : Arrays.stream(chooser.getSelectedFiles()).map(File::toPath).toList();
                }
            } catch (RuntimeException exception) {
                failed = true;
                LOGGER.debug("Could not open Dash playlist file picker", exception);
            } finally {
                dialog = null;
            }
            List<Path> selectedFiles = files;
            boolean pickerFailed = failed;
            client.execute(() -> {
                choosing = false;
                if (client.screen != this || SaveMode.isPaused()) return;
                if (pickerFailed) {
                    dialogStatus = text("Не вдалося відкрити вибір файлів.", "Не удалось открыть выбор файлов.",
                            "Could not open the file picker.");
                }
                if (selectedFiles.isEmpty()) return;
                if (executable) Playlist.setFfmpeg(selectedFiles.getFirst());
                else Playlist.importFiles(client, selectedFiles);
            });
        });
    }

    private static final class FfmpegFilter extends FileFilter {
        @Override public boolean accept(File file) {
            return file.isDirectory() || file.getName().equalsIgnoreCase("ffmpeg")
                    || file.getName().equalsIgnoreCase("ffmpeg.exe");
        }
        @Override public String getDescription() { return "FFmpeg (ffmpeg, ffmpeg.exe)"; }
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override
    public void onClose() {
        commitSeek();
        commitVolume();
        minecraft.setScreen(parent);
    }

    @Override
    public void removed() {
        commitVolume();
        if (choosing) SwingUtilities.invokeLater(() -> {
            if (dialog != null) dialog.cancelSelection();
        });
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT && isInList(event.x(), event.y())) {
            int index = scroll + (int) ((event.y() - listY) / ROW);
            if (index < Playlist.tracks().size()) {
                selection = Playlist.tracks().get(index);
                if (doubleClick) Playlist.toggle(minecraft, selection);
                updateControls();
            }
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        if (vertical != 0 && isInList(mouseX, mouseY)) {
            scroll = Math.clamp(scroll + (vertical > 0 ? -1 : 1), 0,
                    Math.max(0, Playlist.tracks().size() - visibleRows));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
    }

    private boolean isInList(double mouseX, double mouseY) {
        return mouseX >= left() && mouseX < left() + insideWidth() && mouseY >= listY && mouseY < listBottom;
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0x8A09080F);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        int accent = DashAppearance.menuAccent();
        DashShape.fill(graphics, x - 2, y + 2, x + panelWidth + 2, y + panelHeight + 5,
                DashAppearance.cornerRadius(), 0x66000000);
        DashShape.frame(graphics, x, y, x + panelWidth, y + panelHeight, DashAppearance.cornerRadius(),
                DashAppearance.MENU_BORDER, DashAppearance.panel(DashAppearance.MENU_SURFACE));
        DashShape.fill(graphics, left(), y + 15, left() + 2, y + 25, 1, accent);
        DashUIRenderer.drawString(graphics, uiFont, title, left() + 7, y + 16, TEXT, false);

        String status = dialogStatus.isEmpty() ? Playlist.status() : dialogStatus;
        if (status.isEmpty() && !Playlist.hasFfmpeg()) {
            status = Playlist.hasNativeAudio()
                    ? text("MP4 потребує встановленого FFmpeg.", "Для MP4 нужен установленный FFmpeg.",
                        "MP4 import requires an installed FFmpeg.")
                    : text("Для музики потрібен встановлений FFmpeg.", "Для музыки нужен установленный FFmpeg.",
                        "Choose an installed FFmpeg to play music.");
        }
        DashUIRenderer.drawString(graphics, uiFont, DashHud.fit(uiFont, status, insideWidth()), left(), y + 29, MUTED, false);

        Playlist.Track current = Playlist.current();
        String clock = time(Playlist.position()) + " / " + (current == null ? "—:—" : time(current.duration()));
        int clockX = left() + insideWidth() - DashUIRenderer.width(uiFont, clock);
        DashUIRenderer.drawString(graphics, uiFont, clock, clockX, y + 42, MUTED, false);
        String playing = current == null ? text("Нічого не відтворюється", "Ничего не воспроизводится",
                "Nothing is playing") : current.title();
        DashUIRenderer.drawString(graphics, uiFont, DashHud.fit(uiFont, playing, clockX - left() - 7), left(), y + 42, TEXT, false);

        List<Playlist.Track> entries = Playlist.tracks();
        String queue = text("Черга", "Очередь", "Queue") + "  ·  " + entries.size();
        DashUIRenderer.drawString(graphics, uiFont, queue, left(), listY - 11, MUTED, false);
        if (entries.isEmpty()) {
            String empty = text("Перетягни сюди MP3 або MP4", "Перетащи сюда MP3 или MP4", "Drop MP3 or MP4 files here");
            DashUIRenderer.drawString(graphics, uiFont, DashHud.fit(uiFont, empty, insideWidth()), left() + 4, listY + 5, MUTED, false);
        } else {
            Playlist.Track selected = selected();
            for (int row = 0; row < visibleRows && scroll + row < entries.size(); row++) {
                int index = scroll + row;
                Playlist.Track entry = entries.get(index);
                int top = listY + row * ROW;
                boolean focused = entry.equals(selected);
                boolean hovered = mouseX >= left() && mouseX < left() + insideWidth()
                        && mouseY >= top && mouseY < top + ROW - 1;
                int fill = focused ? 0xFF292239 : hovered ? 0xFF272432 : DashAppearance.MENU_CONTROL;
                DashShape.frame(graphics, left(), top, left() + insideWidth() - 3, top + ROW - 2, 5,
                        focused ? accent : DashAppearance.MENU_BORDER, fill);
                boolean activeTrack = entry.equals(current) && Playlist.isPlaying();
                String number = activeTrack ? "▶" : Integer.toString(index + 1);
                DashUIRenderer.drawString(graphics, uiFont, number, left() + 6, top + 4, activeTrack ? accent : MUTED, false);
                String duration = time(entry.duration());
                int durationX = left() + insideWidth() - 11 - DashUIRenderer.width(uiFont, duration);
                DashUIRenderer.drawString(graphics, uiFont, duration, durationX, top + 4, MUTED, false);
                DashUIRenderer.drawString(graphics, uiFont, DashHud.fit(uiFont, entry.title(), durationX - left() - 31),
                        left() + 27, top + 4, TEXT, false);
            }
            if (entries.size() > visibleRows) {
                int barHeight = listBottom - listY - 2;
                int thumb = Math.max(4, barHeight * visibleRows / entries.size());
                int thumbY = listY + (barHeight - thumb) * scroll / (entries.size() - visibleRows);
                DashShape.fill(graphics, left() + insideWidth() - 1, listY, left() + insideWidth(), listBottom - 2,
                        1, DashAppearance.MENU_BORDER);
                DashShape.fill(graphics, left() + insideWidth() - 1, thumbY, left() + insideWidth(), thumbY + thumb,
                        1, accent);
            }
        }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private static String time(double seconds) {
        long total = Math.max(0, (long) seconds);
        long remainder = total % 60;
        return total / 60 + (remainder < 10 ? ":0" : ":") + remainder;
    }

    private void commitSeek() {
        if (seekChanged == 0 || seek == null) return;
        seekChanged = 0;
        if (minecraft != null) Playlist.seek(minecraft, seek.fraction());
    }

    private void commitVolume() {
        if (volumeChanged == 0) return;
        volumeChanged = 0;
        Playlist.saveVolume();
    }

    private final class PlaylistSlider extends AbstractSliderButton {
        private final boolean progress;

        PlaylistSlider(int x, int y, int width, boolean progress) {
            super(x, y, width, 17, Component.empty(), progress ? 0 : Playlist.volume());
            this.progress = progress;
            updateMessage();
        }

        double fraction() { return value; }

        void sync(double fraction) {
            value = Math.clamp(fraction, 0, 1);
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            buttonLabel(this, label());
        }

        private String label() {
            if (progress) return text("Позиція", "Позиция", "Seek");
            return text("Гучн.", "Громк.", "Vol.") + " " + Math.round(value * 100) + "%";
        }

        @Override
        protected void applyValue() {
            if (progress) {
                seekChanged = System.nanoTime();
            } else {
                Playlist.setVolume(value);
                volumeChanged = System.nanoTime();
            }
        }

        @Override
        public void onRelease(MouseButtonEvent event) {
            super.onRelease(event);
            if (progress) commitSeek();
            else commitVolume();
        }

        @Override
        public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
            int left = getX(), top = getY(), right = left + getWidth(), bottom = top + getHeight();
            int accent = active ? DashAppearance.menuAccent() : MUTED;
            DashShape.frame(graphics, left, top, right, bottom, 5,
                    active && isHoveredOrFocused() ? accent : DashAppearance.MENU_BORDER, DashAppearance.MENU_CONTROL);
            int barLeft = left + 6, barRight = right - 6;
            int row = progress ? top + 8 : bottom - 4;
            int handle = barLeft + (int) Math.round((barRight - barLeft) * value);
            DashShape.fill(graphics, barLeft, row, barRight, row + 2, 1, DashAppearance.MENU_BORDER);
            if (handle > barLeft) DashShape.fill(graphics, barLeft, row, handle, row + 2, 1, accent);
            DashShape.fill(graphics, handle - 2, row - 2, handle + 3, row + 4, 2, accent);
            if (!progress) {
                String shown = DashHud.fit(uiFont, getMessage().getString(), right - left - 6);
                DashUIRenderer.drawString(graphics, uiFont, shown, left + (getWidth() - DashUIRenderer.width(uiFont, shown)) / 2, top + 2, TEXT, false);
            }
        }
    }

    private final class TileButton extends Button {
        private final boolean primary;

        TileButton(int x, int y, int width, Component title, boolean primary, OnPress press) {
            super(x, y, width, 17, title, press, DEFAULT_NARRATION);
            this.primary = primary;
        }

        @Override
        protected void renderContents(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            int accent = DashAppearance.menuAccent();
            int left = getX(), top = getY();
            boolean hovered = active && isHoveredOrFocused();
            DashShape.frame(graphics, left, top, left + getWidth(), top + getHeight(), 5,
                    active && (hovered || primary) ? accent : DashAppearance.MENU_BORDER,
                    hovered ? 0xFF332944 : primary && active ? 0xFF282134 : DashAppearance.MENU_CONTROL);
            String shown = DashHud.fit(uiFont, getMessage().getString(), getWidth() - 5);
            DashUIRenderer.drawString(graphics, uiFont, shown, left + (getWidth() - DashUIRenderer.width(uiFont, shown)) / 2, top + 4,
                    active ? TEXT : MUTED, false);
        }
    }
}
