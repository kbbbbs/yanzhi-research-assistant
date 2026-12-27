package com.cupk.research.documents;

import java.util.*;
import java.util.regex.Pattern;

/** Anchored review fields. Never treat a free-form conjunction or a table cell as a method. */
public final class ReviewEvidence {
    private ReviewEvidence() { }
    private static final Pattern NAME=Pattern.compile(
            "(?i)局部注意力|自注意力|全局注意力|\\b(?:local[ -]attention|self[ -]attention|transformer|CNN|LSTM|RNN|SVM|ResNet-?\\d+)\\b");
    private static final Pattern NAMED=Pattern.compile(
            "(?i)^(?:方法|实验方法|模型|method|model)\\h*[:：]|\\b[a-z][\\w.]*-[a-z0-9]+\\b");
    private static final Pattern OWN=Pattern.compile(
            "(?i)我们|本文|本研究|采用|\\b(?:we|our|model|architecture|introduce|propose|present|use)\\b");

    public static Map<String,Map<String,Object>> inspect(Map<String,Object> paper,String topic,
                                                        List<Map<String,Object>> evidence) {
        var experiment=ComparisonEvidence.extract(paper,topic);
        var result=new LinkedHashMap<String,Map<String,Object>>();
        for (String key:List.of("method","limitations")) {
            var field=experiment.fields.get(key);
            if (field==null) continue;
            var excerpt=field.source();
            String quote=excerpt.get("quote").toString();
            if("method".equals(key) && !NAME.matcher(field.value()).find()
                    && !NAMED.matcher(field.value()).find() && !NAMED.matcher(quote).lookingAt()) continue;
            // P07 exposes both browser indices and code points. P06/P09 require code points.
            var anchor=Map.of("versionId",excerpt.get("versionId"),"parseRev",excerpt.get("parseRev"),
                    "blockId",excerpt.get("blockId"),"page",excerpt.get("page"),
                    "start",excerpt.get("codePointStart"),"end",excerpt.get("codePointEnd"));
            result.put(key,Map.of("value",field.value(),"anchor",anchor,"quote",quote));
        }
        // Prefer an already located method from the selected experiment over surrounding prose.
        for(var source:evidence) {
            if(!"METHOD".equals(source.get("role")))continue;
            var name=NAME.matcher(source.get("quote").toString());
            if(!name.find()) continue;
            var field=new LinkedHashMap<>(source);
            field.put("value",name.group());
            result.put("method",field);
            break;
        }
        if(!result.containsKey("method"))findDeclaration(paper).ifPresent(m->result.put("method",m));
        return result;
    }

    private static boolean usable(Map<?,?> source) {
        return !Boolean.TRUE.equals(source.get("needsReview")) && !"DEEPSEEK_OCR".equals(source.get("method"))
                && !Set.of("FAILED","OCR_UNVERIFIED","PENDING").contains(Objects.toString(source.get("status"),""));
    }

    private static Optional<Map<String,Object>> findDeclaration(Map<String,Object> paper) {
        if(!usable(paper) || !(paper.get("blocks") instanceof List<?> blocks))return Optional.empty();
        var unavailable=new HashSet<Object>();
        if(paper.get("pages") instanceof List<?> pages)
            for(Object page:pages)if(page instanceof Map<?,?> p && !usable(p))unavailable.add(p.get("page"));
        boolean background=false;
        for(Object item:blocks) {
            if(!(item instanceof Map<?,?> b) || !(b.get("text") instanceof String raw))continue;
            var type=Objects.toString(b.get("type"),"paragraph");
            if("heading".equals(type)) {
                background=raw.matches("(?i).*(?:references|bibliography|related work|background|参考文献|相关工作|背景).*");
                continue;
            }
            if(background || !Set.of("paragraph","abstract","body").contains(type)
                    || !usable(b) || !(b.get("page") instanceof Number p) || p.intValue()<1
                    || unavailable.contains(p) || !(b.get("id") instanceof String id) || id.isBlank())continue;
            var name=NAME.matcher(raw);
            if(!name.find() || !OWN.matcher(raw).find() || raw.matches("(?is).*\\[\\d+].*"))continue;
            int left=Math.max(raw.lastIndexOf(". ",name.start()),raw.lastIndexOf("。",name.start()))+1;
            int right=raw.indexOf(". ",name.end()),han=raw.indexOf("。",name.end());
            if(right<0 || (han>=0 && han<right))right=han;
            right=right<0?raw.length():right+1;
            while(left<name.start() && Character.isWhitespace(raw.charAt(left)))left++;
            String quote=raw.substring(left,right);
            if(quote.length()>600 || !OWN.matcher(quote).find())continue;
            var anchor=Map.of("versionId",paper.get("id"),"parseRev",paper.get("parseRevision"),"blockId",id,
                    "page",p,"start",raw.codePointCount(0,left),"end",raw.codePointCount(0,right));
            return Optional.of(Map.of("value",name.group(),"anchor",anchor,"quote",quote));
        }
        return Optional.empty();
    }
}
