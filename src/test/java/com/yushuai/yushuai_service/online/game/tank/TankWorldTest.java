package com.yushuai.yushuai_service.online.game.tank;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TankWorldTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String HUMAN = "player-human", OTHER = "bot-1";

    @TestFactory
    List<DynamicTest> exactlyMatchesAllNinePublishedWorldReplays() throws Exception {
        JsonNode vectors;
        try (InputStream input = getClass().getResourceAsStream("/online/tank-simulation-vectors.v1.json")) {
            assertNotNull(input); vectors = JSON.readTree(input);
        }
        assertEquals(9, vectors.path("worldReplays").size());
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode vector : vectors.path("worldReplays")) tests.add(DynamicTest.dynamicTest(vector.path("id").asText(), () -> {
            assertEquals("none", vector.path("botIntents").asText());
            TankWorld world = fromSetup(vector.path("setup"));
            for (JsonNode step : vector.path("steps")) {
                JsonNode intent = step.path("humanIntent");
                for (int index = 0; index < step.path("ticks").intValue(); index++)
                    world.step(Collections.singletonMap(HUMAN, new TankInput(intent.path("direction").asText(), intent.path("fire").booleanValue())));
            }
            // Expected fields are authored in the shared JSON, never calculated using the implementation under test.
            // Arrays match exact lengths and every numeric value uses JsonNode equality: no floating-point tolerance.
            assertExpected(vector.path("expected"), replayView(world.snapshot()), vector.path("id").asText());
        }));
        return tests;
    }

    @Test
    void acceptsTwoToFourHumansAndCopiesTheSeatOrderedRoster() {
        for (int count = 2; count <= 4; count++) {
            Map<String, Integer> roster = new LinkedHashMap<>();
            for (int seat = count - 1; seat >= 0; seat--) roster.put("human-" + seat, seat);
            TankWorld world = new TankWorld(roster, 0xffffffffL); roster.clear();
            TankSnapshot snapshot = world.snapshot();
            assertEquals(count, snapshot.tanks.size()); assertEquals(0, snapshot.tick); assertEquals(5400, snapshot.remainingTicks);
            assertEquals(0xffffffffL, snapshot.seed);
            for (int seat = 0; seat < count; seat++) {
                assertEquals(seat, snapshot.tanks.get(seat).seat);
                assertEquals("human-" + seat, snapshot.tanks.get(seat).playerId);
                assertEquals(3, snapshot.tanks.get(seat).hp);
                assertNull(snapshot.tanks.get(seat).lastFireTick);
                for (TankSnapshot.Wall wall : snapshot.walls)
                    assertFalse(TankGeometryContract.overlaps(rect(snapshot.tanks.get(seat)), new TankGeometryContract.Rect(wall.x, wall.y, wall.width, wall.height)));
            }
            world.step(Collections.emptyMap()); assertEquals(count, world.snapshot().tanks.size());
        }
    }

    @Test
    void rejectsInvalidRostersSeedsAndIntentValues() {
        assertThrows(IllegalArgumentException.class, () -> new TankWorld(null, 1));
        assertThrows(IllegalArgumentException.class, () -> new TankWorld(Collections.singletonMap(HUMAN, 0), 1));
        Map<String, Integer> roster = roster(); roster.put("third", 0);
        assertThrows(IllegalArgumentException.class, () -> new TankWorld(roster, 1));
        assertThrows(IllegalArgumentException.class, () -> new TankWorld(roster(), -1));
        assertThrows(IllegalArgumentException.class, () -> new TankWorld(roster(), 0x100000000L));
        for (String invalid : Arrays.asList(null, "", "a\n", "email@example.test", "<script>")) {
            Map<String, Integer> bad = roster(); bad.remove(HUMAN); bad.put(invalid, 0);
            assertThrows(IllegalArgumentException.class, () -> new TankWorld(bad, 1));
        }
        for (Integer seat : Arrays.asList(null, -1, 4)) {
            Map<String, Integer> bad = roster(); bad.put(HUMAN, seat);
            assertThrows(IllegalArgumentException.class, () -> new TankWorld(bad, 1));
        }
        Map<String, Integer> excess = roster(); excess.put("p2", 2); excess.put("p3", 3); excess.put("p4", 4);
        assertThrows(IllegalArgumentException.class, () -> new TankWorld(excess, 1));
        assertThrows(IllegalArgumentException.class, () -> new TankInput("diagonal", true));
        assertThrows(IllegalArgumentException.class, () -> new TankInput(null, true));
    }

    @Test
    void invalidOrUnknownInputCannotAdvanceOrPartiallyMutateTheWorld() {
        TankWorld world = new TankWorld(roster(), 1); JsonNode before = JSON.valueToTree(world.snapshot());
        Map<String, TankInput> inputs = new LinkedHashMap<>(); inputs.put(HUMAN, new TankInput("right", true)); inputs.put("outsider", TankInput.NONE);
        assertThrows(IllegalArgumentException.class, () -> world.step(inputs));
        assertThrows(IllegalArgumentException.class, () -> world.step(null));
        assertThrows(IllegalArgumentException.class, () -> world.step(Collections.singletonMap(HUMAN, null)));
        assertEquals(before, JSON.valueToTree(world.snapshot()));
    }

    @Test
    void queuedDeparturesAreAppliedTogetherAndNeverRespawnOrAcceptLateSteps() {
        TankWorld world = new TankWorld(roster(), 1);
        assertTrue(world.eliminate(HUMAN)); assertFalse(world.eliminate(HUMAN));
        assertTrue(world.eliminate(OTHER)); assertFalse(world.eliminate("unknown"));
        assertFalse(world.isFinished()); assertEquals(3, world.snapshot().tanks.get(0).hp);
        world.step(Collections.singletonMap(HUMAN, new TankInput("right", true)));
        assertEquals("no_survivors", world.getResult().reason); assertEquals("draw", world.getResult().outcome);
        assertEquals(Arrays.asList(HUMAN, OTHER), world.getResult().tiedPlayerIds);
        assertTrue(world.snapshot().bullets.isEmpty());
        JsonNode terminal = JSON.valueToTree(world.snapshot()); TankResult result = world.getResult();
        world.step(null); world.step(Collections.singletonMap("invalid", TankInput.NONE));
        assertFalse(world.eliminate(HUMAN)); assertSame(result, world.getResult());
        assertEquals(terminal, JSON.valueToTree(world.snapshot()));
    }

    @Test
    void eliminatedHumansDoNotMoveOrFireWhileOtherHumansKeepPlaying() {
        Map<String, Integer> roster = roster(); roster.put("human-third", 2);
        TankWorld world = new TankWorld(roster, 1); TankSnapshot.Tank before = world.snapshot().tanks.get(0);
        assertTrue(world.eliminate(HUMAN));
        world.step(Collections.singletonMap(HUMAN, new TankInput("right", true)));
        TankSnapshot.Tank after = world.snapshot().tanks.get(0);
        assertEquals(before.x, after.x); assertEquals(before.y, after.y); assertEquals(before.direction, after.direction);
        assertEquals(0, after.hp); assertFalse(after.alive); assertFalse(world.isFinished());
        assertTrue(world.snapshot().bullets.isEmpty()); assertEquals(3, world.snapshot().tanks.size());
    }

    @Test
    void idleMatchSettlesAtExactly5400TicksWithStableTiesAndScores() {
        TankWorld world = new TankWorld(roster(), 1);
        for (int tick = 0; tick < 5399; tick++) world.step(Collections.emptyMap());
        assertFalse(world.isFinished()); assertEquals(1, world.snapshot().remainingTicks);
        world.step(Collections.emptyMap());
        assertEquals(5400, world.getTick()); assertEquals(0, world.snapshot().remainingTicks);
        assertEquals("timeout", world.getResult().reason); assertNull(world.getResult().winnerPlayerId);
        assertEquals(Arrays.asList(HUMAN, OTHER), world.getResult().tiedPlayerIds);
        assertEquals(3, world.getResult().scores.get(0).hp); assertEquals(HUMAN, world.getResult().scores.get(0).playerId);
    }

    @Test
    void snapshotsAndResultsCannotMutateOrTrackFutureWorldChanges() {
        TankWorld world = new TankWorld(roster(), 1); TankSnapshot before = world.snapshot();
        world.step(Collections.singletonMap(HUMAN, new TankInput("right", true)));
        assertEquals(0, before.tick); assertEquals(66000, before.tanks.get(0).x); assertTrue(before.bullets.isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> before.tanks.clear());
        assertThrows(UnsupportedOperationException.class, () -> before.walls.clear());
        assertThrows(UnsupportedOperationException.class, () -> before.destroyedBricks.add(0));
        world.eliminate(OTHER); world.step(Collections.emptyMap());
        assertEquals(HUMAN, world.getResult().winnerPlayerId);
        assertThrows(UnsupportedOperationException.class, () -> world.getResult().winnerPlayerIds.clear());
        assertThrows(UnsupportedOperationException.class, () -> world.getResult().scores.clear());
    }

    @Test
    void projectileCapacityDoesNotConsumeCooldownAndExpiredShotsLeaveBeforeTheNextTick() throws Exception {
        TankWorld world = emptyArena(179); set(tank(world, HUMAN), "lastFireTick", null);
        List<Object> shots = shots(world);
        for (int id = 1; id <= 64; id++) shots.add(bullet(id, HUMAN, 100000, 300000, "right", 0));
        set(world, "nextBulletId", 65);
        world.step(Collections.singletonMap(HUMAN, new TankInput("none", true)));
        assertTrue(world.snapshot().bullets.isEmpty()); assertNull(world.snapshot().tanks.get(0).lastFireTick);
        world.step(Collections.singletonMap(HUMAN, new TankInput("none", true)));
        assertEquals(1, world.snapshot().bullets.size()); assertEquals(65, world.snapshot().bullets.get(0).bulletId);
        assertEquals(Integer.valueOf(181), world.snapshot().tanks.get(0).lastFireTick);
    }

    @Test
    void projectileLifetimeIncludesTick179ButNotTick180AndBulletsPassEachOther() throws Exception {
        TankWorld world = emptyArena(178);
        shots(world).add(bullet(1, HUMAN, 100000, 300000, "right", 0));
        shots(world).add(bullet(2, OTHER, 110000, 300000, "left", 0));
        world.step(Collections.emptyMap());
        assertEquals(2, world.snapshot().bullets.size()); assertEquals(106000, world.snapshot().bullets.get(0).x);
        assertEquals(104000, world.snapshot().bullets.get(1).x);
        world.step(Collections.emptyMap()); assertTrue(world.snapshot().bullets.isEmpty());
    }

    @Test
    void bulletTieHitsWallBeforeTankAndDamageIsClampedAfterAllHits() throws Exception {
        TankWorld blocked = emptyArena(0); set(tank(blocked, OTHER), "x", 200000); set(tank(blocked, OTHER), "y", 100000);
        walls(blocked).put(9, new TankSnapshot.Wall(9, null, "steel", 200000, 100000, 32000, 32000));
        shots(blocked).add(bullet(1, HUMAN, 193000, 112000, "right", 0));
        blocked.step(Collections.emptyMap()); assertEquals(3, blocked.snapshot().tanks.get(1).hp);
        TankWorld damage = emptyArena(0); set(tank(damage, OTHER), "x", 200000); set(tank(damage, OTHER), "y", 100000);
        for (int id = 1; id <= 4; id++) shots(damage).add(bullet(id, HUMAN, 193000, 112000, "right", 0));
        damage.step(Collections.emptyMap()); assertEquals(0, damage.snapshot().tanks.get(1).hp);
        assertEquals("last_alive", damage.getResult().reason); assertEquals(HUMAN, damage.getResult().winnerPlayerId);
    }

    @Test
    void brickIdsAreIndependentFromTileIdsAndSnapshotsCarryTheFullDestroyedSet() throws Exception {
        TankWorld world = emptyArena(0);
        walls(world).put(330, new TankSnapshot.Wall(330, 0, "brick", 140000, 100000, 32000, 32000));
        walls(world).put(590, new TankSnapshot.Wall(590, 1, "brick", 240000, 100000, 32000, 32000));
        shots(world).add(bullet(1, HUMAN, 133000, 112000, "right", 0));
        world.step(Collections.emptyMap()); assertEquals(Collections.singletonList(0), world.snapshot().destroyedBricks);
        shots(world).add(bullet(2, HUMAN, 233000, 112000, "right", 1));
        world.step(Collections.emptyMap()); assertEquals(Arrays.asList(0, 1), world.snapshot().destroyedBricks);
        world.step(Collections.emptyMap()); assertEquals(Arrays.asList(0, 1), world.snapshot().destroyedBricks);
        assertTrue(world.snapshot().walls.isEmpty());
    }

    @Test
    void startingTankPositionsRemainBlockingForLaterSeats() throws Exception {
        TankWorld world = emptyArena(0);
        set(tank(world, HUMAN), "x", 128000); set(tank(world, OTHER), "x", 100000); set(tank(world, OTHER), "y", 100000);
        Map<String, TankInput> inputs = new LinkedHashMap<>(); inputs.put(HUMAN, new TankInput("right", false)); inputs.put(OTHER, new TankInput("right", false));
        world.step(inputs);
        assertEquals(131000, world.snapshot().tanks.get(0).x);
        assertEquals(100000, world.snapshot().tanks.get(1).x);
    }

    private static Map<String, Integer> roster() {
        Map<String, Integer> roster = new LinkedHashMap<>(); roster.put(HUMAN, 0); roster.put(OTHER, 1); return roster;
    }
    private static TankGeometryContract.Rect rect(TankSnapshot.Tank tank) { return new TankGeometryContract.Rect(tank.x, tank.y, tank.width, tank.height); }
    private static TankWorld emptyArena(int tick) throws Exception {
        TankWorld world = new TankWorld(roster(), 1); set(world, "tick", tick); walls(world).clear();
        Object human = tank(world, HUMAN), other = tank(world, OTHER);
        set(human, "x", 100000); set(human, "y", 100000); set(human, "direction", "right"); set(human, "lastFireTick", tick);
        set(other, "x", 600000); set(other, "y", 400000); set(other, "direction", "left"); set(other, "lastFireTick", tick);
        return world;
    }

    /** Only tests may install a handcrafted initial scene; production exposes no state import endpoint or constructor. */
    private static TankWorld fromSetup(JsonNode setup) throws Exception {
        TankWorld world = emptyArena(setup.path("tick").intValue());
        for (JsonNode item : setup.path("tanks")) {
            Object tank = tank(world, item.path("seat").intValue() == 0 ? HUMAN : OTHER);
            for (String field : Arrays.asList("x", "y", "hp")) set(tank, field, item.path(field).intValue());
            set(tank, "direction", item.path("direction").asText());
            if (item.has("lastFireTick")) set(tank, "lastFireTick", item.path("lastFireTick").isNull() ? null : item.path("lastFireTick").intValue());
        }
        int brickId = 0, nextBulletId = 1;
        for (JsonNode item : setup.path("walls")) {
            String type = item.path("type").asText(); int tileId = item.path("tileId").intValue();
            walls(world).put(tileId, new TankSnapshot.Wall(tileId, "brick".equals(type) ? brickId++ : null, type,
                    item.path("x").intValue(), item.path("y").intValue(), 32000, 32000));
        }
        for (JsonNode item : setup.path("bullets")) {
            int id = item.path("id").intValue(); nextBulletId = Math.max(nextBulletId, id + 1);
            shots(world).add(bullet(id, item.path("ownerSeat").intValue() == 0 ? HUMAN : OTHER, item.path("x").intValue(), item.path("y").intValue(),
                    item.path("direction").asText(), item.path("bornTick").intValue()));
        }
        set(world, "nextBulletId", nextBulletId); return world;
    }

    private static JsonNode replayView(TankSnapshot snapshot) {
        ObjectNode view = JSON.valueToTree(snapshot);
        ArrayNode ids = view.putArray("wallTileIds"); for (TankSnapshot.Wall wall : snapshot.walls) ids.add(wall.tileId);
        view.put("bulletCount", snapshot.bullets.size());
        for (JsonNode bullet : view.path("bullets")) ((ObjectNode) bullet).set("id", bullet.path("bulletId"));
        return view;
    }
    private static void assertExpected(JsonNode expected, JsonNode actual, String path) {
        if (expected.isObject()) {
            assertTrue(actual.isObject(), path); Iterator<Map.Entry<String, JsonNode>> fields = expected.fields();
            while (fields.hasNext()) { Map.Entry<String, JsonNode> field = fields.next(); assertExpected(field.getValue(), actual.path(field.getKey()), path + "." + field.getKey()); }
        } else if (expected.isArray()) {
            assertTrue(actual.isArray(), path); assertEquals(expected.size(), actual.size(), path + " length");
            for (int index = 0; index < expected.size(); index++) assertExpected(expected.get(index), actual.get(index), path + "[" + index + "]");
        } else assertEquals(expected, actual, path);
    }
    private static Object get(Object target, String name) throws Exception { Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(target); }
    private static void set(Object target, String name, Object value) throws Exception { Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); field.set(target, value); }
    @SuppressWarnings("unchecked") private static Object tank(TankWorld world, String id) throws Exception { return ((Map<String, Object>) get(world, "tanks")).get(id); }
    @SuppressWarnings("unchecked") private static Map<Integer, TankSnapshot.Wall> walls(TankWorld world) throws Exception { return (Map<Integer, TankSnapshot.Wall>) get(world, "walls"); }
    @SuppressWarnings("unchecked") private static List<Object> shots(TankWorld world) throws Exception { return (List<Object>) get(world, "bullets"); }
    private static Object bullet(int id, String owner, int x, int y, String direction, int bornTick) throws Exception {
        Class<?> type = Class.forName(TankWorld.class.getName() + "$MutableBullet");
        Constructor<?> constructor = type.getDeclaredConstructor(int.class, String.class, int.class, int.class, String.class, int.class);
        constructor.setAccessible(true); return constructor.newInstance(id, owner, x, y, direction, bornTick);
    }
}
