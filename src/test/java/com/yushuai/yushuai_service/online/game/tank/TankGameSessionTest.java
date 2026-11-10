package com.yushuai.yushuai_service.online.game.tank;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yushuai.yushuai_service.online.game.GameSession;
import org.junit.jupiter.api.Test;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class TankGameSessionTest {
    private TankGameSession session() throws Exception {
        return session(2);
    }
    private TankGameSession session(int count) throws Exception {
        Map<String, Integer> seats = new LinkedHashMap<>(); seats.put("a", 0); seats.put("b", 2);
        if(count==3)seats.put("c",1);
        try (InputStream input = getClass().getResourceAsStream("/online/contracts/online-config.v1.json")) {
            TankGameSession session = new TankGameSession("room", "match", seats, 1, new ObjectMapper().readTree(input));
            session.control("a", "ca", 1, true); session.control("b", "cb", 1, true);
            if(count==3)session.control("c","cc",1,true); return session;
        }
    }
    private void start(TankGameSession session) {
        assertNull(session.loaded("a", "ca", 1, "tank-v1", "arena-v1", 0));
        assertNull(session.loaded("b", "cb", 1, "tank-v1", "arena-v1", 0));
        if(session.view(0).snapshot.path("tanks").size()==3)assertNull(session.loaded("c","cc",1,"tank-v1","arena-v1",0));
        assertTrue(session.started());
    }
    private JsonNode tank(TankGameSession session, String id) {
        for (JsonNode tank : session.view(1700000000000L).snapshot.path("tanks")) if (tank.path("playerId").asText().equals(id)) return tank;
        throw new AssertionError("Missing tank");
    }
    private long ms(int tick) { return (tick * 1000L + 29) / 30; }

    @Test void everyCurrentControllerMustLoadMatchingResourcesBeforeOneCommonTickZero() throws Exception {
        TankGameSession session = session();
        assertEquals("CONFLICT", session.loaded("a", "ca", 1, "tank-v1", "wrong", 0));
        assertNull(session.loaded("a", "ca", 1, "tank-v1", "arena-v1", 0));
        assertFalse(session.started()); assertFalse(session.advance(500, 500)); assertEquals(0, session.view(500).tick);
        session.control("a", "new-a", 2, true);
        assertNull(session.loaded("b", "cb", 1, "tank-v1", "arena-v1", 100)); assertFalse(session.started());
        assertEquals("STALE_CONTROL", session.loaded("a", "ca", 2, "tank-v1", "arena-v1", 100));
        assertNull(session.loaded("a", "new-a", 2, "tank-v1", "arena-v1", 100)); assertTrue(session.started());
        assertEquals(0, session.view(100).tick); session.advance(134, 134); assertEquals(1, session.view(134).tick);
        assertNull(session.loaded("a", "new-a", 2, "tank-v1", "arena-v1", 200)); assertEquals(1, session.view(200).tick);
    }

    @Test void messagesOnlyReplaceIntentAndTickAcknowledgesLatestAppliedSequence() throws Exception {
        TankGameSession session = session(); start(session);
        assertEquals("INVALID_MESSAGE", session.input("a", "ca", 1, 1, "diagonal", true, 0));
        assertNull(session.input("a", "ca", 1, 1, "right", true, 0));
        assertNull(session.input("a", "ca", 1, 2, "down", false, 1));
        assertEquals(0, session.view(1).tick); assertEquals(0, tank(session,"a").path("lastInputSeq").asInt());
        assertEquals(66000, tank(session,"a").path("x").asInt());
        session.advance(34, 34);
        assertEquals(1, session.view(34).tick); assertEquals(69000, tank(session,"a").path("y").asInt());
        assertEquals(66000, tank(session,"a").path("x").asInt()); assertEquals(2, tank(session,"a").path("lastInputSeq").asInt());
        assertEquals(0, session.view(34).snapshot.path("bullets").size());
    }

    @Test void staleOrRepeatedInputDoesNotExtendThe250msLease() throws Exception {
        TankGameSession session = session(); start(session);
        assertNull(session.input("a", "ca", 1, 10, "right", false, 0));
        for (int tick=1; tick<=6; tick++) session.advance(ms(tick), ms(tick));
        assertEquals("STALE_INPUT", session.input("a", "ca", 1, 10, "right", false, 220));
        assertEquals("STALE_INPUT", session.input("a", "ca", 1, 9, "right", false, 230));
        session.advance(ms(7), ms(7)); int x = tank(session,"a").path("x").asInt();
        assertEquals(87000, x);
        for(int tick=8; tick<=20; tick++) session.advance(ms(tick), ms(tick));
        assertEquals(x, tank(session,"a").path("x").asInt()); assertEquals(10, tank(session,"a").path("lastInputSeq").asInt());
    }

    @Test void perPlayerRateCannotBeResetByTakingOverWithAnotherTab() throws Exception {
        TankGameSession session=session(); start(session);
        for(int sequence=1; sequence<=20; sequence++) assertNull(session.input("a","ca",1,sequence,"right",false,0));
        assertEquals("RATE_LIMITED",session.input("a","ca",1,21,"right",false,0));
        assertEquals(0,session.view(0).tick); session.advance(34,34);
        assertEquals(69000,tank(session,"a").path("x").asInt());
        session.control("a","ca2",2,true);
        assertEquals(0,tank(session,"a").path("lastInputSeq").asInt());
        assertEquals("STALE_CONTROL",session.input("a","ca",2,1,"right",false,40));
        assertEquals("STALE_CONTROL",session.input("a","ca2",1,21,"right",false,40));
        assertEquals("RATE_LIMITED",session.input("a","ca2",2,1,"right",false,40));
        session.advance(67,67); assertEquals(69000,tank(session,"a").path("x").asInt());
        assertNull(session.input("a","ca2",2,1,"right",false,1000));
        session.advance(1000,1000); assertEquals(1,tank(session,"a").path("lastInputSeq").asInt());
    }

    @Test void disconnectedTankRemainsVulnerableAndRecoveryDoesNotReviveIt() throws Exception {
        TankGameSession session=session(); start(session);
        int aSequence=0,bSequence=0;
        for(int tick=1;tick<=11;tick++) {
            if(tick%2==1) { assertNull(session.input("a","ca",1,++aSequence,"up",false,ms(tick-1))); assertNull(session.input("b","cb",1,++bSequence,"up",false,ms(tick-1))); }
            session.advance(ms(tick),ms(tick));
        }
        assertEquals(33000,tank(session,"a").path("y").asInt()); assertEquals(33000,tank(session,"b").path("y").asInt());
        session.control("b",null,1,false);
        for(int tick=12;tick<=400 && session.view(ms(tick)).result==null;tick++) {
            if(tick%2==0) assertNull(session.input("a","ca",1,++aSequence,"right",true,ms(tick-1)));
            session.advance(ms(tick),ms(tick));
        }
        assertNotNull(session.view(20000).result); assertEquals("a",session.view(20000).result.path("winnerPlayerId").asText());
        assertEquals(0,tank(session,"b").path("hp").asInt()); assertFalse(tank(session,"b").path("connected").asBoolean());
        session.control("b","cb2",2,true);
        assertTrue(tank(session,"b").path("connected").asBoolean()); assertFalse(tank(session,"b").path("alive").asBoolean());
        assertEquals(0,tank(session,"b").path("hp").asInt()); assertEquals("NOT_READY",session.input("b","cb2",2,1,"up",true,20000));
        int tick=session.view(20000).tick; session.advance(50000,50000); assertEquals(tick,session.view(50000).tick);
        session.close(); session.close(); assertFalse(session.advance(60000,60000)); assertThrows(IllegalStateException.class,()->session.view(60000));
    }

    @Test void simulationIs30HzAndSnapshotsAre15HzWithoutUnboundedCatchUp() throws Exception {
        TankGameSession session=session(); start(session); List<Integer> sent=new ArrayList<>();
        for(int tick=1;tick<=60;tick++) if(session.advance(ms(tick),ms(tick))) sent.add(session.view(ms(tick)).tick);
        assertEquals(30,sent.size()); for(int i=0;i<sent.size();i++) assertEquals((i+1)*2,sent.get(i).intValue());
        assertEquals(60,session.view(2000).tick); session.advance(62000,62000); assertEquals(63,session.view(62000).tick);
        session.advance(62000,62000); assertEquals(63,session.view(62000).tick);
        GameSession.View view=session.view(62000); assertEquals(62000,view.snapshot.path("serverTime").asLong());
        assertEquals(view.snapshot.path("destroyedBricks").size(),view.snapshot.path("terrainRevision").asInt());
        view.snapshot.withArray("tanks").removeAll(); assertEquals(2,session.view(62000).snapshot.path("tanks").size());
    }

    @Test void eliminatedPlayerCannotSubmitAnIntentWhileOtherPlayersContinueFighting() throws Exception {
        TankGameSession session=session(3);start(session);int seq=0;
        for(int tick=1;tick<=11;tick++) {
            if(tick%2==1){seq++;assertNull(session.input("a","ca",1,seq,"up",false,ms(tick-1)));assertNull(session.input("b","cb",1,seq,"up",false,ms(tick-1)));}
            session.advance(ms(tick),ms(tick));
        }
        int tick=12;
        for(;tick<=400&&tank(session,"b").path("alive").asBoolean();tick++) {
            if(tick%2==0)assertNull(session.input("a","ca",1,++seq,"right",true,ms(tick-1)));
            session.advance(ms(tick),ms(tick));
        }
        assertFalse(tank(session,"b").path("alive").asBoolean());assertNull(session.view(ms(tick)).result);
        assertEquals("PLAYER_ELIMINATED",session.input("b","cb",1,100,"right",true,ms(tick)));
        session.control("b","cb2",2,true);
        assertEquals("PLAYER_ELIMINATED",session.input("b","cb2",2,1,"up",true,ms(tick)));
        session.advance(ms(tick+1),ms(tick+1));assertEquals(0,tank(session,"b").path("hp").asInt());
    }
}
