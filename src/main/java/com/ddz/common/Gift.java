package com.ddz.common;

public enum Gift {
    FLOWER("鲜花", 1, "🌸"),
    ROCKET("火箭", 100, "🚀"),
    DIAMOND("钻石", 50, "💎"),
    CROWN("皇冠", 200, "👑"),
    HEART("爱心", 10, "❤️");

    private final String name;
    private final int value;
    private final String icon;

    Gift(String name, int value, String icon) {
        this.name = name;
        this.value = value;
        this.icon = icon;
    }

    public String getName() { return name; }
    public int getValue() { return value; }
    public String getIcon() { return icon; }

    public static Gift fromName(String name) {
        for (Gift g : values()) {
            if (g.name().equalsIgnoreCase(name) || g.name.equals(name)) {
                return g;
            }
        }
        return null;
    }
}
