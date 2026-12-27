package com.cupk.research.core;

import java.util.*;
import java.util.concurrent.CancellationException;

/** Bounded unverified answer view. Progress events and final claim checks never enter this sequence. */
public final class AnswerJournal {
    private AnswerJournal() {}
    static final String KEY="answerFrames";
    static void start(Map<String,Object> task) {
        if(!"ask".equals(task.get("type")))return;
        task.put("answerStartedAt",System.currentTimeMillis());
        task.remove(KEY);task.remove("answerPreviewLength");task.remove("firstDeltaMs");
        task.remove("previewLimited");task.remove("streamMode");task.remove("result");
        if(((Number)task.getOrDefault("answerSeq",0)).longValue()>0 || ((Number)task.get("attempts")).intValue()>1)frame(task,"RESET","",1);
    }
    static void append(Map<String,Object> task,String type,String text,int attempt){
        if(!"ask".equals(task.get("type")) || !"RUNNING".equals(task.get("status")))throw new CancellationException();
        if(!Set.of("DELTA","FALLBACK","RESET").contains(type))throw new IllegalArgumentException("无效增量类型");
        int length=((Number)task.getOrDefault("answerPreviewLength",0)).intValue();
        if("DELTA".equals(type)){
            if(text.isEmpty() || (length==0 && text.isBlank()))return;
            if(length>=32000 || records(task).size()>=4000){
                if(!Boolean.TRUE.equals(task.put("previewLimited",true)))frame(task,"FALLBACK","预览已达显示上限，等待最终核验",attempt);
                return;
            }
            int end=Math.min(text.length(),32000-length);
            if(end>0 && Character.isHighSurrogate(text.charAt(end-1)))end--;
            text=text.substring(0,end);
            task.put("answerPreviewLength",length+text.length());
            task.put("streamMode","STREAM");
        } else if("FALLBACK".equals(type))task.put("streamMode","NON_STREAM");
        frame(task,type,text,attempt);
    }
    static void terminal(Map<String,Object> task){
        if("ask".equals(task.get("type")) && Set.of("SUCCEEDED","FAILED","CANCELLED","PARTIAL").contains(task.get("status")))
            frame(task,"DONE","",((Number)task.getOrDefault("attempts",1)).intValue());
    }
    private static void frame(Map<String,Object> task,String type,String text,int attempt) {
        long seq=((Number)task.getOrDefault("answerSeq",0)).longValue()+1;
        long now=System.currentTimeMillis();
        long elapsed=Math.max(0,now-((Number)task.getOrDefault("answerStartedAt",now)).longValue());
        if("DELTA".equals(type))task.putIfAbsent("firstDeltaMs",elapsed);
        task.put("answerSeq",seq);
        Map<String,Object> item=Map.of("runId",task.get("id"),"seq",seq,"type",type,"text",text,
                "attempt",attempt,"elapsedMs",elapsed);
        if(!task.containsKey(KEY))task.put(KEY,new ArrayList<Map<String,Object>>());
        records(task).add(item);
    }
    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> records(Map<String,Object> task){
        return (List<Map<String,Object>>)task.getOrDefault(KEY,List.of());
    }
    public static List<Map<String,Object>> after(Map<String,Object> task,long cursor){
        var pending=records(task).stream().filter(e->((Number)e.get("seq")).longValue()>cursor).toList();
        long previous=cursor,now=System.currentTimeMillis();
        long start=((Number)task.getOrDefault("answerStartedAt",now)).longValue();
        for(var frame:pending){
            long seq=((Number)frame.get("seq")).longValue();
            long created=start+((Number)frame.getOrDefault("elapsedMs",0L)).longValue();
            if((seq!=previous+1 && !"RESET".equals(frame.get("type"))) || now-created>=600_000L)
                throw gap();
            previous=seq;
        }
        if(previous<((Number)task.getOrDefault("answerSeq",0)).longValue())throw gap();
        return pending;
    }
    private static VerificationProblem gap(){
        return new VerificationProblem(409,"EVENT_GAP","回答预览已过期或不连续，请重新读取任务快照");
    }
    public static Map<String,Object> publicView(Map<String,Object> task){
        var view=new LinkedHashMap<>(task);
        view.put("lastSeq",task.getOrDefault("answerSeq",0));
        view.remove(KEY);
        return view;
    }
}
