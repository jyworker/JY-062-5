package com.ddz.common;

public class Spectator {
    private String id;
    private String name;
    private int lastStateVersion;

    public Spectator() {}

    public Spectator(String id, String name) {
        this.id = id;
        this.name = name;
        this.lastStateVersion = 0;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public int getLastStateVersion() { return lastStateVersion; }
    public void setLastStateVersion(int version) { this.lastStateVersion = version; }
}
