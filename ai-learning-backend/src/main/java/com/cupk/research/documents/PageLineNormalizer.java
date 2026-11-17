package com.cupk.research.documents;

import java.util.*;

/** Reassembles positioned PDF callbacks using source baselines and real horizontal gaps. */
final class PageLineNormalizer {
    private static final double BASELINE_TOLERANCE=.003;
    private PageLineNormalizer() { }

    static List<Map<String,Object>> normalize(List<Map<String,Object>> fragments) {
        if(fragments.stream().anyMatch(fragment->!(fragment.get("bbox") instanceof List<?>)))return fragments;
        var ordered=new ArrayList<>(fragments);
        ordered.sort(Comparator.comparingDouble((Map<String,Object> fragment)->box(fragment,3)).thenComparingDouble(fragment->box(fragment,0)));
        var lines=new ArrayList<Map<String,Object>>();
        for(int start=0;start<ordered.size();) {
            int end=start+1;double baseline=box(ordered.get(start),3);
            while(end<ordered.size() && Math.abs(box(ordered.get(end),3)-baseline)<=BASELINE_TOLERANCE)end++;
            var row=new ArrayList<>(ordered.subList(start,end));row.sort(Comparator.comparingDouble(fragment->box(fragment,0)));
            Map<String,Object> current=null;
            for(var fragment:row) {
                if(current==null || !adjacent(current,fragment)) {
                    current=new LinkedHashMap<>(fragment);lines.add(current);
                } else merge(current,fragment);
            }
            start=end;
        }
        return lines;
    }
    private static boolean adjacent(Map<String,Object> left,Map<String,Object> right) {
        double gap=box(right,0)-box(left,2);
        double height=Math.max(box(left,3)-box(left,1),box(right,3)-box(right,1));
        return gap>=-.002 && gap<=Math.min(.035,height*1.25);
    }
    private static void merge(Map<String,Object> left,Map<String,Object> right) {
        String first=Objects.toString(left.get("text"),""),second=Objects.toString(right.get("text"),"");
        double gap=box(right,0)-box(left,2),height=Math.max(box(left,3)-box(left,1),box(right,3)-box(right,1));
        String separator=gap<=Math.max(.001,height*.06)||cjkEdge(first,second)?"":" ";
        if(second.matches("^[,.;:!?，。；：！？)\\]}].*"))separator="";
        if(left.get("fontSize") instanceof Number a && right.get("fontSize") instanceof Number b) {
            left.put("fontSize",(a.doubleValue()*first.length()+b.doubleValue()*second.length())/Math.max(1,first.length()+second.length()));
        }
        left.put("bbox",List.of(Math.min(box(left,0),box(right,0)),Math.min(box(left,1),box(right,1)),Math.max(box(left,2),box(right,2)),Math.max(box(left,3),box(right,3))));
        left.put("text",first+separator+second);
    }
    private static boolean cjkEdge(String first,String second) {
        return !first.isEmpty()&&!second.isEmpty() && (isCjk(first.codePointBefore(first.length()))||isCjk(second.codePointAt(0)));
    }
    private static boolean isCjk(int point) {return Character.UnicodeScript.of(point)==Character.UnicodeScript.HAN;}
    private static double box(Map<String,Object> source,int index) {return ((Number)((List<?>)source.get("bbox")).get(index)).doubleValue();}
}
