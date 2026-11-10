package com.yushuai.yushuai_service.online.lobby;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yushuai.yushuai_service.online.game.GameCatalog;
import com.yushuai.yushuai_service.online.game.GameSession;
import com.yushuai.yushuai_service.online.game.GameSessions;
import com.yushuai.yushuai_service.online.identity.OnlinePlayer;
import com.yushuai.yushuai_service.online.invite.InviteRegistry;
import com.yushuai.yushuai_service.online.invite.InviteRegistry.Invite;
import com.yushuai.yushuai_service.online.room.RoomRegistry;
import com.yushuai.yushuai_service.online.room.RoomRegistry.Member;
import com.yushuai.yushuai_service.online.room.RoomRegistry.Room;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Lobby/index transactions share the transport monitor. Simulation steps run outside it; no socket or database I/O. */
public final class LobbyCoordinator {
    private final Object monitor;
    private final ObjectMapper mapper = new ObjectMapper();
    private final JsonNode config;
    private final GameCatalog games = new GameCatalog();
    private final RoomRegistry rooms;
    private final InviteRegistry invites;
    private final Map<String, Peer> peers = new LinkedHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private long activitySequence;

    public LobbyCoordinator(Object monitor, JsonNode config) {
        this.monitor = monitor; this.config = config;
        rooms = new RoomRegistry(setting("maxRooms"));
        invites = new InviteRegistry(setting("maxInvites"));
    }
    private int setting(String key) { return config.path(key).asInt(); }

    public Result connected(String connectionId, OnlinePlayer player, long now) {
        synchronized (monitor) {
            Result result = maintenance(now);
            peers.put(connectionId, new Peer(connectionId, player, ++activitySequence));
            Room room = rooms.current(player.getPlayerId());
            if (room != null) {
                Member member = room.members.get(player.getPlayerId());
                if (!member.connected) {
                    member.connected = true; member.disconnectDeadline = Long.MAX_VALUE; room.revision++;
                    updateControl(room, member);
                    roomSnapshots(result, room);
                }
            }
            return result;
        }
    }
    public void welcomed(String connectionId) { synchronized (monitor) { Peer peer = peers.get(connectionId); if (peer != null) peer.welcomed = true; } }
    public void subscribed(String connectionId) { synchronized (monitor) { Peer peer = peers.get(connectionId); if (peer != null) peer.subscribed = true; } }
    public Result disconnected(String connectionId, long now) {
        synchronized (monitor) {
            Result result = new Result();
            Peer peer = peers.remove(connectionId);
            if (peer == null) return result;
            Room room = rooms.current(peer.player.getPlayerId());
            if (room == null) return result;
            Member member = room.members.get(peer.player.getPlayerId());
            boolean changed = false;
            if (connectionId.equals(member.controlConnectionId)) { member.controlConnectionId = null; changed = true; }
            // Every authenticated socket counts, including a second tab still completing hello.
            if (!hasConnection(peer.player.getPlayerId())) {
                member.connected = false; member.ready = false;
                member.disconnectDeadline = now + setting("disconnectGraceMs"); changed = true;
            }
            if (changed) { updateControl(room, member); room.revision++; controlChanged(result, room, member); roomSnapshots(result, room); }
            return result;
        }
    }

    /** A result is retained by the bounded request cache, so replay never reruns a mutation. */
    public Result execute(String connectionId, JsonNode message, long now, long wall) {
        synchronized (monitor) {
            Result result = new Result();
            Peer peer = peers.get(connectionId);
            if (peer == null || !peer.welcomed) return result.fail("NOT_READY");
            String type = message.path("type").asText();
            try {
                if (!"connection.activity".equals(type)) require(peer.subscribed, "NOT_READY");
                switch (type) {
                    case "connection.activity": peer.active = message.path("payload").path("active").asBoolean(); peer.activity = ++activitySequence; break;
                    case "invite.sync": inviteSnapshot(result, peer); break;
                    case "room.current": current(result, peer, true); {
                        Room room = rooms.current(peer.player.getPlayerId()); if (room != null) recovered(result, room, peer, wall); break;
                    }
                    case "room.create": create(result, peer, message, now); break;
                    case "invite.send": send(result, peer, message, now, wall); break;
                    case "invite.respond": respond(result, peer, message, now); break;
                    case "invite.cancel": cancel(result, peer, message, now); break;
                    case "room.sync": {
                        Room room = memberRoom(peer, message); result.roomId = room.id;
                        recoverControl(result, room, peer); snapshot(result, room, peer); recovered(result, room, peer, wall); break;
                    }
                    case "control.claim": {
                        Room room = memberRoom(peer, message); result.roomId = room.id;
                        Member member = room.members.get(peer.player.getPlayerId());
                        if (!connectionId.equals(member.controlConnectionId)) {
                            member.controlConnectionId = connectionId; member.controlEpoch++; room.revision++;
                            updateControl(room, member);
                            controlChanged(result, room, member); roomSnapshots(result, room);
                        } else snapshot(result, room, peer);
                        break;
                    }
                    case "room.ready": {
                        Room room = controlledRoom(peer, message, false); requireWaiting(room); result.roomId = room.id;
                        Member member = room.members.get(peer.player.getPlayerId());
                        boolean ready = message.path("payload").path("ready").asBoolean();
                        if (member.ready != ready) { member.ready = ready; room.revision++; }
                        roomSnapshots(result, room); break;
                    }
                    case "room.leave": {
                        Room room = controlledRoom(peer, message, false); result.roomId = room.id;
                        leave(result, room, peer.player.getPlayerId(), "left", now); result.left = true; break;
                    }
                    case "room.start": start(result, peer, message, now, wall); break;
                    case "game.loaded": loaded(result, peer, message, now, wall); break;
                    case "game.input": input(result, peer, message, now); break;
                    case "game.recover": {
                        Room room = memberRoom(peer, message); match(room, message); result.roomId = room.id;
                        require(room.session != null, "RESUME_EXPIRED"); recoverControl(result, room, peer);
                        snapshot(result, room, peer); recovered(result, room, peer, wall); break;
                    }
                    default: result.fail("NOT_READY");
                }
            } catch (BusinessFailure failure) { result.fail(failure.code); }
            if (result.inviteId != null && invites.get(result.inviteId) != null) result.inviteFallback = inviteJson(invites.get(result.inviteId));
            return result;
        }
    }

    public Result replay(String connectionId, JsonNode original, Result receipt) {
        return replay(connectionId, original, receipt, 0);
    }
    public Result replay(String connectionId, JsonNode original, Result receipt, long wall) {
        synchronized (monitor) {
            Result result = new Result();
            result.error = receipt.error;
            Peer peer = peers.get(connectionId);
            if (peer == null) return result;
            String type = original.path("type").asText();
            if (!peer.subscribed && !"connection.activity".equals(type)) return result.fail("NOT_READY");
            Room currentRoom = rooms.current(peer.player.getPlayerId());
            if ("game.recover".equals(type) && (currentRoom == null || !currentRoom.id.equals(original.path("roomId").asText())
                    || !java.util.Objects.equals(currentRoom.matchId, original.path("matchId").asText()))) return result.fail("STALE_MATCH");
            if (receipt.inviteId != null) {
                Invite invite = invites.get(receipt.inviteId);
                ObjectNode value = invite == null ? receipt.inviteFallback : inviteJson(invite);
                if (value != null) emitInvite(result, peer, value, false);
            }
            if ("invite.sync".equals(type)) inviteSnapshot(result, peer);
            if (receipt.left) emit(result, peer, "room.left", receipt.roomId, null, mapper.createObjectNode().put("reason", "left"));
            if (receipt.roomId != null || "room.current".equals(type) || "invite.respond".equals(type)) {
                current(result, peer, false);
                // A duplicate ACK alone cannot repair a lost recovery frame. Project current state without reclaiming control.
                if (currentRoom != null) recovered(result, currentRoom, peer, wall);
            }
            return result;
        }
    }

    private void create(Result result, Peer peer, JsonNode message, long now) {
        require(rooms.current(peer.player.getPlayerId()) == null, "PLAYER_BUSY");
        GameCatalog.Entry game = games.find(message.path("payload").path("gameId").asText());
        require(game != null, "NOT_FOUND");
        int capacity = message.path("payload").path("capacity").asInt();
        require(capacity >= game.minPlayers && capacity <= game.maxPlayers, "INVALID_MESSAGE");
        require(!rooms.full(), "CAPACITY_REACHED");
        Room room = rooms.create(game, capacity, peer.player, peer.id); result.roomId = room.id;
        cancelForBusyPlayer(result, peer.player.getPlayerId(), now);
        roomSnapshots(result, room);
    }
    private void send(Result result, Peer peer, JsonNode message, long now, long wall) {
        Room room = controlledRoom(peer, message, true); requireWaiting(room); result.roomId = room.id;
        require(room.game.id.equals(message.path("payload").path("gameId").asText()), "CONFLICT");
        String targetId = message.path("payload").path("targetPlayerId").asText();
        require(!targetId.equals(peer.player.getPlayerId()), "FORBIDDEN");
        OnlinePlayer target = onlinePlayer(targetId); require(target != null, "NOT_FOUND");
        require(rooms.current(targetId) == null, "PLAYER_BUSY");
        require(room.members.size() < room.capacity, "ROOM_FULL");
        Invite existing = invites.pending(room.id, peer.player.getPlayerId(), targetId);
        if (existing != null) { result.inviteId = existing.id; inviteUpdated(result, existing, false); return; }
        require(!invites.coolingDown(peer.player.getPlayerId(), now, setting("inviteCooldownMs")), "RATE_LIMITED");
        require(invites.pendingCount(peer.player.getPlayerId(), true) < setting("maxPendingInvitesPerPlayer")
                && invites.pendingCount(targetId, false) < setting("maxPendingInvitesPerPlayer"), "CAPACITY_REACHED");
        require(!invites.full(), "CAPACITY_REACHED");
        Invite invite = invites.create(room, peer.player, target, now, wall, setting("inviteTtlMs")); result.inviteId = invite.id;
        inviteUpdated(result, invite, true);
    }
    private void respond(Result result, Peer peer, JsonNode message, long now) {
        Invite invite = invites.get(message.path("payload").path("inviteId").asText()); require(invite != null, "NOT_FOUND");
        require(invite.target.getPlayerId().equals(peer.player.getPlayerId()), "FORBIDDEN"); result.inviteId = invite.id;
        boolean accept = message.path("payload").path("accept").asBoolean();
        // A second tab may answer after the first. Same terminal answer is recoverable, never a fresh join.
        if (!invite.pending()) {
            if ((accept && "accepted".equals(invite.state)) || (!accept && "declined".equals(invite.state))) {
                emitInvite(result, peer, inviteJson(invite), false); current(result, peer, false); return;
            }
            throw new BusinessFailure("expired".equals(invite.state) ? "INVITE_EXPIRED" : "INVITE_TERMINAL");
        }
        if (!accept) { terminal(result, invite, "declined", "declined", now); return; }
        Room room = rooms.get(invite.roomId); require(room != null && "waiting".equals(room.state), "ROOM_NOT_WAITING"); result.roomId = room.id;
        if (rooms.current(peer.player.getPlayerId()) != null) {
            terminal(result, invite, "cancelled", "player_busy", now); throw new BusinessFailure("PLAYER_BUSY");
        }
        if (room.members.size() >= room.capacity) {
            terminal(result, invite, "cancelled", "room_full", now); throw new BusinessFailure("ROOM_FULL");
        }
        // These checks and the index/seat update are one transaction under the transport monitor.
        rooms.join(room, peer.player, peer.id);
        terminal(result, invite, "accepted", "accepted", now);
        cancelForBusyPlayer(result, peer.player.getPlayerId(), now);
        if (room.members.size() == room.capacity) cancelRoomInvites(result, room, "room_full", now);
        roomSnapshots(result, room);
    }
    private void cancel(Result result, Peer peer, JsonNode message, long now) {
        Room room = controlledRoom(peer, message, true); requireWaiting(room); result.roomId = room.id;
        Invite invite = invites.get(message.path("payload").path("inviteId").asText()); require(invite != null, "NOT_FOUND");
        require(invite.roomId.equals(room.id) && invite.sender.getPlayerId().equals(peer.player.getPlayerId()), "FORBIDDEN"); result.inviteId = invite.id;
        if (!invite.pending()) {
            require("cancelled".equals(invite.state) && "sender_cancelled".equals(invite.reason), "INVITE_TERMINAL");
            emitInvite(result, peer, inviteJson(invite), false); return;
        }
        terminal(result, invite, "cancelled", "sender_cancelled", now);
    }
    private void start(Result result, Peer peer, JsonNode message, long now, long wall) {
        Room room = controlledRoom(peer, message, true); requireWaiting(room); result.roomId = room.id;
        require(room.members.size() >= room.game.minPlayers, "NOT_READY");
        for (Member member : room.members.values()) require(member.connected && member.ready, "NOT_ALL_READY");
        String matchId = UUID.randomUUID().toString();
        Map<String, Integer> seats = new LinkedHashMap<>();
        for (Member member : room.members.values()) seats.put(member.player.getPlayerId(), member.seat);
        long seed = random.nextInt() & 0xffffffffL;
        GameSession session = GameSessions.create(room.game.id, room.id, matchId, seats, seed, config);
        room.session = session; room.state = "loading"; room.matchId = matchId; room.revision++;
        room.loadingDeadline = now + setting("loadingTimeoutMs"); room.loadDeadlineAt = wall + setting("loadingTimeoutMs");
        room.seed = seed;
        for (Member member : room.members.values()) updateControl(room, member);
        cancelRoomInvites(result, room, "room_started", now); roomSnapshots(result, room);
    }
    private void current(Result result, Peer peer, boolean recover) {
        Room room = rooms.current(peer.player.getPlayerId());
        if (room == null) emit(result, peer, "room.absent", null, null, mapper.createObjectNode());
        else { result.roomId = room.id; if (recover) recoverControl(result, room, peer); snapshot(result, room, peer); }
    }
    private void updateControl(Room room, Member member) {
        if (room.session != null) room.session.control(member.player.getPlayerId(), member.controlConnectionId, member.controlEpoch, member.connected);
    }
    private void match(Room room, JsonNode message) {
        require(room.matchId != null && room.matchId.equals(message.path("matchId").asText()), "STALE_MATCH");
    }
    private void loaded(Result result, Peer peer, JsonNode message, long now, long wall) {
        Room room = controlledRoom(peer, message, false); match(room, message); result.roomId = room.id;
        require(room.session != null && ("loading".equals(room.state) || "playing".equals(room.state)), "NOT_READY");
        String error = room.session.loaded(peer.player.getPlayerId(), peer.id, message.path("controlEpoch").asLong(),
                message.path("payload").path("rulesVersion").asText(), message.path("payload").path("mapId").asText(), now);
        if (error != null) throw new BusinessFailure(error);
        if ("loading".equals(room.state) && room.session.started()) {
            room.state = "playing"; room.revision++; roomSnapshots(result, room);
            // Initial tick0 is a control barrier, not a replaceable periodic snapshot.
            GameSession.View view = room.session.view(wall);
            for (Peer recipient : peers.values()) if (recipient.subscribed && room.members.containsKey(recipient.player.getPlayerId()))
                emitGame(result, recipient, "game.snapshot", room, view.tick, view.snapshot, false);
        }
    }
    private void input(Result result, Peer peer, JsonNode message, long now) {
        Room room = controlledRoom(peer, message, false); match(room, message);
        require("playing".equals(room.state) && room.session != null, "NOT_READY");
        String error = room.session.input(peer.player.getPlayerId(), peer.id, message.path("controlEpoch").asLong(), message.path("inputSeq").asInt(),
                message.path("payload").path("direction").asText(), message.path("payload").path("fire").asBoolean(), now);
        if (error != null) throw new BusinessFailure(error);
    }
    private void recovered(Result result, Room room, Peer peer, long wall) {
        if (room.session == null || (!"playing".equals(room.state) && !"finished".equals(room.state))) return;
        Member member = room.members.get(peer.player.getPlayerId()); if (member == null) return;
        GameSession.View view = room.session.view(wall);
        ObjectNode payload = mapper.createObjectNode().put("controlEpoch", member.controlEpoch).put("mapId", room.game.mapId).put("seed", room.seed);
        payload.set("selfControl", selfControl(member, peer)); payload.set("staticMap", room.session.staticMap());
        payload.set("snapshot", view.snapshot); if (view.result == null) payload.putNull("result"); else payload.set("result", view.result);
        emitGame(result, peer, "game.recovered", room, view.tick, payload, false);
    }
    /** Copy under the index monitor; workers never hold it while advancing a world. */
    public List<GameSession> gameSessions() {
        synchronized (monitor) {
            List<GameSession> result = new ArrayList<>();
            for (Room room : rooms.all()) if ("playing".equals(room.state) && room.session != null) result.add(room.session);
            return result;
        }
    }
    public Result publishGame(GameSession session, long now, long wall) {
        synchronized (monitor) {
            Result result = new Result(); Room room = rooms.get(session.roomId());
            if (room == null || room.session != session || !"playing".equals(room.state)) return result;
            // Re-project under the lobby transaction so an intervening takeover cannot publish an old epoch afterward.
            GameSession.View view = session.view(wall);
            for (Peer recipient : peers.values()) if (recipient.subscribed && room.members.containsKey(recipient.player.getPlayerId()))
                emitGame(result, recipient, "game.snapshot", room, view.tick, view.snapshot, view.result == null);
            if (view.result != null) {
                room.state = "finished"; room.finishedAt = now; room.revision++; roomSnapshots(result, room);
                for (Peer recipient : peers.values()) if (recipient.subscribed && room.members.containsKey(recipient.player.getPlayerId()))
                    emitGame(result, recipient, "game.finished", room, view.tick, view.result, false);
            }
            return result;
        }
    }
    public Result failGame(GameSession session, long now) {
        synchronized (monitor) {
            Result result = new Result(); Room room = rooms.get(session.roomId());
            if (room != null && room.session == session) closeRoom(result, room, "server_error", now);
            return result;
        }
    }
    private void emitGame(Result result, Peer peer, String type, Room room, int tick, ObjectNode payload, boolean replaceable) {
        ObjectNode message = mapper.createObjectNode().put("version", 1).put("type", type).put("roomId", room.id).put("matchId", room.matchId).put("serverTick", tick);
        message.putNull("requestId"); message.set("payload", payload);
        result.events.add(new Event(peer.id, message, replaceable ? room.id + "/" + room.matchId : null));
    }
    private void recoverControl(Result result, Room room, Peer peer) {
        Member member = room.members.get(peer.player.getPlayerId());
        if (member.controlConnectionId == null || !peers.containsKey(member.controlConnectionId)) {
            member.controlConnectionId = peer.id; member.controlEpoch++; room.revision++;
            updateControl(room, member);
            controlChanged(result, room, member); roomSnapshots(result, room);
        }
    }
    private Room memberRoom(Peer peer, JsonNode message) {
        Room room = rooms.get(message.path("roomId").asText()); require(room != null, "NOT_FOUND");
        require(room == rooms.current(peer.player.getPlayerId()), "FORBIDDEN"); return room;
    }
    private Room controlledRoom(Peer peer, JsonNode message, boolean owner) {
        Room room = memberRoom(peer, message); Member member = room.members.get(peer.player.getPlayerId());
        require(peer.id.equals(member.controlConnectionId) && member.controlEpoch == message.path("controlEpoch").asLong(), "STALE_CONTROL");
        require(!owner || room.ownerPlayerId.equals(peer.player.getPlayerId()), "FORBIDDEN"); return room;
    }
    private void requireWaiting(Room room) { require("waiting".equals(room.state), "ROOM_NOT_WAITING"); }
    private void leave(Result result, Room room, String playerId, String reason, long now) {
        if ("loading".equals(room.state)) { closeRoom(result, room, "member_left", now); return; }
        require("waiting".equals(room.state) || "playing".equals(room.state) || "finished".equals(room.state), "NOT_READY");
        if (room.session != null) room.session.leave(playerId);
        boolean owner = room.ownerPlayerId.equals(playerId);
        rooms.remove(room, playerId);
        for (Peer peer : peers.values()) if (peer.welcomed && peer.player.getPlayerId().equals(playerId))
            emit(result, peer, "room.left", room.id, null, mapper.createObjectNode().put("reason", reason));
        if (owner) {
            cancelRoomInvites(result, room, "owner_left", now);
            Member next = room.members.values().stream().min(Comparator.comparingInt(member -> member.seat)).orElse(null);
            room.ownerPlayerId = next == null ? null : next.player.getPlayerId();
        }
        if (room.members.isEmpty()) closeRoom(result, room, "empty", now); else roomSnapshots(result, room);
    }
    private void closeRoom(Result result, Room room, String reason, long now) {
        if ("closed".equals(room.state)) return;
        if (room.session != null) { room.session.close(); room.session = null; }
        rooms.close(room, reason, now); cancelRoomInvites(result, room, "room_closed", now); roomSnapshots(result, room);
        for (Peer peer : peers.values()) if (peer.welcomed && room.members.containsKey(peer.player.getPlayerId()))
            emit(result, peer, "room.left", room.id, null, mapper.createObjectNode().put("reason", "room_closed"));
    }
    private void cancelForBusyPlayer(Result result, String playerId, long now) {
        for (Invite invite : invites.all()) if (invite.pending() && (invite.target.getPlayerId().equals(playerId) || invite.sender.getPlayerId().equals(playerId)))
            terminal(result, invite, "cancelled", "player_busy", now);
    }
    private void cancelRoomInvites(Result result, Room room, String reason, long now) {
        for (Invite invite : invites.all()) if (invite.pending() && invite.roomId.equals(room.id)) terminal(result, invite, "cancelled", reason, now);
    }
    private void terminal(Result result, Invite invite, String state, String reason, long now) {
        invites.terminal(invite, state, reason, now); inviteUpdated(result, invite, false);
    }
    public Result maintenance(long now) {
        synchronized (monitor) {
            Result result = new Result();
            for (Invite invite : invites.all()) if (invite.pending() && now >= invite.deadline) terminal(result, invite, "expired", "expired", now);
            for (Room room : rooms.all()) {
                if ("loading".equals(room.state) && now >= room.loadingDeadline) closeRoom(result, room, "load_timeout", now);
                if ("finished".equals(room.state) && now - room.finishedAt >= setting("finishedRetentionMs")) closeRoom(result, room, "finished", now);
                if ("closed".equals(room.state)) continue;
                for (Member member : new ArrayList<>(room.members.values())) if (!member.connected && now >= member.disconnectDeadline) {
                    leave(result, room, member.player.getPlayerId(), "disconnect_timeout", now);
                    if ("closed".equals(room.state)) break;
                }
            }
            invites.prune(now, setting("inviteRetentionMs")); rooms.prune(now, setting("requestCacheTtlMs"));
            return result;
        }
    }
    public void clear() { synchronized (monitor) { for (Room room : rooms.all()) if (room.session != null) room.session.close(); peers.clear(); rooms.clear(); invites.clear(); } }

    /** Room seats survive disconnect, but the public online list contains only welcomed connections. */
    public Map<String, ObjectNode> presence() {
        synchronized (monitor) {
            Map<String, ObjectNode> result = new LinkedHashMap<>();
            for (Peer peer : peers.values()) if (peer.welcomed) {
                Room room = rooms.current(peer.player.getPlayerId());
                result.put(peer.player.getPlayerId(), publicPresence(peer.player, room == null ? "available" : "playing".equals(room.state) ? "playing" : "in_room"));
            }
            return result;
        }
    }
    private ObjectNode publicPresence(OnlinePlayer player, String status) { ObjectNode node = mapper.valueToTree(player); node.put("status", status); return node; }
    private boolean hasConnection(String playerId) { for (Peer peer : peers.values()) if (peer.player.getPlayerId().equals(playerId)) return true; return false; }
    private OnlinePlayer onlinePlayer(String playerId) { for (Peer peer : peers.values()) if (peer.welcomed && peer.player.getPlayerId().equals(playerId)) return peer.player; return null; }
    private void inviteSnapshot(Result result, Peer peer) {
        ArrayNode array = mapper.createArrayNode();
        for (Invite invite : invites.all()) if (invite.pending() && (invite.sender.getPlayerId().equals(peer.player.getPlayerId()) || invite.target.getPlayerId().equals(peer.player.getPlayerId()))) array.add(inviteJson(invite));
        ObjectNode payload = mapper.createObjectNode(); payload.set("invites", array); emit(result, peer, "invite.snapshot", null, null, payload);
    }
    private ObjectNode inviteJson(Invite invite) {
        ObjectNode node = mapper.createObjectNode().put("inviteId", invite.id).put("roomId", invite.roomId).put("gameId", invite.gameId).put("gameTitle", invite.gameTitle);
        node.set("sender", mapper.valueToTree(invite.sender)); node.set("target", mapper.valueToTree(invite.target));
        node.put("targetPlayerId", invite.target.getPlayerId()).put("state", invite.state).put("createdAt", invite.createdAt).put("expiresAt", invite.expiresAt);
        if (invite.reason == null) node.putNull("reason"); else node.put("reason", invite.reason); return node;
    }
    private void inviteUpdated(Result result, Invite invite, boolean notify) {
        Peer selected = null;
        for (Peer peer : peers.values()) if (peer.subscribed && peer.player.getPlayerId().equals(invite.target.getPlayerId())) {
            if (selected == null || (peer.active && !selected.active) || (peer.active == selected.active && peer.activity > selected.activity)) selected = peer;
        }
        ObjectNode value = inviteJson(invite);
        for (Peer peer : peers.values()) if (peer.subscribed && (peer.player.getPlayerId().equals(invite.target.getPlayerId()) || peer.player.getPlayerId().equals(invite.sender.getPlayerId())))
            emitInvite(result, peer, value, notify && peer == selected && invite.pending());
    }
    private void emitInvite(Result result, Peer peer, ObjectNode value, boolean notify) {
        ObjectNode payload = mapper.createObjectNode().put("notify", notify); payload.set("invite", value); emit(result, peer, "invite.updated", null, null, payload);
    }
    private ObjectNode selfControl(Member member, Peer peer) {
        ObjectNode payload = mapper.createObjectNode().put("controlEpoch", member.controlEpoch).put("canControl", peer.id.equals(member.controlConnectionId));
        if (member.controlConnectionId == null) payload.putNull("connectionId"); else payload.put("connectionId", member.controlConnectionId); return payload;
    }
    private void controlChanged(Result result, Room room, Member member) {
        for (Peer peer : peers.values()) if (peer.welcomed && peer.player.getPlayerId().equals(member.player.getPlayerId())) {
            ObjectNode payload = mapper.createObjectNode(); payload.set("selfControl", selfControl(member, peer)); emit(result, peer, "control.changed", room.id, null, payload);
        }
    }
    private void roomSnapshots(Result result, Room room) { for (Peer peer : peers.values()) if (peer.welcomed && room.members.containsKey(peer.player.getPlayerId())) snapshot(result, room, peer); }
    private void snapshot(Result result, Room room, Peer peer) {
        Member self = room.members.get(peer.player.getPlayerId()); if (self == null) return;
        ObjectNode payload = mapper.createObjectNode().put("revision", room.revision).put("gameId", room.game.id).put("gameTitle", room.game.title)
                .put("minPlayers", room.game.minPlayers).put("state", room.state).put("capacity", room.capacity);
        if (room.ownerPlayerId == null) payload.putNull("ownerPlayerId"); else payload.put("ownerPlayerId", room.ownerPlayerId);
        if (room.matchId == null) payload.putNull("matchId"); else payload.put("matchId", room.matchId);
        if (room.closeReason == null) payload.putNull("closeReason"); else payload.put("closeReason", room.closeReason);
        ArrayNode members = mapper.createArrayNode();
        room.members.values().stream().sorted(Comparator.comparingInt(member -> member.seat)).forEach(member -> {
            ObjectNode value = mapper.valueToTree(member.player); value.put("seat", member.seat).put("ready", member.ready).put("connected", member.connected); members.add(value);
        });
        payload.set("members", members); payload.set("selfControl", selfControl(self, peer)); emit(result, peer, "room.snapshot", room.id, null, payload);
        if ("loading".equals(room.state)) loading(result, room, peer);
    }
    private void loading(Result result, Room room, Peer peer) {
        ObjectNode payload = mapper.createObjectNode().put("rulesVersion", room.game.rulesVersion).put("mapId", room.game.mapId).put("seed", room.seed).put("loadDeadlineAt", room.loadDeadlineAt)
                .put("serverTime", room.loadDeadlineAt - setting("loadingTimeoutMs"));
        payload.set("staticMap", room.session.staticMap());
        ArrayNode players = mapper.createArrayNode();
        for (Member member : room.members.values()) players.add(mapper.createObjectNode().put("playerId", member.player.getPlayerId()).put("seat", member.seat));
        payload.set("players", players); emit(result, peer, "game.loading", room.id, room.matchId, payload);
    }
    private void emit(Result result, Peer peer, String type, String roomId, String matchId, ObjectNode payload) {
        ObjectNode message = mapper.createObjectNode().put("version", 1).put("type", type); message.putNull("requestId"); message.set("payload", payload);
        if (roomId != null) message.put("roomId", roomId); if (matchId != null) message.put("matchId", matchId);
        result.events.add(new Event(peer.id, message));
    }
    private static void require(boolean condition, String code) { if (!condition) throw new BusinessFailure(code); }
    private static final class BusinessFailure extends RuntimeException {
        final String code;
        BusinessFailure(String code) { super(code, null, false, false); this.code = code; }
    }
    private static final class Peer {
        final String id; final OnlinePlayer player;
        boolean welcomed, subscribed, active;
        long activity;
        Peer(String id, OnlinePlayer player, long sequence) { this.id = id; this.player = player; activity = sequence; }
    }
    public static final class Result {
        public final List<Event> events = new ArrayList<>();
        public String error;
        public String roomId;
        public String inviteId;
        public ObjectNode inviteFallback;
        public boolean left;
        Result fail(String code) { error = code; return this; }
        public boolean retryable() { return "RATE_LIMITED".equals(error) || "CAPACITY_REACHED".equals(error); }
        /** The retry receipt needs references/outcome, not an unbounded copy of every recipient's events. */
        public Result receipt() {
            Result copy = new Result(); copy.error = error; copy.roomId = roomId; copy.inviteId = inviteId; copy.inviteFallback = inviteFallback; copy.left = left; return copy;
        }
    }
    public static final class Event {
        public final String connectionId;
        public final ObjectNode message;
        public final String snapshotKey;
        Event(String connectionId, ObjectNode message) { this(connectionId, message, null); }
        Event(String connectionId, ObjectNode message, String snapshotKey) { this.connectionId = connectionId; this.message = message; this.snapshotKey = snapshotKey; }
    }
}
