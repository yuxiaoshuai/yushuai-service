package com.yushuai.yushuai_service.online.presence;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Public projection only. The shared coordinator monitor orders each revision before later deltas. */
public final class PresenceRegistry {
    private final Map<String, ObjectNode> players = new LinkedHashMap<>();
    private long revision;
    public ObjectNode get(String playerId) { return players.get(playerId); }
    public List<String> playerIds() { return new ArrayList<>(players.keySet()); }
    public boolean put(String playerId, ObjectNode player) {
        if (player.equals(players.get(playerId))) return false;
        players.put(playerId, player.deepCopy()); revision++; return true;
    }
    public boolean remove(String playerId) { if (players.remove(playerId) == null) return false; revision++; return true; }
    public long revision() { return revision; }
    public int size() { return players.size(); }
    public List<ObjectNode> snapshot() { return new ArrayList<>(players.values()); }
}
