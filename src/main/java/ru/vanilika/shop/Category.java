package ru.vanilika.shop;

import org.bukkit.Material;

import java.util.ArrayList;
import java.util.List;

/** Раздел магазина из shop.yml. */
final class Category {
    final String id;
    final String name;
    final String color;
    final Material icon;
    final List<String> description;
    final List<ShopItem> items = new ArrayList<>();

    Category(String id, String name, String color, Material icon, List<String> description) {
        this.id = id;
        this.name = name;
        this.color = color;
        this.icon = icon;
        this.description = description;
    }

    String title() {
        return "<color:" + color + ">" + name + "</color>";
    }
}
