package com.yushuai.yushuai_service.online.game.tank;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pure authoritative world. Positions are integer units; one step is exactly one 1/30-second tick.
 * The owning session serializes access. No clock, transport, client state or AI can mutate this world.
 */
public final class TankWorld {
    private final TankRules rules = TankRules.DEFAULT;
    private final long seed;
    private final Map<String, MutableTank> tanks = new LinkedHashMap<>();
    private final Map<Integer, TankSnapshot.Wall> walls = new LinkedHashMap<>();
    private final Set<Integer> destroyedBricks = new TreeSet<>();
    private final Set<String> pendingEliminations = new LinkedHashSet<>();
    private List<MutableBullet> bullets = new ArrayList<>();
    private int tick;
    private int nextBulletId = 1;
    private TankResult result;

    public TankWorld(Map<String, Integer> playerSeats, long seed) {
        if (playerSeats == null || playerSeats.size() < 2 || playerSeats.size() > 4 || seed < 0 || seed > 0xffffffffL)
            throw new IllegalArgumentException("Expected 2 to 4 players and an unsigned 32-bit seed");
        Set<Integer> seats = new HashSet<>();
        List<Map.Entry<String, Integer>> roster = new ArrayList<>(playerSeats.entrySet());
        for (Map.Entry<String, Integer> player : roster) {
            Integer seat = player.getValue();
            if (player.getKey() == null || !player.getKey().matches("[A-Za-z0-9_-]{1,64}")
                    || seat == null || seat < 0 || seat > 3 || !seats.add(seat))
                throw new IllegalArgumentException("Invalid player identity or seat");
        }
        roster.sort(Comparator.comparingInt(Map.Entry::getValue));
        for (Map.Entry<String, Integer> player : roster) {
            TankMap.Spawn spawn = TankMap.DEFAULT.spawns.get(player.getValue());
            tanks.put(player.getKey(), new MutableTank(player.getKey(), player.getValue(), spawn.x, spawn.y, spawn.direction, rules.contract.maxHp));
        }
        for (TankSnapshot.Wall wall : TankMap.DEFAULT.walls) walls.put(wall.tileId, wall);
        this.seed = seed;
    }

    /** Queue trusted lifecycle elimination. Applying a batch at the next tick preserves simultaneous departures. */
    public boolean eliminate(String playerId) {
        MutableTank tank = tanks.get(playerId);
        return result == null && tank != null && tank.hp > 0 && pendingEliminations.add(playerId);
    }

    /** Inputs are intentions only. Missing players are neutral; malformed input is rejected before advancing time. */
    public void step(Map<String, TankInput> latest) {
        if (result != null) return;
        if (latest == null) throw new IllegalArgumentException("Expected input map");
        Map<String, TankInput> intents = new LinkedHashMap<>();
        for (Map.Entry<String, TankInput> input : latest.entrySet()) {
            if (!tanks.containsKey(input.getKey()) || input.getValue() == null) throw new IllegalArgumentException("Unknown player or missing intention");
            intents.put(input.getKey(), input.getValue());
        }
        for (String playerId : tanks.keySet()) if (!intents.containsKey(playerId)) intents.put(playerId, TankInput.NONE);
        tick++;
        for (String playerId : pendingEliminations) tanks.get(playerId).hp = 0;
        pendingEliminations.clear();
        moveTanks(intents);
        fire(intents);
        projectiles();
        List<TankRuleContract.PlayerLife> lives = new ArrayList<>();
        for (MutableTank tank : tanks.values()) lives.add(new TankRuleContract.PlayerLife(tank.playerId, tank.hp));
        TankRuleContract.Settlement settled = TankRuleContract.settleMatch(rules.contract, lives, tick);
        if ("finished".equals(settled.status)) result = new TankResult(settled, lives);
    }

    private void moveTanks(Map<String, TankInput> intents) {
        Map<String, TankGeometryContract.Rect> starts = new LinkedHashMap<>(), accepted = new LinkedHashMap<>();
        List<TankGeometryContract.Rect> wallRects = new ArrayList<>();
        for (TankSnapshot.Wall wall : walls.values()) wallRects.add(rect(wall));
        for (MutableTank tank : tanks.values()) if (tank.hp > 0) starts.put(tank.playerId, rect(tank));
        TankGeometryContract.Rect bounds = new TankGeometryContract.Rect(0, 0, rules.width, rules.height);
        for (MutableTank tank : tanks.values()) {
            if (tank.hp <= 0) continue;
            TankInput intent = intents.get(tank.playerId);
            if ("none".equals(intent.direction)) continue;
            tank.direction = intent.direction;
            TankRuleContract.MovementDelta delta = TankRuleContract.movementDelta(rules.contract, intent.direction, 1);
            List<TankGeometryContract.Rect> obstacles = new ArrayList<>(wallRects);
            for (Map.Entry<String, TankGeometryContract.Rect> item : starts.entrySet()) if (!item.getKey().equals(tank.playerId)) obstacles.add(item.getValue());
            for (Map.Entry<String, TankGeometryContract.Rect> item : accepted.entrySet()) if (!item.getKey().equals(tank.playerId)) obstacles.add(item.getValue());
            // Keep every starting rectangle until this tick ends, so seat order cannot allow tanks to swap through each other.
            if (TankGeometryContract.canMove(rect(tank), delta.x, delta.y, obstacles, bounds)) {
                tank.x += delta.x; tank.y += delta.y;
            }
            accepted.put(tank.playerId, rect(tank));
        }
    }

    private void fire(Map<String, TankInput> intents) {
        for (MutableTank tank : tanks.values()) {
            if (tank.hp <= 0 || !intents.get(tank.playerId).fire || !TankRuleContract.canFire(rules.contract, tick, tank.lastFireTick)) continue;
            // At capacity no shot exists, so its cooldown is not consumed. Expiry runs later, matching the JS tick order.
            if (bullets.size() >= rules.maxProjectiles) continue;
            int x = tank.x + (rules.tankWidth - rules.projectileSize) / 2;
            int y = tank.y + (rules.tankHeight - rules.projectileSize) / 2;
            if ("up".equals(tank.direction)) y = tank.y - rules.projectileSize;
            else if ("right".equals(tank.direction)) x = tank.x + rules.tankWidth;
            else if ("down".equals(tank.direction)) y = tank.y + rules.tankHeight;
            else x = tank.x - rules.projectileSize;
            bullets.add(new MutableBullet(nextBulletId++, tank.playerId, x, y, tank.direction, tick));
            tank.lastFireTick = tick;
        }
    }

    private void projectiles() {
        Map<String, Integer> damage = new LinkedHashMap<>();
        List<MutableBullet> remaining = new ArrayList<>();
        bullets.sort(Comparator.comparingInt(item -> item.bulletId));
        for (MutableBullet bullet : bullets) {
            if (tick - bullet.bornTick >= rules.projectileTtlTicks) continue;
            int dx = "left".equals(bullet.direction) ? -rules.projectileSpeed : "right".equals(bullet.direction) ? rules.projectileSpeed : 0;
            int dy = "up".equals(bullet.direction) ? -rules.projectileSpeed : "down".equals(bullet.direction) ? rules.projectileSpeed : 0;
            List<TankGeometryContract.Candidate> candidates = new ArrayList<>();
            for (TankSnapshot.Wall wall : walls.values()) candidates.add(new TankGeometryContract.Candidate("wall", wall.tileId, rect(wall)));
            for (MutableTank tank : tanks.values()) if (tank.hp > 0 && !tank.playerId.equals(bullet.ownerPlayerId))
                candidates.add(new TankGeometryContract.Candidate("tank", tank.seat, rect(tank)));
            TankGeometryContract.Collision hit = TankGeometryContract.firstCollision(rect(bullet), dx, dy, candidates);
            if (hit != null) {
                if ("wall".equals(hit.kind)) {
                    TankSnapshot.Wall wall = walls.get(hit.key);
                    if ("brick".equals(wall.type)) { walls.remove(wall.tileId); destroyedBricks.add(wall.brickId); }
                } else {
                    for (MutableTank tank : tanks.values()) if (tank.seat == hit.key)
                        damage.put(tank.playerId, damage.getOrDefault(tank.playerId, 0) + rules.contract.projectileDamage);
                }
                continue;
            }
            bullet.x += dx; bullet.y += dy;
            if (bullet.x >= 0 && bullet.y >= 0 && bullet.x + rules.projectileSize <= rules.width && bullet.y + rules.projectileSize <= rules.height)
                remaining.add(bullet);
        }
        bullets = remaining;
        // All bullets see the same living roster. Apply accumulated hits together so mutual kills remain draws.
        for (Map.Entry<String, Integer> hit : damage.entrySet()) {
            MutableTank tank = tanks.get(hit.getKey());
            tank.hp = TankRuleContract.applyDamage(rules.contract, tank.hp, hit.getValue());
        }
    }

    public int getTick() { return tick; }
    public boolean isAlive(String playerId) { MutableTank tank = tanks.get(playerId); return tank != null && tank.hp > 0; }
    public boolean isFinished() { return result != null; }
    public TankResult getResult() { return result; }

    public TankSnapshot snapshot() {
        List<TankSnapshot.Tank> players = new ArrayList<>();
        List<TankSnapshot.Bullet> shots = new ArrayList<>();
        for (MutableTank tank : tanks.values()) players.add(new TankSnapshot.Tank(tank.playerId, tank.seat, tank.x, tank.y,
                rules.tankWidth, rules.tankHeight, tank.direction, tank.hp, tank.lastFireTick));
        for (MutableBullet bullet : bullets) shots.add(new TankSnapshot.Bullet(bullet.bulletId, bullet.ownerPlayerId, bullet.x, bullet.y,
                rules.projectileSize, rules.projectileSize, bullet.direction, bullet.bornTick));
        return new TankSnapshot(tick, seed, result, players, shots, new ArrayList<>(walls.values()), new ArrayList<>(destroyedBricks), rules);
    }

    private TankGeometryContract.Rect rect(MutableTank tank) { return new TankGeometryContract.Rect(tank.x, tank.y, rules.tankWidth, rules.tankHeight); }
    private TankGeometryContract.Rect rect(MutableBullet bullet) { return new TankGeometryContract.Rect(bullet.x, bullet.y, rules.projectileSize, rules.projectileSize); }
    private static TankGeometryContract.Rect rect(TankSnapshot.Wall wall) { return new TankGeometryContract.Rect(wall.x, wall.y, wall.width, wall.height); }

    private static final class MutableTank {
        final String playerId;
        final int seat;
        int x, y, hp;
        String direction;
        Integer lastFireTick;
        MutableTank(String playerId, int seat, int x, int y, String direction, int hp) {
            this.playerId = playerId; this.seat = seat; this.x = x; this.y = y; this.direction = direction; this.hp = hp;
        }
    }
    private static final class MutableBullet {
        final int bulletId, bornTick;
        final String ownerPlayerId, direction;
        int x, y;
        MutableBullet(int bulletId, String ownerPlayerId, int x, int y, String direction, int bornTick) {
            this.bulletId = bulletId; this.ownerPlayerId = ownerPlayerId; this.x = x; this.y = y; this.direction = direction; this.bornTick = bornTick;
        }
    }
}
