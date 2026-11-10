package com.yushuai.yushuai_service.online.game.tank;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TankGeometryContractTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @TestFactory
    List<DynamicTest> consumesSharedGeometryAndMapPrimitives() throws Exception {
        JsonNode vectors;
        try (InputStream stream = getClass().getResourceAsStream("/online/tank-simulation-vectors.v1.json")) {
            assertNotNull(stream, "Missing shared simulation vectors");
            vectors = mapper.readTree(stream);
        }
        assertEquals(1, TankRuleContract.readInteger(vectors.path("schemaVersion")));
        assertEquals("tank-v1", vectors.path("rulesVersion").textValue());
        assertEquals("arena-v1", vectors.path("mapId").textValue());
        assertTrue(vectors.path("primitives").isArray());
        assertFalse(vectors.path("primitives").isEmpty());
        List<DynamicTest> tests = new ArrayList<>();
        Set<String> identifiers = new HashSet<>();
        for (JsonNode vector : vectors.path("primitives")) {
            String id = vector.path("id").textValue();
            assertNotNull(id);
            assertTrue(identifiers.add(id), "Duplicate vector identifier");
            tests.add(DynamicTest.dynamicTest(id, () -> {
                if (vector.path("error").asBoolean(false)) {
                    assertThrows(IllegalArgumentException.class, () -> execute(vector));
                } else {
                    assertTrue(vector.has("expected"), "A valid vector needs an explicit expected result");
                    assertEquals(vector.get("expected"), mapper.valueToTree(execute(vector)));
                }
            }));
        }
        // TankWorldTest executes worldReplays separately; these tests prove only primitive/map parity.
        return tests;
    }

    @Test
    void validatesThePackagedMapAgainstTheExistingRuleDimensions() throws Exception {
        JsonNode map = TankMapContract.loadDefaultMap();
        JsonNode rules;
        try (InputStream stream = getClass().getResourceAsStream("/online/contracts/tank-rules.v1.json")) {
            assertNotNull(stream);
            rules = mapper.readTree(stream);
        }
        int tile = number(map, "tileUnits");
        assertEquals(number(rules.path("world"), "widthUnits"), number(map, "columns") * tile);
        assertEquals(number(rules.path("world"), "heightUnits"), number(map, "rows") * tile);
        assertEquals(number(rules.path("world"), "tileUnits"), tile);
        int width = number(rules.path("tank"), "widthUnits"), height = number(rules.path("tank"), "heightUnits");
        List<TankGeometryContract.Rect> spawns = new ArrayList<>();
        for (JsonNode spawn : map.path("spawns")) {
            TankGeometryContract.Rect rectangle = new TankGeometryContract.Rect(number(spawn, "column") * tile + (tile - width) / 2,
                    number(spawn, "row") * tile + (tile - height) / 2, width, height);
            for (TankGeometryContract.Rect previous : spawns) assertFalse(TankGeometryContract.overlaps(previous, rectangle));
            spawns.add(rectangle);
        }
        assertEquals(4, spawns.size());
    }

    private Object execute(JsonNode vector) {
        JsonNode input = vector.path("input");
        switch (vector.path("op").asText()) {
            case "overlaps": return TankGeometryContract.overlaps(TankGeometryContract.readRect(input.get("a")), TankGeometryContract.readRect(input.get("b")));
            case "sweepAabb": return TankGeometryContract.sweepAabb(TankGeometryContract.readRect(input.get("moving")), number(input, "dx"), number(input, "dy"), TankGeometryContract.readRect(input.get("target")));
            case "firstCollision": {
                JsonNode values = input.get("candidates");
                TankGeometryContract.require(values != null && values.isArray(), "Expected candidates");
                List<TankGeometryContract.Candidate> candidates = new ArrayList<>();
                for (JsonNode value : values) candidates.add(TankGeometryContract.readCandidate(value));
                return TankGeometryContract.firstCollision(TankGeometryContract.readRect(input.get("moving")), number(input, "dx"), number(input, "dy"), candidates);
            }
            case "canMove": {
                JsonNode values = input.get("obstacles");
                TankGeometryContract.require(values != null && values.isArray(), "Expected obstacles");
                List<TankGeometryContract.Rect> obstacles = new ArrayList<>();
                for (JsonNode value : values) obstacles.add(TankGeometryContract.readRect(value));
                return TankGeometryContract.canMove(TankGeometryContract.readRect(input.get("moving")), number(input, "dx"), number(input, "dy"), obstacles, TankGeometryContract.readRect(input.get("bounds")));
            }
            case "validateMap": return TankMapContract.validateMap(input.get("map"));
            default: throw new AssertionError("Unknown shared primitive: " + vector.path("op").asText());
        }
    }

    private static int number(JsonNode value, String name) { return TankRuleContract.readInteger(value.get(name)); }
}
