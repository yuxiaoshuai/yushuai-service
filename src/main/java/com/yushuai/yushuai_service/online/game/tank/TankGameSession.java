package com.yushuai.yushuai_service.online.game.tank;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yushuai.yushuai_service.online.game.GameSession;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;

/** One monitor serializes this match only. No callback, socket, database or wall clock is used while holding it. */
public final class TankGameSession implements GameSession {
    public static final int MAX_CATCH_UP_TICKS = 3;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ObjectNode MAP = readMap();
    private final String roomId, matchId;
    private final int simulationHz, snapshotEvery, holdMs, inputHz;
    private final Map<String, Control> controls = new LinkedHashMap<>();
    private TankWorld world;
    private TankSnapshot finished;
    private boolean started, closed;
    private long lastAdvance, accumulator;
    private int lastSnapshotTick;

    public TankGameSession(String roomId, String matchId, Map<String, Integer> seats, long seed, JsonNode config) {
        this.roomId = roomId; this.matchId = matchId;
        simulationHz = config.path("simulationHz").asInt();
        int snapshotHz = config.path("snapshotHz").asInt();
        holdMs = config.path("inputHoldTimeoutMs").asInt(); inputHz = config.path("maxInputHz").asInt();
        if (simulationHz != 30 || snapshotHz != 15 || holdMs != 250 || inputHz != 20) throw new IllegalArgumentException("Invalid tank-v1 timing");
        snapshotEvery = simulationHz / snapshotHz;
        world = new TankWorld(seats, seed);
        for (String id : seats.keySet()) controls.put(id, new Control());
    }
    private static ObjectNode readMap() {
        try (InputStream input = TankGameSession.class.getResourceAsStream("/online/contracts/tank-map.v1.json")) {
            if (input == null) throw new IllegalStateException("Missing map");
            return (ObjectNode) JSON.readTree(input);
        } catch (IOException error) { throw new IllegalStateException("Invalid map", error); }
    }
    @Override public String roomId() { return roomId; }
    @Override public String matchId() { return matchId; }
    @Override public ObjectNode staticMap() { return MAP.deepCopy(); }
    @Override public synchronized boolean started() { return started; }

    @Override public synchronized void control(String playerId, String connectionId, long epoch, boolean connected) {
        Control control = controls.get(playerId); if (closed || control == null || control.left) return;
        if (epoch < control.epoch) throw new IllegalArgumentException("Control epoch cannot decrease");
        boolean changed = epoch != control.epoch || !java.util.Objects.equals(connectionId, control.connectionId);
        if (changed || !connected) { control.intent = TankInput.NONE; control.updatedAt = Long.MIN_VALUE; if (!started) control.loaded = false; }
        if (epoch != control.epoch) { control.received = 0; control.applied = 0; }
        // Keep the per-player rate window across takeovers; swapping tabs cannot buy more input bandwidth.
        control.connectionId = connectionId; control.epoch = epoch; control.connected = connected;
    }
    private String authorized(Control control, String connectionId, long epoch) {
        if (closed || control == null || control.left) return "FORBIDDEN";
        if (!control.connected || connectionId == null || !connectionId.equals(control.connectionId) || epoch != control.epoch) return "STALE_CONTROL";
        return null;
    }
    @Override public synchronized String loaded(String playerId, String connectionId, long epoch, String rulesVersion, String mapId, long now) {
        Control control = controls.get(playerId); String error = authorized(control, connectionId, epoch); if (error != null) return error;
        if (!MAP.path("rulesVersion").asText().equals(rulesVersion) || !MAP.path("mapId").asText().equals(mapId)) return "CONFLICT";
        if (started) return null;
        control.loaded = true;
        for (Control member : controls.values()) if (!member.loaded || !member.connected || member.connectionId == null) return null;
        started = true; lastAdvance = now; accumulator = 0;
        return null;
    }
    @Override public synchronized String input(String playerId, String connectionId, long epoch, int sequence, String direction, boolean fire, long now) {
        Control control = controls.get(playerId); String error = authorized(control, connectionId, epoch); if (error != null) return error;
        if (!started || finished != null) return "NOT_READY";
        TankInput intent;
        try { intent = new TankInput(direction, fire); } catch (IllegalArgumentException invalid) { return "INVALID_MESSAGE"; }
        if (sequence < 1) return "INVALID_MESSAGE";
        if (!world.isAlive(playerId)) return "PLAYER_ELIMINATED";
        if (sequence <= control.received) return "STALE_INPUT";
        while (!control.times.isEmpty() && now - control.times.peekFirst() >= 1000) control.times.removeFirst();
        if (control.times.size() >= inputHz) return "RATE_LIMITED";
        control.times.addLast(now); control.received = sequence; control.updatedAt = now; control.intent = intent;
        return null;
    }
    @Override public synchronized void leave(String playerId) {
        Control control = controls.get(playerId); if (closed || control == null || control.left) return;
        control.left = true; control.connected = false; control.connectionId = null; control.intent = TankInput.NONE; control.times.clear();
        if (world != null) world.eliminate(playerId);
    }
    @Override public synchronized boolean advance(long now, long wall) {
        if (closed || !started) return false;
        if (finished != null) return true;
        // Milliseconds * Hz avoids accumulating a truncated 33ms step. Debt beyond three ticks is discarded.
        long elapsed = Math.max(0, now - lastAdvance); lastAdvance = now;
        accumulator = Math.min(MAX_CATCH_UP_TICKS * 1000L, accumulator + Math.min(elapsed, 1000) * simulationHz);
        int steps = 0;
        while (accumulator >= 1000 && steps++ < MAX_CATCH_UP_TICKS && !world.isFinished()) {
            Map<String, TankInput> latest = new LinkedHashMap<>();
            for (Map.Entry<String, Control> entry : controls.entrySet()) {
                Control control = entry.getValue();
                if (!control.left && control.connected && control.connectionId != null && control.updatedAt != Long.MIN_VALUE
                        && now - control.updatedAt < holdMs) {
                    latest.put(entry.getKey(), control.intent); control.applied = control.received;
                } else { control.intent = TankInput.NONE; latest.put(entry.getKey(), TankInput.NONE); }
            }
            world.step(latest); accumulator -= 1000;
        }
        if (world.isFinished()) {
            finished = world.snapshot(); world = null; accumulator = 0;
            for (Control control : controls.values()) { control.intent = TankInput.NONE; control.times.clear(); }
            return true;
        }
        if (world.getTick() - lastSnapshotTick >= snapshotEvery) { lastSnapshotTick = world.getTick(); return true; }
        return false;
    }
    @Override public synchronized View view(long wall) {
        if (closed) throw new IllegalStateException("Session closed");
        TankSnapshot state = finished == null ? world.snapshot() : finished;
        ObjectNode payload = JSON.createObjectNode().put("rulesVersion", state.rulesVersion).put("remainingTicks", state.remainingTicks)
                .put("serverTime", wall).put("terrainRevision", state.destroyedBricks.size());
        ArrayNode tanks = payload.putArray("tanks");
        for (TankSnapshot.Tank tank : state.tanks) {
            Control control = controls.get(tank.playerId);
            tanks.add(JSON.createObjectNode().put("playerId", tank.playerId).put("seat", tank.seat).put("x", tank.x).put("y", tank.y)
                    .put("direction", tank.direction).put("hp", tank.hp).put("alive", tank.alive).put("connected", control.connected)
                    .put("controlEpoch", control.epoch).put("lastInputSeq", control.applied));
        }
        ArrayNode bullets = payload.putArray("bullets");
        for (TankSnapshot.Bullet bullet : state.bullets) bullets.add(JSON.createObjectNode().put("bulletId", bullet.bulletId)
                .put("ownerPlayerId", bullet.ownerPlayerId).put("x", bullet.x).put("y", bullet.y).put("direction", bullet.direction));
        payload.set("destroyedBricks", JSON.valueToTree(state.destroyedBricks));
        ObjectNode result = null;
        if (state.result != null) {
            result = JSON.createObjectNode().put("reason", state.result.reason);
            if (state.result.winnerPlayerId == null) result.putNull("winnerPlayerId"); else result.put("winnerPlayerId", state.result.winnerPlayerId);
            result.set("tiedPlayerIds", JSON.valueToTree(state.result.tiedPlayerIds)); result.set("scores", JSON.valueToTree(state.result.scores));
        }
        return new View(state.tick, payload, result);
    }
    @Override public synchronized void close() {
        if (closed) return; closed = true; world = null; finished = null; controls.clear(); accumulator = 0;
    }
    private static final class Control {
        String connectionId; long epoch = 1, updatedAt = Long.MIN_VALUE;
        boolean connected, loaded, left;
        int received, applied;
        TankInput intent = TankInput.NONE;
        final Deque<Long> times = new ArrayDeque<>();
    }
}
