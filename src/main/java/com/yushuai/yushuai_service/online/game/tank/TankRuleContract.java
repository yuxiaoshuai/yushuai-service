package com.yushuai.yushuai_service.online.game.tank;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Small rule contract only: the JS and Java runtimes consume the same data, not the same engine. */
public final class TankRuleContract {
    private TankRuleContract() { }

    public static Rules loadDefaultRules() throws IOException {
        try (InputStream stream = TankRuleContract.class.getResourceAsStream("/online/contracts/tank-rules.v1.json")) {
            if (stream == null) throw new IOException("Missing tank-rules.v1.json");
            return readRules(stream);
        }
    }

    public static Rules readRules(InputStream stream) throws IOException {
        return parseRules(new ObjectMapper().readTree(stream));
    }

    public static Rules parseRules(JsonNode node) {
        require(node != null && node.isObject(), "Expected rule object");
        require(readInteger(node.path("schemaVersion")) == 1, "Unsupported schema version");
        require("tank-v1".equals(node.path("rulesVersion").asText()), "Unsupported rule version");
        require("arena-v1".equals(node.path("mapId").asText()), "Unsupported mapId");
        require("tank-battle".equals(node.path("gameId").asText()), "Unsupported gameId");
        int simulationHz = positive(node.path("simulationHz"));
        int durationTicks = positive(node.path("durationTicks"));
        positive(node.path("coordinates").path("unitsPerPixel"));
        for (String field : new String[]{"widthUnits", "heightUnits", "tileUnits"}) positive(node.path("world").path(field));
        for (String field : new String[]{"widthUnits", "heightUnits", "maxHp", "moveUnitsPerTick"}) positive(node.path("tank").path(field));
        for (String field : new String[]{"sizeUnits", "moveUnitsPerTick", "damage", "fireCooldownTicks"}) positive(node.path("projectile").path(field));
        int maxHp = readInteger(node.path("tank").path("maxHp"));
        JsonNode players = node.path("players");
        JsonNode walls = node.path("walls");
        require(simulationHz == 30 && durationTicks == 180 * simulationHz && maxHp == 3,
                "Rules conflict with the v1 game contract");
        require(readInteger(walls.path("brickHitPoints")) == 1 && walls.path("steelDestructible").isBoolean()
                && !walls.path("steelDestructible").booleanValue(), "Unsupported wall rules");
        require(readInteger(players.path("localHumans")) == 1 && readInteger(players.path("localMinBots")) == 1
                && readInteger(players.path("localMaxBots")) == 3 && readInteger(players.path("networkMinHumans")) == 2
                && readInteger(players.path("networkMaxHumans")) == 4 && readInteger(players.path("networkBots")) == 0,
                "Unsupported player counts");
        require(readInteger(node.path("limits").path("maxProjectiles")) == 64
                && readInteger(node.path("limits").path("maxDestructibleBricks")) == 256, "Unsupported game limits");
        return new Rules(durationTicks, maxHp, positive(node.path("tank").path("moveUnitsPerTick")),
                positive(node.path("projectile").path("fireCooldownTicks")), positive(node.path("projectile").path("damage")));
    }

    /** Match JS mathematical integers (including JSON 1.0) without Jackson's asInt() truncation. */
    public static int readInteger(JsonNode node) {
        require(node != null && node.isNumber(), "Expected 32-bit integer");
        double value = node.doubleValue();
        require(Double.isFinite(value) && Math.rint(value) == value
                && value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE, "Expected 32-bit integer");
        return (int) value;
    }

    private static int positive(JsonNode node) {
        int value = readInteger(node);
        require(value > 0, "Expected positive integer");
        return value;
    }

    /** Coordinates are integer units and time is whole simulation ticks, avoiding rounding drift. */
    public static MovementDelta movementDelta(Rules rules, String direction, int ticks) {
        require(ticks >= 0, "ticks must not be negative");
        long distance = (long) rules.moveUnitsPerTick * ticks;
        require(distance <= Integer.MAX_VALUE, "Movement overflow");
        int step = (int) distance;
        if ("none".equals(direction)) return new MovementDelta(0, 0);
        if ("up".equals(direction)) return new MovementDelta(0, -step);
        if ("right".equals(direction)) return new MovementDelta(step, 0);
        if ("down".equals(direction)) return new MovementDelta(0, step);
        if ("left".equals(direction)) return new MovementDelta(-step, 0);
        throw new IllegalArgumentException("Unsupported movement direction");
    }

    /** Null means no previous shot. A shot is allowed on the exact ending cooldown tick. */
    public static boolean canFire(Rules rules, int currentTick, Integer lastFireTick) {
        require(currentTick >= 0, "currentTick must not be negative");
        if (lastFireTick == null) return true;
        require(lastFireTick >= 0 && lastFireTick <= currentTick, "Invalid lastFireTick");
        return currentTick - lastFireTick >= rules.fireCooldownTicks;
    }

    public static WallHit resolveWallHit(String wall) {
        if ("empty".equals(wall)) return new WallHit(false, false);
        if ("brick".equals(wall)) return new WallHit(true, true);
        if ("steel".equals(wall)) return new WallHit(true, false);
        throw new IllegalArgumentException("Unsupported wall type");
    }

    public static int applyDamage(Rules rules, int hp, int damage) {
        require(hp >= 0 && hp <= rules.maxHp, "Invalid hp");
        require(damage >= 0, "damage must not be negative");
        return Math.max(0, hp - damage);
    }

    /** Call after all hits in the tick, so simultaneous elimination resolves to a draw. */
    public static Settlement settleMatch(Rules rules, List<PlayerLife> players, int elapsedTicks) {
        require(elapsedTicks >= 0, "elapsedTicks must not be negative");
        require(players != null && players.size() >= 2 && players.size() <= 4, "Expected 2 to 4 players");
        Set<String> ids = new HashSet<>();
        List<PlayerLife> alive = new ArrayList<>();
        for (PlayerLife player : players) {
            require(player != null && player.playerId != null && player.playerId.matches("[A-Za-z0-9_-]{1,64}")
                    && ids.add(player.playerId), "Invalid or duplicate playerId");
            require(player.hp >= 0 && player.hp <= rules.maxHp, "Invalid hp");
            if (player.hp > 0) alive.add(player);
        }
        if (alive.isEmpty()) return Settlement.finished("no_survivors", null);
        if (alive.size() == 1) return Settlement.finished("last_alive", alive.get(0).playerId);
        if (elapsedTicks >= rules.durationTicks) {
            int maxHp = -1;
            int leaders = 0;
            String winner = null;
            for (PlayerLife player : alive) {
                if (player.hp > maxHp) {
                    maxHp = player.hp;
                    leaders = 1;
                    winner = player.playerId;
                } else if (player.hp == maxHp) {
                    leaders++;
                }
            }
            return Settlement.finished("timeout", leaders == 1 ? winner : null);
        }
        return new Settlement("running", null, null, Collections.<String>emptyList());
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }

    public static final class Rules {
        public final int durationTicks;
        public final int maxHp;
        public final int moveUnitsPerTick;
        public final int fireCooldownTicks;
        public final int projectileDamage;

        private Rules(int durationTicks, int maxHp, int moveUnitsPerTick, int fireCooldownTicks, int projectileDamage) {
            this.durationTicks = durationTicks;
            this.maxHp = maxHp;
            this.moveUnitsPerTick = moveUnitsPerTick;
            this.fireCooldownTicks = fireCooldownTicks;
            this.projectileDamage = projectileDamage;
        }
    }

    public static final class MovementDelta {
        public final int x;
        public final int y;

        private MovementDelta(int x, int y) { this.x = x; this.y = y; }
    }

    public static final class WallHit {
        public final boolean blocked;
        public final boolean destroyed;

        private WallHit(boolean blocked, boolean destroyed) { this.blocked = blocked; this.destroyed = destroyed; }
    }

    public static final class PlayerLife {
        public final String playerId;
        public final int hp;

        public PlayerLife(String playerId, int hp) { this.playerId = playerId; this.hp = hp; }
    }

    public static final class Settlement {
        public final String status;
        public final String reason;
        public final String outcome;
        public final List<String> winnerPlayerIds;

        private Settlement(String status, String reason, String outcome, List<String> winnerPlayerIds) {
            this.status = status;
            this.reason = reason;
            this.outcome = outcome;
            this.winnerPlayerIds = winnerPlayerIds;
        }

        private static Settlement finished(String reason, String winner) {
            return new Settlement("finished", reason, winner == null ? "draw" : "winner",
                    winner == null ? Collections.<String>emptyList() : Collections.singletonList(winner));
        }
    }
}
