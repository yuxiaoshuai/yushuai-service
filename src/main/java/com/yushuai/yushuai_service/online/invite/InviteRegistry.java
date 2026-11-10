package com.yushuai.yushuai_service.online.invite;

import com.yushuai.yushuai_service.online.identity.OnlinePlayer;
import com.yushuai.yushuai_service.online.room.RoomRegistry.Room;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Bounded invitation history. Pending invites reserve no seat; terminal records survive the retry window. */
public final class InviteRegistry {
    private final int capacity;
    private final Map<String, Invite> invitations = new LinkedHashMap<>();
    public InviteRegistry(int capacity) { this.capacity = capacity; }
    public Invite get(String id) { return invitations.get(id); }
    public Collection<Invite> all() { return invitations.values(); }
    public boolean full() { return invitations.size() >= capacity; }
    public Invite pending(String roomId, String sender, String target) {
        for (Invite invite : invitations.values()) if (invite.pending() && invite.roomId.equals(roomId)
                && invite.sender.getPlayerId().equals(sender) && invite.target.getPlayerId().equals(target)) return invite;
        return null;
    }
    public int pendingCount(String playerId, boolean outgoing) {
        int count = 0;
        for (Invite invite : invitations.values()) if (invite.pending() && playerId.equals((outgoing ? invite.sender : invite.target).getPlayerId())) count++;
        return count;
    }
    public boolean coolingDown(String sender, long now, long cooldownMs) {
        for (Invite invite : invitations.values()) if (invite.sender.getPlayerId().equals(sender) && now - invite.createdMono < cooldownMs) return true;
        return false;
    }
    public Invite create(Room room, OnlinePlayer sender, OnlinePlayer target, long now, long wall, long ttlMs) {
        if (full()) throw new IllegalStateException("Invite registry full");
        Invite invite = new Invite(room, sender, target, now, wall, ttlMs);
        invitations.put(invite.id, invite);
        return invite;
    }
    public void terminal(Invite invite, String state, String reason, long now) {
        if (!invite.pending()) throw new IllegalStateException("Terminal invitation is immutable");
        invite.state = state; invite.reason = reason; invite.terminalAt = now;
    }
    public void prune(long now, long retentionMs) { invitations.values().removeIf(invite -> !invite.pending() && now - invite.terminalAt >= retentionMs); }
    public void clear() { invitations.clear(); }

    public static final class Invite {
        public final String id = UUID.randomUUID().toString();
        public final String roomId;
        public final String gameId;
        public final String gameTitle;
        public final OnlinePlayer sender;
        public final OnlinePlayer target;
        public final long createdMono;
        public final long deadline;
        public final long createdAt;
        public final long expiresAt;
        public String state = "pending";
        public String reason;
        public long terminalAt;
        Invite(Room room, OnlinePlayer sender, OnlinePlayer target, long now, long wall, long ttlMs) {
            roomId = room.id; gameId = room.game.id; gameTitle = room.game.title; this.sender = sender; this.target = target;
            createdMono = now; deadline = now + ttlMs; createdAt = wall; expiresAt = wall + ttlMs;
        }
        public boolean pending() { return "pending".equals(state); }
    }
}
