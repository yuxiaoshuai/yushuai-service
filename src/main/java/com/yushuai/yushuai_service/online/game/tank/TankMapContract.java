package com.yushuai.yushuai_service.online.game.tank;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

import static com.yushuai.yushuai_service.online.game.tank.TankGeometryContract.fields;
import static com.yushuai.yushuai_service.online.game.tank.TankGeometryContract.integer;
import static com.yushuai.yushuai_service.online.game.tank.TankGeometryContract.require;

/** Validates the versioned map independently of any server match or scheduling lifecycle. */
public final class TankMapContract {
    private TankMapContract() { }

    public static JsonNode loadDefaultMap() throws IOException {
        try (InputStream stream = TankMapContract.class.getResourceAsStream("/online/contracts/tank-map.v1.json")) {
            if (stream == null) throw new IOException("Missing tank-map.v1.json");
            JsonNode map = new ObjectMapper().readTree(stream);
            validateMap(map);
            return map;
        }
    }

    /** Open tiles and all four spawn tiles must be connected without first destroying a brick. */
    public static boolean validateMap(JsonNode map) {
        fields(map, "schemaVersion", "mapId", "rulesVersion", "columns", "rows", "tileUnits", "legend", "grid", "spawns");
        require(integer(map.get("schemaVersion")) == 1 && text(map.get("mapId"), "arena-v1")
                && text(map.get("rulesVersion"), "tank-v1"), "Unsupported map version");
        int columns = integer(map.get("columns")), rows = integer(map.get("rows"));
        require(columns == 30 && rows == 20 && integer(map.get("tileUnits")) == 32000, "Map dimensions differ from tank-v1");
        JsonNode legend = map.get("legend");
        fields(legend, ".", "S", "B");
        require(text(legend.get("."), "empty") && text(legend.get("S"), "steel") && text(legend.get("B"), "brick"), "Invalid map legend");
        JsonNode grid = map.get("grid");
        require(grid.isArray() && grid.size() == rows, "Invalid grid rows");
        int brickCount = 0, openCount = 0, firstOpen = -1;
        for (int row = 0; row < rows; row++) {
            JsonNode line = grid.get(row);
            require(line.isTextual() && line.textValue().length() == columns, "Invalid grid columns");
            for (int column = 0; column < columns; column++) {
                char tile = line.textValue().charAt(column);
                require(tile == '.' || tile == 'S' || tile == 'B', "Invalid map tile");
                if (tile == 'B') brickCount++;
                if (tile == '.') { openCount++; if (firstOpen < 0) firstOpen = row * columns + column; }
            }
        }
        require(brickCount <= 256, "Too many destructible bricks");
        JsonNode spawns = map.get("spawns");
        require(spawns.isArray() && spawns.size() == 4, "Expected four spawns");
        Set<Integer> seats = new HashSet<>(), spawnTiles = new HashSet<>();
        for (JsonNode spawn : spawns) {
            fields(spawn, "seat", "column", "row", "direction");
            int seat = integer(spawn.get("seat")), column = integer(spawn.get("column")), row = integer(spawn.get("row"));
            require(seat >= 0 && seat <= 3 && seats.add(seat), "Invalid spawn seat");
            require(column >= 0 && column < columns && row >= 0 && row < rows
                    && spawnTiles.add(row * columns + column), "Invalid spawn tile");
            require(tile(grid, row, column) == '.', "Spawn is blocked");
            JsonNode direction = spawn.get("direction");
            require(text(direction, "up") || text(direction, "right") || text(direction, "down") || text(direction, "left"), "Invalid spawn direction");
        }
        require(firstOpen >= 0, "Map has no open tile");
        boolean[] visited = new boolean[columns * rows];
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        queue.add(firstOpen); visited[firstOpen] = true;
        int reached = 0;
        int[] dx = {0, 1, 0, -1}, dy = {-1, 0, 1, 0};
        while (!queue.isEmpty()) {
            int index = queue.removeFirst(); reached++;
            int row = index / columns, column = index % columns;
            for (int direction = 0; direction < 4; direction++) {
                int nextColumn = column + dx[direction], nextRow = row + dy[direction];
                if (nextColumn < 0 || nextColumn >= columns || nextRow < 0 || nextRow >= rows) continue;
                int next = nextRow * columns + nextColumn;
                if (!visited[next] && tile(grid, nextRow, nextColumn) == '.') { visited[next] = true; queue.addLast(next); }
            }
        }
        require(reached == openCount, "Open tiles are disconnected");
        return true;
    }

    private static char tile(JsonNode grid, int row, int column) { return grid.get(row).textValue().charAt(column); }
    private static boolean text(JsonNode value, String expected) { return value != null && value.isTextual() && expected.equals(value.textValue()); }
}
