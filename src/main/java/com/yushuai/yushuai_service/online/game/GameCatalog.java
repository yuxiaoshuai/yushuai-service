package com.yushuai.yushuai_service.online.game;

/** Trusted lobby metadata; registering a game never loads its simulation or rendering code. */
public final class GameCatalog {
    private final Entry tank = new Entry("tank-battle", "坦克大战", 2, 4, "tank-v1", "arena-v1");

    public Entry find(String gameId) { return tank.id.equals(gameId) ? tank : null; }

    public static final class Entry {
        public final String id;
        public final String title;
        public final int minPlayers;
        public final int maxPlayers;
        public final String rulesVersion;
        public final String mapId;
        private Entry(String id, String title, int minPlayers, int maxPlayers, String rulesVersion, String mapId) {
            this.id = id; this.title = title; this.minPlayers = minPlayers; this.maxPlayers = maxPlayers;
            this.rulesVersion = rulesVersion; this.mapId = mapId;
        }
    }
}
