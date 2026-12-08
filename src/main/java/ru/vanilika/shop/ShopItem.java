package ru.vanilika.shop;

import org.bukkit.Material;

/** Товар: цена покупки и продажи (0 = нельзя). */
record ShopItem(Material material, double buy, double sell) {}
