package com.cupk.research.documents;

import java.util.*;

/** Reassembles positioned PDF callbacks using source baselines and real horizontal gaps. */
final class PageLineNormalizer {
    static final String VERSION="column-bands-v5";
    private static final double BASELINE_TOLERANCE=.003;
    private static final java.util.regex.Pattern INDEX_ENTRY=
            java.util.regex.Pattern.compile("[,，]\\h*\\d+(?:[–-]\\d+)?$");
    private PageLineNormalizer() { }

    static List<Map<String,Object>> normalize(List<Map<String,Object>> fragments) {
        if(fragments.stream().anyMatch(fragment->!(fragment.get("bbox") instanceof List<?>)))return fragments;
        var ordered=publicationOrdinals(fragments);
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
        return readingOrder(lines);
    }

    // A small raised suffix is sometimes emitted before the line it completes.
    // Keep the printed glyph, and never infer a missing ordinal from the venue.
    private static List<Map<String,Object>> publicationOrdinals(List<Map<String,Object>> fragments) {
        var ordered=new ArrayList<>(fragments);
        var replacements=new IdentityHashMap<Map<String,Object>,List<Map<String,Object>>>();
        for(var suffix:fragments) {
            String text=Objects.toString(suffix.get("text"),"").strip();
            if(!Set.of("st","nd","rd","th").contains(text) || box(suffix,2)-box(suffix,0)>.023)continue;
            int match=-1;
            for(int i=0;i<ordered.size();i++) {
                var candidate=ordered.get(i);
                double gap=box(suffix,0)-box(candidate,2), rise=box(candidate,3)-box(suffix,3);
                if(gap<-.001 || gap>.004 || rise<=BASELINE_TOLERANCE || rise>.009)continue;
                String base=Objects.toString(candidate.get("text"),"").strip();
                if(!base.matches("(?:.* )?[1-9]\\d{0,2}") || !publicationPrefix(fragments,candidate))continue;
                int n=Integer.parseInt(base.substring(base.lastIndexOf(' ')+1));
                String expected=n%100>=11 && n%100<=13 ? "th" : switch(n%10) {
                    case 1 -> "st"; case 2 -> "nd"; case 3 -> "rd"; default -> "th";
                };
                if(!text.equals(expected))continue;
                if(match!=-1){match=-1;break;}
                match=i;
            }
            if(match<0)continue;
            replacements.computeIfAbsent(ordered.get(match),k->new ArrayList<>()).add(suffix);
        }
        if(replacements.isEmpty())return ordered;
        var consumed=Collections.newSetFromMap(new IdentityHashMap<Map<String,Object>,Boolean>());
        for(int i=0;i<ordered.size();i++){
            var matches=replacements.get(ordered.get(i));
            if(matches==null || matches.size()!=1)continue;
            var suffix=matches.getFirst();
            var base=new LinkedHashMap<>(ordered.get(i));
            String original=Objects.toString(base.get("text"),"").strip();
            merge(base,suffix);
            base.put("text",original+Objects.toString(suffix.get("text"),"").strip());
            ordered.set(i,base);
            consumed.add(suffix);
        }
        ordered.removeIf(consumed::contains);
        return ordered;
    }

    private static boolean publicationPrefix(List<Map<String,Object>> fragments,Map<String,Object> end){
        var row=fragments.stream().filter(p->Math.abs(box(p,3)-box(end,3))<=BASELINE_TOLERANCE
                        && box(p,0)<=box(end,0))
                .sorted(Comparator.comparingDouble(p->box(p,0))).toList();
        Map<String,Object> prefix=null;
        for(var p:row){
            if(prefix==null || !adjacent(prefix,p))prefix=new LinkedHashMap<>(p);
            else merge(prefix,p);
        }
        return prefix!=null && Objects.toString(prefix.get("text"),"").strip()
                .matches("(?i)Proceedings of the [1-9]\\d{0,2}");
    }

    static String readingText(String published,List<Map<String,Object>> lines) {
        if(!hasProseColumns(lines))return published;
        var reading=String.join("\n",lines.stream().map(l->Objects.toString(l.get("text"),"")).toList());
        // Old page caches can contain incomplete coordinates. Reordering may
        // change whitespace but must account for every published character.
        return Arrays.equals(characters(published),characters(reading)) ? reading : published;
    }

    private static int[] characters(String text) {
        return text.codePoints().filter(c->!Character.isWhitespace(c)).sorted().toArray();
    }

    // A few aligned formula or table cells can form a band on a single-column page.
    // Only project columns into the reader when they dominate the prose on the page.
    private static boolean hasProseColumns(List<Map<String,Object>> lines) {
        if(lines.stream().noneMatch(line->line.containsKey("column")))return false;
        int left=0,right=0,spanning=0;
        boolean index=false,hasLeft=false,hasRight=false;
        for(var line:lines) {
            String text=Objects.toString(line.get("text"),"");
            if(line.containsKey("sourceRole")) {
                if("header".equals(line.get("sourceRole")) && indexHeading(text))index=true;
                continue;
            }
            int column=(int)line.getOrDefault("column",-1);
            hasLeft|=column==0;
            hasRight|=column==1;
            if(!(line.get("bbox") instanceof List<?>) || box(line,2)-box(line,0)<.15
                    || text.codePoints().filter(Character::isLetter).limit(6).count()<6)continue;
            if(column==0)left++;
            else if(column==1)right++;
            else spanning++;
        }
        return (index && hasLeft && hasRight) || (left>=2 && right>=2 && left+right>2*spanning);
    }

    private static boolean indexHeading(String text) {
        return text.equalsIgnoreCase("Index") || text.equals("索引");
    }

    private static boolean indexEntry(Map<String,Object> line) {
        return INDEX_ENTRY.matcher(Objects.toString(line.get("text"),"").strip()).find();
    }

    // A short last index column may have just one item. Require a running index
    // heading, a shared first baseline, a clear gap and repeated locators below.
    private static boolean lastIndexColumn(List<Map<String,Object>> body) {
        if(body.size()<5)return false;
        var left=body.getFirst();
        var right=body.get(1);
        double start=box(right,0);
        if(Math.abs(box(left,3)-box(right,3))>BASELINE_TOLERANCE || start<.4
                || start-box(left,2)<.06 || !indexEntry(left) || !indexEntry(right))return false;
        int entries=0;
        for(int i=2;i<body.size();i++) {
            var line=body.get(i);
            if(box(line,1)>.88)break;
            if(box(line,2)>start-.012)return false;
            if(indexEntry(line))entries++;
        }
        return entries>=3;
    }

    private static List<Map<String,Object>> readingOrder(List<Map<String,Object>> source) {
        var headers=new ArrayList<Map<String,Object>>();var footers=new ArrayList<Map<String,Object>>();
        var body=new ArrayList<Map<String,Object>>();
        boolean indexPage=source.stream().anyMatch(l->box(l,1)<.16 && indexHeading(Objects.toString(l.get("text"),"")))
                && source.stream().filter(PageLineNormalizer::indexEntry).limit(5).count()==5;
        for(var original:source) {
            var line=new LinkedHashMap<>(original);String text=Objects.toString(line.get("text"),"");
            boolean runningName=text.matches("(?i)references|bibliography|参考文献") || (indexPage && indexHeading(text));
            if(box(line,1)<.16 && (runningName || text.matches("\\d+"))) {
                line.put("sourceRole","header");headers.add(line);
            } else if(box(line,1)>.88 && (text.matches("\\d+") || text.contains("Creative Commons") || text.contains("MIT Press"))) {
                line.put("sourceRole","footer");footers.add(line);
            } else body.add(line);
        }
        if(indexPage && lastIndexColumn(body)) {
            var last=body.remove(1);
            last.put("column",1);
            int end=0;
            while(end<body.size() && box(body.get(end),1)<=.88)body.get(end++).put("column",0);
            body.add(end,last);
            headers.addAll(body);headers.addAll(footers);
            return headers;
        }
        var gaps=new ArrayList<List<Double>>();
        for(int index=1;index<body.size();index++) {
            var left=body.get(index-1);var right=body.get(index);
            if(Math.abs(box(left,3)-box(right,3))<=BASELINE_TOLERANCE
                    && box(left,2)<box(right,0)-.012 && box(left,2)>.3 && box(right,0)<.7)
                gaps.add(List.of(box(left,2),box(right,0)));
        }
        if(gaps.size()<2) {headers.addAll(body);headers.addAll(footers);return headers;}
        var edges=new TreeSet<Double>();for(var gap:gaps)edges.addAll(gap);
        var boundaries=new ArrayList<>(edges);int bestCount=0;double bestWidth=0,gutter=0;
        for(int index=1;index<boundaries.size();index++) {
            double left=boundaries.get(index-1),right=boundaries.get(index),candidate=(left+right)/2;
            int count=(int)gaps.stream().filter(gap->gap.get(0)<=candidate && gap.get(1)>=candidate).count();
            if(count>bestCount || (count==bestCount && right-left>bestWidth)) {
                bestCount=count;bestWidth=right-left;gutter=candidate;
            }
        }
        if(bestCount<2) {headers.addAll(body);headers.addAll(footers);return headers;}
        var result=new ArrayList<Map<String,Object>>(headers);
        var band=new ArrayList<Map<String,Object>>();
        for(var line:body) {
            if(box(line,0)<gutter && box(line,2)>gutter) {
                appendColumns(result,band,gutter);band.clear();result.add(line);
            } else band.add(line);
        }
        appendColumns(result,band,gutter);result.addAll(footers);return result;
    }

    private static void appendColumns(List<Map<String,Object>> result,List<Map<String,Object>> band,double gutter) {
        for(int column=0;column<2;column++)for(var line:band) {
            int actual=box(line,0)>=gutter?1:0;
            if(actual==column) {line.put("column",column);result.add(line);}
        }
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
