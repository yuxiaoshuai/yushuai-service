package com.yushuai.yushuai_service.online.game.tank;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Fixed validated map. A match copies wall membership; immutable geometry is safe to share. */
final class TankMap {
    static final TankMap DEFAULT = load();
    final Map<Integer, Spawn> spawns;
    final List<TankSnapshot.Wall> walls;

    private TankMap(JsonNode map, TankRules rules) {
        TankMapContract.validateMap(map);
        int columns = number(map, "columns"), rows = number(map, "rows"), tile = number(map, "tileUnits");
        if ((long) columns * tile != rules.width || (long) rows * tile != rules.height || tile != rules.tile)
            throw new IllegalArgumentException("Map and rule dimensions differ");
        Map<Integer, Spawn> starts = new LinkedHashMap<>();
        for (JsonNode spawn : map.path("spawns")) {
            int x = Math.toIntExact((long) number(spawn, "column") * tile + (tile - rules.tankWidth) / 2);
            int y = Math.toIntExact((long) number(spawn, "row") * tile + (tile - rules.tankHeight) / 2);
            starts.put(number(spawn, "seat"), new Spawn(x, y, spawn.path("direction").textValue()));
        }
        List<TankSnapshot.Wall> terrain = new ArrayList<>();
        int brickId = 0;
        for (int row = 0; row < rows; row++) for (int column = 0; column < columns; column++) {
            char cell = map.path("grid").get(row).textValue().charAt(column);
            if (cell == '.') continue;
            terrain.add(new TankSnapshot.Wall(row * columns + column, cell == 'B' ? brickId++ : null,
                    cell == 'B' ? "brick" : "steel", column * tile, row * tile, tile, tile));
        }
        if (brickId > rules.maxBricks) throw new IllegalArgumentException("Too many bricks");
        spawns = Collections.unmodifiableMap(starts); walls = Collections.unmodifiableList(terrain);
    }

    private static TankMap load() {
        try { return new TankMap(TankMapContract.loadDefaultMap(), TankRules.DEFAULT); }
        catch (IOException error) { throw new IllegalStateException("Cannot load tank map", error); }
    }
    private static int number(JsonNode value, String name) { return TankRuleContract.readInteger(value.get(name)); }

    static final class Spawn {
        final int x, y;
        final String direction;
        Spawn(int x, int y, String direction) { this.x = x; this.y = y; this.direction = direction; }
    }
}
