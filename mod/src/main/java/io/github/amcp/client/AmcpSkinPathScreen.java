package io.github.amcp.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Fallback when the native file dialog is unavailable: paste the PNG path. */
public final class AmcpSkinPathScreen extends Screen {
    private static final int PANEL_W = 320;
    private static final int PANEL_H = 104;

    private final AmcpConfigScreen parent;
    private final String character;
    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;
    private int contentX;
    private int contentW;
    private EditBox pathBox;

    AmcpSkinPathScreen(AmcpConfigScreen parent, String character) {
        super(Component.translatable("amcp.ui.skin.path_title"));
        this.parent = parent;
        this.character = character;
    }

    @Override
    protected void init() {
        panelW = Math.min(PANEL_W, this.width - 8);
        panelH = Math.min(PANEL_H, this.height - 8);
        panelX = (this.width - panelW) / 2;
        panelY = (this.height - panelH) / 2;
        contentX = panelX + 8;
        contentW = panelW - 16;

        pathBox = new EditBox(this.font, contentX, panelY + 40, contentW, 20,
                Component.translatable("amcp.ui.skin.path_label"));
        pathBox.setMaxLength(512);
        pathBox.setHint(Component.translatable("amcp.ui.skin.path_hint"));
        addRenderableWidget(pathBox);

        int buttonW = 92;
        addRenderableWidget(Button.builder(Component.translatable("amcp.ui.button.confirm"), b -> confirm())
                .bounds(this.width / 2 - buttonW - 2, panelY + panelH - 28, buttonW, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("amcp.ui.button.cancel"), b -> onClose())
                .bounds(this.width / 2 + 2, panelY + panelH - 28, buttonW, 20).build());
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(graphics, mouseX, mouseY, partialTick);
        graphics.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xB0000000);
        graphics.fill(panelX, panelY, panelX + panelW, panelY + 1, 0xFF8B8B8B);
        graphics.fill(panelX, panelY + panelH - 1, panelX + panelW, panelY + panelH, 0xFF8B8B8B);
        graphics.fill(panelX, panelY, panelX + 1, panelY + panelH, 0xFF8B8B8B);
        graphics.fill(panelX + panelW - 1, panelY, panelX + panelW, panelY + panelH, 0xFF8B8B8B);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawString(this.font, this.title, contentX, panelY + 10, 0xFFFFFF, false);
        graphics.drawString(this.font, Component.translatable("amcp.ui.skin.path_prompt", character),
                contentX, panelY + 26, 0xA0A0A0, false);
    }

    private void confirm() {
        String path = pathBox.getValue().strip();
        if (path.isEmpty()) return;
        Minecraft.getInstance().setScreen(null);
        parent.loadSkinFile(path);
    }

    @Override
    public void onClose() {
        parent.reopen();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
