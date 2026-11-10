package com.yushuai.yushuai_service.online.identity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yushuai.yushuai_service.online.lobby.LobbyCoordinator;
import com.yushuai.yushuai_service.online.lobby.LobbyCoordinator.Event;
import com.yushuai.yushuai_service.online.lobby.LobbyCoordinator.Result;
import com.yushuai.yushuai_service.online.protocol.ProtocolValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import static org.junit.jupiter.api.Assertions.*;

/** No Spring context, sockets, database, or wall-clock sleeps. Public output is checked against the shared contract. */
class OnlineLobbyCoordinatorTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ProtocolValidator validator = new ProtocolValidator();
    private ObjectNode config;
    private LobbyCoordinator lobby;
    private long now;
    private int sequence;
    @BeforeEach void setUp() throws Exception {
        try (InputStream input = getClass().getResourceAsStream("/online/contracts/online-config.v1.json")) { config = (ObjectNode) mapper.readTree(input); }
        lobby = new LobbyCoordinator(new Object(), config);
    }

    @Test void catalogAndRoomSnapshotsAreServerOwnedAndPrivate() throws Exception {
        peer("owner", "o"); peer("outsider", "x");
        Result created = create("o", 4);
        JsonNode snapshot = last(created, "o", "room.snapshot");
        assertEquals("坦克大战", snapshot.path("payload").path("gameTitle").asText());
        assertEquals(2, snapshot.path("payload").path("minPlayers").asInt());
        assertEquals("owner", snapshot.path("payload").path("ownerPlayerId").asText());
        assertEquals(1, snapshot.path("payload").path("members").size());
        assertTrue(created.events.stream().noneMatch(event -> event.connectionId.equals("x")));
        assertEquals("FORBIDDEN", run("x", "room.sync", created.roomId, null, "{}").error);
        assertEquals("PLAYER_BUSY", create("o", 2).error);
        assertEquals("INVALID_MESSAGE", run("x", "room.create", null, null, "{\"gameId\":\"tank-battle\",\"capacity\":5}").error);
        assertEquals("in_room", lobby.presence().get("owner").path("status").asText());
    }

    @Test void helloWithoutSubscriptionCannotCreateOrReadPrivateLobbyState() throws Exception {
        lobby.connected("only_hello", player("owner"), now); lobby.welcomed("only_hello");
        assertEquals("NOT_READY", create("only_hello", 4).error);
        assertEquals("NOT_READY", run("only_hello", "invite.sync", null, null, "{}").error);
        assertNull(run("only_hello", "connection.activity", null, null, "{\"active\":true}").error);
        lobby.subscribed("only_hello"); assertNull(create("only_hello", 4).error);
    }

    @Test void inviteOnlyNotifiesOneMostRecentlyActiveSubscribedTab() throws Exception {
        peer("owner", "o"); peer("target", "t1"); peer("target", "t2"); peer("target", "t3"); peer("stranger", "s");
        String room = create("o", 4).roomId;
        run("t1", "connection.activity", null, null, "{\"active\":true}");
        run("t2", "connection.activity", null, null, "{\"active\":true}");
        run("t3", "connection.activity", null, null, "{\"active\":false}");
        Result sent = send("o", room, "target");
        assertEquals(4, sent.events.size());
        List<Event> notices = sent.events.stream().filter(event -> event.message.path("payload").path("notify").asBoolean()).collect(Collectors.toList());
        assertEquals(1, notices.size()); assertEquals("t2", notices.get(0).connectionId);
        assertEquals("target", notices.get(0).message.path("payload").path("invite").path("target").path("playerId").asText());
        assertEquals("坦克大战", notices.get(0).message.path("payload").path("invite").path("gameTitle").asText());
        Result declined = respond("t1", sent.inviteId, false);
        assertEquals(4, declined.events.size());
        assertTrue(declined.events.stream().noneMatch(event -> event.message.path("payload").path("notify").asBoolean()));
        Result unrelated = run("s", "invite.sync", null, null, "{}");
        assertEquals(0, last(unrelated, "s", "invite.snapshot").path("payload").path("invites").size());
    }

    @Test void inactiveTabsUseServerActivitySequenceAndCoalescingDoesNotNotifyAgain() throws Exception {
        peer("owner", "o"); peer("target", "first"); peer("target", "recent");
        String room = create("o", 4).roomId;
        Result sent = send("o", room, "target");
        assertTrue(last(sent, "recent", "invite.updated").path("payload").path("notify").asBoolean());
        Result coalesced = send("o", room, "target");
        assertEquals(sent.inviteId, coalesced.inviteId);
        assertTrue(coalesced.events.stream().noneMatch(event -> event.message.path("payload").path("notify").asBoolean()));
        assertEquals(1, last(run("o", "invite.sync", null, null, "{}"), "o", "invite.snapshot").path("payload").path("invites").size());
    }

    @Test void cooldownOutgoingAndIncomingLimitsAreIndependent() throws Exception {
        peer("owner", "o"); String room = create("o", 4).roomId;
        for (int i = 0; i < 6; i++) peer("target" + i, "t" + i);
        assertNull(send("o", room, "target0").error);
        assertEquals("RATE_LIMITED", send("o", room, "target1").error);
        for (int i = 1; i < 5; i++) { now += 2000; assertNull(send("o", room, "target" + i).error); }
        now += 2000; assertEquals("CAPACITY_REACHED", send("o", room, "target5").error);
        peer("shared", "shared");
        for (int i = 0; i < 6; i++) {
            peer("sender" + i, "s" + i); String other = create("s" + i, 2).roomId;
            assertEquals(i < 5 ? null : "CAPACITY_REACHED", send("s" + i, other, "shared").error);
        }
    }

    @Test void expiredAndUnauthorizedInvitesNeverAllocateASeat() throws Exception {
        peer("owner", "o"); peer("target", "t"); peer("other", "x"); String room = create("o", 2).roomId;
        Result sent = send("o", room, "target");
        Result forbidden = respond("x", sent.inviteId, true);
        assertEquals("FORBIDDEN", forbidden.error); assertNull(forbidden.inviteId); assertTrue(forbidden.events.isEmpty());
        now = 29999; assertEquals("pending", inviteState(run("t", "invite.sync", null, null, "{}"), "t"));
        now = 30000; Result expired = lobby.maintenance(now); validate(expired);
        assertEquals("expired", last(expired, "t", "invite.updated").path("payload").path("invite").path("state").asText());
        assertEquals("INVITE_EXPIRED", respond("t", sent.inviteId, true).error);
        assertNotNull(last(run("t", "room.current", null, null, "{}"), "t", "room.absent"));
        assertEquals(1, roomSnapshot("o").path("members").size());
    }

    @Test void acceptingOneInviteCancelsOtherRoomsWithoutRejoiningAfterLeave() throws Exception {
        peer("first", "a"); peer("second", "b"); peer("target", "t");
        String a = create("a", 2).roomId, b = create("b", 2).roomId;
        Result first = send("a", a, "target"), second = send("b", b, "target");
        JsonNode accept = message("invite.respond", null, null, "{\"inviteId\":\"" + first.inviteId + "\",\"accept\":true}");
        Result joined = lobby.execute("t", accept, now, wall()); validate(joined);
        assertEquals("accepted", last(joined, "a", "invite.updated").path("payload").path("invite").path("state").asText());
        assertEquals("player_busy", last(joined, "b", "invite.updated").path("payload").path("invite").path("reason").asText());
        assertEquals("INVITE_TERMINAL", respond("t", second.inviteId, true).error);
        assertNull(run("t", "room.leave", a, 1L, "{}").error);
        Result replay = lobby.replay("t", accept, joined.receipt()); validate(replay);
        assertEquals("accepted", last(replay, "t", "invite.updated").path("payload").path("invite").path("state").asText());
        assertNotNull(last(replay, "t", "room.absent"));
        Result sameAnswer = respond("t", first.inviteId, true);
        assertNull(sameAnswer.error); assertNotNull(last(sameAnswer, "t", "room.absent"));
        assertEquals(1, roomSnapshot("a").path("members").size());
    }

    @Test void concurrentFinalSeatAcceptsOnlyOnePlayerAndCancelsLoser() throws Exception {
        peer("owner", "o"); peer("first", "a"); peer("second", "b"); String room = create("o", 2).roomId;
        Result a = send("o", room, "first"); now += 2000; Result b = send("o", room, "second");
        JsonNode am = message("invite.respond", null, null, "{\"inviteId\":\"" + a.inviteId + "\",\"accept\":true}");
        JsonNode bm = message("invite.respond", null, null, "{\"inviteId\":\"" + b.inviteId + "\",\"accept\":true}");
        List<Result> results = parallel(() -> lobby.execute("a", am, now, wall()), () -> lobby.execute("b", bm, now, wall()));
        assertEquals(1, results.stream().filter(result -> result.error == null).count());
        assertEquals(2, roomSnapshot("o").path("members").size());
        assertEquals(0, last(run("o", "invite.sync", null, null, "{}"), "o", "invite.snapshot").path("payload").path("invites").size());
    }

    @Test void concurrentRoomsCannotReserveTheSamePlayerTwice() throws Exception {
        peer("first", "a"); peer("second", "b"); peer("target", "t1"); peer("target", "t2");
        String a = create("a", 2).roomId, b = create("b", 2).roomId;
        String ai = send("a", a, "target").inviteId, bi = send("b", b, "target").inviteId;
        JsonNode am = message("invite.respond", null, null, "{\"inviteId\":\"" + ai + "\",\"accept\":true}");
        JsonNode bm = message("invite.respond", null, null, "{\"inviteId\":\"" + bi + "\",\"accept\":true}");
        List<Result> results = parallel(() -> lobby.execute("t1", am, now, wall()), () -> lobby.execute("t2", bm, now, wall()));
        assertEquals(1, results.stream().filter(result -> result.error == null).count());
        assertEquals(3, roomSnapshot("a").path("members").size() + roomSnapshot("b").path("members").size());
    }

    @Test void aNewRoomCancelsCrossedInvitationsAndBusyPlayersCannotBeInvited() throws Exception {
        peer("a", "a"); peer("b", "b"); String a = create("a", 4).roomId;
        String invitation = send("a", a, "b").inviteId;
        Result b = create("b", 4);
        assertEquals("player_busy", last(b, "a", "invite.updated").path("payload").path("invite").path("reason").asText());
        assertEquals("INVITE_TERMINAL", respond("b", invitation, true).error);
        assertEquals("PLAYER_BUSY", send("b", b.roomId, "a").error);
    }

    @Test void liveControlRequiresClaimAndLostControlRecoversWithIncrementedEpoch() throws Exception {
        peer("owner", "first"); peer("owner", "second"); String room = create("first", 4).roomId;
        JsonNode observing = roomSnapshot("second"); assertFalse(observing.path("selfControl").path("canControl").asBoolean());
        assertEquals("STALE_CONTROL", run("second", "room.ready", room, 1L, "{\"ready\":true}").error);
        JsonNode claim = message("control.claim", room, null, "{}");
        Result claimed = lobby.execute("second", claim, now, wall()); validate(claimed);
        assertEquals(2, last(claimed, "second", "room.snapshot").path("payload").path("selfControl").path("controlEpoch").asLong());
        assertEquals("STALE_CONTROL", run("first", "room.leave", room, 1L, "{}").error);
        Result replayed = lobby.replay("second", claim, claimed.receipt()); validate(replayed);
        assertEquals(2, last(replayed, "second", "room.snapshot").path("payload").path("selfControl").path("controlEpoch").asLong());
        validate(lobby.disconnected("second", now));
        JsonNode restored = roomSnapshot("first"); assertEquals(3, restored.path("selfControl").path("controlEpoch").asLong());
        assertTrue(restored.path("selfControl").path("canControl").asBoolean());
    }

    @Test void authenticatedSecondTabPreventsDisconnectAndReadyResetEvenBeforeHello() throws Exception {
        peer("owner", "first"); String room = create("first", 4).roomId;
        run("first", "room.ready", room, 1L, "{\"ready\":true}");
        validate(lobby.connected("pending", player("owner"), now));
        validate(lobby.disconnected("first", now));
        now = 30000; validate(lobby.maintenance(now));
        lobby.welcomed("pending"); lobby.subscribed("pending");
        JsonNode snapshot = roomSnapshot("pending");
        assertTrue(snapshot.path("members").get(0).path("connected").asBoolean());
        assertTrue(snapshot.path("members").get(0).path("ready").asBoolean());
        assertEquals(2, snapshot.path("selfControl").path("controlEpoch").asLong());
    }

    @Test void disconnectGraceHasAnExactBoundaryAndDoesNotKeepPublicPresence() throws Exception {
        peer("owner", "first"); String room = create("first", 4).roomId;
        run("first", "room.ready", room, 1L, "{\"ready\":true}");
        validate(lobby.disconnected("first", now)); assertFalse(lobby.presence().containsKey("owner"));
        now = 29999; peer("owner", "restored");
        JsonNode restored = roomSnapshot("restored"); assertFalse(restored.path("members").get(0).path("ready").asBoolean());
        assertEquals(2, restored.path("selfControl").path("controlEpoch").asLong());
        validate(lobby.disconnected("restored", now));
        now += 30000; peer("owner", "too_late");
        assertNotNull(last(run("too_late", "room.current", null, null, "{}"), "too_late", "room.absent"));
        assertEquals("available", lobby.presence().get("owner").path("status").asText());
    }

    @Test void ownerTransferChoosesLowestSeatEvenIfAwayAndCancelsOldInvites() throws Exception {
        peer("owner", "o"); peer("first", "a"); peer("second", "b"); peer("target", "t"); String room = create("o", 4).roomId;
        respond("a", send("o", room, "first").inviteId, true);
        now += 2000; respond("b", send("o", room, "second").inviteId, true);
        now += 2000; send("o", room, "target");
        validate(lobby.disconnected("a", now));
        Result left = run("o", "room.leave", room, 1L, "{}");
        assertEquals("first", last(left, "b", "room.snapshot").path("payload").path("ownerPlayerId").asText());
        assertEquals("owner_left", last(left, "t", "invite.updated").path("payload").path("invite").path("reason").asText());
        now += 30000; Result timedOut = lobby.maintenance(now); validate(timedOut);
        assertEquals("second", last(timedOut, "b", "room.snapshot").path("payload").path("ownerPlayerId").asText());
    }

    @Test void startValidatesOwnerReadyAndOnlineThenOnlyLoadsUntilTimeout() throws Exception {
        peer("owner", "o"); peer("member", "m"); peer("target", "t"); String room = create("o", 4).roomId;
        assertEquals("NOT_READY", run("o", "room.start", room, 1L, "{}").error);
        respond("m", send("o", room, "member").inviteId, true);
        assertEquals("FORBIDDEN", run("m", "room.start", room, 1L, "{}").error);
        run("o", "room.ready", room, 1L, "{\"ready\":true}");
        assertEquals("NOT_ALL_READY", run("o", "room.start", room, 1L, "{}").error);
        run("m", "room.ready", room, 1L, "{\"ready\":true}");
        now += 2000; send("o", room, "target");
        Result start = run("o", "room.start", room, 1L, "{}");
        assertNull(start.error);
        assertEquals(1, start.events.stream().filter(event -> event.connectionId.equals("o") && event.message.path("type").asText().equals("game.loading")).count());
        assertEquals("loading", last(start, "o", "room.snapshot").path("payload").path("state").asText());
        assertEquals("room_started", last(start, "t", "invite.updated").path("payload").path("invite").path("reason").asText());
        assertEquals("STALE_MATCH", run("o", "game.loaded", room, 1L, "{\"rulesVersion\":\"tank-v1\",\"mapId\":\"arena-v1\"}").error);
        now += 14999; assertTrue(lobby.maintenance(now).events.isEmpty());
        now++; Result expired = lobby.maintenance(now); validate(expired);
        assertEquals("load_timeout", last(expired, "m", "room.snapshot").path("payload").path("closeReason").asText());
        assertNotNull(last(run("o", "room.current", null, null, "{}"), "o", "room.absent"));
    }

    @Test void wholeDisconnectResetsReadyAndPreventsStart() throws Exception {
        peer("owner", "o"); peer("member", "m"); String room = create("o", 2).roomId;
        respond("m", send("o", room, "member").inviteId, true);
        run("o", "room.ready", room, 1L, "{\"ready\":true}"); run("m", "room.ready", room, 1L, "{\"ready\":true}");
        validate(lobby.disconnected("m", now));
        assertEquals("NOT_ALL_READY", run("o", "room.start", room, 1L, "{}").error);
        JsonNode snapshot = roomSnapshot("o"); assertFalse(snapshot.path("members").get(1).path("ready").asBoolean());
        assertFalse(snapshot.path("members").get(1).path("connected").asBoolean());
        now = 29999; assertEquals(2, snapshot.path("members").size());
        now = 30000; validate(lobby.maintenance(now)); assertEquals(1, roomSnapshot("o").path("members").size());
    }

    @Test void roomAndInviteRegistriesRetainTerminalHistoryUntilTheRetryWindow() throws Exception {
        config.put("maxRooms", 1).put("maxInvites", 1); lobby = new LobbyCoordinator(new Object(), config);
        peer("owner", "o"); peer("target", "t"); String room = create("o", 2).roomId;
        String invite = send("o", room, "target").inviteId; respond("t", invite, false);
        now = 2000; assertEquals("CAPACITY_REACHED", send("o", room, "target").error);
        run("o", "room.leave", room, 1L, "{}");
        assertEquals("CAPACITY_REACHED", create("o", 2).error);
        now = 120000; validate(lobby.maintenance(now)); assertEquals("CAPACITY_REACHED", create("o", 2).error);
        now = 122000; validate(lobby.maintenance(now)); String fresh = create("o", 2).roomId;
        assertNotNull(fresh); assertNotEquals(room, fresh); assertNull(send("o", fresh, "target").error);
    }

    private long wall() { return 1700000000000L + now; }
    private OnlinePlayer player(String id) { return new OnlinePlayer(id, "访客" + id, "guest"); }
    private void peer(String playerId, String connectionId) { validate(lobby.connected(connectionId, player(playerId), now)); lobby.welcomed(connectionId); lobby.subscribed(connectionId); }
    private Result create(String connection, int capacity) throws Exception { return run(connection, "room.create", null, null, "{\"gameId\":\"tank-battle\",\"capacity\":" + capacity + "}"); }
    private Result send(String connection, String room, String target) throws Exception { return run(connection, "invite.send", room, 1L, "{\"gameId\":\"tank-battle\",\"targetPlayerId\":\"" + target + "\"}"); }
    private Result respond(String connection, String invite, boolean accept) throws Exception { return run(connection, "invite.respond", null, null, "{\"inviteId\":\"" + invite + "\",\"accept\":" + accept + "}"); }
    private Result run(String connection, String type, String room, Long epoch, String payload) throws Exception {
        validate(lobby.maintenance(now)); Result result = lobby.execute(connection, message(type, room, epoch, payload), now, wall()); validate(result); return result;
    }
    private JsonNode message(String type, String room, Long epoch, String payload) throws Exception {
        ObjectNode message = mapper.createObjectNode().put("version", 1).put("type", type).put("requestId", "r" + ++sequence);
        message.set("payload", mapper.readTree(payload)); if (room != null) message.put("roomId", room); if (epoch != null) message.put("controlEpoch", epoch); return message;
    }
    private JsonNode roomSnapshot(String connection) throws Exception { return last(run(connection, "room.current", null, null, "{}"), connection, "room.snapshot").path("payload"); }
    private String inviteState(Result result, String connection) { return last(result, connection, "invite.snapshot").path("payload").path("invites").get(0).path("state").asText(); }
    private JsonNode last(Result result, String connection, String type) {
        List<Event> matching = result.events.stream().filter(event -> event.connectionId.equals(connection) && event.message.path("type").asText().equals(type)).collect(Collectors.toList());
        assertFalse(matching.isEmpty(), "Missing " + type + " for " + connection); return matching.get(matching.size() - 1).message;
    }
    private void validate(Result result) { for (Event event : result.events) validator.validate(event.message, "s2c"); }
    @SafeVarargs private final List<Result> parallel(Callable<Result>... calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.length);
        try {
            List<Future<Result>> futures = new ArrayList<>(); for (Callable<Result> call : calls) futures.add(pool.submit(call));
            List<Result> results = new ArrayList<>(); for (Future<Result> future : futures) { Result result = future.get(2, TimeUnit.SECONDS); validate(result); results.add(result); } return results;
        } finally { pool.shutdownNow(); assertTrue(pool.awaitTermination(2, TimeUnit.SECONDS)); }
    }
}
