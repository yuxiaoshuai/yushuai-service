package com.yushuai.yushuai_service.online.game;

import com.fasterxml.jackson.databind.JsonNode;
import com.yushuai.yushuai_service.online.game.tank.TankGameSession;
import java.util.Map;

/** The only game-specific construction boundary; transport/lobby use GameSession. */
public final class GameSessions {
    private GameSessions() { }
    public static GameSession create(String gameId, String roomId, String matchId, Map<String, Integer> seats, long seed, JsonNode config) {
        if (!"tank-battle".equals(gameId)) throw new IllegalArgumentException("Unknown game");
        return new TankGameSession(roomId, matchId, seats, seed, config);
    }
}
