package com.yushuai.yushuai_service.online.game.tank;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TankRuleContractTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private TankRuleContract.Rules rules;
    private JsonNode vectors;

    @BeforeEach
    void loadSharedContracts() throws Exception {
        rules = TankRuleContract.loadDefaultRules();
        try (InputStream stream = getClass().getResourceAsStream("/online/tank-vectors.v1.json")) {
            assertNotNull(stream, "Missing shared test vectors");
            vectors = mapper.readTree(stream);
        }
        assertEquals("tank-v1", vectors.path("rulesVersion").asText());
    }

    @Test
    void consumesAllLegalSharedVectors() {
        for (JsonNode v : vectors.path("movement")) {
            assertEquals(v.path("expected"), mapper.valueToTree(TankRuleContract.movementDelta(rules,
                    v.path("direction").asText(), number(v, "ticks"))));
        }
        for (JsonNode v : vectors.path("cooldown")) {
            assertEquals(v.path("expected").booleanValue(), TankRuleContract.canFire(rules, number(v, "currentTick"),
                    v.path("lastFireTick").isNull() ? null : number(v, "lastFireTick")));
        }
        for (JsonNode v : vectors.path("wallHits")) {
            assertEquals(v.path("expected"), mapper.valueToTree(TankRuleContract.resolveWallHit(v.path("wall").asText())));
        }
        for (JsonNode v : vectors.path("damage")) {
            assertEquals(number(v, "expected"), TankRuleContract.applyDamage(rules, number(v, "hp"), number(v, "damage")));
        }
        for (JsonNode v : vectors.path("settlement")) {
            assertEquals(v.path("expected"), mapper.valueToTree(TankRuleContract.settleMatch(rules, players(v), number(v, "elapsedTicks"))));
        }
    }

    @Test
    void rejectsAllIllegalSharedVectors() {
        for (JsonNode v : vectors.path("invalid")) {
            assertThrows(IllegalArgumentException.class, () -> applyInvalidVector(v), v.toString());
        }
        assertThrows(IllegalArgumentException.class, () -> TankRuleContract.movementDelta(rules, "right", Integer.MAX_VALUE));
    }

    @Test
    void rejectsUnsupportedAndMalformedRules() throws Exception {
        ObjectNode ruleJson;
        try (InputStream stream = getClass().getResourceAsStream("/online/contracts/tank-rules.v1.json")) {
            ruleJson = (ObjectNode) mapper.readTree(stream);
        }
        ObjectNode wrongVersion = ruleJson.deepCopy();
        wrongVersion.put("rulesVersion", "tank-v2");
        assertThrows(IllegalArgumentException.class, () -> TankRuleContract.parseRules(wrongVersion));
        ObjectNode wrongHz = ruleJson.deepCopy();
        wrongHz.put("simulationHz", 0);
        assertThrows(IllegalArgumentException.class, () -> TankRuleContract.parseRules(wrongHz));
        ObjectNode fractionalSpeed = ruleJson.deepCopy();
        ((ObjectNode) fractionalSpeed.path("tank")).put("moveUnitsPerTick", 1.5);
        assertThrows(IllegalArgumentException.class, () -> TankRuleContract.parseRules(fractionalSpeed));
        ObjectNode integralSpeed = ruleJson.deepCopy();
        ((ObjectNode) integralSpeed.path("tank")).put("moveUnitsPerTick", 3000.0);
        assertEquals(3000, TankRuleContract.parseRules(integralSpeed).moveUnitsPerTick);
        ObjectNode nullSpeed = ruleJson.deepCopy();
        ((ObjectNode) nullSpeed.path("tank")).putNull("moveUnitsPerTick");
        assertThrows(IllegalArgumentException.class, () -> TankRuleContract.parseRules(nullSpeed));
        ObjectNode textSpeed = ruleJson.deepCopy();
        ((ObjectNode) textSpeed.path("tank")).put("moveUnitsPerTick", "3000");
        assertThrows(IllegalArgumentException.class, () -> TankRuleContract.parseRules(textSpeed));
    }

    private void applyInvalidVector(JsonNode v) {
        switch (v.path("operation").asText()) {
            case "movement": TankRuleContract.movementDelta(rules, v.path("direction").asText(), number(v, "ticks")); break;
            case "cooldown": TankRuleContract.canFire(rules, number(v, "currentTick"), number(v, "lastFireTick")); break;
            case "wallHit": TankRuleContract.resolveWallHit(v.path("wall").asText()); break;
            case "damage": TankRuleContract.applyDamage(rules, number(v, "hp"), number(v, "damage")); break;
            case "settlement": TankRuleContract.settleMatch(rules, players(v), number(v, "elapsedTicks")); break;
            default: throw new AssertionError("Unknown vector operation");
        }
    }

    private static int number(JsonNode v, String field) { return TankRuleContract.readInteger(v.path(field)); }

    private static List<TankRuleContract.PlayerLife> players(JsonNode v) {
        List<TankRuleContract.PlayerLife> players = new ArrayList<>();
        for (JsonNode player : v.path("players")) {
            players.add(new TankRuleContract.PlayerLife(player.path("playerId").asText(), number(player, "hp")));
        }
        return players;
    }
}
