package com.cupk.research.documents;

import java.util.*;
import java.util.regex.Pattern;

/** Narrow literal lookups. Other prompts use normal question answering.
 * The book's printed index number must never replace the physical PDF page. */
record ScientificLookup(boolean index, Pattern evidence) {
    private static final String WORD="[\\p{L}0-9][\\p{L}\\p{M}0-9_'-]{0,63}";
    private static final String TERM=WORD+"(?:\\h+"+WORD+"){0,8}";
    private static final Pattern INDEX_EN=Pattern.compile("(?iu)^(?:according to (?:the )?(?:book['’]s )?index,?\\h*)?"
            +"(?:which|what) page (?:number )?is (?:listed|given) for ("+TERM+")(?: in (?:the )?index)?\\??$");
    private static final Pattern INDEX_CN=Pattern.compile("^(?:末页|书末|书后|书中)?索引(?:中|里)?[，,]?\\h*"
            +"(.{1,225}?)\\h*(?:对应的?|的)?页码(?:是|为)?(?:多少|几)?[？?。]?$");
    private static final Pattern ADJACENT=Pattern.compile("^紧接\\h*(.{1,96}?)\\h*的\\h*(.{1,96})$");
    private static final Pattern COUNT_EN=Pattern.compile("(?iu)^how many ("+WORD+") (?:does|do) (?:the )?("+TERM+") (have|contain|include)\\??$");
    private static final String PAGES="\\d{1,6}(?:\\h*[,–—-]\\h*\\d{1,6}){0,12}";
    private static String literal(String value){
        return String.join("\\h+",Arrays.stream(value.strip().split("\\h+")).map(Pattern::quote).toList());
    }
    private static ScientificLookup entry(String key,String previous) {
        String predecessor=previous==null?"":literal(previous)+",\\h*"+PAGES+"\\h*\\R\\h*";
        return new ScientificLookup(true,Pattern.compile("(?imu)^\\h*"+predecessor+"("+literal(key)+",\\h*"+PAGES+")\\h*$"));
    }
    static ScientificLookup parse(String query){
        if(query==null || query.length()>300)return null;
        String q=query.strip();
        var cn=INDEX_CN.matcher(q);
        if(cn.matches()){
            String requested=cn.group(1).strip();
            var pair=ADJACENT.matcher(requested);
            if(pair.matches())return pair.group(2).matches(TERM) && pair.group(1).matches(TERM)
                    ? entry(pair.group(2),pair.group(1)):null;
            if(!requested.startsWith("紧接") && requested.matches(TERM))return entry(requested,null);
            return null;
        }
        var en=INDEX_EN.matcher(q);
        if(en.matches() && q.toLowerCase(Locale.ROOT).matches(".*\\bindex\\b.*"))
            return entry(en.group(1).replaceFirst("(?i) in (?:the )?index$",""),null);
        var count=COUNT_EN.matcher(q);
        if(!count.matches())return null;
        String verb=switch(count.group(3).toLowerCase(Locale.ROOT)){
            case "contain" -> "contains?";
            case "include" -> "includes?";
            default -> "(?:has|have)";
        };
        return new ScientificLookup(false,Pattern.compile("(?imu)(?:^|(?<=[.!?])\\h+)((?:the\\h+)?"+literal(count.group(2))
                +"\\h+"+verb+"\\h+(?:exactly\\h+)?\\d+(?:,\\d{3})*\\h+"+literal(count.group(1))+"\\.)"));
    }
    boolean matches(Map<String,Object> row){
        return evidence.matcher(Objects.toString(row.get("text"),"")).find();
    }
}
