package com.cupk.research.core;

import com.cupk.aiacademy.model.RuntimeModelProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AnswerStreamingTest {
    private final ObjectMapper json=new ObjectMapper();
    private ResearchModel configure(HttpServer server) {
        var p=new RuntimeModelProperties();
        p.getGeneration().setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort());
        p.getGeneration().setApiKey("local-test-fixture");
        p.getGeneration().setModel("local-chat");
        p.getGeneration().setTimeoutSeconds(10);
        return new ResearchModel(p,json);
    }

    private String frame(String s) throws Exception {
        return "data: "+json.writeValueAsString(Map.of("choices",List.of(Map.of("delta",Map.of("content",s)))))+"\r\n\r\n";
    }

    @Test void receivesActualClaimBeforeCompletionAndIgnoresReasoningAndQuotes() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var first=new CountDownLatch(1);
        var early=new AtomicBoolean();
        var requested=new AtomicBoolean();
        String start="{\"claims\":[{\"text\":\"使用";
        String rest="了\\u0038台设备\",\"quote\":\"source\"},{\"text\":\"第二条\"}]}";
        String frames=": keepalive\r\n\r\ndata: {\"choices\":[{\"delta\":{\"reasoning_content\":\"do not display\"}}]}\n\n"
                +frame(start.substring(0,9))+frame(start.substring(9));
        String last=frame(rest.substring(0,4))+frame(rest.substring(4))+"data: [DONE]\n\n";
        server.createContext("/v1/chat/completions",exchange->{
            requested.set(json.readTree(exchange.getRequestBody()).path("stream").asBoolean());
            exchange.getResponseHeaders().set("Content-Type","text/event-stream; charset=utf-8");
            exchange.sendResponseHeaders(200,0);
            try(var out=exchange.getResponseBody()){
                out.write(frames.getBytes(StandardCharsets.UTF_8));out.flush();
                try {early.set(first.await(3,TimeUnit.SECONDS));} catch(InterruptedException e){Thread.currentThread().interrupt();}
                out.write(last.getBytes(StandardCharsets.UTF_8));
            }
        });
        server.start();
        try {
            var model=configure(server);
            var preview=new StringBuilder();
            var result=model.generateAnswer("instruction","source",Duration.ofSeconds(6),()->false,
                    (type,text)->{if("DELTA".equals(type)){preview.append(text);first.countDown();}});
            assertTrue(requested.get() && early.get());
            assertEquals("使用了8台设备\n第二条",preview.toString());
            assertEquals(start+rest,result);
        } finally { server.stop(0); }
    }

    @Test void completeJsonDowngradeIsMarkedAndNeverManufacturesIncrements() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var body=json.writeValueAsBytes(Map.of("choices",List.of(Map.of("message",Map.of("content","answer")))));
        server.createContext("/v1/chat/completions",e->{
            e.getRequestBody().readAllBytes();e.getResponseHeaders().set("Content-Type","application/json");
            e.sendResponseHeaders(200,body.length);
            try(var out=e.getResponseBody()){out.write(body);}
        });
        server.start();
        try {
            var types=new ArrayList<String>();
            var answer=configure(server).generateAnswer("query","source",Duration.ofSeconds(3),()->false,(t,v)->types.add(t));
            assertEquals("answer",answer);assertEquals(List.of("FALLBACK"),types);
        } finally {server.stop(0);}
    }

    @Test void truncatedOrLengthLimitedStreamCannotBecomeVerifiedText() throws Exception {
        String prefix=frame("{\"claims\":[{\"text\":\"尚未完成\"}]}");
        for(String end:List.of("","data: {\"choices\":[{\"finish_reason\":\"length\"}]}\n\ndata: [DONE]\n\n")){
            var bytes=new java.io.ByteArrayInputStream((prefix+end).getBytes(StandardCharsets.UTF_8));
            assertThrows(java.io.IOException.class,()->AnswerStream.read(bytes,json,(k,v)->{}));
        }
    }

    @Test void cancellationInterruptsStalledStreamAfterItsFirstDelta() throws Exception {
        var s=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var latch=new CountDownLatch(1);
        var cancelled=new AtomicBoolean();
        byte[] fragment=frame("{\"claims\":[{\"text\":\"未完成").getBytes(StandardCharsets.UTF_8);
        s.createContext("/v1/chat/completions",e->{
            e.getRequestBody().readAllBytes();e.getResponseHeaders().set("Content-Type","text/event-stream");e.sendResponseHeaders(200,0);
            try(var out=e.getResponseBody()){
                out.write(fragment);out.flush();
                try { latch.await(5,TimeUnit.SECONDS); } catch(InterruptedException ex){Thread.currentThread().interrupt();}
            }
        });
        s.start();
        try {
            var model=configure(s);
            assertTimeoutPreemptively(Duration.ofSeconds(3),()->assertThrows(CancellationException.class,
                    ()->model.generateAnswer("ask","source",Duration.ofSeconds(6),cancelled::get,(k,v)->cancelled.set(true))));
            assertTrue(cancelled.get());
        } finally {latch.countDown();s.stop(0);}
    }

    @Test void cancellingWhileQueuedThenRetryingKeepsAMonotonicSequence() {
        Map<String,Object> task=new LinkedHashMap<>(Map.of("id","a","type","ask","status","CANCELLED","attempts",0));
        AnswerJournal.terminal(task);
        task.put("status","RUNNING");
        task.put("attempts",1);
        AnswerJournal.start(task);
        AnswerJournal.append(task,"DELTA","新回答",1);
        var fresh=AnswerJournal.after(task,0);
        assertEquals(List.of("RESET","DELTA"),fresh.stream().map(r->r.get("type")).toList());
        assertEquals(2L,fresh.getFirst().get("seq"));
    }

    @Test void staleOrMissingAnswerFramesRequireAFreshSnapshotWithoutReplayingTheTail() {
        var task=new LinkedHashMap<String,Object>(Map.of("id","a","type","ask","status","RUNNING","attempts",1));
        AnswerJournal.start(task);
        AnswerJournal.append(task,"DELTA","old",1);
        AnswerJournal.append(task,"DELTA","tail",1);
        long started=((Number)task.get("answerStartedAt")).longValue();
        task.put("answerStartedAt",started-Duration.ofMinutes(11).toMillis());
        assertEquals("EVENT_GAP",assertThrows(VerificationProblem.class,()->AnswerJournal.after(task,0)).code());
        assertTrue(AnswerJournal.after(task,2).isEmpty());
        task.put("answerStartedAt",started);
        ((List<?>)task.get("answerFrames")).removeFirst();
        assertEquals("EVENT_GAP",assertThrows(VerificationProblem.class,()->AnswerJournal.after(task,0)).code());
        var snapshot=AnswerJournal.publicView(task);
        assertEquals(2L,snapshot.get("lastSeq"));
        assertFalse(snapshot.containsKey("answerFrames"));
        assertFalse(snapshot.containsValue("tail"));
    }

    @Test void oneAttemptIsReplayableAfterCursorAndCancelledRunCannotAppend() {
        Map<String,Object> t=new LinkedHashMap<>(Map.of("id","a","type","ask","status","RUNNING","attempts",1));
        AnswerJournal.append(t,"DELTA","A",1);
        AnswerJournal.append(t,"DELTA","B",1);
        var replay=AnswerJournal.after(t,1);
        assertEquals(1,replay.size());assertEquals("B",replay.getFirst().get("text"));
        assertEquals("a",replay.getFirst().get("runId"));
        assertEquals(2,((Number)replay.getFirst().get("seq")).intValue());
        t.put("status","CANCELLED");AnswerJournal.terminal(t);
        assertThrows(CancellationException.class,()->AnswerJournal.append(t,"DELTA","late",1));
        assertEquals("DONE",AnswerJournal.after(t,2).getFirst().get("type"));
        assertTrue(AnswerJournal.after(t,3).isEmpty());
    }
}
