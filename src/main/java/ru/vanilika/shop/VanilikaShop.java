package ru.vanilika.shop;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.Locale;

public final class VanilikaShop extends JavaPlugin {
    static final String BRAND = "<gradient:#ffd86f:#ff7eb3><bold>Vanilika</bold></gradient>";
    static final String ADMIN = "vanilikashop.admin";

    private Market market;
    private ShopMenu menu;
    private Economy economy;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!new File(getDataFolder(), "shop.yml").exists()) saveResource("shop.yml", false);
        try {
            market = new Market(this);
        } catch (Exception e) {
            // повреждённый файл оборота не затираем: выключаемся
            getLogger().severe("market.yml не читается, плагин выключен: " + e.getMessage());
            market = null;
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        menu = new ShopMenu(this, market);
        getServer().getPluginManager().registerEvents(menu, this);

        ShopCommand command = new ShopCommand(this, market, menu);
        for (String name : new String[]{"shop", "sell", "worth"}) {
            if (getCommand(name) == null) continue;
            getCommand(name).setExecutor(command);
            getCommand(name).setTabCompleter(command);
        }
        getServer().getScheduler().runTaskTimer(this, market::saveIfDirty, 2400L, 2400L);
        getLogger().info("VanilikaShop: товаров " + market.itemCount() + ", категорий " + market.categories.size());
    }

    @Override
    public void onDisable() {
        if (menu != null) menu.shutdown();
        if (market != null) market.save(true);
    }

    Economy economy() {
        if (economy == null) {
            RegisteredServiceProvider<Economy> provider = getServer().getServicesManager().getRegistration(Economy.class);
            if (provider != null) economy = provider.getProvider();
        }
        return economy;
    }

    static Component mm(String text) {
        return MiniMessage.miniMessage().deserialize(text);
    }

    static void send(CommandSender to, String text) {
        to.sendMessage(mm(BRAND + " <dark_gray>»</dark_gray> <gray>" + text));
    }

    /** 1234567 -> "1 234 567", мелкие суммы с одним знаком. */
    static String fmt(double value) {
        if (value < 100 && value != Math.rint(value)) return String.format(Locale.US, "%.1f", value);
        return String.format(Locale.US, "%,d", Math.round(value)).replace(',', ' ');
    }
}
