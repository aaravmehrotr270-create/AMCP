package io.github.amcp.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Confirm the skin PNG picked from disk before it is sent to the server. */
public final class AmcpSkinConfirmScreen extends Screen {
    private static final int PANEL_W = 240;
    private static final int PANEL_H = 96;

    private final AmcpConfigScreen parent;
    private final String character;
    private final String fileName;
    private final byte[] png;
    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;

    AmcpSkinConfirmScreen(AmcpConfigScreen parent, String character, String fileName, byte[] png) {
        super(Component.translatable("amcp.ui.skin.confirm_title"));
        this.parent = parent;
        this.character = character;
        this.fileName = fileName;
        this.png = png;
    }

    @Override
    protected void init() {
        panelW = Math.min(PANEL_W, this.width - 8);
        panelH = Math.min(PANEL_H, this.height - 8);
        panelX = (this.width - panelW) / 2;
        panelY = (this.height - panelH) / 2;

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
        int x = panelX + 8;
        graphics.drawString(this.font, this.title, x, panelY + 10, 0xFFFFFF, false);
        graphics.drawString(this.font, Component.translatable("amcp.ui.skin.confirm_prompt", character),
                x, panelY + 30, 0xA0A0A0, false);
        String name = this.font.plainSubstrByWidth(fileName, panelW - 16);
        graphics.drawString(this.font, name, x, panelY + 44, 0xFFFFFF, false);
        graphics.drawString(this.font, Component.translatable("amcp.ui.skin.confirm_size"),
                x, panelY + 56, 0x808080, false);
    }

    private void confirm() {
        parent.sendAddSkin(fileName, png);
        Minecraft.getInstance().setScreen(null);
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
