package io.github.amcp.client;

import io.github.amcp.net.AddSkinPayload;
import io.github.amcp.net.OpenConfigPayload;
import io.github.amcp.net.SaveConfigPayload;
import io.github.amcp.net.SelectCharacterPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;

/**
 * Vanilla-style per-character config window with three aligned tabs:
 * skin (default), model config and persona. One fixed window size for all tabs.
 * The skin tab lists the online characters; clicking one switches the window.
 */
public final class AmcpConfigScreen extends Screen {
    private static final int PANEL_W = 340;
    private static final int PANEL_H = 220;
    private static final int PAD = 8;
    private static final int TAB_H = 20;
    private static final int TAB_GAP = 4;
    private static final int FOOTER_H = 20;
    private static final int ROW_H = 18;

    private static final int LABEL_COLOR = 0xA0A0A0;
    private static final int ERROR_COLOR = 0xFF5555;
    private static final int BORDER_COLOR = 0xFF8B8B8B;
    private static final int PANEL_FILL = 0xB0000000;
    private static final int SELECTED_FILL = 0xFF3A5795;
    private static final int HOVER_FILL = 0x40FFFFFF;

    private enum Tab {
        SKIN("皮肤"), CONFIG("配置"), PERSONA("人设");

        final String label;

        Tab(String label) {
            this.label = label;
        }
    }

    private final OpenConfigPayload data;
    private final List<String> characters = new ArrayList<>();

    private Tab tab = Tab.SKIN;
    private String baseUrl;
    private String model;
    private String apiKey;
    private String persona;
    private String error = "";
    private String statusOverride = "";
    private int scroll;

    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;
    private int contentX;
    private int contentW;
    private int contentY;
    private int contentBottom;
    private int footerY;

    private EditBox baseUrlBox;
    private EditBox modelBox;
    private EditBox keyBox;
    private MultiLineEditBox personaBox;
    private Button skinAddButton;
    private Button saveButton;
    private Button cancelButton;

    public AmcpConfigScreen(OpenConfigPayload data) {
        super(Component.literal("AMCP 配置 · " + data.character()));
        this.data = data;
        this.baseUrl = data.core().baseUrl();
        this.model = data.core().model();
        this.apiKey = data.core().keyMasked();
        this.persona = data.core().persona();
        for (String name : data.look().characters().split("\n")) {
            if (!name.isBlank()) characters.add(name.strip());
        }
    }

    @Override
    protected void init() {
        panelW = Math.min(PANEL_W, this.width - 8);
        panelH = Math.min(PANEL_H, this.height - 8);
        panelX = (this.width - panelW) / 2;
        panelY = (this.height - panelH) / 2;
        contentX = panelX + PAD;
        contentW = panelW - PAD * 2;
        contentY = panelY + 36;
        contentBottom = panelY + panelH - 38;
        footerY = panelY + panelH - 30;

        int tabW = (contentW - TAB_GAP * 2) / 3;
        int index = 0;
        for (Tab value : Tab.values()) {
            Button button = Button.builder(Component.literal(value.label),
                            b -> switchTab(value))
                    .bounds(contentX + index * (tabW + TAB_GAP), panelY + 8, tabW, TAB_H)
                    .build();
            button.active = value != tab;
            addRenderableWidget(button);
            index++;
        }

        if (tab == Tab.SKIN) {
            skinAddButton = Button.builder(Component.literal("添加自定义皮肤"), b -> pickSkinFile())
                    .bounds(contentX, contentY + 122, 150, FOOTER_H).build();
            addRenderableWidget(skinAddButton);
        } else if (tab == Tab.CONFIG) {
            baseUrlBox = editBox(contentY + 12, baseUrl, 512, "https://api.example.com/v1");
            modelBox = editBox(contentY + 48, model, 256, "模型名");
            keyBox = editBox(contentY + 84, apiKey, 512, "留空表示不修改");
        } else {
            personaBox = new MultiLineEditBox(this.font, contentX, contentY + 12, contentW,
                    contentBottom - contentY - 12, Component.literal("留空使用默认人设"),
                    Component.literal("人设"));
            personaBox.setValue(persona);
            personaBox.setCharacterLimit(12_000);
            addRenderableWidget(personaBox);
        }

        int buttonW = 92;
        int saveX = this.width / 2 - buttonW - 2;
        saveButton = Button.builder(Component.literal("保存"), b -> save())
                .bounds(saveX, footerY, buttonW, FOOTER_H).build();
        addRenderableWidget(saveButton);
        cancelButton = Button.builder(Component.literal("取消"), b -> onClose())
                .bounds(this.width / 2 + 2, footerY, buttonW, FOOTER_H).build();
        addRenderableWidget(cancelButton);
    }

    private EditBox editBox(int y, String value, int maxLength, String hint) {
        EditBox box = new EditBox(this.font, contentX, y, contentW, 20, Component.literal(hint));
        box.setMaxLength(maxLength);
        box.setValue(value == null ? "" : value);
        box.setHint(Component.literal(hint));
        addRenderableWidget(box);
        return box;
    }

    private void switchTab(Tab next) {
        captureFields();
        tab = next;
        error = "";
        rebuildWidgets();
    }

    /** Keep what was typed when switching tabs. */
    private void captureFields() {
        if (baseUrlBox != null) baseUrl = baseUrlBox.getValue();
        if (modelBox != null) model = modelBox.getValue();
        if (keyBox != null) apiKey = keyBox.getValue();
        if (personaBox != null) persona = personaBox.getValue();
    }

    /** Native file picker for a skin PNG; success shows a confirm step. */
    private void pickSkinFile() {
        Thread thread = new Thread(() -> {
            byte[] bytes;
            String fileName;
            try {
                var chooser = new javax.swing.JFileChooser();
                chooser.setDialogTitle("选择皮肤 PNG（64x64）");
                chooser.setFileFilter(
                        new javax.swing.filechooser.FileNameExtensionFilter("PNG 图片", "png"));
                if (chooser.showOpenDialog(null) != javax.swing.JFileChooser.APPROVE_OPTION) {
                    return;
                }
                var file = chooser.getSelectedFile();
                bytes = java.nio.file.Files.readAllBytes(file.toPath());
                fileName = file.getName();
            } catch (Throwable error) {
                // Some launchers run the client headless, where AWT dialogs are
                // impossible; fall back to typing the path.
                io.github.amcp.AMCP.LOG.warn("[AMCP] file chooser failed: {}: {}",
                        error.getClass().getName(), error.getMessage());
                Minecraft.getInstance().execute(() -> Minecraft.getInstance().setScreen(
                        new AmcpSkinPathScreen(this, data.character())));
                return;
            }
            byte[] png = bytes;
            String name = fileName;
            Minecraft.getInstance().execute(() -> Minecraft.getInstance().setScreen(
                    new AmcpSkinConfirmScreen(this, data.character(), name, png)));
        }, "amcp-skin-picker");
        thread.setDaemon(true);
        thread.start();
    }

    /** Read a skin PNG from a path typed into {@link AmcpSkinPathScreen}. */
    void loadSkinFile(String path) {
        Thread thread = new Thread(() -> {
            try {
                var file = new java.io.File(path == null ? "" : path.strip());
                if (!file.isFile()) {
                    message("找不到文件: " + path);
                    Minecraft.getInstance().execute(this::reopen);
                    return;
                }
                byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
                String name = file.getName();
                Minecraft.getInstance().execute(() -> Minecraft.getInstance().setScreen(
                        new AmcpSkinConfirmScreen(this, data.character(), name, bytes)));
            } catch (Throwable error) {
                message("读取文件失败: " + error);
                Minecraft.getInstance().execute(this::reopen);
            }
        }, "amcp-skin-read");
        thread.setDaemon(true);
        thread.start();
    }

    /** The confirm screen sends the bytes; this reopens us if it was cancelled. */
    void sendAddSkin(String fileName, byte[] png) {
        PacketDistributor.sendToServer(new AddSkinPayload(data.character(), fileName, png));
    }

    AmcpConfigScreen reopen() {
        Minecraft.getInstance().setScreen(this);
        return this;
    }

    private void message(String text) {
        Minecraft.getInstance().execute(() -> {
            var player = Minecraft.getInstance().player;
            if (player != null) {
                player.displayClientMessage(Component.literal("[AMCP] " + text), false);
            }
        });
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(graphics, mouseX, mouseY, partialTick);
        panel(graphics, panelX, panelY, panelW, panelH);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawString(this.font, this.title, contentX, panelY - 12, 0xFFFFFF, false);
        String status = statusOverride.isEmpty() ? data.core().status() : statusOverride;
        if (status.length() > 46) status = status.substring(0, 46) + "…";
        graphics.drawString(this.font, status,
                contentX + contentW - this.font.width(status), panelY - 12, LABEL_COLOR, false);

        switch (tab) {
            case SKIN -> renderSkinTab(graphics, mouseX, mouseY);
            case CONFIG -> renderConfigTab(graphics);
            case PERSONA -> renderPersonaTab(graphics);
        }
        if (!error.isEmpty()) {
            graphics.drawString(this.font, error, contentX, footerY - 11, ERROR_COLOR, false);
        }
    }

    private void renderSkinTab(GuiGraphics graphics, int mouseX, int mouseY) {
        int listY = contentY;
        int listH = contentBottom - contentY - 24;
        panel(graphics, contentX, listY, 150, listH);
        int visible = Math.max(1, (listH - 2) / ROW_H);
        scroll = clampScroll(scroll, visible);
        for (int i = 0; i < visible; i++) {
            int index = scroll + i;
            if (index >= characters.size()) break;
            int rowY = listY + 1 + i * ROW_H;
            String name = characters.get(index);
            boolean hover = mouseX >= contentX + 1 && mouseX < contentX + 149
                    && mouseY >= rowY && mouseY < rowY + ROW_H;
            if (name.equals(data.character())) {
                graphics.fill(contentX + 1, rowY, contentX + 149, rowY + ROW_H, SELECTED_FILL);
            } else if (hover) {
                graphics.fill(contentX + 1, rowY, contentX + 149, rowY + ROW_H, HOVER_FILL);
            }
            graphics.drawString(this.font, name, contentX + 5, rowY + 5, 0xFFFFFF, false);
        }
        if (characters.size() > visible) {
            int barH = Math.max(8, (listH - 2) * visible / characters.size());
            int barY = listY + 1 + (listH - 2 - barH) * scroll
                    / Math.max(1, characters.size() - visible);
            graphics.fill(contentX + 148, barY, contentX + 150, barY + barH, 0xFFC0C0C0);
        }

        int previewX = contentX + 156;
        int previewW = contentW - 156;
        int previewH = contentBottom - contentY;
        panel(graphics, previewX, contentY, previewW, previewH);
        var level = Minecraft.getInstance().level;
        var entity = level == null ? null : level.getEntity(data.look().entityId());
        if (entity instanceof LivingEntity living) {
            graphics.enableScissor(previewX + 1, contentY + 1, previewX + previewW - 1,
                    contentY + previewH - 1);
            InventoryScreen.renderEntityInInventoryFollowsMouse(graphics,
                    previewX + 4, contentY + 4, previewX + previewW - 4, contentY + previewH - 4,
                    30, 0.0625f, mouseX, mouseY, living);
            graphics.disableScissor();
        } else {
            graphics.drawCenteredString(this.font, "看不到身体", previewX + previewW / 2,
                    contentY + previewH / 2 - 4, LABEL_COLOR);
        }
    }

    private void renderConfigTab(GuiGraphics graphics) {
        graphics.drawString(this.font, "接口地址 (Base URL)", contentX, contentY, LABEL_COLOR, false);
        graphics.drawString(this.font, "模型名 (Model)", contentX, contentY + 36, LABEL_COLOR, false);
        graphics.drawString(this.font, "API Key", contentX, contentY + 72, LABEL_COLOR, false);
    }

    private void renderPersonaTab(GuiGraphics graphics) {
        graphics.drawString(this.font, "人设 (persona.md)", contentX, contentY, LABEL_COLOR, false);
    }

    private void panel(GuiGraphics graphics, int x, int y, int w, int h) {
        graphics.fill(x, y, x + w, y + h, PANEL_FILL);
        graphics.fill(x, y, x + w, y + 1, BORDER_COLOR);
        graphics.fill(x, y + h - 1, x + w, y + h, BORDER_COLOR);
        graphics.fill(x, y, x + 1, y + h, BORDER_COLOR);
        graphics.fill(x + w - 1, y, x + w, y + h, BORDER_COLOR);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (keyBox != null && keyBox.isMouseOver(mouseX, mouseY)
                && keyBox.getValue().contains("****")) {
            keyBox.setValue("");
        }
        if (tab == Tab.SKIN && button == 0) {
            int row = characterRowAt(mouseX, mouseY);
            if (row >= 0) {
                String name = characters.get(row);
                if (!name.equals(data.character())) {
                    PacketDistributor.sendToServer(new SelectCharacterPayload(name));
                }
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (tab == Tab.SKIN && overCharacterList(mouseX, mouseY) && !characters.isEmpty()) {
            int listH = contentBottom - contentY - 24;
            int visible = Math.max(1, (listH - 2) / ROW_H);
            scroll = clampScroll(scroll + (scrollY < 0 ? 1 : -1), visible);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private int characterRowAt(double mouseX, double mouseY) {
        int listH = contentBottom - contentY - 24;
        if (!overCharacterList(mouseX, mouseY)) return -1;
        int row = (int) ((mouseY - contentY - 1) / ROW_H);
        if (row < 0 || row * ROW_H >= listH - 1) return -1;
        int index = scroll + row;
        return index < characters.size() ? index : -1;
    }

    private boolean overCharacterList(double mouseX, double mouseY) {
        int listH = contentBottom - contentY - 24;
        return mouseX >= contentX + 1 && mouseX < contentX + 149
                && mouseY >= contentY + 1 && mouseY < contentY + listH;
    }

    private int clampScroll(int value, int visible) {
        return Math.max(0, Math.min(value, Math.max(0, characters.size() - visible)));
    }

    private void save() {
        captureFields();
        String url = baseUrl.strip();
        String modelName = model.strip();
        if (url.isEmpty() || modelName.isEmpty()) {
            error = "接口地址和模型名不能为空";
            return;
        }
        error = "";
        statusOverride = "已提交，等待服务器…";
        PacketDistributor.sendToServer(new SaveConfigPayload(
                data.character(), url, modelName, apiKey, persona));
    }

    /** Shown inline while the window stays open (save result, skin result). */
    void setStatus(String text) {
        statusOverride = text == null ? "" : text;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
