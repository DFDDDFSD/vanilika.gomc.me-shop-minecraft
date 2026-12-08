package ru.vanilika.shop;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/** Каталог, цены, события дня и сами сделки. */
final class Market {
    record Flow(double d, long t) {}

    record Result(boolean ok, String message) {}

    record SellAll(double total, int items, Map<Material, Integer> counts) {}

    private final VanilikaShop plugin;
    private final File flowFile;
    private final File priceFile;
    private final Object writeLock = new Object();
    final Map<String, Category> categories = new LinkedHashMap<>();
    private final Map<Material, ShopItem> items = new HashMap<>();
    private final Map<Material, Category> owner = new HashMap<>();
    private final Map<Material, Flow> flows = new HashMap<>();
    private boolean dirty;
    private long cachedDay = Long.MIN_VALUE;
    private Material sale;
    private Material demand;

    Market(VanilikaShop plugin) throws IOException, InvalidConfigurationException {
        this.plugin = plugin;
        this.flowFile = new File(plugin.getDataFolder(), "market.yml");
        this.priceFile = new File(plugin.getDataFolder(), "prices.yml");
        reload();
        if (flowFile.exists()) {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.load(flowFile);
            ConfigurationSection section = yaml.getConfigurationSection("flows");
            if (section != null) {
                for (String key : section.getKeys(false)) {
                    Material material = Material.matchMaterial(key);
                    if (material != null) flows.put(material, new Flow(section.getDouble(key + ".d"), section.getLong(key + ".t")));
                }
            }
        }
    }

    private FileConfiguration cfg() {
        return plugin.getConfig();
    }

    int itemCount() {
        return items.size();
    }

    // ---------- каталог ----------

    void reload() {
        categories.clear();
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), "shop.yml"));
        ConfigurationSection root = yaml.getConfigurationSection("categories");
        List<String> unknown = new ArrayList<>();
        if (root != null) {
            for (String id : root.getKeys(false)) {
                ConfigurationSection s = root.getConfigurationSection(id);
                if (s == null) continue;
                Material icon = Material.matchMaterial(s.getString("icon", "CHEST"));
                Category category = new Category(id.toLowerCase(Locale.ROOT), s.getString("name", id), s.getString("color", "#ffffff"),
                        icon == null ? Material.CHEST : icon, s.getStringList("description"));
                ConfigurationSection list = s.getConfigurationSection("items");
                if (list != null) {
                    for (String key : list.getKeys(false)) {
                        Material material = Material.matchMaterial(key);
                        List<Double> price = list.getDoubleList(key);
                        if (material == null || !material.isItem() || price.size() < 2) {
                            unknown.add(key);
                            continue;
                        }
                        category.items.add(new ShopItem(material, Math.max(0, price.get(0)), Math.max(0, price.get(1))));
                    }
                }
                categories.put(category.id, category);
            }
        }
        applyOverrides();
        items.clear();
        owner.clear();
        for (Category category : categories.values()) {
            category.items.removeIf(item -> items.containsKey(item.material()));
            for (ShopItem item : category.items) {
                items.put(item.material(), item);
                owner.put(item.material(), category);
            }
        }
        cachedDay = Long.MIN_VALUE;
        if (!unknown.isEmpty()) plugin.getLogger().warning("Не найдены в этой версии игры и пропущены: " + String.join(", ", unknown));
    }

    /** Цены, изменённые командой /shop setprice, лежат отдельно и перекрывают shop.yml. */
    private void applyOverrides() {
        if (!priceFile.exists()) return;
        ConfigurationSection prices = YamlConfiguration.loadConfiguration(priceFile).getConfigurationSection("prices");
        if (prices == null) return;
        for (String id : prices.getKeys(false)) {
            Category category = categories.get(id);
            ConfigurationSection section = prices.getConfigurationSection(id);
            if (category == null || section == null) continue;
            for (String key : section.getKeys(false)) {
                Material material = Material.matchMaterial(key);
                List<Double> price = section.getDoubleList(key);
                if (material == null || price.size() < 2) continue;
                category.items.removeIf(item -> item.material() == material);
                if (price.get(0) > 0 || price.get(1) > 0) {
                    category.items.add(new ShopItem(material, Math.max(0, price.get(0)), Math.max(0, price.get(1))));
                }
            }
        }
    }

    Category categoryOf(Material material) {
        return owner.get(material);
    }

    ShopItem item(Material material) {
        return items.get(material);
    }

    Category find(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        Category category = categories.get(lower);
        if (category != null) return category;
        for (Category other : categories.values()) if (other.name.equalsIgnoreCase(text)) return other;
        return null;
    }

    /** Возвращает ошибку или null. Нулевые обе цены прячут товар. */
    String setPrice(Material material, double buy, double sell, String categoryId) {
        Category category = categoryOf(material);
        if (categoryId != null) {
            Category wanted = find(categoryId);
            if (wanted == null) return "Нет такой категории.";
            if (category != null && category != wanted) return "Этот товар уже в категории «" + category.name + "».";
            category = wanted;
        }
        if (category == null) return "Этого товара нет в магазине: добавьте категорию в конце команды.";
        YamlConfiguration yaml = priceFile.exists() ? YamlConfiguration.loadConfiguration(priceFile) : new YamlConfiguration();
        yaml.set("prices." + category.id + "." + material.name(), List.of(buy, sell));
        try {
            Files.writeString(priceFile.toPath(), yaml.saveToString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "Не удалось сохранить prices.yml.";
        }
        reload();
        return null;
    }

    // ---------- цены ----------

    private double buyBase(ShopItem item) {
        return item.buy() * cfg().getDouble("buy-multiplier", 1.0);
    }

    private double sellBase(ShopItem item) {
        return item.sell() * cfg().getDouble("sell-multiplier", 1.0);
    }

    private double scale() {
        return Math.max(1, cfg().getDouble("dynamic.flow-scale", 500000));
    }

    private double currentFlow(Material material) {
        Flow flow = flows.get(material);
        if (flow == null) return 0;
        double hours = (System.currentTimeMillis() - flow.t()) / 3_600_000.0;
        return flow.d() * Math.pow(0.5, hours / Math.max(0.1, cfg().getDouble("dynamic.half-life-hours", 6)));
    }

    private double factor(double flow) {
        double lo = cfg().getDouble("dynamic.min-factor", 0.6);
        double hi = cfg().getDouble("dynamic.max-factor", 1.4);
        return Math.max(lo, Math.min(hi, 1 - flow / scale()));
    }

    /** Текущий множитель цены товара (1 = обычная). */
    double trend(Material material) {
        return cfg().getBoolean("dynamic.enabled", true) ? factor(currentFlow(material)) : 1;
    }

    /** Средний множитель за всю сделку: чем больше партия, тем сильнее она двигает цену. */
    private double average(Material material, double delta) {
        if (!cfg().getBoolean("dynamic.enabled", true)) return 1;
        double start = currentFlow(material);
        return (factor(start) + factor(start + delta)) / 2;
    }

    private void applyFlow(Material material, double delta) {
        double limit = scale() * 2;
        double value = Math.max(-limit, Math.min(limit, currentFlow(material) + delta));
        flows.put(material, new Flow(value, System.currentTimeMillis()));
        dirty = true;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    /** Цена покупки партии, -1 если купить нельзя. */
    double quoteBuy(Material material, int amount) {
        ShopItem item = items.get(material);
        if (item == null || item.buy() <= 0) return -1;
        double base = buyBase(item);
        double discount = material == saleItem() ? 1 - cfg().getDouble("events.sale-discount", 0.20) : 1;
        return round2(base * discount * average(material, -base * amount) * amount);
    }

    /** Цена продажи партии, -1 если продать нельзя. */
    double quoteSell(Material material, int amount) {
        ShopItem item = items.get(material);
        if (item == null || item.sell() <= 0) return -1;
        double base = sellBase(item);
        double bonus = material == demandItem() ? 1 + cfg().getDouble("events.demand-bonus", 0.25) : 1;
        double total = base * bonus * average(material, base * amount) * amount;
        // продавать всегда выгоднее покупки на 10%+, чтобы нельзя было заработать на разнице
        if (item.buy() > 0) total = Math.min(total, quoteBuy(material, 1) * 0.9 * amount);
        return round2(total);
    }

    // ---------- события дня ----------

    private long today() {
        ZoneId zone;
        try {
            zone = ZoneId.of(cfg().getString("timezone", "Europe/Moscow"));
        } catch (RuntimeException e) {
            zone = ZoneId.systemDefault();
        }
        return LocalDate.now(zone).toEpochDay();
    }

    private void refreshEvents() {
        long day = today();
        if (day == cachedDay) return;
        cachedDay = day;
        sale = null;
        demand = null;
        if (!cfg().getBoolean("events.enabled", true)) return;
        double min = cfg().getDouble("events.min-price", 60);
        List<Material> buyable = new ArrayList<>();
        List<Material> sellable = new ArrayList<>();
        for (ShopItem item : items.values()) {
            if (item.buy() >= min) buyable.add(item.material());
            if (item.sell() >= min * 0.25) sellable.add(item.material());
        }
        buyable.sort(Comparator.comparing(Enum::name));
        sellable.sort(Comparator.comparing(Enum::name));
        if (!buyable.isEmpty()) sale = buyable.get(new Random(day * 31 + 0xA1L).nextInt(buyable.size()));
        sellable.remove(sale);
        if (!sellable.isEmpty()) demand = sellable.get(new Random(day * 31 + 0xB2L).nextInt(sellable.size()));
    }

    Material saleItem() {
        refreshEvents();
        return sale;
    }

    Material demandItem() {
        refreshEvents();
        return demand;
    }

    // ---------- инвентарь ----------

    static String name(Material material) {
        return "<lang:" + material.translationKey() + ">";
    }

    /** Сколько штук поместится в инвентарь игрока. */
    int capacity(Player player, Material material) {
        PlayerInventory inventory = player.getInventory();
        int max = material.getMaxStackSize();
        int space = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack == null || stack.getType().isAir()) space += max;
            else if (stack.getType() == material && !stack.hasItemMeta() && stack.getAmount() < max) space += max - stack.getAmount();
        }
        return space;
    }

    /** Только обычные предметы: без названия, чар и износа. */
    int count(Player player, Material material) {
        PlayerInventory inventory = player.getInventory();
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack != null && stack.getType() == material && !stack.hasItemMeta()) total += stack.getAmount();
        }
        return total;
    }

    private void take(Player player, Material material, int amount) {
        PlayerInventory inventory = player.getInventory();
        int left = amount;
        for (int i = 0; i < 36 && left > 0; i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack == null || stack.getType() != material || stack.hasItemMeta()) continue;
            int removed = Math.min(left, stack.getAmount());
            left -= removed;
            if (removed == stack.getAmount()) {
                inventory.setItem(i, null);
            } else {
                stack.setAmount(stack.getAmount() - removed);
                inventory.setItem(i, stack);
            }
        }
    }

    /** Кладёт предметы и возвращает, сколько реально поместилось. */
    private int give(Player player, Material material, int amount) {
        int left = amount;
        int given = 0;
        while (left > 0) {
            int part = Math.min(left, material.getMaxStackSize());
            int rest = player.getInventory().addItem(new ItemStack(material, part)).values().stream().mapToInt(ItemStack::getAmount).sum();
            given += part - rest;
            left -= part;
            if (rest > 0) break;
        }
        return given;
    }

    // ---------- сделки ----------

    private static Result fail(String text) {
        return new Result(false, text);
    }

    Result buy(Player player, Material material, int amount) {
        ShopItem item = items.get(material);
        if (item == null || item.buy() <= 0) return fail("<red>Этот товар нельзя купить.");
        Economy economy = plugin.economy();
        if (economy == null) return fail("<red>Экономика не подключена. Сообщите админу.");
        int space = capacity(player, material);
        if (space <= 0) return fail("<red>В инвентаре нет места.");
        int n = Math.min(amount, space);
        double total = quoteBuy(material, n);
        if (!economy.has(player, total)) {
            return fail("<red>Не хватает денег: нужно <gold>" + VanilikaShop.fmt(total) + "</gold><red>, у вас <gold>"
                    + VanilikaShop.fmt(economy.getBalance(player)) + "</gold><red>.");
        }
        if (!economy.withdrawPlayer(player, total).transactionSuccess()) return fail("<red>Платёж не прошёл.");
        int given = give(player, material, n);
        if (given < n) {
            // не всё влезло: возвращаем деньги за недодачу
            economy.depositPlayer(player, round2(total * (n - given) / n));
            total = round2(total * given / n);
        }
        if (given == 0) return fail("<red>В инвентаре нет места.");
        applyFlow(material, -buyBase(item) * given);
        return new Result(true, "<green>Куплено <white>" + given + " × " + name(material) + "</white> за <gold>"
                + VanilikaShop.fmt(total) + "</gold>." + (given < amount ? " <gray>(больше не поместилось)" : ""));
    }

    /** amount <= 0 - продать всё. */
    Result sell(Player player, Material material, int amount) {
        double earned = doSell(player, material, amount);
        if (earned == -2) return fail("<red>Экономика не подключена. Сообщите админу.");
        if (earned == -1) return fail("<red>Этот товар не покупается.");
        if (earned == 0) return fail("<red>У вас нет такого предмета (подойдут только обычные, без названия, чар и износа).");
        return new Result(true, "<green>Продано на <gold>" + VanilikaShop.fmt(earned) + "</gold> монет.");
    }

    /** Возвращает заработок, 0 - нечего продавать, -1 - не покупается, -2 - нет экономики. */
    private double doSell(Player player, Material material, int amount) {
        ShopItem item = items.get(material);
        if (item == null || item.sell() <= 0) return -1;
        Economy economy = plugin.economy();
        if (economy == null) return -2;
        int have = count(player, material);
        if (have <= 0) return 0;
        int n = amount <= 0 ? have : Math.min(amount, have);
        double total = quoteSell(material, n);
        if (total <= 0) return 0;
        take(player, material, n);
        if (!economy.depositPlayer(player, total).transactionSuccess()) {
            give(player, material, n);
            return 0;
        }
        applyFlow(material, sellBase(item) * n);
        return total;
    }

    Result sellHand(Player player) {
        ItemStack hand = player.getInventory().getItemInMainHand();
        Material material = hand.getType();
        ShopItem item = items.get(material);
        if (hand.getType().isAir()) return fail("<red>Возьмите предмет в руку.");
        if (item == null || item.sell() <= 0) return fail("<red>Этот предмет не покупается.");
        if (hand.hasItemMeta()) return fail("<red>Предмет с названием, чарами или износом продать нельзя.");
        Economy economy = plugin.economy();
        if (economy == null) return fail("<red>Экономика не подключена. Сообщите админу.");
        int n = hand.getAmount();
        double total = quoteSell(material, n);
        if (total <= 0) return fail("<red>Этот предмет не покупается.");
        player.getInventory().setItemInMainHand(null);
        if (!economy.depositPlayer(player, total).transactionSuccess()) {
            player.getInventory().setItemInMainHand(hand);
            return fail("<red>Платёж не прошёл.");
        }
        applyFlow(material, sellBase(item) * n);
        return new Result(true, "<green>Продано <white>" + n + " × " + name(material) + "</white> за <gold>" + VanilikaShop.fmt(total) + "</gold>.");
    }

    SellAll quoteAll(Player player) {
        Map<Material, Integer> counts = new LinkedHashMap<>();
        PlayerInventory inventory = player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack == null || stack.hasItemMeta()) continue;
            ShopItem item = items.get(stack.getType());
            if (item != null && item.sell() > 0) counts.merge(stack.getType(), stack.getAmount(), Integer::sum);
        }
        double total = 0;
        int pieces = 0;
        for (Map.Entry<Material, Integer> entry : counts.entrySet()) {
            total += Math.max(0, quoteSell(entry.getKey(), entry.getValue()));
            pieces += entry.getValue();
        }
        return new SellAll(round2(total), pieces, counts);
    }

    Result sellAll(Player player) {
        double total = 0;
        int kinds = 0;
        for (Material material : quoteAll(player).counts().keySet()) {
            double earned = doSell(player, material, 0);
            if (earned == -2) return fail("<red>Экономика не подключена. Сообщите админу.");
            if (earned > 0) {
                total += earned;
                kinds++;
            }
        }
        if (kinds == 0) return fail("<red>Нечего продавать.");
        return new Result(true, "<green>Продано видов предметов: <white>" + kinds + "</white>, получено <gold>" + VanilikaShop.fmt(total) + "</gold> монет.");
    }

    // ---------- сохранение ----------

    void saveIfDirty() {
        if (dirty) save(false);
    }

    void save(boolean sync) {
        YamlConfiguration yaml = new YamlConfiguration();
        flows.forEach((material, flow) -> {
            if (Math.abs(flow.d()) < 1) return;
            yaml.set("flows." + material.name() + ".d", flow.d());
            yaml.set("flows." + material.name() + ".t", flow.t());
        });
        String text = yaml.saveToString();
        dirty = false;
        if (sync) write(text);
        else Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> write(text));
    }

    private void write(String text) {
        synchronized (writeLock) {
            try {
                Files.createDirectories(flowFile.toPath().getParent());
                File temp = new File(plugin.getDataFolder(), "market.yml.tmp");
                Files.writeString(temp.toPath(), text, StandardCharsets.UTF_8);
                Files.move(temp.toPath(), flowFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                plugin.getLogger().severe("Не удалось сохранить market.yml: " + e.getMessage());
            }
        }
    }
}
