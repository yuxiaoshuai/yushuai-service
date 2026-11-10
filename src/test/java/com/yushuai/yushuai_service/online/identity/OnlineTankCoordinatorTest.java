package com.yushuai.yushuai_service.online.identity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yushuai.yushuai_service.online.protocol.ProtocolValidator;
import com.yushuai.yushuai_service.online.transport.OnlinePresenceCoordinator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.socket.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Authenticated automated clients exercise the actual protocol dispatcher; only transport/time are controlled. */
class OnlineTankCoordinatorTest {
    private final ObjectMapper json=new ObjectMapper();
    private final ProtocolValidator validator=new ProtocolValidator();
    private AtomicLong clock;
    private OnlinePresenceCoordinator server;
    private Manual sends;
    private int requestId, socketId;
    @BeforeEach void setup() {
        clock=new AtomicLong(); sends=new Manual();
        OnlineIdentityService identities=mock(OnlineIdentityService.class); when(identities.isActive(any())).thenReturn(true);
        server=new OnlinePresenceCoordinator(identities,clock::get,()->1700000000000L+clock.get(),sends,mock(ScheduledExecutorService.class),false);
    }
    @AfterEach void cleanup() { server.close(); sends.runAll(); }
    private ObjectNode obj(){return json.createObjectNode();}
    private Client connect(String id) throws Exception {
        Client client=new Client(id,"socket_"+(++socketId));
        when(client.socket.getId()).thenReturn(client.socketId); when(client.socket.isOpen()).thenAnswer(call->client.close==null);
        doAnswer(call->{ WebSocketMessage<?> message=call.getArgument(0); if(message instanceof TextMessage) {
            JsonNode frame=validator.parse(((TextMessage)message).getPayload(),"s2c"); client.frames.add(frame);
            assertFalse(frame.toString().contains("private-binding"));
        } return null; }).when(client.socket).sendMessage(any());
        doAnswer(call->{client.close=call.getArgument(0);return null;}).when(client.socket).close(any());
        server.connected(client.socket,new OnlinePrincipal(new OnlinePlayer(id,"Visitor","guest"),"private-binding",1,Long.MAX_VALUE));
        send(client,"connection.hello",obj().put("tabId","same-untrusted-tab"),null);
        ack(send(client,"online.subscribe",obj(),null)); return client;
    }
    private ObjectNode context(Client client, boolean match, boolean control) {
        JsonNode room=last(client,"room.snapshot"); ObjectNode value=obj().put("roomId",room.path("roomId").asText());
        if(match)value.put("matchId",room.path("payload").path("matchId").asText());
        if(control)value.put("controlEpoch",room.path("payload").path("selfControl").path("controlEpoch").asLong()); return value;
    }
    private JsonNode send(Client client,String type,ObjectNode payload,ObjectNode context) {
        ObjectNode message=obj().put("version",1).put("type",type).put("requestId","req_"+(++requestId)); message.set("payload",payload);
        if(context!=null)message.setAll(context);
        server.text(client.socket,message.toString()); sends.runAll();
        for(int i=client.frames.size()-1;i>=0;i--)if(client.frames.get(i).path("requestId").equals(message.path("requestId")))return client.frames.get(i);
        return null;
    }
    private void ack(JsonNode message){assertNotNull(message);assertEquals("ack",message.path("type").asText(),message.toString());}
    private JsonNode last(Client client,String type){ for(int i=client.frames.size()-1;i>=0;i--)if(type.equals(client.frames.get(i).path("type").asText()))return client.frames.get(i);throw new AssertionError("Missing "+type);}
    private List<Client> room(int count,boolean load) throws Exception {
        List<Client> players=new ArrayList<>();for(int i=0;i<count;i++)players.add(connect("player_"+socketId+"_"+i));
        Client owner=players.get(0); ack(send(owner,"room.create",obj().put("gameId","tank-battle").put("capacity",count),null));
        for(int i=1;i<count;i++) {
            if(i>1)clock.addAndGet(2100);
            Client target=players.get(i); ack(send(owner,"invite.send",obj().put("gameId","tank-battle").put("targetPlayerId",target.id),context(owner,false,true)));
            String invitation=last(target,"invite.updated").path("payload").path("invite").path("inviteId").asText();
            ack(send(target,"invite.respond",obj().put("inviteId",invitation).put("accept",true),null));
        }
        for(Client player:players)ack(send(player,"room.ready",obj().put("ready",true),context(player,false,true)));
        ack(send(owner,"room.start",obj(),context(owner,false,true)));
        if(load)for(Client player:players)ack(send(player,"game.loaded",obj().put("rulesVersion","tank-v1").put("mapId","arena-v1"),context(player,true,true)));
        return players;
    }
    private JsonNode input(Client client,int seq,String direction,boolean fire){return send(client,"game.input",obj().put("direction",direction).put("fire",fire),context(client,true,true).put("inputSeq",seq));}
    private void step(long now){clock.set(now);server.advanceGames();sends.runAll();}
    private JsonNode tank(Client viewer,String id){for(JsonNode tank:last(viewer,"game.snapshot").path("payload").path("tanks"))if(id.equals(tank.path("playerId").asText()))return tank;throw new AssertionError("Missing tank");}

    @ParameterizedTest @ValueSource(ints={2,3,4})
    void automatedClientsCompleteTheSameBattleAndReceiveOneAuthoritativeResult(int count) throws Exception {
        List<Client> players=room(count,true);Client owner=players.get(0);long began=clock.get(); int[] sequences=new int[count];
        for(Client player:players)assertEquals(0,last(player,"game.snapshot").path("serverTick").asInt());
        boolean finished=false;
        for(int tick=1;tick<=1200&&!finished;tick++) {
            clock.set(began+((tick-1)*1000L+29)/30);
            if(tick%2==1)for(int seat=0;seat<count;seat++) {
                Client player=players.get(seat);if(!tank(owner,player.id).path("alive").asBoolean())continue;
                String direction;boolean fire=false;
                if(seat==0){direction=tick<=11?"up":tick==13?"right":tick>=501?"left":"none";fire=tick>=13;}
                else if(seat==3){direction=tick<=200?"up":tick<=212?"left":tick<=400?"up":"none";}
                else if(seat==1) direction=tick<=11?"right":tick<=210?"up":"none";
                else direction=tick<=200?"up":"none";
                JsonNode reply=input(player,++sequences[seat],direction,fire);
                assertNull(reply,"valid input has snapshot acknowledgment only: "+reply);
            }
            step(began+(tick*1000L+29)/30);
            finished=owner.frames.stream().anyMatch(frame->"game.finished".equals(frame.path("type").asText()));
        }
        assertTrue(finished,"real movement and projectiles must complete this scripted encounter: "+last(owner,"game.snapshot"));
        JsonNode result=last(owner,"game.finished");assertEquals("last_alive",result.path("payload").path("reason").asText());
        assertEquals(owner.id,result.path("payload").path("winnerPlayerId").asText());
        assertEquals(3,tank(owner,owner.id).path("hp").asInt());
        for(int i=1;i<count;i++)assertEquals(0,tank(owner,players.get(i).id).path("hp").asInt());
        for(Client player:players) {
            assertEquals(result,last(player,"game.finished"));
            assertEquals(1,player.frames.stream().filter(frame->"game.finished".equals(frame.path("type").asText())).count());
            assertFalse(player.frames.stream().anyMatch(frame->"error".equals(frame.path("type").asText())));
        }
        for(int i=0;i<10;i++)step(clock.get()+100);
        assertEquals(1,owner.frames.stream().filter(frame->"game.finished".equals(frame.path("type").asText())).count());
        ack(send(owner,"game.recover",obj().put("lastServerTick",0),context(owner,true,false)));
        JsonNode recovered=last(owner,"game.recovered"); assertEquals(result.path("payload"),recovered.path("payload").path("result"));
        assertEquals(20,recovered.path("payload").path("staticMap").path("grid").size());
        clock.addAndGet(30000);send(owner,"connection.ping",obj(),null);server.maintenance();sends.runAll();
        assertEquals("closed",last(owner,"room.snapshot").path("payload").path("state").asText());
        assertEquals("finished",last(owner,"room.snapshot").path("payload").path("closeReason").asText());
        assertEquals(0,server.pendingGameTasks());
    }

    @Test void inputsCannotAccelerateTheWorldAndOldControlOrMatchCannotWrite() throws Exception {
        List<Client> players=room(2,true);Client a=players.get(0),b=players.get(1);long began=clock.get();
        for(int seq=1;seq<=20;seq++)assertNull(input(a,seq,"right",false));
        assertEquals("RATE_LIMITED",input(a,21,"right",false).path("payload").path("code").asText());
        assertEquals(0,last(a,"game.snapshot").path("serverTick").asInt());step(began+67);
        assertEquals(72000,tank(a,a.id).path("x").asInt());assertEquals(20,tank(a,a.id).path("lastInputSeq").asInt());
        Client tab=connect(a.id);ack(send(tab,"room.current",obj(),null));
        assertFalse(last(tab,"room.snapshot").path("payload").path("selfControl").path("canControl").asBoolean());
        ack(send(tab,"control.claim",obj(),context(tab,false,false)));
        assertEquals(2,last(tab,"room.snapshot").path("payload").path("selfControl").path("controlEpoch").asInt());
        // Let the transport rate window pass; authority must still reject the old connection even with the new epoch.
        clock.set(began+1001);
        assertEquals("STALE_CONTROL",input(a,22,"down",true).path("payload").path("code").asText());
        ObjectNode stale=context(tab,true,true).put("matchId","another-match").put("inputSeq",1);
        assertEquals("STALE_MATCH",send(tab,"game.input",obj().put("direction","right").put("fire",true),stale).path("payload").path("code").asText());
        step(began+1001);assertEquals(72000,tank(b,a.id).path("x").asInt());assertEquals(0,tank(b,a.id).path("lastInputSeq").asInt());
        ack(send(tab,"game.recover",obj().put("lastServerTick",999999),context(tab,true,false)));
        JsonNode recovered=last(tab,"game.recovered");assertTrue(recovered.path("payload").path("selfControl").path("canControl").asBoolean());
        assertEquals(2,recovered.path("payload").path("controlEpoch").asInt());assertTrue(recovered.path("serverTick").asInt()<999999);
        Client outsider=connect("outsider");
        assertEquals("FORBIDDEN",send(outsider,"game.input",obj().put("direction","up").put("fire",true),context(tab,true,true).put("inputSeq",1)).path("payload").path("code").asText());
    }

    @Test void forgedCoordinatesAndHitsAreRejectedWithoutDamagingAnyone() throws Exception {
        List<Client> players=room(2,true);Client a=players.get(0),b=players.get(1);
        send(a,"game.input",obj().put("direction","right").put("fire",true).put("x",900000).put("hp",999).put("hitPlayerId",b.id),context(a,true,true).put("inputSeq",1));
        assertNotNull(a.close);assertEquals(1008,a.close.getCode());step(clock.get()+100);
        assertEquals(3,tank(b,b.id).path("hp").asInt());assertEquals(66000,tank(b,a.id).path("x").asInt());
    }

    @Test void delayedStartAckAndDuplicateLoadedNeverAllocateOrRestartAnotherMatch() throws Exception {
        List<Client> players=room(2,false); Client owner=players.get(0),guest=players.get(1);
        String match=last(owner,"room.snapshot").path("payload").path("matchId").asText();
        String originalRequest=last(owner,"ack").path("requestId").asText();
        ObjectNode start=context(owner,false,true).put("requestId",originalRequest);
        JsonNode replay=send(owner,"room.start",obj(),start); ack(replay);
        assertTrue(replay.path("payload").path("duplicate").asBoolean());
        assertEquals("ROOM_NOT_WAITING",send(owner,"room.start",obj(),context(owner,false,true)).path("payload").path("code").asText());
        assertEquals(match,last(owner,"room.snapshot").path("payload").path("matchId").asText());
        clock.addAndGet(1001); // Normal commands have their own 10Hz budget; this test targets replay, not that limit.
        for(Client player:players)ack(send(player,"game.loaded",obj().put("rulesVersion","tank-v1").put("mapId","arena-v1"),context(player,true,true)));
        step(clock.get()+67);
        int tick=last(guest,"game.snapshot").path("serverTick").asInt(); assertEquals(2,tick);
        ack(send(owner,"game.loaded",obj().put("rulesVersion","tank-v1").put("mapId","arena-v1"),context(owner,true,true)));
        replay=send(owner,"room.start",obj(),start); ack(replay);
        assertTrue(replay.path("payload").path("duplicate").asBoolean());
        assertEquals(match,last(owner,"game.recovered").path("matchId").asText());
        assertEquals(tick,last(owner,"game.recovered").path("serverTick").asInt());
        assertEquals(1,guest.frames.stream().filter(frame->"game.snapshot".equals(frame.path("type").asText())&&frame.path("serverTick").asInt()==0).count());
    }

    @Test void loadingTimeoutCancelsResourcesAndNeverProducesAFakeResult() throws Exception {
        List<Client> players=room(2,false);Client a=players.get(0),b=players.get(1);long began=clock.get();
        ObjectNode oldMatch=context(b,true,true);
        ack(send(a,"game.loaded",obj().put("rulesVersion","tank-v1").put("mapId","arena-v1"),context(a,true,true)));
        // The wire contract permits arena-v1 only: an unknown map is rejected before command dispatch,
        // with an uncorrelated protocol error and socket close, rather than the inner session's CONFLICT.
        assertNull(send(b,"game.loaded",obj().put("rulesVersion","tank-v1").put("mapId","unavailable-map"),oldMatch));
        assertEquals("INVALID_MESSAGE",last(b,"error").path("payload").path("code").asText());
        assertNotNull(b.close); assertEquals(1008,b.close.getCode());
        step(began+10000);assertFalse(a.frames.stream().anyMatch(frame->"game.snapshot".equals(frame.path("type").asText())));
        clock.set(began+15000);server.maintenance();sends.runAll();
        assertEquals("load_timeout",last(a,"room.snapshot").path("payload").path("closeReason").asText());
        assertFalse(b.frames.stream().anyMatch(frame->"game.finished".equals(frame.path("type").asText())));
        assertEquals(0,server.pendingGameTasks());
        Client returned=connect(b.id);
        ack(send(returned,"room.create",obj().put("gameId","tank-battle").put("capacity",2),null));
        assertEquals("waiting",last(returned,"room.snapshot").path("payload").path("state").asText());
        assertEquals("FORBIDDEN",send(returned,"game.loaded",obj().put("rulesVersion","tank-v1").put("mapId","arena-v1"),oldMatch).path("payload").path("code").asText());
    }

    @Test void lostRecoveryFramesCanBeReplayedWithoutMutatingControlOrRestoringAnotherMatch() throws Exception {
        Client a=room(2,true).get(0);ObjectNode context=context(a,true,false).put("requestId","recover-once");
        ack(send(a,"game.recover",obj().put("lastServerTick",0),context));
        a.frames.removeIf(frame->"game.recovered".equals(frame.path("type").asText()));
        JsonNode duplicate=send(a,"game.recover",obj().put("lastServerTick",0),context);ack(duplicate);
        assertTrue(duplicate.path("payload").path("duplicate").asBoolean());
        assertEquals(1,last(a,"game.recovered").path("payload").path("controlEpoch").asInt());
        clock.addAndGet(1001);
        for(String type:new String[]{"room.current","room.sync"}) {
            ObjectNode scope="room.sync".equals(type)?context(a,false,false):obj();scope.put("requestId","retry-"+type.replace('.','-'));
            ack(send(a,type,obj(),scope));a.frames.removeIf(frame->"game.recovered".equals(frame.path("type").asText()));
            ack(send(a,type,obj(),scope));assertEquals(1,last(a,"game.recovered").path("payload").path("controlEpoch").asInt());
        }
        ack(send(a,"room.leave",obj(),context(a,false,true)));
        ack(send(a,"room.create",obj().put("gameId","tank-battle").put("capacity",2),null));
        a.frames.removeIf(frame->"game.recovered".equals(frame.path("type").asText()));
        assertEquals("STALE_MATCH",send(a,"game.recover",obj().put("lastServerTick",0),context).path("payload").path("code").asText());
        assertFalse(a.frames.stream().anyMatch(frame->"game.recovered".equals(frame.path("type").asText())));
    }

    @Test void hostDisconnectDoesNotStopOthersAndGraceExpiryEliminatesWithoutResurrection() throws Exception {
        List<Client> players=room(2,true);Client a=players.get(0),b=players.get(1);long began=clock.get();
        assertNull(input(a,1,"right",true));step(began+67);int x=tank(b,a.id).path("x").asInt();
        server.disconnected(a.socket);sends.runAll();
        step(began+167);assertEquals(x,tank(b,a.id).path("x").asInt());assertFalse(tank(b,a.id).path("connected").asBoolean());
        assertTrue(last(b,"game.snapshot").path("serverTick").asInt()>2);
        clock.set(began+30067);send(b,"connection.ping",obj(),null);server.maintenance();sends.runAll();step(clock.get()+34);
        assertEquals(b.id,last(b,"game.finished").path("payload").path("winnerPlayerId").asText());
        Client late=connect(a.id);ack(send(late,"room.current",obj(),null));assertEquals("room.absent",last(late,"room.absent").path("type").asText());
        assertEquals("FORBIDDEN",send(late,"game.recover",obj().put("lastServerTick",0),context(b,true,false)).path("payload").path("code").asText());
    }

    @Test void blockedSocketDoesNotHoldSimulationOrOtherRoomsAndCongestionClosesExplicitly() throws Exception {
        List<Client> first=room(2,true),second=room(2,true);Client slow=first.get(0),fast=second.get(0);
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);ExecutorService blocked=Executors.newSingleThreadExecutor();
        doAnswer(call->{WebSocketMessage<?> message=call.getArgument(0);if(message instanceof TextMessage){
            JsonNode frame=validator.parse(((TextMessage)message).getPayload(),"s2c");
            if("game.snapshot".equals(frame.path("type").asText())){entered.countDown();assertTrue(release.await(5,TimeUnit.SECONDS));}
            slow.frames.add(frame);
        }return null;}).when(slow.socket).sendMessage(any());
        try {
            clock.set(67);server.advanceGames();Runnable stalled=sends.take();assertNotNull(stalled);
            Future<?> sending=blocked.submit(stalled);assertTrue(entered.await(2,TimeUnit.SECONDS));
            sends.runAll();assertEquals(2,last(fast,"game.snapshot").path("serverTick").asInt());
            for(int tick:new int[]{4,6,8}){clock.set((tick*1000L+29)/30);server.advanceGames();sends.runAll();}
            assertEquals(8,last(fast,"game.snapshot").path("serverTick").asInt());
            assertFalse(sending.isDone());assertNull(slow.close);
            clock.set(5067);server.maintenance();sends.runAll();
            assertNotNull(slow.close);assertEquals(1013,slow.close.getCode());
            server.advanceGames();sends.runAll();assertTrue(last(fast,"game.snapshot").path("serverTick").asInt()>8);
            release.countDown();sending.get(2,TimeUnit.SECONDS);
        } finally {release.countDown();blocked.shutdownNow();assertTrue(blocked.awaitTermination(2,TimeUnit.SECONDS));}
    }

    @Test void ownerLeavingPlayingEliminatesOnlyTheOwnerAndTheOthersContinue() throws Exception {
        List<Client> players=room(3,true);Client a=players.get(0),b=players.get(1);long began=clock.get();
        ack(send(a,"room.leave",obj(),context(a,false,true)));step(began+67);
        assertEquals("playing",last(b,"room.snapshot").path("payload").path("state").asText());
        assertEquals(2,last(b,"room.snapshot").path("payload").path("members").size());
        assertEquals(b.id,last(b,"room.snapshot").path("payload").path("ownerPlayerId").asText());
        assertEquals(0,tank(b,a.id).path("hp").asInt());assertEquals(2,last(b,"game.snapshot").path("serverTick").asInt());
        assertFalse(b.frames.stream().anyMatch(frame->"game.finished".equals(frame.path("type").asText())));
        ack(send(a,"room.create",obj().put("gameId","tank-battle").put("capacity",2),null));
    }

    private static final class Client {
        final String id,socketId;final WebSocketSession socket=mock(WebSocketSession.class);final List<JsonNode> frames=Collections.synchronizedList(new ArrayList<>());volatile CloseStatus close;
        Client(String id,String socketId){this.id=id;this.socketId=socketId;}
    }
    private static final class Manual extends AbstractExecutorService {
        final Deque<Runnable> tasks=new ArrayDeque<>();boolean stopped;
        @Override public synchronized void execute(Runnable task){tasks.addLast(task);}
        synchronized Runnable take(){return tasks.pollFirst();}
        void runAll(){Runnable task;while((task=take())!=null)task.run();}
        @Override public void shutdown(){stopped=true;}
        @Override public List<Runnable> shutdownNow(){stopped=true;return Collections.emptyList();}
        @Override public boolean isShutdown(){return stopped;}
        @Override public boolean isTerminated(){return stopped;}
        @Override public boolean awaitTermination(long timeout,TimeUnit unit){return stopped;}
    }
}
