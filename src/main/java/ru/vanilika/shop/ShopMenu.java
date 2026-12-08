package ru.vanilika.shop;

import net.kyori.adventure.text.Component;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.*;

/** Красивые меню магазина: главная, категория, выбор количества. */
final class ShopMenu implements Listener {
    private enum Kind { MAIN, CATEGORY, AMOUNT }

    private static final int[] CATEGORY_SLOTS = {10, 12, 14, 16, 19, 21, 23, 25, 29, 31, 33, 28, 30, 32, 34};
    private static final int[] ITEM_SLOTS = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34, 37, 38, 39, 40, 41, 42, 43};
    private static final int[] AMOUNTS = {1, 8, 16, 32, 64};

    private static final class Holder implements InventoryHolder {
        final Kind kind;
        Category category;
        int page;
        Material material;
        Inventory inventory;

        Holder(Kind kind) {
            this.kind = kind;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final VanilikaShop plugin;
    private final Market market;
    private final Map<UUID, Long> sellAllPending = new HashMap<>();

    ShopMenu(VanilikaShop plugin, Market market) {
        this.plugin = plugin;
        this.market = market;
    }

    void shutdown() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof Holder) player.closeInventory();
        }
    }

    // ---------- предметы-значки ----------

    private static ItemStack icon(Material material, String name, List<String> lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(VanilikaShop.mm("<!italic>" + name));
        List<Component> lines = new ArrayList<>();
        for (String line : lore) lines.add(VanilikaShop.mm("<!italic>" + line));
        meta.lore(lines);
        meta.addItemFlags(org.bukkit.inventory.ItemFlag.values());
        stack.setItemMeta(meta);
        return stack;
    }

    private static ItemStack filler() {
        return icon(Material.BLACK_STAINED_GLASS_PANE, "<gray> ", List.of());
    }

    private String balance(Player player) {
        Economy economy = plugin.economy();
        return economy == null ? "—" : VanilikaShop.fmt(economy.getBalance(player));
    }

    private ItemStack balanceIcon(Player player) {
        return icon(Material.GOLD_INGOT, "<gold><bold>Ваш баланс", List.of("<yellow>" + balance(player) + " <gray>монет"));
    }

    private ItemStack eventIcon(boolean sale) {
        Material material = sale ? market.saleItem() : market.demandItem();
        if (material == null) {
            return icon(Material.BARRIER, sale ? "<gray>Скидки сегодня нет" : "<gray>Повышенного спроса сегодня нет", List.of());
        }
        List<String> lore = new ArrayList<>();
        lore.add("<white>" + Market.name(material));
        if (sale) {
            lore.add("<gray>Покупка со скидкой <green>-" + Math.round(plugin.getConfig().getDouble("events.sale-discount", 0.2) * 100) + "%");
        } else {
            lore.add("<gray>Скупается дороже на <green>+" + Math.round(plugin.getConfig().getDouble("events.demand-bonus", 0.25) * 100) + "%");
        }
        lore.add("<dark_gray>Меняется каждый день");
        ItemStack stack = icon(material, sale ? "<gradient:#7cffb2:#2fd37a><bold>Скидка дня</bold></gradient>"
                : "<gradient:#ffd86f:#ff9f43><bold>Спрос дня</bold></gradient>", lore);
        return stack;
    }

    private ItemStack sellAllIcon(Player player) {
        Market.SellAll quote = market.quoteAll(player);
        List<String> lore = new ArrayList<>();
        if (quote.items() == 0) {
            lore.add("<gray>В инвентаре нечего продавать.");
        } else {
            lore.add("<gray>Предметов: <white>" + quote.items());
            lore.add("<gray>Выручка: <gold>" + VanilikaShop.fmt(quote.total()) + "</gold> монет");
            lore.add("");
            lore.add("<yellow>Нажмите дважды, чтобы продать");
            lore.add("<dark_gray>Именные и зачарованные не берём");
        }
        return icon(Material.HOPPER, "<gradient:#ff9f43:#ff5e62><bold>Продать всё</bold></gradient>", lore);
    }

    private ItemStack goodsIcon(Player player, ShopItem item) {
        Material material = item.material();
        List<String> lore = new ArrayList<>();
        double buy = market.quoteBuy(material, 1);
        double sell = market.quoteSell(material, 1);
        lore.add(buy >= 0 ? "<gray>Купить: <gold>" + VanilikaShop.fmt(buy) + "</gold>" : "<gray>Купить: <red>нельзя");
        lore.add(sell >= 0 ? "<gray>Продать: <green>" + VanilikaShop.fmt(sell) + "</green>" : "<gray>Продать: <red>нельзя");
        double change = (market.trend(material) - 1) * 100;
        if (Math.abs(change) >= 1) {
            lore.add("<gray>Цена сейчас: " + (change > 0 ? "<red>▲ +" : "<green>▼ ") + Math.round(change) + "%");
        }
        if (material == market.saleItem()) lore.add("<green>★ Скидка дня");
        if (material == market.demandItem()) lore.add("<gold>★ Спрос дня");
        int have = market.count(player, material);
        if (have > 0 && sell >= 0) lore.add("<gray>У вас: <white>" + have);
        lore.add("");
        if (buy >= 0) {
            lore.add("<yellow>ЛКМ <gray>купить 1  <dark_gray>|  <yellow>Shift+ЛКМ <gray>купить стак");
        }
        if (sell >= 0) {
            lore.add("<yellow>ПКМ <gray>продать 1  <dark_gray>|  <yellow>Shift+ПКМ <gray>продать всё");
        }
        lore.add("<yellow>Q <gray>выбрать количество");
        return icon(material, "<white>" + Market.name(material), lore);
    }

    // ---------- открытие ----------

    void openMain(Player player) {
        Holder holder = new Holder(Kind.MAIN);
        holder.inventory = Bukkit.createInventory(holder, 54, VanilikaShop.mm("<gradient:#ffd86f:#ff7eb3><bold>Магазин Vanilika</bold></gradient>"));
        fillMain(player, holder);
        player.openInventory(holder.inventory);
    }

    void openCategory(Player player, Category category, int page) {
        Holder holder = new Holder(Kind.CATEGORY);
        holder.category = category;
        holder.page = page;
        holder.inventory = Bukkit.createInventory(holder, 54, VanilikaShop.mm("<gradient:#ffd86f:#ff7eb3><bold>Vanilika</bold></gradient> <dark_gray>»</dark_gray> " + category.title()));
        fillCategory(player, holder);
        player.openInventory(holder.inventory);
    }

    private void openAmount(Player player, Category category, int page, Material material) {
        Holder holder = new Holder(Kind.AMOUNT);
        holder.category = category;
        holder.page = page;
        holder.material = material;
        holder.inventory = Bukkit.createInventory(holder, 27, VanilikaShop.mm("<gradient:#ffd86f:#ff7eb3><bold>Количество</bold></gradient>"));
        fillAmount(player, holder);
        player.openInventory(holder.inventory);
    }

    private void refresh(Player player, Holder holder) {
        switch (holder.kind) {
            case MAIN -> fillMain(player, holder);
            case CATEGORY -> fillCategory(player, holder);
            case AMOUNT -> fillAmount(player, holder);
        }
    }

    private void fillMain(Player player, Holder holder) {
        Inventory inv = holder.inventory;
        inv.clear();
        for (int i = 0; i < 54; i++) inv.setItem(i, filler());
        inv.setItem(4, balanceIcon(player));
        int index = 0;
        for (Category category : market.categories.values()) {
            if (index >= CATEGORY_SLOTS.length) break;
            List<String> lore = new ArrayList<>();
            for (String line : category.description) lore.add("<gray>" + line);
            lore.add("");
            lore.add("<gray>Товаров: <white>" + category.items.size());
            lore.add("<yellow>Нажмите, чтобы открыть");
            inv.setItem(CATEGORY_SLOTS[index++], icon(category.icon, category.title(), lore));
        }
        inv.setItem(47, eventIcon(true));
        inv.setItem(49, sellAllIcon(player));
        inv.setItem(51, eventIcon(false));
    }

    private int pages(Category category) {
        return Math.max(1, (category.items.size() + ITEM_SLOTS.length - 1) / ITEM_SLOTS.length);
    }

    private void fillCategory(Player player, Holder holder) {
        Inventory inv = holder.inventory;
        Category category = holder.category;
        holder.page = Math.max(0, Math.min(holder.page, pages(category) - 1));
        inv.clear();
        for (int i = 0; i < 54; i++) inv.setItem(i, filler());
        inv.setItem(4, balanceIcon(player));
        int from = holder.page * ITEM_SLOTS.length;
        for (int i = 0; i < ITEM_SLOTS.length && from + i < category.items.size(); i++) {
            inv.setItem(ITEM_SLOTS[i], goodsIcon(player, category.items.get(from + i)));
        }
        inv.setItem(45, icon(Material.ARROW, "<yellow>← В главное меню", List.of()));
        if (holder.page > 0) inv.setItem(48, icon(Material.SPECTRAL_ARROW, "<yellow>← Назад", List.of()));
        inv.setItem(49, icon(Material.PAPER, "<white>Страница " + (holder.page + 1) + " из " + pages(category), List.of()));
        if (holder.page < pages(category) - 1) inv.setItem(50, icon(Material.SPECTRAL_ARROW, "<yellow>Вперёд →", List.of()));
        inv.setItem(53, sellAllIcon(player));
    }

    private void fillAmount(Player player, Holder holder) {
        Inventory inv = holder.inventory;
        Material material = holder.material;
        inv.clear();
        for (int i = 0; i < 27; i++) inv.setItem(i, filler());
        ShopItem item = market.item(material);
        if (item == null) return;
        inv.setItem(4, goodsIcon(player, item));
        for (int i = 0; i < AMOUNTS.length; i++) {
            int n = AMOUNTS[i];
            double buy = market.quoteBuy(material, n);
            if (buy >= 0) {
                inv.setItem(10 + i, withAmount(icon(Material.LIME_STAINED_GLASS_PANE, "<green>Купить " + n,
                        List.of("<gray>Цена: <gold>" + VanilikaShop.fmt(buy))), n));
            }
            double sell = market.quoteSell(material, n);
            if (sell >= 0) {
                inv.setItem(19 + i, withAmount(icon(Material.RED_STAINED_GLASS_PANE, "<red>Продать " + n,
                        List.of("<gray>Выручка: <gold>" + VanilikaShop.fmt(sell))), n));
            }
        }
        if (market.quoteSell(material, 1) >= 0) {
            inv.setItem(24, icon(Material.HOPPER, "<red>Продать всё", List.of("<gray>У вас: <white>" + market.count(player, material))));
        }
        inv.setItem(22, icon(Material.ARROW, "<yellow>← К товарам", List.of()));
    }

    private static ItemStack withAmount(ItemStack stack, int amount) {
        stack.setAmount(Math.max(1, Math.min(64, amount)));
        return stack;
    }

    // ---------- клики ----------

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) event.setCancelled(true);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Holder holder)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (event.getClickedInventory() == null || event.getClickedInventory() != event.getView().getTopInventory()) return;
        int slot = event.getSlot();
        ClickType click = event.getClick();
        switch (holder.kind) {
            case MAIN -> clickMain(player, holder, slot);
            case CATEGORY -> clickCategory(player, holder, slot, click);
            case AMOUNT -> clickAmount(player, holder, slot);
        }
    }

    private void clickMain(Player player, Holder holder, int slot) {
        if (slot == 49) {
            sellAll(player, holder);
            return;
        }
        for (int i = 0; i < CATEGORY_SLOTS.length; i++) {
            if (CATEGORY_SLOTS[i] != slot) continue;
            List<Category> list = new ArrayList<>(market.categories.values());
            if (i < list.size()) {
                Category category = list.get(i);
                Bukkit.getScheduler().runTask(plugin, () -> openCategory(player, category, 0));
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.2f);
            }
            return;
        }
    }

    private void clickCategory(Player player, Holder holder, int slot, ClickType click) {
        Category category = holder.category;
        switch (slot) {
            case 45 -> {
                Bukkit.getScheduler().runTask(plugin, () -> openMain(player));
                return;
            }
            case 48 -> {
                if (holder.page > 0) {
                    holder.page--;
                    fillCategory(player, holder);
                }
                return;
            }
            case 50 -> {
                if (holder.page < pages(category) - 1) {
                    holder.page++;
                    fillCategory(player, holder);
                }
                return;
            }
            case 53 -> {
                sellAll(player, holder);
                return;
            }
            default -> { }
        }
        int index = -1;
        for (int i = 0; i < ITEM_SLOTS.length; i++) if (ITEM_SLOTS[i] == slot) index = i;
        if (index < 0) return;
        int pos = holder.page * ITEM_SLOTS.length + index;
        if (pos >= category.items.size()) return;
        Material material = category.items.get(pos).material();
        switch (click) {
            case LEFT -> report(player, market.buy(player, material, 1));
            case SHIFT_LEFT -> report(player, market.buy(player, material, material.getMaxStackSize()));
            case RIGHT -> report(player, market.sell(player, material, 1));
            case SHIFT_RIGHT -> report(player, market.sell(player, material, 0));
            case DROP, CONTROL_DROP -> {
                int page = holder.page;
                Bukkit.getScheduler().runTask(plugin, () -> openAmount(player, category, page, material));
                return;
            }
            default -> { return; }
        }
        fillCategory(player, holder);
    }

    private void clickAmount(Player player, Holder holder, int slot) {
        Material material = holder.material;
        if (slot == 22) {
            Category category = holder.category;
            int page = holder.page;
            Bukkit.getScheduler().runTask(plugin, () -> openCategory(player, category, page));
            return;
        }
        if (slot == 24) {
            report(player, market.sell(player, material, 0));
        } else if (slot >= 10 && slot < 10 + AMOUNTS.length) {
            report(player, market.buy(player, material, AMOUNTS[slot - 10]));
        } else if (slot >= 19 && slot < 19 + AMOUNTS.length) {
            report(player, market.sell(player, material, AMOUNTS[slot - 19]));
        } else {
            return;
        }
        fillAmount(player, holder);
    }

    private void sellAll(Player player, Holder holder) {
        long now = System.currentTimeMillis();
        Long first = sellAllPending.get(player.getUniqueId());
        if (first == null || now - first > 10_000) {
            if (market.quoteAll(player).items() == 0) {
                report(player, new Market.Result(false, "<red>Нечего продавать."));
                return;
            }
            sellAllPending.put(player.getUniqueId(), now);
            player.sendActionBar(VanilikaShop.mm("<yellow>Нажмите ещё раз, чтобы продать всё"));
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.0f);
            return;
        }
        sellAllPending.remove(player.getUniqueId());
        report(player, market.sellAll(player));
        refresh(player, holder);
    }

    private void report(Player player, Market.Result result) {
        player.sendActionBar(VanilikaShop.mm(result.message()));
        player.playSound(player.getLocation(), result.ok() ? Sound.ENTITY_EXPERIENCE_ORB_PICKUP : Sound.ENTITY_VILLAGER_NO,
                0.7f, result.ok() ? 1.3f : 1.0f);
    }
}
