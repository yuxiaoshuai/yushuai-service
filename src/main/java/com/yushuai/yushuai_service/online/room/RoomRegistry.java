package com.yushuai.yushuai_service.online.room;

import com.yushuai.yushuai_service.online.game.GameCatalog;
import com.yushuai.yushuai_service.online.game.GameSession;
import com.yushuai.yushuai_service.online.identity.OnlinePlayer;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Storage is owned by LobbyCoordinator's monitor. The membership index reserves disconnected seats too. */
public final class RoomRegistry {
    private final int capacity;
    private final Map<String, Room> rooms = new LinkedHashMap<>();
    private final Map<String, String> membership = new LinkedHashMap<>();

    public RoomRegistry(int capacity) { this.capacity = capacity; }
    public Room get(String id) { return rooms.get(id); }
    public Room current(String playerId) { return rooms.get(membership.get(playerId)); }
    public Collection<Room> all() { return rooms.values(); }
    public boolean full() { return rooms.size() >= capacity; }
    public Room create(GameCatalog.Entry game, int seats, OnlinePlayer player, String connectionId) {
        if (full() || current(player.getPlayerId()) != null) throw new IllegalStateException("Room capacity or membership changed");
        Room room = new Room(game, seats, player.getPlayerId());
        rooms.put(room.id, room);
        join(room, player, connectionId);
        return room;
    }
    public Member join(Room room, OnlinePlayer player, String connectionId) {
        if (current(player.getPlayerId()) != null || room.members.size() >= room.capacity) throw new IllegalStateException("Seat already reserved");
        int seat = 0;
        while (hasSeat(room, seat)) seat++;
        Member member = new Member(player, seat, connectionId);
        room.members.put(player.getPlayerId(), member);
        membership.put(player.getPlayerId(), room.id);
        room.revision++;
        return member;
    }
    private boolean hasSeat(Room room, int seat) { for (Member member : room.members.values()) if (member.seat == seat) return true; return false; }
    public void remove(Room room, String playerId) { room.members.remove(playerId); membership.remove(playerId, room.id); room.revision++; }
    public void close(Room room, String reason, long now) {
        room.state = "closed"; room.closeReason = reason; room.closedAt = now; room.revision++;
        for (String playerId : room.members.keySet()) membership.remove(playerId, room.id);
    }
    public void prune(long now, long retentionMs) { rooms.values().removeIf(room -> "closed".equals(room.state) && now - room.closedAt >= retentionMs); }
    public void clear() { membership.clear(); rooms.clear(); }

    public static final class Room {
        public final String id = UUID.randomUUID().toString();
        public final GameCatalog.Entry game;
        public final int capacity;
        public final Map<String, Member> members = new LinkedHashMap<>();
        public String ownerPlayerId;
        public String state = "waiting";
        public String matchId;
        public String closeReason;
        public long revision;
        public long loadingDeadline;
        public long loadDeadlineAt;
        public long seed;
        public long closedAt;
        public long finishedAt;
        public GameSession session;
        Room(GameCatalog.Entry game, int capacity, String owner) { this.game = game; this.capacity = capacity; ownerPlayerId = owner; }
    }
    public static final class Member {
        public final OnlinePlayer player;
        public final int seat;
        public boolean ready;
        public boolean connected = true;
        public String controlConnectionId;
        public long controlEpoch = 1;
        // All deadline arithmetic uses monotonic milliseconds; wall time is only a public display value.
        public long disconnectDeadline = Long.MAX_VALUE;
        Member(OnlinePlayer player, int seat, String connectionId) { this.player = player; this.seat = seat; controlConnectionId = connectionId; }
    }
}
