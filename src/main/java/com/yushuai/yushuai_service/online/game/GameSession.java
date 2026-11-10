package com.yushuai.yushuai_service.online.game;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** A room owns a session; the generic lobby never imports a particular game's world. */
public interface GameSession extends AutoCloseable {
    String roomId();
    String matchId();
    void control(String playerId, String connectionId, long epoch, boolean connected);
    String loaded(String playerId, String connectionId, long epoch, String rulesVersion, String mapId, long now);
    boolean started();
    String input(String playerId, String connectionId, long epoch, int sequence, String direction, boolean fire, long now);
    void leave(String playerId);
    ObjectNode staticMap();
    /** Called by bounded simulation workers, never by a received input message. Times are monotonic/wall milliseconds. */
    boolean advance(long now, long wall);
    View view(long wall);
    void close();

    final class View {
        public final int tick;
        public final ObjectNode snapshot;
        public final ObjectNode result;
        public View(int tick, ObjectNode snapshot, ObjectNode result) { this.tick = tick; this.snapshot = snapshot; this.result = result; }
    }
}
