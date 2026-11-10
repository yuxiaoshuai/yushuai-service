package com.yushuai.yushuai_service.online.game.tank;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Detached immutable simulation view. The session projects protocol fields; it must not serialize this whole object. */
public final class TankSnapshot {
    public final int tick, remainingTicks;
    public final String rulesVersion, mapId, status;
    public final long seed;
    public final TankResult result;
    public final List<Tank> tanks;
    public final List<Bullet> bullets;
    public final List<Wall> walls;
    public final List<Integer> destroyedBricks;

    TankSnapshot(int tick, long seed, TankResult result, List<Tank> tanks, List<Bullet> bullets,
                 List<Wall> walls, List<Integer> destroyedBricks, TankRules rules) {
        this.tick = tick; this.seed = seed; this.result = result;
        remainingTicks = Math.max(0, rules.contract.durationTicks - tick);
        rulesVersion = rules.rulesVersion; mapId = rules.mapId; status = result == null ? "playing" : "finished";
        this.tanks = immutable(tanks); this.bullets = immutable(bullets); this.walls = immutable(walls); this.destroyedBricks = immutable(destroyedBricks);
    }
    private static <T> List<T> immutable(List<T> values) { return Collections.unmodifiableList(new ArrayList<>(values)); }

    public static final class Tank {
        public final String playerId, direction;
        public final int seat, x, y, width, height, hp;
        public final boolean alive;
        public final Integer lastFireTick;
        Tank(String playerId, int seat, int x, int y, int width, int height, String direction, int hp, Integer lastFireTick) {
            this.playerId = playerId; this.seat = seat; this.x = x; this.y = y; this.width = width; this.height = height;
            this.direction = direction; this.hp = hp; alive = hp > 0; this.lastFireTick = lastFireTick;
        }
    }
    public static final class Bullet {
        public final int bulletId, x, y, width, height, bornTick;
        public final String ownerPlayerId, direction;
        Bullet(int bulletId, String ownerPlayerId, int x, int y, int width, int height, String direction, int bornTick) {
            this.bulletId = bulletId; this.ownerPlayerId = ownerPlayerId; this.x = x; this.y = y; this.width = width; this.height = height;
            this.direction = direction; this.bornTick = bornTick;
        }
    }
    public static final class Wall {
        public final int tileId, x, y, width, height;
        public final Integer brickId;
        public final String type;
        Wall(int tileId, Integer brickId, String type, int x, int y, int width, int height) {
            this.tileId = tileId; this.brickId = brickId; this.type = type; this.x = x; this.y = y; this.width = width; this.height = height;
        }
    }
}
