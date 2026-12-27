package com.cupk.research.documents;

import java.util.*;
import java.util.regex.Pattern;

/** Adapted from the existing RagBm25 baseline, with scientific query inflection normalization. */
final class ScientificBm25 {
    private static final Pattern WORD=Pattern.compile("[\\p{IsHan}]+|[a-zA-Z0-9_]+");
    private static final Set<String> STOP=Set.of("the","a","an","and","or","is","are","was","were","to","of","in","on","for","with","what","which","how","many","this","that","it","we","our","they","their","used","using","use","during","about","from","by","as","at","does","do","did","can","could","please","compare","什么","怎么","如何","是否","请问","多少","使用");
    private ScientificBm25() { }
    static List<String> tokens(String source) {
        String normalized=source.toLowerCase(Locale.ROOT)
                .replaceAll("\\b(?:train|trains|trained|training)\\b","train")
                .replaceAll("\\bgpus\\b","gpu").replaceAll("\\bmodels\\b","model");
        var tokens=new ArrayList<String>();var matcher=WORD.matcher(normalized);
        while(matcher.find()) {
            String word=matcher.group();
            if(Character.UnicodeScript.of(word.codePointAt(0))==Character.UnicodeScript.HAN) {
                int[] points=word.codePoints().toArray();
                if(points.length==1)tokens.add(word);
                else for(int i=0;i+1<points.length;i++) {String pair=new String(points,i,2);if(!STOP.contains(pair))tokens.add(pair);}
            } else if(!STOP.contains(word))tokens.add(word);
        }
        return tokens;
    }
    static double[] scores(String query,List<String> documents) {
        var terms=new HashSet<>(tokens(query));var frequencies=new ArrayList<Map<String,Integer>>();
        var documentFrequency=new HashMap<String,Integer>();int[] length=new int[documents.size()];double average=0;
        for(int i=0;i<documents.size();i++) {
            var tokens=tokens(documents.get(i));length[i]=tokens.size();average+=length[i];var counts=new HashMap<String,Integer>();
            for(String token:tokens)if(terms.contains(token))counts.merge(token,1,Integer::sum);
            for(String token:counts.keySet())documentFrequency.merge(token,1,Integer::sum);frequencies.add(counts);
        }
        average=documents.isEmpty()?1:Math.max(1,average/documents.size());var result=new double[documents.size()];
        for(int i=0;i<documents.size();i++)for(String term:terms) {
            int count=frequencies.get(i).getOrDefault(term,0);if(count==0)continue;
            double idf=Math.log(1+(documents.size()-documentFrequency.get(term)+.5)/(documentFrequency.get(term)+.5));
            result[i]+=idf*(count*2.2)/(count+1.2*(.25+.75*length[i]/average));
        }
        return result;
    }
}
