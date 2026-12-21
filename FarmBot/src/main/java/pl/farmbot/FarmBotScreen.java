package pl.farmbot;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

import java.util.Locale;

public class FarmBotScreen extends Screen {

    public FarmBotScreen() {
        super(Text.literal("FarmBot"));
    }

    @Override
    protected void init() {
        int cx = this.width / 2;
        int y = this.height / 2 + 62;
        addDrawableChild(ButtonWidget.builder(Text.literal("Start"), b -> FarmBot.begin(FarmBot.Mode.BOTH))
                .dimensions(cx - 102, y, 66, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Stop"), b -> FarmBot.stop("FarmBot STOP"))
                .dimensions(cx - 33, y, 66, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Reset"), b -> FarmBot.resetStats())
                .dimensions(cx + 36, y, 66, 20).build());
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    // Własne tło bez rozmycia (żeby panel nie był rozmywany)
    @Override
    public void renderBackground(DrawContext ctx, int mouseX, int mouseY, float delta) {
    }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        int w = 230, h = 170;
        int x = (this.width - w) / 2, y = (this.height - h) / 2 - 8;
        ctx.fill(0, 0, this.width, this.height, 0x66000000);
        ctx.fill(x, y, x + w, y + h, 0xE0101018);
        ctx.fill(x, y, x + w, y + 1, 0xFF55FF55);

        super.render(ctx, mouseX, mouseY, delta);

        long sec = FarmBot.runTicks / 20;
        double money = FarmBot.harvested * FarmBot.PRICE;
        double hours = FarmBot.runTicks / 72000.0;
        double perHour = hours > 0 ? money / hours : 0;

        int tx = x + 12, ty = y + 10;
        line(ctx, "FarmBot", tx, ty, 0xFF55FF55);
        line(ctx, "Stan: " + (FarmBot.running ? "działa (" + FarmBot.mode + ")" : "zatrzymany"), tx, ty + 16, 0xFFFFFFFF);
        line(ctx, String.format("Czas pracy: %02d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60), tx, ty + 30, 0xFFFFFFFF);
        line(ctx, "Zniszczone (zebrane): " + FarmBot.harvested, tx, ty + 44, 0xFFFFFFFF);
        line(ctx, "Zasadzone: " + FarmBot.planted, tx, ty + 58, 0xFFFFFFFF);
        line(ctx, "Odłożenia do skrzyni: " + FarmBot.deposits, tx, ty + 72, 0xFFFFFFFF);
        line(ctx, String.format(Locale.US, "Zarobek: %.2f$  (%.2f$ / szt.)", money, FarmBot.PRICE), tx, ty + 90, 0xFFFFD84A);
        line(ctx, String.format(Locale.US, "Zarobek na godzinę: %.2f$", perHour), tx, ty + 104, 0xFFFFD84A);
        line(ctx, "Bot jest wstrzymany, gdy to okno jest otwarte.", tx, ty + 124, 0xFF999999);
    }

    private void line(DrawContext ctx, String s, int x, int y, int color) {
        ctx.drawTextWithShadow(this.textRenderer, Text.literal(s), x, y, color);
    }
}
