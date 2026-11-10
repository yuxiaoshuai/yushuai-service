package com.yushuai.yushuai_service.online.game.tank;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;

/** Immutable values loaded from the published contract; this class has no configurable client input. */
final class TankRules {
    static final TankRules DEFAULT = load();
    final TankRuleContract.Rules contract;
    final String rulesVersion, mapId;
    final int width, height, tile, tankWidth, tankHeight, projectileSize, projectileSpeed;
    final int maxProjectiles, maxBricks, projectileTtlTicks;

    private TankRules(JsonNode rules, JsonNode runtime) {
        contract = TankRuleContract.parseRules(rules);
        rulesVersion = rules.path("rulesVersion").textValue(); mapId = rules.path("mapId").textValue();
        width = positive(rules.path("world"), "widthUnits"); height = positive(rules.path("world"), "heightUnits");
        tile = positive(rules.path("world"), "tileUnits");
        tankWidth = positive(rules.path("tank"), "widthUnits"); tankHeight = positive(rules.path("tank"), "heightUnits");
        projectileSize = positive(rules.path("projectile"), "sizeUnits"); projectileSpeed = positive(rules.path("projectile"), "moveUnitsPerTick");
        maxProjectiles = positive(rules.path("limits"), "maxProjectiles"); maxBricks = positive(rules.path("limits"), "maxDestructibleBricks");
        // Reuse the published projectile lifetime. Local AI/effect settings never enter the server world.
        if (!rulesVersion.equals(runtime.path("rulesVersion").asText()) || !mapId.equals(runtime.path("mapId").asText()))
            throw new IllegalArgumentException("Mismatched tank runtime version");
        projectileTtlTicks = positive(runtime, "projectileTtlTicks");
        if (projectileTtlTicks > contract.durationTicks || tankWidth > tile || tankHeight > tile
                || projectileSize >= tankWidth || projectileSize >= tankHeight
                || (tile - tankWidth) % 2 != 0 || (tile - tankHeight) % 2 != 0
                || (tankWidth - projectileSize) % 2 != 0 || (tankHeight - projectileSize) % 2 != 0)
            throw new IllegalArgumentException("Tank geometry cannot be represented in integer units");
        new TankGeometryContract.Rect(0, 0, width, height);
    }

    private static TankRules load() {
        try { return new TankRules(read("tank-rules.v1.json"), read("tank-local-config.v1.json")); }
        catch (IOException error) { throw new IllegalStateException("Cannot load tank contracts", error); }
    }

    static JsonNode read(String name) throws IOException {
        try (InputStream input = TankRules.class.getResourceAsStream("/online/contracts/" + name)) {
            if (input == null) throw new IOException("Missing tank contract: " + name);
            return new ObjectMapper().readTree(input);
        }
    }

    private static int positive(JsonNode node, String name) {
        int value = TankRuleContract.readInteger(node.get(name));
        if (value <= 0) throw new IllegalArgumentException("Expected positive tank setting");
        return value;
    }
}
