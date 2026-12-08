package ru.vanilika.shop;

import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.*;

final class ShopCommand implements TabExecutor {
    private final VanilikaShop plugin;
    private final Market market;
    private final ShopMenu menu;
    private final Map<UUID, Long> pending = new HashMap<>();

    ShopCommand(VanilikaShop plugin, Market market, ShopMenu menu) {
        this.plugin = plugin;
        this.market = market;
        this.menu = menu;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        switch (command.getName().toLowerCase(Locale.ROOT)) {
            case "sell" -> sell(sender, args);
            case "worth" -> worth(sender);
            default -> shop(sender, args);
        }
        return true;
    }

    private void shop(CommandSender sender, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission(VanilikaShop.ADMIN)) {
                VanilikaShop.send(sender, "<red>Нет прав.");
                return;
            }
            plugin.reloadConfig();
            market.reload();
            VanilikaShop.send(sender, "<green>Настройки и цены перезагружены. Товаров: <white>" + market.itemCount());
            return;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("setprice")) {
            setPrice(sender, args);
            return;
        }
        if (!(sender instanceof Player player)) {
            VanilikaShop.send(sender, "Команда только для игроков.");
            return;
        }
        if (!player.hasPermission("vanilikashop.use")) {
            VanilikaShop.send(player, "<red>Нет прав.");
            return;
        }
        if (args.length > 0) {
            Category category = market.find(args[0]);
            if (category != null) {
                menu.openCategory(player, category, 0);
                return;
            }
        }
        menu.openMain(player);
    }

    private void setPrice(CommandSender sender, String[] args) {
        if (!sender.hasPermission(VanilikaShop.ADMIN)) {
            VanilikaShop.send(sender, "<red>Нет прав.");
            return;
        }
        if (args.length < 4) {
            VanilikaShop.send(sender, "<yellow>/shop setprice <предмет> <покупка> <продажа> [категория] <gray>(0 и 0 - убрать товар)");
            return;
        }
        Material material = Material.matchMaterial(args[1]);
        if (material == null || !material.isItem()) {
            VanilikaShop.send(sender, "<red>Нет такого предмета.");
            return;
        }
        double buy;
        double sell;
        try {
            buy = Double.parseDouble(args[2]);
            sell = Double.parseDouble(args[3]);
        } catch (NumberFormatException e) {
            VanilikaShop.send(sender, "<red>Цены должны быть числами.");
            return;
        }
        if (buy < 0 || sell < 0 || Double.isNaN(buy) || Double.isNaN(sell) || Double.isInfinite(buy) || Double.isInfinite(sell)) {
            VanilikaShop.send(sender, "<red>Цены не могут быть отрицательными.");
            return;
        }
        String error = market.setPrice(material, buy, sell, args.length > 4 ? args[4] : null);
        if (error != null) {
            VanilikaShop.send(sender, "<red>" + error);
            return;
        }
        VanilikaShop.send(sender, "<green>Цена <white>" + material.name() + "</white> изменена: покупка <gold>" + VanilikaShop.fmt(buy)
                + "</gold>, продажа <gold>" + VanilikaShop.fmt(sell) + "</gold>.");
    }

    private void sell(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            VanilikaShop.send(sender, "Команда только для игроков.");
            return;
        }
        if (!player.hasPermission("vanilikashop.use")) {
            VanilikaShop.send(player, "<red>Нет прав.");
            return;
        }
        String mode = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "";
        if (mode.equals("hand") || mode.equals("рука")) {
            Market.Result result = market.sellHand(player);
            VanilikaShop.send(player, result.message());
        } else if (mode.equals("all") || mode.equals("все") || mode.equals("всё")) {
            long seconds = plugin.getConfig().getLong("sell-all-confirm-seconds", 30);
            boolean confirm = args.length > 1 && args[1].equalsIgnoreCase("confirm");
            Long first = pending.get(player.getUniqueId());
            if (confirm && first != null && System.currentTimeMillis() - first <= seconds * 1000) {
                pending.remove(player.getUniqueId());
                VanilikaShop.send(player, market.sellAll(player).message());
                return;
            }
            Market.SellAll quote = market.quoteAll(player);
            if (quote.items() == 0) {
                VanilikaShop.send(player, "<red>Нечего продавать.");
                return;
            }
            pending.put(player.getUniqueId(), System.currentTimeMillis());
            VanilikaShop.send(player, "Будет продано предметов: <white>" + quote.items() + "</white>, выручка <gold>"
                    + VanilikaShop.fmt(quote.total()) + "</gold>. <click:run_command:'/sell all confirm'><green><underlined>[Подтвердить]</underlined></green></click>");
        } else {
            VanilikaShop.send(player, "<yellow>/sell hand <gray>- продать предметы из руки");
            VanilikaShop.send(player, "<yellow>/sell all <gray>- продать всё подходящее из инвентаря");
        }
    }

    private void worth(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            VanilikaShop.send(sender, "Команда только для игроков.");
            return;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        Material material = hand.getType();
        if (material.isAir()) {
            VanilikaShop.send(player, "<red>Возьмите предмет в руку.");
            return;
        }
        double buy = market.quoteBuy(material, 1);
        double sell = market.quoteSell(material, 1);
        if (buy < 0 && sell < 0) {
            VanilikaShop.send(player, "<red>Этот предмет не торгуется.");
            return;
        }
        VanilikaShop.send(player, "<white>" + Market.name(material) + "</white>: покупка "
                + (buy >= 0 ? "<gold>" + VanilikaShop.fmt(buy) : "<red>нельзя") + "</gold>, продажа "
                + (sell >= 0 ? "<gold>" + VanilikaShop.fmt(sell) : "<red>нельзя") + "</gold>"
                + (hand.getAmount() > 1 && sell >= 0 ? " <gray>(вся пачка: <gold>" + VanilikaShop.fmt(market.quoteSell(material, hand.getAmount())) + "</gold>)" : ""));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        List<String> out = new ArrayList<>();
        String name = command.getName().toLowerCase(Locale.ROOT);
        String last = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        if (name.equals("sell")) {
            if (args.length == 1) out.addAll(List.of("hand", "all"));
        } else if (name.equals("shop")) {
            boolean admin = sender.hasPermission(VanilikaShop.ADMIN);
            if (args.length == 1) {
                out.addAll(market.categories.keySet());
                if (admin) out.addAll(List.of("reload", "setprice"));
            } else if (admin && args[0].equalsIgnoreCase("setprice")) {
                if (args.length == 2) {
                    for (Material material : Material.values()) if (material.isItem() && !material.name().startsWith("LEGACY_")) out.add(material.name().toLowerCase(Locale.ROOT));
                } else if (args.length == 5) {
                    out.addAll(market.categories.keySet());
                }
            }
        }
        out.removeIf(s -> !s.toLowerCase(Locale.ROOT).startsWith(last));
        return out.size() > 60 ? out.subList(0, 60) : out;
    }
}
