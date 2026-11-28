package io.github.amcp.client;

import io.github.amcp.ModelCatalogSupport;
import io.github.amcp.net.AddSkinPayload;
import io.github.amcp.net.FetchModelsPayload;
import io.github.amcp.net.ModelsListPayload;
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
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Vanilla-style per-character config window with three aligned tabs:
 * skin (default), model config (with searchable live /models picker) and persona.
 * All UI strings automatically follow Minecraft's language setting (Chinese for {@code zh_*},
 * English for all other locales).
 */
public final class AmcpConfigScreen extends Screen {
    private static final int PANEL_W = 340;
    private static final int PANEL_H = 220;
    private static final int PAD = 8;
    private static final int TAB_H = 20;
    private static final int TAB_GAP = 4;
    private static final int FOOTER_H = 20;
    private static final int ROW_H = 18;

    private static final int DROPDOWN_HEADER_H = 14;
    private static final int DROPDOWN_ROW_H = 16;
    private static final int DROPDOWN_MAX_ROWS = 5;

    private static final int LABEL_COLOR = 0xA0A0A0;
    private static final int ERROR_COLOR = 0xFF5555;
    private static final int BORDER_COLOR = 0xFF8B8B8B;
    private static final int DROPDOWN_BORDER = 0xFF6FA8DC;
    private static final int DROPDOWN_FILL = 0xF2121622;
    private static final int DROPDOWN_HEADER_FILL = 0xFF1B2336;
    private static final int PANEL_FILL = 0xB0000000;
    private static final int SELECTED_FILL = 0xFF3A5795;
    private static final int HOVER_FILL = 0x40FFFFFF;

    private enum Tab {
        SKIN("amcp.ui.tab.skin"),
        CONFIG("amcp.ui.tab.config"),
        PERSONA("amcp.ui.tab.persona");

        final String translationKey;

        Tab(String translationKey) {
            this.translationKey = translationKey;
        }
    }

    private final OpenConfigPayload data;
    private final List<String> characters = new ArrayList<>();

    private Tab tab = Tab.SKIN;
    private String baseUrl;
    private String model;
    private String apiKey;
    private String persona;
    private String errorKey = "";
    private String statusOverride = "";
    private int scroll;

    // Model picker dropdown state
    private boolean modelDropdownOpen;
    private boolean modelLoading;
    private boolean filterModelsByInput;
    private boolean suppressModelResponder;
    private int modelRequestSeq;
    private String lastFetchedEndpointKey = "";
    private List<String> availableModels = List.of();
    private String modelFetchError = "";
    private int modelScroll;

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
    private Button modelPickerButton;
    private EditBox keyBox;
    private MultiLineEditBox personaBox;
    private Button skinAddButton;
    private Button saveButton;
    private Button cancelButton;

    public AmcpConfigScreen(OpenConfigPayload data) {
        super(Component.translatable("amcp.ui.config.title", data.character()));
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
            Button button = Button.builder(Component.translatable(value.translationKey),
                            b -> switchTab(value))
                    .bounds(contentX + index * (tabW + TAB_GAP), panelY + 8, tabW, TAB_H)
                    .build();
            button.active = value != tab;
            addRenderableWidget(button);
            index++;
        }

        if (tab == Tab.SKIN) {
            skinAddButton = Button.builder(Component.translatable("amcp.ui.button.add_skin"), b -> pickSkinFile())
                    .bounds(contentX, contentY + 122, 150, FOOTER_H).build();
            addRenderableWidget(skinAddButton);
        } else if (tab == Tab.CONFIG) {
            baseUrlBox = editBox(contentX, contentY + 12, contentW, baseUrl, 512,
                    Component.translatable("amcp.ui.hint.base_url"));
            modelBox = editBox(contentX, contentY + 48, contentW - 22, model, 256,
                    Component.translatable("amcp.ui.hint.model"));
            modelBox.setResponder(text -> {
                this.model = text;
                if (suppressModelResponder || tab != Tab.CONFIG) return;
                filterModelsByInput = true;
                modelScroll = 0;
                if (!modelDropdownOpen && (modelLoading || !availableModels.isEmpty() || !modelFetchError.isEmpty())) {
                    modelDropdownOpen = true;
                }
            });
            modelPickerButton = Button.builder(
                            Component.literal(modelDropdownOpen ? "↻" : "▼"),
                            b -> onModelPickerButton())
                    .bounds(contentX + contentW - 20, contentY + 48, 20, 20)
                    .build();
            addRenderableWidget(modelPickerButton);
            keyBox = editBox(contentX, contentY + 84, contentW, apiKey, 512,
                    Component.translatable("amcp.ui.hint.api_key"));
        } else {
            personaBox = new MultiLineEditBox(this.font, contentX, contentY + 12, contentW,
                    contentBottom - contentY - 12,
                    Component.translatable("amcp.ui.hint.persona"),
                    Component.translatable("amcp.ui.field.persona"));
            personaBox.setValue(persona);
            personaBox.setCharacterLimit(12_000);
            addRenderableWidget(personaBox);
        }

        int buttonW = 92;
        int saveX = this.width / 2 - buttonW - 2;
        saveButton = Button.builder(Component.translatable("amcp.ui.button.save"), b -> save())
                .bounds(saveX, footerY, buttonW, FOOTER_H).build();
        addRenderableWidget(saveButton);
        cancelButton = Button.builder(Component.translatable("amcp.ui.button.cancel"), b -> onClose())
                .bounds(this.width / 2 + 2, footerY, buttonW, FOOTER_H).build();
        addRenderableWidget(cancelButton);
    }

    private EditBox editBox(int x, int y, int width, String value, int maxLength, Component hint) {
        EditBox box = new EditBox(this.font, x, y, width, 20, hint);
        box.setMaxLength(maxLength);
        box.setValue(value == null ? "" : value);
        box.setHint(hint);
        addRenderableWidget(box);
        return box;
    }

    private void switchTab(Tab next) {
        captureFields();
        tab = next;
        errorKey = "";
        modelDropdownOpen = false;
        rebuildWidgets();
    }

    /** Keep what was typed when switching tabs. */
    private void captureFields() {
        if (baseUrlBox != null) baseUrl = baseUrlBox.getValue();
        if (modelBox != null) model = modelBox.getValue();
        if (keyBox != null) apiKey = keyBox.getValue();
        if (personaBox != null) persona = personaBox.getValue();
    }

    private void onModelPickerButton() {
        if (modelDropdownOpen) {
            requestAvailableModels(true);
            return;
        }
        openModelDropdown(hasShiftDown());
    }

    private void openModelDropdown(boolean forceRefresh) {
        modelDropdownOpen = true;
        filterModelsByInput = false;
        modelScroll = 0;
        if (modelPickerButton != null) {
            modelPickerButton.setMessage(Component.literal("↻"));
        }
        if (forceRefresh) {
            requestAvailableModels(true);
        } else {
            ensureModelsFetched();
        }
    }

    private void closeModelDropdown() {
        modelDropdownOpen = false;
        filterModelsByInput = false;
        if (modelPickerButton != null) {
            modelPickerButton.setMessage(Component.literal("▼"));
        }
    }

    private void ensureModelsFetched() {
        captureFields();
        String key = endpointCacheKey();
        if (modelLoading && Objects.equals(key, lastFetchedEndpointKey)) {
            return;
        }
        if (!Objects.equals(key, lastFetchedEndpointKey)
                || (availableModels.isEmpty() && modelFetchError.isEmpty())
                || !modelFetchError.isEmpty()) {
            requestAvailableModels(false);
        }
    }

    private void requestAvailableModels(boolean force) {
        captureFields();
        String url = baseUrl == null ? "" : baseUrl.strip();
        if (url.isEmpty()) {
            modelLoading = false;
            availableModels = List.of();
            modelFetchError = I18n.get("amcp.ui.models.need_url");
            return;
        }
        String endpointKey = endpointCacheKey();
        if (!force && modelLoading && Objects.equals(endpointKey, lastFetchedEndpointKey)) {
            return;
        }
        lastFetchedEndpointKey = endpointKey;
        modelLoading = true;
        modelFetchError = "";
        modelScroll = 0;
        int seq = ++modelRequestSeq;
        PacketDistributor.sendToServer(new FetchModelsPayload(
                seq, data.character(), url, apiKey == null ? "" : apiKey.strip()));
    }

    private String endpointCacheKey() {
        String u = baseUrl == null ? "" : baseUrl.strip();
        String k = apiKey == null ? "" : apiKey.strip();
        return u + "|" + k;
    }

    /** Receives discovered models from the server for the active /models query. */
    void onModelsList(ModelsListPayload payload) {
        if (payload == null || payload.requestId() != modelRequestSeq) {
            return;
        }
        modelLoading = false;
        availableModels = payload.models() == null ? List.of() : payload.models();
        modelFetchError = payload.error() == null ? "" : payload.error();
        modelScroll = 0;
    }

    private List<String> displayedModels() {
        if (!filterModelsByInput || modelBox == null) {
            return availableModels;
        }
        return ModelCatalogSupport.filterModels(availableModels, modelBox.getValue());
    }

    /** Native file picker for a skin PNG; success shows a confirm step. */
    private void pickSkinFile() {
        String pickerTitle = I18n.get("amcp.ui.skin.picker_title");
        String pickerFilter = I18n.get("amcp.ui.skin.picker_filter");
        Thread thread = new Thread(() -> {
            byte[] bytes;
            String fileName;
            try {
                var chooser = new javax.swing.JFileChooser();
                chooser.setDialogTitle(pickerTitle);
                chooser.setFileFilter(
                        new javax.swing.filechooser.FileNameExtensionFilter(pickerFilter, "png"));
                if (chooser.showOpenDialog(null) != javax.swing.JFileChooser.APPROVE_OPTION) {
                    return;
                }
                var file = chooser.getSelectedFile();
                bytes = java.nio.file.Files.readAllBytes(file.toPath());
                fileName = file.getName();
            } catch (Throwable error) {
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
                    message(I18n.get("amcp.ui.skin.not_found", String.valueOf(path)));
                    Minecraft.getInstance().execute(this::reopen);
                    return;
                }
                byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
                String name = file.getName();
                Minecraft.getInstance().execute(() -> Minecraft.getInstance().setScreen(
                        new AmcpSkinConfirmScreen(this, data.character(), name, bytes)));
            } catch (Throwable error) {
                message(I18n.get("amcp.ui.skin.read_failed", String.valueOf(error)));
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
        if (!errorKey.isEmpty()) {
            graphics.drawString(this.font, Component.translatable(errorKey),
                    contentX, footerY - 11, ERROR_COLOR, false);
        }
        if (tab == Tab.CONFIG && modelDropdownOpen) {
            renderModelDropdown(graphics, mouseX, mouseY);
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
            graphics.drawCenteredString(this.font, Component.translatable("amcp.ui.skin.no_body"),
                    previewX + previewW / 2, contentY + previewH / 2 - 4, LABEL_COLOR);
        }
    }

    private void renderConfigTab(GuiGraphics graphics) {
        graphics.drawString(this.font, Component.translatable("amcp.ui.field.base_url"),
                contentX, contentY, LABEL_COLOR, false);
        graphics.drawString(this.font, Component.translatable("amcp.ui.field.model"),
                contentX, contentY + 36, LABEL_COLOR, false);
        graphics.drawString(this.font, Component.translatable("amcp.ui.field.api_key"),
                contentX, contentY + 72, LABEL_COLOR, false);
    }

    private void renderPersonaTab(GuiGraphics graphics) {
        graphics.drawString(this.font, Component.translatable("amcp.ui.field.persona"),
                contentX, contentY, LABEL_COLOR, false);
    }

    private int[] dropdownBounds(int visibleRows) {
        int x = contentX;
        int w = contentW;
        int y = contentY + 69;
        int h = DROPDOWN_HEADER_H + visibleRows * DROPDOWN_ROW_H + 2;
        if (y + h > this.height - 4) {
            h = Math.max(DROPDOWN_HEADER_H + DROPDOWN_ROW_H + 2, this.height - 4 - y);
        }
        return new int[]{x, y, w, h};
    }

    private void renderModelDropdown(GuiGraphics graphics, int mouseX, int mouseY) {
        List<String> shown = displayedModels();
        int visibleRows = shown.isEmpty() ? 1 : Math.min(DROPDOWN_MAX_ROWS, shown.size());
        int[] box = dropdownBounds(visibleRows);
        int dx = box[0], dy = box[1], dw = box[2], dh = box[3];

        graphics.pose().pushPose();
        graphics.pose().translate(0.0f, 0.0f, 200.0f);

        graphics.fill(dx, dy, dx + dw, dy + dh, DROPDOWN_FILL);
        graphics.fill(dx + 1, dy + 1, dx + dw - 1, dy + 1 + DROPDOWN_HEADER_H, DROPDOWN_HEADER_FILL);
        graphics.fill(dx, dy, dx + dw, dy + 1, DROPDOWN_BORDER);
        graphics.fill(dx, dy + dh - 1, dx + dw, dy + dh, DROPDOWN_BORDER);
        graphics.fill(dx, dy, dx + 1, dy + dh, DROPDOWN_BORDER);
        graphics.fill(dx + dw - 1, dy, dx + dw, dy + dh, DROPDOWN_BORDER);

        String headerText;
        int headerColor = 0xBFD8FF;
        if (modelLoading) {
            headerText = I18n.get("amcp.ui.models.loading");
        } else if (!modelFetchError.isEmpty()) {
            headerText = I18n.get("amcp.ui.models.error", modelFetchError);
            headerColor = ERROR_COLOR;
        } else if (availableModels.isEmpty()) {
            headerText = I18n.get("amcp.ui.models.empty");
        } else if (filterModelsByInput && !model.isBlank()) {
            headerText = I18n.get("amcp.ui.models.filtered",
                    String.valueOf(shown.size()), String.valueOf(availableModels.size()));
        } else {
            headerText = I18n.get("amcp.ui.models.count", String.valueOf(availableModels.size()));
        }
        String trimmedHeader = this.font.plainSubstrByWidth(headerText, dw - 10);
        graphics.drawString(this.font, trimmedHeader, dx + 5, dy + 3, headerColor, false);

        int listTop = dy + 1 + DROPDOWN_HEADER_H;
        if (shown.isEmpty()) {
            String emptyText = modelLoading
                    ? "..."
                    : (!modelFetchError.isEmpty() ? modelFetchError : I18n.get("amcp.ui.models.no_match"));
            graphics.drawString(this.font, this.font.plainSubstrByWidth(emptyText, dw - 10),
                    dx + 5, listTop + 4, LABEL_COLOR, false);
        } else {
            modelScroll = clampListScroll(modelScroll, visibleRows, shown.size());
            String currentModel = modelBox == null ? "" : modelBox.getValue().strip();
            for (int i = 0; i < visibleRows; i++) {
                int idx = modelScroll + i;
                if (idx >= shown.size()) break;
                int rowY = listTop + i * DROPDOWN_ROW_H;
                String candidate = shown.get(idx);
                boolean selected = candidate.equals(currentModel);
                boolean hover = mouseX >= dx + 1 && mouseX < dx + dw - 4
                        && mouseY >= rowY && mouseY < rowY + DROPDOWN_ROW_H;
                if (selected) {
                    graphics.fill(dx + 1, rowY, dx + dw - 1, rowY + DROPDOWN_ROW_H, SELECTED_FILL);
                } else if (hover) {
                    graphics.fill(dx + 1, rowY, dx + dw - 1, rowY + DROPDOWN_ROW_H, HOVER_FILL);
                }
                String label = (selected ? "✓ " : "  ") + candidate;
                graphics.drawString(this.font, this.font.plainSubstrByWidth(label, dw - 14),
                        dx + 4, rowY + 4, selected ? 0xFFFFFF : 0xE6E6E6, false);
            }
            if (shown.size() > visibleRows) {
                int listH = visibleRows * DROPDOWN_ROW_H;
                int barH = Math.max(8, listH * visibleRows / shown.size());
                int barY = listTop + (listH - barH) * modelScroll / Math.max(1, shown.size() - visibleRows);
                graphics.fill(dx + dw - 3, barY, dx + dw - 1, barY + barH, 0xFFC0C0C0);
            }
        }
        graphics.pose().popPose();
    }

    private boolean overModelDropdown(double mouseX, double mouseY) {
        if (tab != Tab.CONFIG || !modelDropdownOpen) return false;
        List<String> shown = displayedModels();
        int visibleRows = shown.isEmpty() ? 1 : Math.min(DROPDOWN_MAX_ROWS, shown.size());
        int[] box = dropdownBounds(visibleRows);
        return mouseX >= box[0] && mouseX < box[0] + box[2]
                && mouseY >= box[1] && mouseY < box[1] + box[3];
    }

    private int modelRowAt(double mouseX, double mouseY) {
        List<String> shown = displayedModels();
        if (shown.isEmpty() || !overModelDropdown(mouseX, mouseY)) return -1;
        int visibleRows = Math.min(DROPDOWN_MAX_ROWS, shown.size());
        int[] box = dropdownBounds(visibleRows);
        int listTop = box[1] + 1 + DROPDOWN_HEADER_H;
        int row = (int) ((mouseY - listTop) / DROPDOWN_ROW_H);
        if (row < 0 || row >= visibleRows) return -1;
        int idx = modelScroll + row;
        return idx < shown.size() ? idx : -1;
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
        if (tab == Tab.CONFIG && modelDropdownOpen) {
            if (overModelDropdown(mouseX, mouseY)) {
                if (button == 0) {
                    int row = modelRowAt(mouseX, mouseY);
                    if (row >= 0) {
                        String chosen = displayedModels().get(row);
                        suppressModelResponder = true;
                        if (modelBox != null) {
                            modelBox.setValue(chosen);
                            modelBox.moveCursorToEnd(false);
                        }
                        model = chosen;
                        suppressModelResponder = false;
                        closeModelDropdown();
                    }
                }
                return true;
            }
            if (modelBox != null && modelBox.isMouseOver(mouseX, mouseY) && button == 0) {
                openModelDropdown(false);
                return super.mouseClicked(mouseX, mouseY, button);
            }
            if (modelPickerButton != null && modelPickerButton.isMouseOver(mouseX, mouseY)) {
                return super.mouseClicked(mouseX, mouseY, button);
            }
            closeModelDropdown();
        } else if (tab == Tab.CONFIG && button == 0 && modelBox != null && modelBox.isMouseOver(mouseX, mouseY)) {
            openModelDropdown(false);
            return super.mouseClicked(mouseX, mouseY, button);
        }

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
        if (tab == Tab.CONFIG && modelDropdownOpen && overModelDropdown(mouseX, mouseY)) {
            List<String> shown = displayedModels();
            if (!shown.isEmpty()) {
                int visibleRows = Math.min(DROPDOWN_MAX_ROWS, shown.size());
                modelScroll = clampListScroll(modelScroll + (scrollY < 0 ? 1 : -1), visibleRows, shown.size());
            }
            return true;
        }
        if (tab == Tab.SKIN && overCharacterList(mouseX, mouseY) && !characters.isEmpty()) {
            int listH = contentBottom - contentY - 24;
            int visible = Math.max(1, (listH - 2) / ROW_H);
            scroll = clampScroll(scroll + (scrollY < 0 ? 1 : -1), visible);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (tab == Tab.CONFIG && modelDropdownOpen && keyCode == GLFW.GLFW_KEY_ESCAPE) {
            closeModelDropdown();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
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
        return clampListScroll(value, visible, characters.size());
    }

    private static int clampListScroll(int value, int visible, int total) {
        return Math.max(0, Math.min(value, Math.max(0, total - visible)));
    }

    private void save() {
        closeModelDropdown();
        captureFields();
        String url = baseUrl.strip();
        String modelName = model.strip();
        if (url.isEmpty() || modelName.isEmpty()) {
            errorKey = "amcp.ui.error.missing_url_model";
            return;
        }
        errorKey = "";
        statusOverride = I18n.get("amcp.ui.status.saving");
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
