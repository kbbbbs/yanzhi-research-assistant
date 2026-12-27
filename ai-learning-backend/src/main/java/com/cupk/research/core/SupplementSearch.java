package com.cupk.research.core;

import com.cupk.research.documents.ResearchDocuments;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongSupplier;

import static com.cupk.research.core.ResearchOperations.map;
import static com.cupk.research.core.VerificationProblem.rows;

/** A single run owns one durable outbound window. No requests are replayed from an unfinished receipt. */
@Service
public final class SupplementSearch {
    public interface Transport {
        List<Map<String,Object>> search(String source,String query,Duration timeout) throws Exception;
        byte[] download(String source,Map<String,Object> candidate,Duration timeout) throws Exception;
    }
    public static final class Failure extends IOException {
        final int status;
        final long retryAfterMillis;
        public Failure(int status,long retryAfterMillis) {
            this.status=status;
            this.retryAfterMillis=retryAfterMillis;
        }
    }
    @FunctionalInterface interface Pause { void waitFor(long millis) throws InterruptedException; }

    private final ResearchStore store;
    private final ResearchDocuments documents;
    private final Transport transport;
    private final LongSupplier clock;
    private final Pause pause;

    @Autowired
    public SupplementSearch(ResearchStore store,ResearchDocuments documents,Transport transport) {
        this(store,documents,transport,System::currentTimeMillis,Thread::sleep);
    }
    SupplementSearch(ResearchStore store,ResearchDocuments documents,Transport transport,LongSupplier clock,Pause pause) {
        this.store=store;
        this.documents=documents;
        this.transport=transport;
        this.clock=clock;
        this.pause=pause;
    }

    private static String text(Map<String,Object> item,String key) {
        return Objects.toString(item.get(key),"").strip();
    }

    private record Term(String query,int position,int claimOrder) {}

    private static List<Term> approved(Map<String,Object> plan,List<String> gaps) {
        if(!(plan.get("supplementClaims") instanceof List<?> claims)
                || !(map(plan,"grants").get("queries") instanceof List<?> terms)
                || claims.size()!=terms.size()) return List.of();
        var selected=new LinkedHashMap<String,Term>();
        for(int order=0;order<gaps.size();order++) {
            for(int i=0;i<claims.size();i++) {
                if(gaps.get(order).equals(claims.get(i)) && terms.get(i) instanceof String query && !query.isBlank())
                    selected.putIfAbsent(query.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+"," "),
                            new Term(query,i+1,order));
            }
        }
        return selected.values().stream().limit(2).toList();
    }

    private static Set<String> identities(Map<String,Object> item) {
        var keys=new HashSet<String>();
        ResearchChronology.identifiers(item).forEach((k,v)->keys.add(k+":"+v));
        for(String field:List.of("workId","id","pdfUrl","sha256","textFingerprint")) {
            String value=text(item,field);
            if(!value.isBlank()) keys.add(field+":"+value);
        }
        if(!text(item,"sourceUrl").isBlank()) keys.add("pdfUrl:"+text(item,"sourceUrl"));
        String title=text(item,"title").toLowerCase(Locale.ROOT).replaceAll("(?U)\\s+"," ");
        if(!title.isBlank()) keys.add("title:"+title);
        return keys;
    }

    private record Candidate(Term term,int rank,int priority,String source,Map<String,Object> paper) {}
    private record Acquired(Candidate candidate,String id) {}
    @FunctionalInterface private interface Call<T> { T send(Duration timeout) throws Exception; }

    public Map<String,Object> collect(ResearchTasks.TaskContext ctx,Map<String,Object> plan,List<String> gapIds) {
        var grants=map(plan,"grants");
        var queries=approved(plan,gapIds);
        var sources=new LinkedHashSet<String>();
        if(grants.get("sources") instanceof List<?> permitted)
            for(Object name:permitted) if("arxiv".equals(name)||"openalex".equals(name)) sources.add(name.toString());
        int original=rows(plan,"versions").size();
        var run=new Run(ctx,original,Boolean.TRUE.equals(grants.get("externalSearch")));
        var previous=map(ctx.current(),"supplement");
        if(!previous.isEmpty()) return replay(previous);
        if(!run.allowed) return run.result("NOT_AUTHORIZED");
        if(run.capacity==0) return run.result("CAPACITY");
        if(gapIds.isEmpty()) return run.result("NO_GAP");
        if(queries.isEmpty() || sources.isEmpty()) return run.result("NO_APPROVED_QUERY");
        // The first write is the compare-and-set for this run, including its original wall-clock deadline.
        try {
            ctx.updateSupplement(task->{
                if(!map(task,"supplement").isEmpty() || Boolean.TRUE.equals(task.get("externalPending"))
                        || map(task,"budget").get("rounds") instanceof Number n && n.intValue()>0)
                    throw new AlreadyClaimed();
                run.deadline=clock.getAsLong()+90_000;
                run.write(task,false);
            });
        } catch(AlreadyClaimed claimed) {
            var saved=ctx.current();
            var receipt=map(saved,"supplement");
            if(!receipt.isEmpty()) return replay(receipt);
            return Map.of("added",List.of(),"budget",map(saved,"budget"),"records",List.of(),
                    "reason","UNCERTAIN","partial",true);
        }
        run.acquire(run.search(queries,sources));
        run.closed=true;
        run.save(false);
        for(var item:run.acquired) run.prepare(item);
        return run.finish();
    }

    private static final class AlreadyClaimed extends RuntimeException {}
    private static Map<String,Object> replay(Map<String,Object> previous) {
        if(!"IN_PROGRESS".equals(previous.get("reason"))) return previous;
        var result=new LinkedHashMap<>(previous);
        result.put("reason","UNCERTAIN");
        result.put("partial",true);
        return result;
    }

    private final class Run {
        final ResearchTasks.TaskContext ctx;
        final int original,capacity;
        final boolean allowed;
        final List<Map<String,Object>> records=new ArrayList<>(), added=new ArrayList<>();
        final List<Acquired> acquired=new ArrayList<>();
        long deadline;
        int queries,logicalQueries,sourceRequests,downloadRequests,candidates,reserved;
        boolean partial,closed;
        String reason="EXHAUSTED";

        Run(ResearchTasks.TaskContext ctx,int original,boolean allowed) {
            this.ctx=ctx;
            this.original=original;
            this.allowed=allowed;
            this.capacity=allowed?Math.max(0,Math.min(3,100-original)):0;
        }

        Map<String,Object> result(String state) {
            var budget=new LinkedHashMap<String,Object>();
            int rounds=deadline>0?1:0;
            budget.put("rounds",rounds);
            budget.put("queries",queries);
            budget.put("logicalQueries",logicalQueries);
            budget.put("sourceRequests",sourceRequests);
            budget.put("downloadRequests",downloadRequests);
            budget.put("requests",sourceRequests+downloadRequests);
            budget.put("candidates",candidates);
            budget.put("reserved",reserved);
            budget.put("additions",acquired.size());
            budget.put("adopted",added.size());
            budget.put("versions",original+added.size());
            budget.put("closed",closed || !"IN_PROGRESS".equals(state));
            if(rounds>0) budget.put("deadline",Instant.ofEpochMilli(deadline).toString());
            budget.put("remaining",Map.of("rounds",capacity>0?1-rounds:0,"queries",capacity>0?2-queries:0,
                    "candidates",capacity>0?5-candidates:0,"additions",capacity-acquired.size()-reserved));
            return Map.of("added",List.copyOf(added),"records",List.copyOf(records),"budget",budget,
                    "reason",state,"partial",partial);
        }

        void write(Map<String,Object> task,boolean pending) {
            var snapshot=result("IN_PROGRESS");
            task.put("budget",snapshot.get("budget"));
            task.put("supplement",snapshot);
            if(pending) task.put("externalPending",true);
            else task.remove("externalPending");
        }

        void save(boolean pending) { ctx.updateSupplement(task->write(task,pending)); }

        Map<String,Object> finish() {
            var snapshot=result(reason);
            ctx.updateSupplement(task->{
                task.put("budget",snapshot.get("budget"));
                task.put("supplement",snapshot);
                task.remove("externalPending");
            });
            return snapshot;
        }

        boolean expired() {
            if(clock.getAsLong()>=deadline) {
                closed=true;
                partial=true;
                reason="DEADLINE";
            }
            return closed;
        }

        void audit(Candidate item,String type,String status) {
            records.add(Map.of("type",type,"source",item.source,"status",status,
                    "queryIndex",item.term.position,"rank",item.rank,"request",sourceRequests+downloadRequests));
        }

        <T> T request(Candidate item,Call<T> operation) {
            boolean search=item.rank==0;
            String type=search?"search":"acquire";
            for(int attempt=0;attempt<2 && !expired();attempt++) {
                ctx.current();
                if(search) sourceRequests++;
                else downloadRequests++;
                audit(item,type,"PENDING");
                save(true);
                store.flushExternalReservation();
                ctx.current();
                if(expired()) {
                    records.removeLast();
                    if(search)sourceRequests--;
                    else downloadRequests--;
                    save(false);
                    return null;
                }
                long until=Math.min(deadline,clock.getAsLong()+15_000);
                Exception failure=null;
                T response=null;
                try {
                    response=bounded(until,operation,false);
                } catch(CancellationException cancelled) {throw cancelled;}
                catch(Exception error) {failure=error;}
                if(failure==null) {
                    records.removeLast();
                    audit(item,type,"SUCCEEDED");
                    save(false);
                    return response;
                }
                records.removeLast();
                String status=failure instanceof Failure http?"HTTP_"+http.status:
                        failure instanceof TimeoutException?"TIMEOUT":"FAILED";
                audit(item,type,status);
                save(false);
                boolean transientError=failure instanceof Failure http?
                        http.status==429 || (http.status>=500 && http.status<600):
                        failure instanceof IOException || failure instanceof TimeoutException;
                if(attempt>0 || !transientError || expired()) break;
                long delay=Math.max(1000,failure instanceof Failure http?http.retryAfterMillis:0);
                if(delay>=deadline-clock.getAsLong()) {
                    reason="RETRY_EXCEEDS_DEADLINE";
                    closed=true;
                    break;
                }
                try {
                    bounded(deadline,ignored->{pause.waitFor(delay);return true;},false);
                } catch(CancellationException cancelled) { throw cancelled; }
                catch(Exception interrupted) { closed=true;reason="DEADLINE";break; }
            }
            partial=true;
            return null;
        }

        /** Bound DNS/headers/body and parsing alike. A late thread cannot continue writing through ResearchStore. */
        <T> T bounded(long until,Call<T> action,boolean local) throws Exception {
            long endNanos=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(Math.max(0,until-clock.getAsLong()));
            var job=new FutureTask<T>(()->{
                if(local) store.beginWork(()->clock.getAsLong()>=until || System.nanoTime()>=endNanos || ctx.cancelled());
                try {
                    ctx.current();
                    long left=until-clock.getAsLong();
                    long leftNanos=Math.min(TimeUnit.MILLISECONDS.toNanos(left),endNanos-System.nanoTime());
                    if(leftNanos<=0) throw new TimeoutException();
                    return action.send(Duration.ofNanos(leftNanos));
                } finally { if(local) store.endWork(); }
            });
            Thread.startVirtualThread(job);
            try {
                while(true) {
                    long left=until-clock.getAsLong();
                    if(left<=0 || System.nanoTime()>=endNanos) throw new TimeoutException();
                    try {
                        var response=job.get(Math.min(left,200),TimeUnit.MILLISECONDS);
                        ctx.current();
                        if(clock.getAsLong()>=until || System.nanoTime()>=endNanos) throw new TimeoutException();
                        return response;
                    } catch(TimeoutException timeout) {
                        ctx.current();
                        if(clock.getAsLong()>=until || System.nanoTime()>=endNanos) throw timeout;
                    }
                }
            } catch(ExecutionException failed) {
                if(failed.getCause() instanceof Error error) throw error;
                if(failed.getCause() instanceof CancellationException && clock.getAsLong()>=until)
                    throw new TimeoutException();
                if(failed.getCause() instanceof Exception exception) throw exception;
                throw new IllegalStateException(failed.getCause());
            } catch(InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancellationException();
            } finally { job.cancel(true); }
        }

        List<Candidate> search(List<Term> terms,Set<String> sources) {
            var pool=new ArrayList<Candidate>();
            for(var term:terms) {
                if(expired()) break;
                queries++;
                int priority=0;
                for(String source:sources) {
                    if(expired()) break;
                    logicalQueries++;
                    var request=new Candidate(term,0,priority++,source,Map.of());
                    var hits=request(request,timeout->transport.search(source,term.query,timeout));
                    if(hits==null) continue;
                    for(int i=0;i<Math.min(hits.size(),20);i++) {
                        var paper=hits.get(i);
                        if(paper==null) continue;
                        var item=new Candidate(term,i+1,request.priority,source,paper);
                        if(text(paper,"pdfUrl").isEmpty() || Boolean.FALSE.equals(paper.get("openAccess"))
                                || Boolean.FALSE.equals(paper.get("downloadable"))) audit(item,"candidate","METADATA_ONLY");
                        else pool.add(item);
                    }
                }
            }
            pool.sort(Comparator.comparingInt((Candidate item)->item.term.claimOrder).thenComparingInt(Candidate::rank)
                    .thenComparingInt(Candidate::priority).thenComparing(item->text(item.paper,"id")));
            return pool;
        }

        void acquire(List<Candidate> pool) {
            var seen=new HashSet<String>();
            var library=store.listPaperSummaries(ctx.projectId());
            for(var paper:library) seen.addAll(identities(paper));
            for(var item:pool) {
                if(expired()) break;
                var keys=identities(item.paper);
                if(!Collections.disjoint(keys,seen) ||
                        library.stream().anyMatch(paper->ResearchOperations.sameSource(paper,item.paper))) {
                    audit(item,"candidate","DUPLICATE");
                    continue;
                }
                seen.addAll(keys);
                reserved=1;
                candidates++;
                var data=request(item,timeout->transport.download(item.source,item.paper,timeout));
                try {
                    if(data==null || expired()) continue;
                    String filename=text(item.paper,"filename");
                    if(filename.isBlank()) filename="supplement-"+candidates+".pdf";
                    ctx.current();
                    var uploaded=documents.upload(ctx.projectId(),filename,new ByteArrayInputStream(data));
                    if(Boolean.TRUE.equals(uploaded.get("alreadyExists"))) {
                        audit(item,"acquire","DUPLICATE");
                        continue;
                    }
                    var id=uploaded.get("id").toString();
                    uploaded.put("sourceUrl",item.paper.get("pdfUrl"));
                    for(String field:List.of("title","doi","arxivId","published","year","authors","pdfUrl"))
                        if(item.paper.containsKey(field) && !text(item.paper,field).isEmpty()) uploaded.put(field,item.paper.get(field));
                    var saved=store.put(ctx.projectId(),"paper",id,uploaded);
                    seen.addAll(identities(saved));
                    acquired.add(new Acquired(item,id));
                    records.add(Map.of("type","acquire","source",item.source,"status","ADDED","rank",item.rank,
                            "queryIndex",item.term.position,"sha256",saved.get("sha256"),"versionId",id));
                } catch(CancellationException cancelled) {throw cancelled;}
                catch(IllegalArgumentException invalid) {
                    audit(item,"acquire","INVALID_OR_ARCHIVED");
                    partial=true;
                } finally {
                    reserved=0;
                    if(acquired.size()>=capacity) {closed=true;reason="CAPACITY";}
                    else if(candidates>=5) {closed=true;reason="CANDIDATE_LIMIT";}
                    save(false);
                }
            }
        }

        void prepare(Acquired item) {
            var candidate=item.candidate;
            try {
                var paper=bounded(clock.getAsLong()+600_000,
                        ignored->documents.parseLocal(ctx.projectId(),item.id),true);
                if(!"READY".equals(paper.get("status")) || Boolean.TRUE.equals(paper.get("archived"))
                        || rows(paper,"blocks").isEmpty() || text(paper,"indexVersion").isEmpty()) {
                    audit(candidate,"prepare","INCOMPLETE");
                    partial=true;
                } else if(!rows(paper,"duplicateCandidates").isEmpty() || ResearchChronology.inconsistentArxiv(paper)
                        || duplicateAfterParsing(paper)) {
                    audit(candidate,"prepare","IDENTITY_REVIEW");
                    partial=true;
                } else {
                    added.add(Map.of("versionId",item.id,"workId",paper.getOrDefault("workId",item.id),
                            "workRev",paper.getOrDefault("workRev",1),"parseRev",paper.get("parseRevision"),
                            "indexRev",paper.get("indexVersion"),"sha256",paper.get("sha256")));
                    audit(candidate,"prepare","READY");
                }
            } catch(CancellationException cancelled) {throw cancelled;}
            catch(Exception failure) {
                audit(candidate,"prepare",failure instanceof TimeoutException?"TIMEOUT":"FAILED");
                partial=true;
            }
            save(false);
        }

        boolean duplicateAfterParsing(Map<String,Object> paper) {
            var keys=identities(paper);
            for(var other:store.listPaperSummaries(ctx.projectId())) {
                if(!paper.get("id").equals(other.get("id")) && !Collections.disjoint(keys,identities(other))) return true;
            }
            return false;
        }
    }
}
